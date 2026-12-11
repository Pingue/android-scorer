package uk.co.mfrost.scorer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals

class SyncPlannerTest {

    @Test
    fun `newer side wins`() {
        val actions = SyncPlanner.plan(
            local = mapOf("a" to 2, "b" to 1, "c" to 5),
            remote = mapOf("a" to 1, "b" to 2, "c" to 5),
            baseline = emptyMap(),
        )
        assertEquals(listOf(SyncAction.Upload("a", create = false), SyncAction.Download("b")), actions)
    }

    @Test
    fun `new files are copied both ways`() {
        val actions = SyncPlanner.plan(mapOf("l" to 1), mapOf("r" to 1), emptyMap())
        assertEquals(listOf(SyncAction.Upload("l", create = true), SyncAction.Download("r")), actions)
    }

    @Test
    fun `deletions propagate when the other side is unchanged`() {
        val actions = SyncPlanner.plan(
            local = mapOf("keptLocally" to 5),
            remote = mapOf("keptRemotely" to 5),
            baseline = mapOf("keptLocally" to 5, "keptRemotely" to 5),
        )
        assertEquals(listOf(SyncAction.DeleteLocal("keptLocally"), SyncAction.DeleteRemote("keptRemotely")), actions)
    }

    @Test
    fun `edits since the last sync resurrect a deleted score`() {
        val actions = SyncPlanner.plan(mapOf("a" to 9), emptyMap(), mapOf("a" to 5))
        assertEquals(listOf(SyncAction.Upload("a", create = true)), actions)
    }

    @Test
    fun `baseline drops deleted ids and keeps the newest time`() {
        val local = mapOf("a" to 3L, "b" to 1L)
        val remote = mapOf("a" to 4L, "c" to 2L)
        val actions = listOf(SyncAction.Download("a"), SyncAction.DeleteLocal("b"), SyncAction.Download("c"))
        assertEquals(mapOf("a" to 4L, "c" to 2L), SyncPlanner.nextBaseline(local, remote, actions))
    }
}
