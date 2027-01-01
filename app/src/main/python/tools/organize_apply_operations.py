"""Apply fixed, app-validated organizer operations to the local schedule."""

import json
import re
import sqlite3
from typing import Any, Mapping, MutableMapping, MutableSet

_ITEM = "SELECT * FROM item WHERE id=?"
_EVENT = "SELECT * FROM event WHERE id=?"


def _json(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def _rows(cursor):
    columns = [column[0] for column in cursor.description]
    return (dict(zip(columns, row)) for row in cursor)


def _row(conn, query, row_id):
    row = next(_rows(conn.execute(query, (row_id,))), None)
    if row is None:
        raise ValueError("Missing schedule row")
    return row


def _resolve_event(ref, staged):
    if ref is None or ref == "":
        return None
    if ref in staged:
        return staged[ref]
    if isinstance(ref, str) and re.fullmatch(r"[+-]?[0-9]{1,19}", ref):
        event_id = int(ref)
        if -(2**63) <= event_id < 2**63:
            return event_id
    raise ValueError("Unknown event reference")


def _touch(touched_events, *event_ids):
    touched_events.update(event_id for event_id in event_ids if event_id is not None)


def _archive_event(conn, event_id):
    if conn.execute("UPDATE event SET status='archived' WHERE id=?", (event_id,)).rowcount != 1:
        raise ValueError("Missing or concurrently changed event")


def split_membership(event: Mapping[str, Any]) -> tuple[set[int], dict[int, int]]:
    """Return the source event IDs and provenance-ordered item destinations."""
    raw = event.get("merged_from")
    if raw is None:
        raise ValueError("Event has no merge history")
    provenance = json.loads(raw)
    if not isinstance(provenance, list) or len(provenance) < 2:
        raise ValueError("Invalid merge history")
    sources: set[int] = set()
    destinations: dict[int, int] = {}
    for source in provenance:
        if not isinstance(source, dict):
            raise ValueError("Invalid merge history")
        source_id = source.get("id")
        items = source.get("items")
        if (not _positive_id(source_id) or source_id == event["id"] or source_id in sources
                or not isinstance(items, list)):
            raise ValueError("Invalid merge history")
        sources.add(source_id)
        for item in items:
            if not isinstance(item, dict):
                raise ValueError("Invalid item membership in merge history")
            item_id = item.get("id")
            origin = item.get("event_id")
            if not _positive_id(item_id) or not _positive_id(origin) or origin != source_id or item_id in destinations:
                raise ValueError("Invalid item membership in merge history")
            destinations[item_id] = source_id
    return sources, destinations


def _positive_id(value):
    return type(value) is int and 0 < value < 2**63


def apply_operation(
    conn: sqlite3.Connection,
    op: Mapping[str, Any],
    tid: str,
    seq: int,
    staged: MutableMapping[str, int],
    affected: MutableSet[int],
    touched_events: MutableSet[int],
) -> dict[str, Any]:
    """Apply one decoded CamelCase forward_args operation; return inverse metadata.

    Caller validates/authorizes the operation and owns commit/rollback. The
    connection must already be in a transaction and use tuple or sqlite3.Row
    results. Discard the accumulators if the enclosing transaction rolls back.
    """
    if not conn.in_transaction:
        raise ValueError("Organizer apply requires an open transaction")
    kind = op["kind"]
    if kind == "CreateEvent":
        event_id = conn.execute(
            "INSERT INTO event(title,category,status,created_at) VALUES(?,?,'active',?)",
            (op["title"], op.get("category") or None, op["createdAt"]),
        ).lastrowid
        inverse = {"createdEventId": event_id, "afterEvent": _row(conn, _EVENT, event_id)}
        staged[f"{tid}:{seq}"] = event_id
        touched_events.add(event_id)
        return inverse
    if kind == "CreateItem":
        event_id = _resolve_event(op.get("eventRef"), staged)
        item_id = conn.execute(
            "INSERT INTO item(title,event_id,type,due,due_at,created_at,ai_created) VALUES(?,?,'task',?,?,?,1)",
            (op["title"], event_id, op["due"], op["due"], op["createdAt"]),
        ).lastrowid
        inverse = {"createdItemId": item_id, "afterItem": _row(conn, _ITEM, item_id)}
        affected.add(item_id)
        _touch(touched_events, event_id)
        return inverse
    if kind == "Attach":
        item_id = op["itemId"]
        before = _row(conn, _ITEM, item_id)
        event_id = _resolve_event(op.get("eventRef"), staged)
        if conn.execute(
            "UPDATE item SET event_id=? WHERE id=? AND deleted_at IS NULL AND merged_into IS NULL AND event_id IS ?",
            (event_id, item_id, before["event_id"]),
        ).rowcount != 1:
            raise ValueError("Missing or concurrently changed item")
        inverse = {"beforeItem": before, "afterItem": _row(conn, _ITEM, item_id), "afterEventId": event_id}
        affected.add(item_id)
        _touch(touched_events, before["event_id"], event_id)
        return inverse
    if kind == "SoftDelete":
        item_id = op["itemId"]
        before = _row(conn, _ITEM, item_id)
        if conn.execute(
            "UPDATE item SET deleted_at=? WHERE id=? AND deleted_at IS ?",
            (op["deletedAt"], item_id, before["deleted_at"]),
        ).rowcount != 1:
            raise ValueError("Missing or concurrently changed item")
        inverse = {"beforeItem": before, "afterItem": _row(conn, _ITEM, item_id)}
        affected.add(item_id)
        _touch(touched_events, before["event_id"])
        return inverse
    if kind == "RenameEvent":
        event_id = op["eventId"]
        before = _row(conn, _EVENT, event_id)
        if conn.execute(
            "UPDATE event SET title=? WHERE id=? AND title=?", (op["title"], event_id, before["title"]),
        ).rowcount != 1:
            raise ValueError("Concurrent event edit")
        inverse = {"beforeEvent": before, "afterEvent": _row(conn, _EVENT, event_id)}
        touched_events.add(event_id)
        return inverse
    if kind == "MergeItem":
        ids = list(dict.fromkeys(op["sourceIds"]))
        if not ids:
            raise ValueError("Missing merge sources")
        before = [_row(conn, _ITEM, item_id) for item_id in ids]
        merged_id = conn.execute(
            "INSERT INTO item(title,type,due,created_at,source_items) VALUES(?,'memo',?,?,?)",
            (op["title"], op["due"], op["createdAt"], _json({"source_ids": ids})),
        ).lastrowid
        for item_id in ids:
            if conn.execute(
                "UPDATE item SET merged_into=? WHERE id=? AND merged_into IS NULL AND deleted_at IS NULL",
                (merged_id, item_id),
            ).rowcount != 1:
                raise ValueError("Missing or concurrently changed source item")
        inverse = {
            "createdItemId": merged_id, "afterItem": _row(conn, _ITEM, merged_id),
            "beforeItems": before, "afterItems": [_row(conn, _ITEM, item_id) for item_id in ids],
        }
        affected.update(ids)
        affected.add(merged_id)
        _touch(touched_events, *(row["event_id"] for row in before))
        return inverse
    if kind == "MergeEvent":
        sources = [_row(conn, _EVENT, event_id) for event_id in op["sourceIds"]]
        provenance = []
        before = []
        for source in sources:
            children = sorted(
                _rows(conn.execute("SELECT * FROM item WHERE event_id=?", (source["id"],))),
                key=lambda row: (row["due"].encode("utf-16-be"), row["id"]),
            )
            before.extend(children)
            provenance.append({"id": source["id"], "title": source["title"], "items": children})
        merged_id = conn.execute(
            "INSERT INTO event(title,created_at,merged_from) VALUES(?,?,?)",
            (op["title"], op["createdAt"], _json(provenance)),
        ).lastrowid
        for source in sources:
            event_id = source["id"]
            conn.execute("UPDATE item SET event_id=? WHERE event_id=?", (merged_id, event_id))
            _archive_event(conn, event_id)
        ids = [row["id"] for row in before]
        inverse = {"createdEventId": merged_id, "beforeItems": before,
                   "afterItems": [_row(conn, _ITEM, item_id) for item_id in ids]}
        affected.update(ids)
        touched_events.update(op["sourceIds"])
        touched_events.add(merged_id)
        return inverse
    if kind == "SplitEvent":
        event_id = op["eventId"]
        sources, destinations = split_membership(_row(conn, _EVENT, event_id))
        before = [_row(conn, _ITEM, item_id) for item_id in destinations]
        for item_id, source_id in destinations.items():
            if conn.execute(
                "UPDATE item SET event_id=? WHERE id=? AND event_id=?", (source_id, item_id, event_id),
            ).rowcount != 1:
                raise ValueError("Missing or concurrently changed item membership")
        _archive_event(conn, event_id)
        inverse = {"beforeItems": before, "afterItems": [_row(conn, _ITEM, item_id) for item_id in destinations]}
        affected.update(destinations)
        touched_events.update(sources)
        touched_events.add(event_id)
        return inverse
    raise ValueError("Unknown organizer operation")
