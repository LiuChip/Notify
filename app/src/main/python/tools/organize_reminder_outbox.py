"""Record Android reminder reconciliation jobs in the organizer writer transaction."""

from uuid import uuid4


def record_reminder_recovery(connection, item_ids):
    if not item_ids:
        return
    if not connection.in_transaction:
        raise ValueError("Reminder recovery requires an open transaction")
    # Mirror ReminderRecoveryStore: no foreign key, since a removed task can
    # still have a platform alarm that the Android worker needs to cancel.
    connection.execute(
        "CREATE TABLE IF NOT EXISTS reminder_recovery(item_id INTEGER PRIMARY KEY, generation TEXT NOT NULL)"
    )
    generation = str(uuid4())
    connection.executemany(
        "REPLACE INTO reminder_recovery(item_id, generation) VALUES (?, ?)",
        ((item_id, generation) for item_id in sorted(item_ids)),
    )
