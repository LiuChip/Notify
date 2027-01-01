"""Apply an app-confirmed organizer proposal and persist its undo metadata atomically."""

from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3
import sys

if __package__:
    from .organize_apply_operations import apply_operation, split_membership
    from .organize_commit_guard import require_confirmed_snapshot, selected_operations
    from .organize_refresh_event import refresh_event
    from .organize_reminder_outbox import record_reminder_recovery
else:
    from organize_apply_operations import apply_operation, split_membership
    from organize_commit_guard import require_confirmed_snapshot, selected_operations
    from organize_refresh_event import refresh_event
    from organize_reminder_outbox import record_reminder_recovery


def _row(connection, table, row_id):
    # The table is selected by this module, never from the proposal's arguments.
    cursor = connection.execute(f"SELECT * FROM {table} WHERE id=?", (row_id,))
    row = cursor.fetchone()
    if row is None:
        raise ValueError("Missing organizer row")
    return dict(zip((column[0] for column in cursor.description), row))


def _children(connection, event_id):
    return [row[0] for row in connection.execute("SELECT id FROM item WHERE event_id=? ORDER BY id", (event_id,))]


_LEGACY_ALL = object()  # Explicit null or an empty selection must never apply the whole proposal.


def commit_proposal(connection, transaction_id, lifecycle_id, operations, rows, now, undo_hash,
                    selected_indices=_LEGACY_ALL):
    if connection.in_transaction or not re.fullmatch(r"[0-9a-f]{64}", undo_hash):
        raise ValueError("Invalid organizer commit context")
    connection.execute("BEGIN IMMEDIATE")
    try:
        rows = require_confirmed_snapshot(
            connection, transaction_id, lifecycle_id, operations, rows,
            selection=selected_indices is not _LEGACY_ALL,
        )
        decoded = [json.loads(payload) for payload in operations]
        if selected_indices is not _LEGACY_ALL:
            decoded = selected_operations(transaction_id, decoded, selected_indices, rows)
        for operation in decoded:
            kind = operation["kind"]
            item_ids = ([operation["itemId"]] if kind in ("Attach", "SoftDelete") else
                        operation["sourceIds"] if kind == "MergeItem" else [])
            if any(rows.get(f"item:{item_id}") is None for item_id in item_ids):
                raise ValueError("Organizer operation requires existing confirmed items")
            if (selected_indices is not _LEGACY_ALL and kind in ("SoftDelete", "MergeItem")
                    and any(f"reminders:{item_id}" not in rows for item_id in item_ids)):
                raise ValueError("Selected operation requires confirmed reminders")
            events = {rows[f"item:{item_id}"]["event_id"] for item_id in item_ids}
            if kind == "RenameEvent":
                events.add(operation["eventId"])
            if kind in ("Attach", "CreateItem"):
                ref = operation.get("eventRef")
                if ref and ":" not in ref:
                    events.add(int(ref))
            if any(rows.get(f"event:{event_id}") is None for event_id in events if event_id is not None):
                raise ValueError("Organizer operation requires existing confirmed events")
            if kind not in ("MergeEvent", "SplitEvent"):
                continue
            if len(decoded) != 1:
                raise ValueError("Event merge or split must stand alone")
            if kind == "MergeEvent":
                event_ids = operation["sourceIds"]
            else:
                merged_id = operation["eventId"]
                source_ids, destinations = split_membership(_row(connection, "event", merged_id))
                event_ids = sorted(source_ids | {merged_id})
                if (set(_children(connection, merged_id)) != destinations.keys()
                        or any(_children(connection, source) for source in source_ids)):
                    raise ValueError("Split membership no longer matches provenance")
            for event_id in event_ids:
                children = rows.get(f"children:{event_id}")
                if (rows.get(f"event:{event_id}") is None or children is None
                        or any(rows.get(f"item:{item_id}") is None for item_id in children)):
                    raise ValueError("Event membership snapshot is incomplete")
        if len(decoded) != len(operations):
            # Keep the transaction identity and only the selected inverses. A
            # failed apply rolls back this compaction with the schedule changes.
            deleted = connection.execute(
                "DELETE FROM change_operation WHERE transaction_id=?", (transaction_id,)
            ).rowcount
            inserted = connection.executemany(
                "INSERT INTO change_operation(transaction_id,seq,forward_sql,inverse_sql,forward_args) "
                "VALUES(?,?,'','',?)",
                ((transaction_id, seq, json.dumps(op, ensure_ascii=False, separators=(",", ":")))
                 for seq, op in enumerate(decoded, 1)),
            ).rowcount
            if deleted != len(operations) or inserted != len(decoded):
                raise ValueError("Incomplete organizer operation log")
        before_children = {key: _children(connection, snapshot["id"])
                           for key, snapshot in rows.items() if key.startswith("event:") and snapshot is not None}
        staged, affected, touched = {}, set(), set()
        inverses = [apply_operation(connection, operation, transaction_id, seq, staged, affected, touched)
                    for seq, operation in enumerate(decoded, 1)]
        created_events = {inverse["createdEventId"] for inverse in inverses if "createdEventId" in inverse}
        event_undo = {}
        for event_id in sorted(touched):
            key = f"event:{event_id}"
            created = event_id in created_events
            initial = _row(connection, "event", event_id) if created else rows[key]
            refresh_event(connection, event_id, now)
            event_undo[str(event_id)] = {
                "before": initial, "after": _row(connection, "event", event_id),
                "beforeChildren": [] if created else before_children[key],
                "afterChildren": _children(connection, event_id),
            }
            affected.update(row[0] for row in connection.execute(
                "SELECT id FROM item WHERE event_id=? AND type IN ('task','schedule')", (event_id,)))
        for seq, (operation, inverse) in enumerate(zip(decoded, inverses), 1):
            kind = operation["kind"]
            if kind in ("Attach", "SoftDelete"):
                item_id = operation["itemId"]
                inverse.update(beforeItem=rows[f"item:{item_id}"], afterItem=_row(connection, "item", item_id))
            elif kind == "MergeItem":
                ids = list(dict.fromkeys(operation["sourceIds"]))
                inverse.update(beforeItems=[rows[f"item:{item_id}"] for item_id in ids],
                               afterItems=[_row(connection, "item", item_id) for item_id in ids])
            elif kind == "RenameEvent":
                inverse["beforeEvent"] = event_undo[str(operation["eventId"])]["before"]
            event_id = inverse.get("createdEventId") or inverse.get("beforeEvent", {}).get("id")
            if event_id is not None:
                event = event_undo[str(event_id)]
                inverse.update(afterEvent=event["after"], afterChildren=event["afterChildren"])
            if seq == 1 and event_undo:
                inverse["eventUndo"] = event_undo
            saved = connection.execute(
                "UPDATE change_operation SET inverse_args=? WHERE transaction_id=? AND seq=?",
                (json.dumps(inverse, ensure_ascii=False, separators=(",", ":")), transaction_id, seq),
            ).rowcount
            if saved != 1:
                raise ValueError("Missing organizer undo record")
        record_reminder_recovery(connection, affected, now)
        changed = connection.execute(
            "UPDATE change_transaction SET status='applied', applied_at=?, undo_token_hash=? "
            "WHERE id=? AND status='proposed' AND kind='organizer' AND lifecycle_id=?",
            (now, undo_hash, transaction_id, lifecycle_id),
        ).rowcount
        if changed != 1:
            raise ValueError("Organizer proposal changed during commit")
        connection.commit()
        return affected
    finally:
        if connection.in_transaction:
            connection.rollback()


def main(argv):
    if len(argv) != 3:
        raise ValueError("Expected database and app-owned request paths")
    database, request = map(Path, argv[1:])
    data = json.loads(request.read_text(encoding="utf-8"))
    with closing(sqlite3.connect(database.absolute().as_uri() + "?mode=rw", uri=True, timeout=1.0)) as connection:
        connection.execute("PRAGMA foreign_keys=ON")
        affected = commit_proposal(connection, **data)
    print(json.dumps({"item_ids": sorted(affected)}, separators=(",", ":")))


if __name__ == "__main__":
    try:
        main(sys.argv)
    except (OSError, sqlite3.Error, ValueError, TypeError, KeyError) as exc:
        print("organize_commit failed: " + type(exc).__name__, file=sys.stderr)
        sys.exit(2)
