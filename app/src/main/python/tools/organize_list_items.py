"""List visible calendar items from an app-selected SQLite database."""

from contextlib import closing
import json
from pathlib import Path
import sqlite3
import sys


def list_items(database: Path, filters: object) -> list[dict]:
    if not isinstance(filters, dict) or filters.keys() - {"event_id", "type", "done"}:
        raise ValueError("Invalid item filters")

    conditions = ["deleted_at IS NULL", "merged_into IS NULL"]
    values = []
    if "event_id" in filters:
        event_id = filters["event_id"]
        if event_id is None:
            conditions.append("event_id IS NULL")
        elif type(event_id) is int and 0 < event_id < 2**63:
            conditions.append("event_id = ?")
            values.append(event_id)
        else:
            raise ValueError("Invalid event id")
    if "type" in filters:
        item_type = filters["type"]
        if not isinstance(item_type, str) or item_type.lower() not in {"schedule", "task", "memo"}:
            raise ValueError("Invalid item type")
        conditions.append("type = ?")
        values.append(item_type.lower())
    if "done" in filters:
        done = filters["done"]
        if type(done) is not bool:
            raise ValueError("Invalid done flag")
        conditions.append("done = ?")
        values.append(int(done))

    sql = ("SELECT id, title, event_id, due, upper(type) AS type, done FROM item WHERE "
           + " AND ".join(conditions) + " ORDER BY due, id")
    with closing(sqlite3.connect(database.absolute().as_uri() + "?mode=ro",
                                 uri=True, timeout=1.0)) as connection:
        connection.execute("PRAGMA trusted_schema = OFF")
        connection.row_factory = sqlite3.Row
        return [dict(row) | {"done": bool(row["done"])}
                for row in connection.execute(sql, values)]


def main() -> None:
    reply = {"ok": False, "error": "list_items_failed"}
    if len(sys.argv) == 3:
        try:
            reply = {"ok": True, "items": list_items(Path(sys.argv[1]), json.loads(sys.argv[2]))}
        except (OSError, ValueError, sqlite3.Error):
            pass
    print(json.dumps(reply, ensure_ascii=True, separators=(",", ":")))


if __name__ == "__main__":
    main()
