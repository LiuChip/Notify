package com.example.qqaihelper.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OrganizerSelectionTest {
    private val tid = "review"
    private val proposed = listOf(
        ChangeOperation.CreateEvent("Unused", "now"),
        ChangeOperation.Attach(10, EventRef("$tid:1")),
        ChangeOperation.CreateEvent("Course", "now"),
        ChangeOperation.Attach(11, EventRef("$tid:3")),
        ChangeOperation.CreateItem("Homework", EventRef("$tid:3"), "due", "now"),
        ChangeOperation.Attach(12, EventRef("42")),
        ChangeOperation.CreateEvent("Independent", "now"),
    )

    @Test fun sharedGroupsAreImplicitAndIndependentGroupsStaySelectable() {
        val choices = OrganizerSelection(tid, proposed, emptyMap())
        assertEquals(listOf(2, 4, 5, 6, 7), choices.selectable.toList())
        assertEquals(listOf(3, 4, 5, 7), choices.expanded(setOf(7, 5, 4)))
        assertEquals(listOf(6), choices.expanded(setOf(6)))
        assertEquals(listOf(7), choices.expanded(setOf(7)))
    }

    @Test fun laterMovesAndRenamesReplaceEarlierChoicesAndDropUnusedDestinations() {
        val plan = listOf(
            ChangeOperation.CreateEvent("Not needed", "now"),
            ChangeOperation.Attach(42, EventRef("$tid:1")),
            ChangeOperation.CreateEvent("Chosen", "now"),
            ChangeOperation.Attach(42, EventRef("$tid:3")),
            ChangeOperation.RenameEvent(11, "Draft"),
            ChangeOperation.RenameEvent(11, "Final"),
        )
        val choices = OrganizerSelection(tid, plan, emptyMap())
        assertEquals(setOf(4, 6), choices.selectable)
        assertEquals(listOf(3, 4, 6), choices.expanded(choices.selectable))
        assertThrows(IllegalArgumentException::class.java) { choices.expanded(setOf(2)) }
    }

    @Test fun compactionRewritesStagedReferencesButPreservesExistingGroupIds() {
        val compacted = OrganizerSelection.compact(tid, proposed, listOf(3, 4, 5, 6))
        assertEquals("Course", (compacted[0] as ChangeOperation.CreateEvent).title)
        assertEquals("$tid:1", (compacted[1] as ChangeOperation.Attach).eventRef?.value)
        assertEquals("$tid:1", (compacted[2] as ChangeOperation.CreateItem).eventRef?.value)
        assertEquals("42", (compacted[3] as ChangeOperation.Attach).eventRef?.value)
        assertEquals("$tid:3", (proposed[3] as ChangeOperation.Attach).eventRef?.value)
    }

    @Test fun invalidOrHiddenIndicesAndCrossProposalReferencesAreRejected() {
        val choices = OrganizerSelection(tid, proposed, emptyMap())
        assertThrows(IllegalArgumentException::class.java) { choices.expanded(emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { choices.expanded(setOf(1, 4)) }
        assertThrows(IllegalArgumentException::class.java) { choices.expanded(setOf(2, 8)) }
        assertThrows(IllegalArgumentException::class.java) { OrganizerSelection("different", proposed, emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { OrganizerSelection(tid, proposed.reversed(), emptyMap()) }
    }
}
