"""Validate the app-confirmed organizer snapshot inside the writer transaction."""


def require_confirmed_snapshot(connection, transaction_id, lifecycle_id, operations, rows):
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
    for key, snapshot in rows.items():
        kind, _, raw_id = key.partition(":")
        if not raw_id.isascii() or not raw_id.isdecimal():
            raise ValueError("Invalid organizer snapshot identifier")
        row_id = int(raw_id)
        if not 0 < row_id <= 2**63 - 1:
            raise ValueError("Invalid organizer snapshot identifier")
        if kind == "children":
            actual = [row[0] for row in connection.execute("SELECT id FROM item WHERE event_id=? ORDER BY id", (row_id,))]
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
        if actual != snapshot:
            raise ValueError("Organizer targets changed after confirmation")
