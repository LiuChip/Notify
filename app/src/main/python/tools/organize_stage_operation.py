#!/usr/bin/env python3
"""Append one app-validated operation to a private organizer proposal, not to the schedule."""
import json
from pathlib import Path
import re
import sqlite3
import sys

UUID = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}")
REQUIRED = {
    "CreateEvent": {"title", "createdAt"},
    "CreateItem": {"title", "due", "createdAt"},
    "Attach": {"itemId"},
    "SoftDelete": {"itemId", "deletedAt"},
    "RenameEvent": {"eventId", "title"},
    "MergeItem": {"sourceIds", "title", "due", "createdAt"},
    "MergeEvent": {"sourceIds", "title", "createdAt"},
    "SplitEvent": {"eventId"},
}
OPTIONAL = {"CreateEvent": {"category"}, "CreateItem": {"eventRef"}, "Attach": {"eventRef"}}
STANDALONE = {"MergeEvent", "SplitEvent"}


def positive_id(value):
    return type(value) is int and 0 < value <= 2**63 - 1


def operation_kind(raw):
    op = json.loads(raw)
    if not isinstance(op, dict) or type(op.get("kind")) is not str:
        raise ValueError("Invalid operation")
    kind = op["kind"]
    fields = op.keys() - {"kind"}
    if kind not in REQUIRED or not REQUIRED[kind] <= fields <= REQUIRED[kind] | OPTIONAL.get(kind, set()):
        raise ValueError("Unknown operation or fields")
    for key in fields:
        value = op[key]
        if key in {"itemId", "eventId"}:
            valid = positive_id(value)
        elif key == "sourceIds":
            valid = (isinstance(value, list) and len(value) >= 2 and all(map(positive_id, value))
                     and len(set(value)) == len(value))
        else:
            valid = isinstance(value, str)
        if not valid:
            raise ValueError("Invalid operation value")
    return kind


def main(argv):
    if len(argv) != 6:
        raise ValueError("Expected database path, transaction, lifecycle, sequence, and operation")
    database, transaction_id, lifecycle_id, sequence, raw = argv[1:]
    if not UUID.fullmatch(transaction_id) or not UUID.fullmatch(lifecycle_id):
        raise ValueError("Invalid organizer identifiers")
    if not re.fullmatch(r"[1-9][0-9]{0,9}", sequence) or int(sequence) > 2**31 - 1:
        raise ValueError("Invalid sequence")
    seq = int(sequence)
    kind = operation_kind(raw)
    connection = sqlite3.connect(Path(database).absolute().as_uri() + "?mode=rw", uri=True, timeout=5)
    try:
        connection.execute("BEGIN IMMEDIATE")
        owner = connection.execute(
            "SELECT status, kind, lifecycle_id FROM change_transaction WHERE id=?", (transaction_id,)
        ).fetchone()
        if owner != ("proposed", "organizer", lifecycle_id):
            raise ValueError("Transaction is not a current organizer proposal")
        existing = connection.execute(
            "SELECT seq, forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq", (transaction_id,)
        ).fetchall()
        if seq != (existing[-1][0] + 1 if existing else 1):
            raise ValueError("Stale sequence")
        if existing and (kind in STANDALONE or any(operation_kind(entry[1]) in STANDALONE for entry in existing)):
            raise ValueError("An event merge or split must stand alone")
        connection.execute(
            "INSERT INTO change_operation(transaction_id,seq,forward_sql,inverse_sql,forward_args,inverse_args) "
            "VALUES(?,?,'','',?,NULL)", (transaction_id, seq, raw),
        )
        connection.commit()
    finally:
        connection.close()
    print(json.dumps({"seq": seq}, separators=(",", ":")))


if __name__ == "__main__":
    try:
        main(sys.argv)
    except Exception as exc:
        print("organize_stage_operation failed: " + type(exc).__name__, file=sys.stderr)
        sys.exit(2)
