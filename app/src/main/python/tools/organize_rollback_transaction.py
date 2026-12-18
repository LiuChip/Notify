#!/usr/bin/env python3
"""Discard an uncommitted organizer proposal in the shared SQLite database."""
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
    database, transaction_id, lifecycle_id, rolled_back_at = argv[1:]
    if not UUID.fullmatch(transaction_id) or not UUID.fullmatch(lifecycle_id) or not UTC.fullmatch(rolled_back_at):
        raise ValueError("Invalid transaction identifiers or timestamp")
    datetime.strptime(rolled_back_at, "%Y-%m-%dT%H:%M:%S.%fZ")
    connection = sqlite3.connect("file:" + database + "?mode=rw", uri=True, timeout=5)
    try:
        connection.execute("PRAGMA busy_timeout=5000")
        connection.execute("BEGIN IMMEDIATE")
        row = connection.execute(
            "SELECT status, kind, lifecycle_id FROM change_transaction WHERE id=?", (transaction_id,)
        ).fetchone()
        if row is None:
            raise ValueError("Unknown transaction")
        if row == ("rolled_back", "organizer", lifecycle_id):
            connection.rollback()
            print(json.dumps({"rolled_back": False}, separators=(",", ":")))
            return
        if row != ("proposed", "organizer", lifecycle_id):
            raise ValueError("Transaction is not the requested proposed organizer transaction")
        changed = connection.execute(
            "UPDATE change_transaction SET status='rolled_back', rolled_back_at=? "
            "WHERE id=? AND status='proposed' AND kind='organizer' AND lifecycle_id=?",
            (rolled_back_at, transaction_id, lifecycle_id),
        ).rowcount
        if changed != 1:
            raise RuntimeError("Proposal changed while rolling back")
        connection.commit()
        print(json.dumps({"rolled_back": True}, separators=(",", ":")))
    except Exception:
        connection.rollback()
        raise
    finally:
        connection.close()


if __name__ == "__main__":
    try:
        main(sys.argv)
    except Exception as exc:
        print("organize_rollback_transaction failed: " + type(exc).__name__, file=sys.stderr)
        sys.exit(2)
