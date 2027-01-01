import json
from pathlib import Path
import re
import sqlite3
import sys
import unittest


SRC = Path(__file__).resolve().parents[2] / "main"
sys.path.insert(0, str(SRC / "python"))

from tools.organize_apply_operations import apply_operation


STAMP = "2026-12-07T12:00:00Z"


class OrganizeApplyOperationsTest(unittest.TestCase):
    def setUp(self):
        helper = SRC / "java/com/example/qqaihelper/data/ScheduleDbHelper.kt"
        schema = re.findall(r"CREATE TABLE (?:event|item) \(.*?\n\s*\)", helper.read_text(), re.S)
        self.assertEqual(len(schema), 2)
        self.conn = sqlite3.connect(":memory:", isolation_level=None)
        self.addCleanup(self.conn.close)
        self.conn.execute("PRAGMA foreign_keys=ON")
        self.conn.executescript(";".join(schema))
        self.conn.execute("CREATE TABLE audit_log(id INTEGER PRIMARY KEY, action TEXT, reason TEXT)")
        self.conn.execute("BEGIN IMMEDIATE")
        self.staged = {}
        self.affected = set()
        self.touched = set()

    def apply(self, kind, seq=1, **fields):
        return apply_operation(self.conn, {"kind": kind, **fields}, "tid", seq,
                               self.staged, self.affected, self.touched)

    def test_create_event_keeps_literal_values_and_records_staged_reference(self):
        title = "Today: 'grocery list'"
        inverse = self.apply("CreateEvent", title=title, createdAt=STAMP, category="personal")
        self.assertEqual(inverse, {"createdEventId": 1, "afterEvent": {
            "id": 1, "title": title, "category": "personal", "status": "active",
            "start_at": None, "end_at": None, "merged_from": None, "created_at": STAMP,
            "updated_at": None,
        }})
        self.assertEqual(self.staged, {"tid:1": 1})
        self.assertEqual(self.touched, {1})
        self.assertEqual(self.affected, set())

    def test_create_item_resolves_staged_reference_and_tracks_full_inverse(self):
        self.conn.row_factory = sqlite3.Row
        event_id = self.apply("CreateEvent", title="Event", createdAt=STAMP)["createdEventId"]
        self.touched.clear()
        inverse = self.apply("CreateItem", 2, title="Task", due=STAMP, createdAt=STAMP, eventRef="tid:1")
        row = dict(self.conn.execute("SELECT * FROM item").fetchone())
        self.assertEqual(inverse, {"createdItemId": row["id"], "afterItem": row})
        self.assertEqual((row["event_id"], row["type"], row["ai_created"]), (event_id, "task", 1))
        self.assertEqual(self.affected, {row["id"]})
        self.assertEqual(self.touched, {event_id})

    def test_attach_tracks_source_and_destination_and_detach_keeps_null_inverse(self):
        first = self.apply("CreateEvent", title="First", createdAt=STAMP)["createdEventId"]
        second = self.apply("CreateEvent", 2, title="Second", createdAt=STAMP)["createdEventId"]
        item = self.apply("CreateItem", 3, title="Task", due=STAMP, createdAt=STAMP, eventRef=str(first))["afterItem"]
        self.affected.clear()
        self.touched.clear()
        moved = self.apply("Attach", 4, itemId=item["id"], eventRef=str(second))
        self.assertEqual(moved, {"beforeItem": item, "afterItem": {**item, "event_id": second}, "afterEventId": second})
        self.assertEqual(self.affected, {item["id"]})
        self.assertEqual(self.touched, {first, second})
        self.touched.clear()
        detached = self.apply("Attach", 5, itemId=item["id"])
        self.assertEqual(detached, {"beforeItem": moved["afterItem"], "afterItem": {**item, "event_id": None}, "afterEventId": None})
        self.assertEqual(self.touched, {second})

    def test_soft_delete_preserves_the_item_and_its_membership_in_inverse(self):
        event_id = self.apply("CreateEvent", title="Event", createdAt=STAMP)["createdEventId"]
        item = self.apply("CreateItem", 2, title="Task", due=STAMP, createdAt=STAMP, eventRef="tid:1")["afterItem"]
        self.affected.clear()
        self.touched.clear()
        inverse = self.apply("SoftDelete", 3, itemId=item["id"], deletedAt=STAMP)
        self.assertEqual(inverse, {"beforeItem": item, "afterItem": {**item, "deleted_at": STAMP}})
        self.assertEqual(self.affected, {item["id"]})
        self.assertEqual(self.touched, {event_id})

    def test_rename_keeps_before_and_after_event_and_marks_it_touched(self):
        event = self.apply("CreateEvent", title="Old", createdAt=STAMP)["afterEvent"]
        self.touched.clear()
        inverse = self.apply("RenameEvent", 2, eventId=event["id"], title="New")
        self.assertEqual(inverse, {"beforeEvent": event, "afterEvent": {**event, "title": "New"}})
        self.assertEqual(self.touched, {event["id"]})
        self.assertFalse(self.affected)

    def test_merge_items_deduplicates_in_order_and_records_full_inverse(self):
        event_id = self.apply("CreateEvent", title="Event", createdAt=STAMP)["createdEventId"]
        first = self.apply("CreateItem", 2, title="First", due=STAMP, createdAt=STAMP)["afterItem"]
        second = self.apply("CreateItem", 3, title="Second", due=STAMP, createdAt=STAMP, eventRef="tid:1")["afterItem"]
        ordered = [second["id"], first["id"]]
        self.affected.clear()
        self.touched.clear()
        inverse = self.apply("MergeItem", 4, title="Merged", due=STAMP, createdAt=STAMP,
                             sourceIds=[*ordered, second["id"]])
        merged_id = inverse["createdItemId"]
        merged = inverse["afterItem"]
        self.assertEqual((merged["id"], merged["type"], merged["ai_created"]), (merged_id, "memo", 0))
        self.assertEqual(json.loads(merged["source_items"]), {"source_ids": ordered})
        self.assertEqual(inverse["beforeItems"], [second, first])
        self.assertEqual(inverse["afterItems"], [{**row, "merged_into": merged_id} for row in [second, first]])
        self.assertEqual(self.affected, {*ordered, merged_id})
        self.assertEqual(self.touched, {event_id})

    def test_child_cannot_move_or_merge_without_parent(self):
        parent = self.apply("CreateItem", title="Parent", due=STAMP, createdAt=STAMP)["createdItemId"]
        child = self.apply("CreateItem", 2, title="Sub", due=STAMP, createdAt=STAMP)["createdItemId"]
        self.conn.execute("UPDATE item SET parent_id=? WHERE id=?", (parent, child))
        self.apply("CreateEvent", 3, title="Group", createdAt=STAMP)
        with self.assertRaisesRegex(ValueError, "parent"):
            self.apply("Attach", 4, itemId=child, eventRef="tid:3")
        with self.assertRaisesRegex(ValueError, "parent"):
            self.apply("MergeItem", 4, sourceIds=[child, parent], title="Merged", due=STAMP, createdAt=STAMP)
        self.assertEqual([(None,), (None,)], self.conn.execute("SELECT event_id FROM item").fetchall())

    def test_move_cannot_inherit_target_calendar_interval(self):
        target = self.apply("CreateEvent", title="Interval", createdAt=STAMP)["createdEventId"]
        self.conn.execute("UPDATE event SET start_at=?, end_at='2026-12-08T12:00:00Z'", (STAMP,))
        item = self.apply("CreateItem", 2, title="Task", due=STAMP, createdAt=STAMP)["createdItemId"]
        with self.assertRaisesRegex(ValueError, "calendar interval"):
            self.apply("Attach", 3, itemId=item, eventRef=str(target))
        self.assertIsNone(self.conn.execute("SELECT event_id FROM item").fetchone()[0])

    def test_merging_archived_or_dated_events_is_rejected(self):
        a = self.apply("CreateEvent", title="First", createdAt=STAMP)["createdEventId"]
        b = self.apply("CreateEvent", 2, title="Second", createdAt=STAMP)["createdEventId"]
        for status, start, end in [("archived", None, None), ("active", STAMP, None), ("active", None, STAMP)]:
            self.conn.execute("UPDATE event SET status=?, start_at=?, end_at=? WHERE id=?", (status, start, end, a))
            with self.assertRaisesRegex(ValueError, "merge"):
                self.apply("MergeEvent", 3, sourceIds=[a, b], title="Combined", createdAt=STAMP)
        self.assertEqual(2, self.conn.execute("SELECT COUNT(*) FROM event").fetchone()[0])

    def test_split_keeps_new_dates_and_parent_relationships_intact(self):
        a = self.apply("CreateEvent", title="First", createdAt=STAMP)["createdEventId"]
        b = self.apply("CreateEvent", 2, title="Second", createdAt=STAMP)["createdEventId"]
        parent = self.apply("CreateItem", 3, title="Parent", due=STAMP, createdAt=STAMP, eventRef="tid:1")["createdItemId"]
        child = self.apply("CreateItem", 4, title="Child", due=STAMP, createdAt=STAMP, eventRef="tid:2")["createdItemId"]
        group = self.apply("MergeEvent", 5, sourceIds=[a, b], title="Combined", createdAt=STAMP)["createdEventId"]
        self.conn.execute("UPDATE event SET start_at=? WHERE id=?", (STAMP, group))
        with self.assertRaisesRegex(ValueError, "dated"):
            self.apply("SplitEvent", 6, eventId=group)
        self.conn.execute("UPDATE event SET start_at=NULL WHERE id=?", (group,))
        self.conn.execute("UPDATE item SET parent_id=? WHERE id=?", (parent, child))
        with self.assertRaisesRegex(ValueError, "parent"):
            self.apply("SplitEvent", 6, eventId=group)
        self.assertEqual([(group,), (group,)], self.conn.execute("SELECT event_id FROM item").fetchall())

    def test_split_can_revive_auto_archive_but_not_a_manually_archived_destination(self):
        first = self.apply("CreateEvent", title="First", createdAt=STAMP)["createdEventId"]
        second = self.apply("CreateEvent", 2, title="Second", createdAt=STAMP)["createdEventId"]
        self.apply("CreateItem", 3, title="Task", due=STAMP, createdAt=STAMP, eventRef="tid:1")
        group = self.apply("MergeEvent", 4, sourceIds=[first, second], title="Combined", createdAt=STAMP)["createdEventId"]
        self.conn.execute("INSERT INTO audit_log(action,reason) VALUES('event_archive',?)", (f"event_id={first}",))
        with self.assertRaisesRegex(ValueError, "manually archived"):
            self.apply("SplitEvent", 5, eventId=group)
        self.assertEqual(group, self.conn.execute("SELECT event_id FROM item").fetchone()[0])
        self.conn.execute("INSERT INTO audit_log(action,reason) VALUES('event_unarchive',?)", (f"event_id={first}",))
        self.apply("SplitEvent", 5, eventId=group)
        self.assertEqual(first, self.conn.execute("SELECT event_id FROM item").fetchone()[0])

    def test_merge_events_moves_all_children_in_provenance_order(self):
        first = self.apply("CreateEvent", title="α", createdAt=STAMP)["createdEventId"]
        second = self.apply("CreateEvent", 2, title="β", createdAt=STAMP)["createdEventId"]
        late = self.apply("CreateItem", 3, title="Late", due="2027", createdAt=STAMP, eventRef="tid:1")["afterItem"]
        early = self.apply("CreateItem", 4, title="Early", due=STAMP, createdAt=STAMP, eventRef="tid:1")["afterItem"]
        deleted = self.apply("SoftDelete", 5, itemId=early["id"], deletedAt=STAMP)["afterItem"]
        peer = self.apply("CreateItem", 6, title="Peer", due=STAMP, createdAt=STAMP, eventRef="tid:2")["afterItem"]
        self.affected.clear()
        self.touched.clear()
        inverse = self.apply("MergeEvent", 7, sourceIds=[second, first], title="Combined", createdAt=STAMP)
        merged = inverse["createdEventId"]
        ordered = [peer, deleted, late]
        self.assertEqual(inverse, {"createdEventId": merged, "beforeItems": ordered,
                                   "afterItems": [{**row, "event_id": merged} for row in ordered]})
        events = self.conn.execute("SELECT id, status, merged_from FROM event ORDER BY id").fetchall()
        self.assertEqual(events[:2], [(first, "archived", None), (second, "archived", None)])
        self.assertEqual(events[2][:2], (merged, "active"))
        self.assertEqual(json.loads(events[2][2]), [
            {"id": second, "title": "β", "items": [peer]},
            {"id": first, "title": "α", "items": [deleted, late]},
        ])
        self.assertEqual(self.affected, {row["id"] for row in ordered})
        self.assertEqual(self.touched, {first, second, merged})

    def test_split_restores_only_provenance_members_and_archives_merged_event(self):
        first = self.apply("CreateEvent", title="First", createdAt=STAMP)["createdEventId"]
        second = self.apply("CreateEvent", 2, title="Second", createdAt=STAMP)["createdEventId"]
        one = self.apply("CreateItem", 3, title="One", due=STAMP, createdAt=STAMP, eventRef="tid:1")["afterItem"]
        two = self.apply("CreateItem", 4, title="Two", due=STAMP, createdAt=STAMP, eventRef="tid:2")["afterItem"]
        merge = self.apply("MergeEvent", 5, sourceIds=[second, first], title="Combined", createdAt=STAMP)
        merged = merge["createdEventId"]
        added = self.apply("CreateItem", 6, title="New", due=STAMP, createdAt=STAMP, eventRef=str(merged))["createdItemId"]
        self.affected.clear()
        self.touched.clear()
        inverse = self.apply("SplitEvent", 7, eventId=merged)
        self.assertEqual(inverse, {"beforeItems": merge["afterItems"], "afterItems": [two, one]})
        self.assertEqual(self.affected, {one["id"], two["id"]})
        self.assertEqual(self.touched, {first, second, merged})
        self.assertEqual(self.conn.execute("SELECT status FROM event").fetchall(), [("archived",)] * 3)
        self.assertEqual(self.conn.execute("SELECT event_id FROM item WHERE id=?", (added,)).fetchone(), (merged,))

    def test_caller_can_roll_back_from_a_failed_merge_after_partial_writes(self):
        first = self.apply("CreateItem", title="Active", due=STAMP, createdAt=STAMP)["createdItemId"]
        second = self.apply("CreateItem", 2, title="Deleted", due=STAMP, createdAt=STAMP)["createdItemId"]
        self.apply("SoftDelete", 3, itemId=second, deletedAt=STAMP)
        self.conn.commit()
        original = self.conn.execute("SELECT * FROM item ORDER BY id").fetchall()
        self.conn.execute("BEGIN IMMEDIATE")
        with self.assertRaisesRegex(ValueError, "concurrently changed source item"):
            self.apply("MergeItem", sourceIds=[first, second], title="Merge", due=STAMP, createdAt=STAMP)
        self.assertTrue(self.conn.in_transaction)
        self.assertNotEqual(self.conn.execute("SELECT * FROM item ORDER BY id").fetchall(), original)
        self.conn.rollback()
        self.assertEqual(self.conn.execute("SELECT * FROM item ORDER BY id").fetchall(), original)

    def test_refuses_to_make_autocommitted_writes(self):
        self.conn.commit()
        with self.assertRaisesRegex(ValueError, "open transaction"):
            self.apply("CreateEvent", title="Event", createdAt=STAMP)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM event").fetchone(), (0,))

    def test_split_rejects_malformed_membership_before_writing(self):
        from tools.organize_apply_operations import split_membership

        def source(event_id, item_id, origin):
            return {"id": event_id, "items": [{"id": item_id, "event_id": origin}]}

        for provenance in [None, "[", "{}", json.dumps([source(1, 10, 1)]),
                           json.dumps([source(1, 10, 1), source(1, 20, 1)]),
                           json.dumps([source(1, 10, 1), source(3, 20, 3)]),
                           json.dumps([source(1, 10, 1), source(2, 10, 2)]),
                           json.dumps([source(1, 10, 1), source(2, 20, 1)])]:
            with self.subTest(provenance=provenance), self.assertRaises(ValueError):
                split_membership({"id": 3, "merged_from": provenance})
