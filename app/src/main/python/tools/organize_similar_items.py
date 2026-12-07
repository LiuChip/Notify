"""Rank visible items of the same type by text overlap and due time."""

from contextlib import closing
from datetime import datetime
import json
from pathlib import Path
import re
import sqlite3
import sys


# Include adjacent Han characters so related phrases can match without a dictionary.
HAN = r"[\u3400-\u9fff\U00020000-\U000323af]"
TOKENS = re.compile(rf"{HAN}+|(?:(?!{HAN})[^\W_])+")


def words(text: str) -> set[str]:
    result = set()
    for token in TOKENS.findall(text.casefold()):
        if re.match(HAN, token) and len(token) > 1:
            result.update(token[index:index + 2] for index in range(len(token) - 1))
        else:
            result.add(token)
    return result


def overlap(left: set[str], right: set[str]) -> float:
    shared = len(left & right)
    return shared / len(left | right) if shared else 0.0


def due_time(row: sqlite3.Row) -> datetime | None:
    try:
        value = datetime.fromisoformat(row["next_occurrence"] or row["due"])
        return value if value.tzinfo is not None else None
    except (TypeError, ValueError):
        return None


def similar_items(database: Path, raw_id: str) -> list[dict]:
    if not re.fullmatch(r"[1-9][0-9]{0,18}", raw_id) or int(raw_id) >= 2**63:
        raise ValueError("Invalid item ID")
    item_id = int(raw_id)
    visible = "deleted_at IS NULL AND merged_into IS NULL"
    columns = "id, title, event_id, due, next_occurrence, type, done, content"
    with closing(sqlite3.connect(database.absolute().as_uri() + "?mode=ro",
                                 uri=True, timeout=1.0)) as connection:
        connection.execute("PRAGMA trusted_schema = OFF")
        connection.row_factory = sqlite3.Row
        connection.execute("BEGIN")
        source = connection.execute(f"SELECT {columns} FROM item WHERE {visible} AND id = ?",
                                    (item_id,)).fetchone()
        if source is None:
            raise ValueError("Unavailable item ID")
        source_title = source["title"].strip().casefold()
        title_words = words(source_title)
        content_words = words(source["content"] or "")
        source_due = due_time(source)
        ranked = []
        candidates = connection.execute(f"SELECT {columns} FROM item WHERE {visible} AND type = ? AND id != ?",
                                        (source["type"], item_id))
        for row in candidates:
            title = row["title"].strip().casefold()
            score = (4.0 if source_title and title == source_title else 0.0)
            score += 2 * overlap(title_words, words(title))
            score += overlap(content_words, words(row["content"] or ""))
            if score == 0:
                continue
            due = due_time(row)
            if source_due is not None and due is not None:
                days_apart = abs((source_due - due).total_seconds()) / 86_400
                score += 0.5 / (1 + days_apart)
            item = {key: row[key] for key in ("id", "title", "event_id", "due")}
            item.update(type=row["type"].upper(), done=bool(row["done"]))
            ranked.append((-score, row["id"], item))
    return [item for _, _, item in sorted(ranked)]


def main() -> None:
    reply = {"ok": False, "error": "similar_items_failed"}
    if len(sys.argv) == 3:
        try:
            reply = {"ok": True, "items": similar_items(Path(sys.argv[1]), sys.argv[2])}
        except (OSError, ValueError, sqlite3.Error):
            pass
    print(json.dumps(reply, ensure_ascii=True, separators=(",", ":")))


if __name__ == "__main__":
    main()
