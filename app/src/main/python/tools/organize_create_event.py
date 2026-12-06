"""Translate organizer requests into operations for the app to preview."""

import json
import re
import sys
import unicodedata


INVALID = {"ok": False, "error": "invalid_create_event"}
EVENT_REF = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}:([1-9][0-9]{0,9})")


def valid_id(value):
    return type(value) is int and 0 < value < 2**63


def valid_ids(ids, minimum):
    return (isinstance(ids, list) and len(ids) >= minimum
            and all(map(valid_id, ids)) and len(set(ids)) == len(ids))


def grouping_operation(request):
    keys = request.keys()
    if not valid_id(request["item_id"]):
        return INVALID
    if keys == {"item_id"}:
        kind = "detach_item"
    elif keys == {"item_id", "event_id"} and valid_id(request["event_id"]):
        kind = "attach_item"
    elif keys == {"item_id", "event_ref"}:
        ref = request["event_ref"]
        match = EVENT_REF.fullmatch(ref) if isinstance(ref, str) else None
        if match is None or int(match[1]) > 2**31 - 1:
            return INVALID
        kind = "attach_item"
    else:
        return INVALID
    return {"ok": True, "operation": {"kind": kind, **request}}


def proposal(payload):
    try:
        request = json.loads(payload)
    except (ValueError, RecursionError):
        return INVALID
    if not isinstance(request, dict):
        return INVALID
    if "item_id" in request:
        return grouping_operation(request)
    if request.keys() == {"event_id"}:
        event_id = request["event_id"]
        if not valid_id(event_id):
            return INVALID
        return {"ok": True, "operation": {"kind": "split_event", "event_id": event_id}}
    if request.keys() == {"ids"}:
        ids = request["ids"]
        if not valid_ids(ids, 1):
            return INVALID
        return {"ok": True, "operation": {"kind": "delete_items", "ids": ids}}
    if request.keys() == {"title"}:
        operation = {"kind": "create_event"}
    elif request.keys() == {"event_id", "title"}:
        event_id = request["event_id"]
        if not valid_id(event_id):
            return INVALID
        operation = {"kind": "rename_event", "event_id": event_id}
    elif request.keys() == {"kind", "ids", "title"}:
        kind, ids = request["kind"], request["ids"]
        if kind not in ("merge_events", "merge_items") or not valid_ids(ids, 2):
            return INVALID
        operation = {"kind": kind, "ids": ids}
    else:
        return INVALID
    title = request["title"]
    if not isinstance(title, str):
        return INVALID
    title = title.strip()
    if not title or any(unicodedata.category(char) in {"Cc", "Cs"} for char in title):
        return INVALID
    # Match Kotlin String.length, which counts UTF-16 code units.
    if len(title.encode("utf-16-le")) > 400:
        return INVALID
    operation["title"] = title
    return {"ok": True, "operation": operation}


if __name__ == "__main__":
    print(json.dumps(proposal(sys.argv[1]) if len(sys.argv) == 2 else INVALID))
