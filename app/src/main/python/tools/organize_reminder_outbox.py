"""Record Android reminder reconciliation jobs in the organizer writer transaction."""

from uuid import uuid4


_ELIGIBLE_ITEMS = """
    FROM item i LEFT JOIN event e ON e.id = i.event_id
    WHERE i.id = ? AND i.type = 'task' AND i.done = 0 AND i.deleted_at IS NULL
      AND i.merged_into IS NULL AND (e.status IS NULL OR e.status != 'archived')
"""
_TRIGGER = "COALESCE(i.next_occurrence, i.due)"


def _request_code(item_id):
    # Kotlin Long.hashCode(): XOR the high and low halves, then cast to signed Int.
    unsigned = (item_id ^ (item_id >> 32)) & 0xFFFFFFFF
    return unsigned if unsigned < 0x80000000 else unsigned - 0x100000000


def record_reminder_recovery(connection, item_ids, now):
    """Record reminder state, then queue Android reconciliation in the same writer transaction."""
    if not item_ids:
        return
    if not connection.in_transaction:
        raise ValueError("Reminder recovery requires an open transaction")
    ordered_ids = sorted(item_ids)
    for item_id in ordered_ids:
        # An inexact alarm can still be awaiting delivery after its trigger.
        if connection.execute(
            f"""SELECT 1 {_ELIGIBLE_ITEMS} AND EXISTS (
                    SELECT 1 FROM reminder r WHERE r.item_id = i.id
                      AND r.status = 'scheduled' AND r.trigger_at = {_TRIGGER}
                )""",
            (item_id,),
        ).fetchone() is not None:
            continue
        connection.execute("DELETE FROM reminder WHERE item_id = ?", (item_id,))
        connection.execute(
            f"""INSERT OR REPLACE INTO reminder (item_id, trigger_at, request_code, status)
                SELECT i.id, {_TRIGGER}, ?, 'scheduled' {_ELIGIBLE_ITEMS} AND {_TRIGGER} >= ?""",
            (_request_code(item_id), item_id, now),
        )
    # Mirror ReminderRecoveryStore: no foreign key, since a removed task can
    # still have a platform alarm that the Android worker needs to cancel.
    connection.execute(
        "CREATE TABLE IF NOT EXISTS reminder_recovery(item_id INTEGER PRIMARY KEY, generation TEXT NOT NULL)"
    )
    generation = str(uuid4())
    connection.executemany(
        "REPLACE INTO reminder_recovery(item_id, generation) VALUES (?, ?)",
        ((item_id, generation) for item_id in ordered_ids),
    )
