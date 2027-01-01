"""Record Android reminder reconciliation jobs in the organizer writer transaction."""

from uuid import uuid4


_ELIGIBLE_ITEMS = """
    FROM item i LEFT JOIN event e ON e.id = i.event_id
    WHERE i.id = ? AND i.type IN ('task', 'schedule') AND i.done = 0 AND i.deleted_at IS NULL
      AND i.merged_into IS NULL AND (e.status IS NULL OR e.status != 'archived')
"""
# Match ReminderStore.AUTO_TRIGGER. An undated task's legacy due is only an anchor.
_TRIGGER = """COALESCE(i.next_occurrence, i.due_at,
                       CASE WHEN i.type = 'schedule' AND i.due_inferred = 0 THEN i.due END)"""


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
        item = connection.execute(f"SELECT {_TRIGGER} {_ELIGIBLE_ITEMS}", (item_id,)).fetchone()
        if item is None:
            connection.execute(
                "UPDATE reminder SET status='paused' WHERE item_id=? AND explicit=1 AND status='scheduled'",
                (item_id,),
            )
        # Never delete independent reminders or a user's cancellation of a particular deadline.
        trigger = item[0] if item else None
        connection.execute(
            "DELETE FROM reminder WHERE item_id=? AND explicit=0 AND status!='canceled' AND trigger_at IS NOT ?",
            (item_id, trigger),
        )
        if trigger is None or trigger < now or connection.execute(
            "SELECT 1 FROM reminder WHERE item_id=? AND explicit=0 AND trigger_at=?", (item_id, trigger)
        ).fetchone():
            continue
        code = _request_code(item_id)
        while connection.execute("SELECT 1 FROM reminder WHERE request_code=?", (code,)).fetchone():
            code = code + 1 if code < 2147483647 else -2147483648
        connection.execute(
            "INSERT INTO reminder (item_id, trigger_at, request_code) VALUES (?, ?, ?)",
            (item_id, trigger, code),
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
