"""Refresh derived event status inside the organizer write transaction."""


def is_manually_archived(connection, event_id):
    latest = connection.execute(
        "SELECT action FROM audit_log WHERE reason=? AND action IN ('event_archive','event_unarchive') "
        "ORDER BY id DESC LIMIT 1", (f"event_id={event_id}",)
    ).fetchone()
    return latest is not None and latest[0] == "event_archive"


def refresh_event(connection, event_id, now):
    if not connection.in_transaction:
        raise ValueError("Event refresh requires an open transaction")
    if connection.execute("SELECT 1 FROM item WHERE event_id=? LIMIT 1", (event_id,)).fetchone() is None:
        return
    # Mirror ItemRepository.ValidityWhere without the self-referential event status test.
    effective = connection.execute(
        "SELECT 1 FROM item WHERE event_id=? AND deleted_at IS NULL AND merged_into IS NULL "
        "AND done=0 AND (type='task' OR COALESCE(next_occurrence,due)>=?) LIMIT 1", (event_id, now)
    ).fetchone()
    if effective is not None and is_manually_archived(connection, event_id):
        return
    status = "active" if effective is not None else "archived"
    connection.execute("UPDATE event SET status=? WHERE id=? AND status<>?", (status, event_id, status))
