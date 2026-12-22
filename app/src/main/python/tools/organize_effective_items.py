"""Read all effective calendar items from an app-selected SQLite database."""

from contextlib import closing
from datetime import datetime
import json
from pathlib import Path
import re
import sqlite3
import sys


# Keep the validity predicate and ordering aligned with ItemRepository.EffectiveSql.
EFFECTIVE_QUERY = """
SELECT id, title, event_id, due, next_occurrence, rrule, upper(type) AS type, done
FROM v_joined_item
WHERE deleted_at IS NULL AND merged_into IS NULL AND done = 0
  AND (type = 'task' OR COALESCE(next_occurrence, due) >= ?)
  AND (event_status IS NULL OR event_status != 'archived')
ORDER BY COALESCE(next_occurrence, due), id
"""
CUTOFF = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{3}Z")


def query_effective_items(database: Path, now: str) -> list[dict]:
    if not CUTOFF.fullmatch(now):
        raise ValueError("Expected canonical UTC timestamp")
    datetime.strptime(now, "%Y-%m-%dT%H:%M:%S.%fZ")
    with closing(sqlite3.connect(database.absolute().as_uri() + "?mode=ro",
                                 uri=True, timeout=1.0)) as connection:
        connection.execute("PRAGMA trusted_schema = OFF")
        connection.row_factory = sqlite3.Row
        return [dict(row) | {"done": bool(row["done"])}
                for row in connection.execute(EFFECTIVE_QUERY, (now,))]


def main() -> None:
    reply = {"ok": False, "error": "effective_items_failed"}
    if len(sys.argv) == 3:
        try:
            reply = {"ok": True, "items": query_effective_items(Path(sys.argv[1]), sys.argv[2])}
        except (OSError, ValueError, sqlite3.Error):
            pass
    print(json.dumps(reply, ensure_ascii=True, separators=(",", ":")))


if __name__ == "__main__":
    main()
