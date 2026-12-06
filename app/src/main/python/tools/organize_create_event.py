"""Translate event title requests into operations for the app to preview."""

import json
import sys
import unicodedata


INVALID = {"ok": False, "error": "invalid_create_event"}


def proposal(payload):
    try:
        request = json.loads(payload)
    except (ValueError, RecursionError):
        return INVALID
    if not isinstance(request, dict):
        return INVALID
    if request.keys() == {"title"}:
        operation = {"kind": "create_event"}
    elif request.keys() == {"event_id", "title"}:
        event_id = request["event_id"]
        if type(event_id) is not int or not 0 < event_id < 2**63:
            return INVALID
        operation = {"kind": "rename_event", "event_id": event_id}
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
