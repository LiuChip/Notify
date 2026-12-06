"""Translate a create-event request into an operation for the app to preview."""

import json
import sys
import unicodedata


INVALID = {"ok": False, "error": "invalid_create_event"}


def proposal(payload):
    try:
        request = json.loads(payload)
    except (ValueError, RecursionError):
        return INVALID
    if not isinstance(request, dict) or request.keys() != {"title"}:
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
    return {"ok": True, "operation": {"kind": "create_event", "title": title}}


if __name__ == "__main__":
    print(json.dumps(proposal(sys.argv[1]) if len(sys.argv) == 2 else INVALID))
