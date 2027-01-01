"""Validate the app-confirmed organizer snapshot inside the writer transaction."""


def require_confirmed_snapshot(connection, transaction_id, lifecycle_id, operations, rows, *, selection=False):
    if not connection.in_transaction:
        raise ValueError("Organizer confirmation requires an open transaction")
    owner = connection.execute(
        "SELECT status, kind, lifecycle_id FROM change_transaction WHERE id=?", (transaction_id,)
    ).fetchone()
    if owner is None or tuple(owner) != ("proposed", "organizer", lifecycle_id):
        raise ValueError("Organizer proposal is no longer current")
    current = connection.execute(
        "SELECT seq, forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq", (transaction_id,)
    )
    expected = list(enumerate(operations, 1))
    if not expected or [tuple(row) for row in current] != expected:
        raise ValueError("Organizer operations changed after confirmation")
    confirmed = {}
    has_reminders = None
    for key, snapshot in rows.items():
        kind, _, raw_id = key.partition(":")
        if not raw_id.isascii() or not raw_id.isdecimal():
            raise ValueError("Invalid organizer snapshot identifier")
        row_id = int(raw_id)
        if not 0 < row_id <= 2**63 - 1:
            raise ValueError("Invalid organizer snapshot identifier")
        if kind == "children":
            actual = [row[0] for row in connection.execute("SELECT id FROM item WHERE event_id=? ORDER BY id", (row_id,))]
        elif kind == "reminders":
            # Deleting or merging this item also affects its independent reminders.
            if has_reminders is None:
                has_reminders = connection.execute(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='reminder'"
                ).fetchone() is not None
            actual = [list(row) for row in connection.execute(
                "SELECT id, trigger_at, label, recurrence_rule, local_time FROM reminder "
                "WHERE item_id=? AND explicit=1 AND status<>'canceled' ORDER BY id", (row_id,)
            )] if has_reminders else []
        else:
            if kind == "event":
                query = "SELECT * FROM event WHERE id=?"
            elif kind == "item":
                query = "SELECT * FROM item WHERE id=?"
            else:
                raise ValueError("Unknown organizer snapshot target")
            cursor = connection.execute(query, (row_id,))
            row = cursor.fetchone()
            actual = None if row is None else dict(zip((column[0] for column in cursor.description), row))
            # A metadata-only refresh may advance the timestamp. Undo must preserve
            # that newer timestamp, while all business fields still match exactly.
            if (selection and actual is not None and isinstance(snapshot, dict)
                    and "updated_at" in actual and "updated_at" in snapshot):
                snapshot = dict(snapshot, updated_at=actual["updated_at"])
        if actual != snapshot:
            raise ValueError("Organizer targets changed after confirmation")
        confirmed[key] = actual
    return confirmed


def selected_operations(transaction_id, operations, selected_indices, rows=None):
    """Translate confirmed 1-based preview indices into a contiguous undo log."""
    if (not isinstance(selected_indices, list) or not selected_indices
            or any(type(i) is not int or i < 1 or i > len(operations) for i in selected_indices)
            or sorted(set(selected_indices)) != selected_indices):
        raise ValueError("Invalid organizer selection")
    if len(operations) > 1 and any(op["kind"] in ("MergeEvent", "SplitEvent") for op in operations):
        raise ValueError("Event merge or split must stand alone")
    references = {op.get("eventRef") for op in operations if op["kind"] in ("Attach", "CreateItem")}
    # Only the last move or rename for a given row appears in the preview.
    last_moves = {op.get("itemId"): seq for seq, op in enumerate(operations, 1) if op["kind"] == "Attach"}
    last_renames = {op.get("eventId"): seq for seq, op in enumerate(operations, 1) if op["kind"] == "RenameEvent"}
    rows = rows or {}
    staged = {}
    used = set()
    selected = []
    for new_seq, original_seq in enumerate(selected_indices, 1):
        op = operations[original_seq - 1]
        if op["kind"] == "Attach":
            item_id = op.get("itemId")
            item = rows.get(f"item:{item_id}")
            current = str(item["event_id"]) if item and item["event_id"] is not None else None
            if last_moves[item_id] != original_seq or (item and current == op.get("eventRef")):
                raise ValueError("Selected move was not shown in the preview")
        elif op["kind"] == "RenameEvent":
            event_id = op["eventId"]
            event = rows.get(f"event:{event_id}")
            if last_renames[event_id] != original_seq or (event and event["title"] == op["title"]):
                raise ValueError("Selected rename was not shown in the preview")
        if op["kind"] == "CreateEvent":
            staged[f"{transaction_id}:{original_seq}"] = f"{transaction_id}:{new_seq}"
        elif op["kind"] in ("Attach", "CreateItem"):
            ref = op.get("eventRef")
            if ref and ":" in ref:
                # Resolve against the old sequence before rewriting. Otherwise
                # an omitted group could alias a newly renumbered one.
                if ref not in staged:
                    raise ValueError("Missing selected event dependency")
                used.add(ref)
                op = dict(op, eventRef=staged[ref])
        selected.append(op)
    if (staged.keys() & references) - used:
        raise ValueError("Selected event has no selected members")
    return selected
