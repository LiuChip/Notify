#!/usr/bin/env python3
"""Start a proposal transaction in the app-owned schedule database."""
from datetime import datetime
import json
import re
import sqlite3
import sys

UUID = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
UTC = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$")


def main(argv):
    if len(argv) != 5:
        raise ValueError("Expected database path, transaction ID, lifecycle ID, and UTC timestamp")
    database, transaction_id, lifecycle_id, created_at = argv[1:]
    if not UUID.fullmatch(transaction_id) or not UUID.fullmatch(lifecycle_id):
        raise ValueError("Invalid transaction identifiers")
    if not UTC.fullmatch(created_at):
        raise ValueError("Invalid UTC timestamp")
    datetime.strptime(created_at, "%Y-%m-%dT%H:%M:%S.%fZ")
    connection = sqlite3.connect("file:" + database + "?mode=rw", uri=True, timeout=5)
    try:
        connection.execute("PRAGMA busy_timeout=5000")
        connection.execute("BEGIN IMMEDIATE")
        connection.execute(
            "INSERT INTO change_transaction(id,status,created_at,kind,lifecycle_id) "
            "VALUES(?, 'proposed', ?, 'organizer', ?)",
            (transaction_id, created_at, lifecycle_id),
        )
        connection.commit()
        print(json.dumps({"transaction_id": transaction_id}, separators=(",", ":")))
    except Exception:
        connection.rollback()
        raise
    finally:
        connection.close()


if __name__ == "__main__":
    try:
        main(sys.argv)
    except Exception as exc:
        print("organize_begin_transaction failed: " + type(exc).__name__, file=sys.stderr)
        sys.exit(2)
