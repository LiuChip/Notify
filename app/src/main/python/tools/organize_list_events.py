"""Read the event projection for the organizer from an app-selected database."""

from contextlib import closing
import json
from pathlib import Path
import sqlite3
import sys


EVENTS_QUERY = """
SELECT id, title, status, item_count, schedule_count, task_count, task_done, task_open
FROM v_event_summary
ORDER BY id
"""


def list_events(database: Path) -> list[dict]:
    with closing(sqlite3.connect(database.absolute().as_uri() + "?mode=ro",
                                 uri=True, timeout=1.0)) as connection:
        connection.execute("PRAGMA trusted_schema = OFF")
        connection.row_factory = sqlite3.Row
        return [dict(row) for row in connection.execute(EVENTS_QUERY)]


def main() -> None:
    if len(sys.argv) != 2:
        reply = {"ok": False, "error": "list_events_failed"}
    else:
        try:
            reply = {"ok": True, "events": list_events(Path(sys.argv[1]))}
        except (OSError, ValueError, sqlite3.Error):
            reply = {"ok": False, "error": "list_events_failed"}
    print(json.dumps(reply, ensure_ascii=True, separators=(",", ":")))


if __name__ == "__main__":
    main()
