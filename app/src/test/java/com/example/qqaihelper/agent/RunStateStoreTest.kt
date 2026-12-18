package com.example.qqaihelper.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RunStateStoreTest {
    @Test fun permitsExpectedTransitionsAndRejectsIllegalMoves() = runBlocking {
        val store = RunStateStore()
        val first = store.start()
        assertEquals(RunStatus.PROPOSING, store.state.value.status)
        assertTrue(store.preview(first, "proposal"))
        assertEquals(RunStatus.PREVIEW, store.state.value.status)
        assertTrue(store.apply(first))
        assertEquals(RunStatus.APPLYING, store.state.value.status)
        assertTrue(store.applied(first))
        assertEquals(RunStatus.APPLIED, store.state.value.status)
        assertFalse(store.fail(first, "late failure"))
        assertEquals(RunStatus.APPLIED, store.state.value.status)
        val second = store.start()
        assertTrue(second > first)
        assertFalse(store.preview(first, "stale"))
        assertEquals(RunStatus.PROPOSING, store.state.value.status)
        assertTrue(store.rollback(second))
        assertEquals(RunStatus.ROLLED_BACK, store.state.value.status)
        val third = store.start()
        assertTrue(store.fail(third, "failure"))
        assertEquals(RunStatus.FAILED, store.state.value.status)
    }

    @Test fun cancellationAndRollbackAreCurrentRunOnly() = runBlocking {
        val store = RunStateStore()
        val run = store.start()
        assertTrue(store.cancel(run))
        assertEquals(RunStatus.ROLLED_BACK, store.state.value.status)
        val newer = store.start()
        assertFalse(store.cancel(run))
        assertEquals(RunStatus.PROPOSING, store.state.value.status)
        assertTrue(store.preview(newer, "preview"))
        assertTrue(store.rollback(newer))
        assertEquals(RunStatus.ROLLED_BACK, store.state.value.status)
    }
}
