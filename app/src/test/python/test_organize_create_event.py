import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_create_event.py"


class OrganizeCreateEventTest(unittest.TestCase):
    def run_tool(self, request):
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run(
                [sys.executable, str(SCRIPT), json.dumps(request)],
                cwd=directory, capture_output=True, text=True, timeout=5,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(list(Path(directory).iterdir()), [])
            return json.loads(result.stdout)

    def test_returns_only_a_normalized_proposal(self):
        title = "\u5468\u4f1a"
        self.assertEqual(self.run_tool({"title": f" {title} "}), {
            "ok": True, "operation": {"kind": "create_event", "title": title},
        })

    def test_rejects_invalid_titles_and_unexpected_fields(self):
        invalid = [[], {}, {"title": 7}, {"title": " "}, {"title": "a\nb"},
                   {"title": "a" * 201}, {"title": "\U0001f600" * 101},
                   {"title": "\ud800"}, {"title": "valid", "transaction_id": "other"}]
        for request in invalid:
            with self.subTest(request=request):
                self.assertEqual(self.run_tool(request), {"ok": False, "error": "invalid_create_event"})

    def test_rename_returns_only_a_normalized_proposal(self):
        self.assertEqual(self.run_tool({"event_id": 9, "title": " Updated "}), {
            "ok": True, "operation": {"kind": "rename_event", "event_id": 9, "title": "Updated"},
        })

    def test_rename_rejects_non_positive_or_non_long_ids(self):
        for invalid in [False, True, 0, -1, 9.0, "9", 2**63, None]:
            with self.subTest(event_id=invalid):
                self.assertEqual(self.run_tool({"event_id": invalid, "title": "Updated"})["ok"], False)

    def test_rename_rejects_invalid_title_and_extra_fields(self):
        for request in [{"event_id": 9, "title": "a\nb"},
                        {"event_id": 9, "title": "Updated", "transaction_id": "other"}]:
            self.assertEqual(self.run_tool(request)["ok"], False)

    def test_attach_and_detach_return_only_the_requested_operation(self):
        cases = [
            ({"item_id": 3, "event_id": 7}, "attach_item"),
            ({"item_id": 3, "event_ref": "123e4567-e89b-12d3-a456-426614174000:1"}, "attach_item"),
            ({"item_id": 3}, "detach_item"),
        ]
        for request, kind in cases:
            with self.subTest(request=request):
                self.assertEqual(self.run_tool(request), {
                    "ok": True, "operation": {"kind": kind, **request},
                })

    def test_attach_and_detach_reject_invalid_or_ambiguous_targets(self):
        cases = [
            {"item_id": True}, {"item_id": 2**63}, {"item_id": 4, "event_id": 0},
            {"item_id": 4, "event_id": 8, "event_ref": "other:1"},
            {"item_id": 4, "event_ref": "123e4567-e89b-12d3-a456-426614174000:0"},
            {"item_id": 4, "event_ref": "other:1"},
            {"item_id": 4, "transaction_id": "other"},
        ]
        for request in cases:
            with self.subTest(request=request):
                self.assertFalse(self.run_tool(request)["ok"])

    def test_split_returns_an_event_scoped_proposal(self):
        self.assertEqual(self.run_tool({"event_id": 9}), {
            "ok": True, "operation": {"kind": "split_event", "event_id": 9},
        })

    def test_split_rejects_invalid_ids_and_external_transaction(self):
        for event_id in [True, 0, -1, 9.0, "9", 2**63, None]:
            with self.subTest(event_id=event_id):
                self.assertFalse(self.run_tool({"event_id": event_id})["ok"])
        self.assertFalse(self.run_tool({"event_id": 9, "transaction_id": "other"})["ok"])

    def test_delete_preserves_the_requested_ids_and_order(self):
        for ids in [[7], [7, 2, 2**63 - 1]]:
            with self.subTest(ids=ids):
                self.assertEqual(self.run_tool({"ids": ids}), {
                    "ok": True, "operation": {"kind": "delete_items", "ids": ids},
                })

    def test_delete_rejects_empty_duplicate_or_invalid_ids(self):
        for ids in [[], [7, 7], [True], [0], [-1], [7.0], ["7"], [2**63], "7", None]:
            with self.subTest(ids=ids):
                self.assertFalse(self.run_tool({"ids": ids})["ok"])
        self.assertFalse(self.run_tool({"ids": [7], "transaction_id": "other"})["ok"])

    def test_merge_preserves_kind_and_order_and_normalizes_title(self):
        for kind in ["merge_events", "merge_items"]:
            with self.subTest(kind=kind):
                self.assertEqual(self.run_tool({"kind": kind, "ids": [9, 2], "title": " Review "}), {
                    "ok": True, "operation": {"kind": kind, "ids": [9, 2], "title": "Review"},
                })

    def test_merge_rejects_invalid_targets_and_requests(self):
        valid = {"kind": "merge_events", "ids": [9, 2], "title": "Review"}
        for fields in [{"ids": [9]}, {"ids": [9, 9]}, {"ids": [9, True]}, {"ids": [9, 2.0]},
                       {"kind": "delete_items"}, {"kind": []}, {"title": "a\nb"}, {"transaction_id": "other"}]:
            with self.subTest(fields=fields):
                self.assertFalse(self.run_tool({**valid, **fields})["ok"])
