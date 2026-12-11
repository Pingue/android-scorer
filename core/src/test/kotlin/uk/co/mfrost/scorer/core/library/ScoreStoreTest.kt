package uk.co.mfrost.scorer.core.library

import uk.co.mfrost.scorer.core.TestScores
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScoreStoreTest {

    private fun tempDir() = Files.createTempDirectory("scores").toFile().also { it.deleteOnExit() }

    @Test
    fun `create list load delete`() {
        var now = 1000L
        val store = ScoreStore(tempDir()) { now }
        val id = store.create(TestScores.twoParts())
        now = 2000L
        val other = store.create(TestScores.blank())
        assertEquals(listOf(other, id), store.list().map { it.id })
        assertEquals("Test Piece", store.entry(id)?.title)
        assertEquals(TestScores.twoParts(), store.load(id))
        store.delete(id)
        assertEquals(listOf(other), store.list().map { it.id })
    }

    @Test
    fun `index is rebuilt from files`() {
        val dir = tempDir()
        val id = ScoreStore(dir).create(TestScores.twoParts())
        java.io.File(dir, ScoreStore.INDEX_NAME).delete()
        val entry = ScoreStore(dir).list().single()
        assertEquals(id, entry.id)
        assertEquals("Test Piece", entry.title)
    }

    @Test
    fun `import lists untitled scores by file name without titling them`() {
        val store = ScoreStore(tempDir())
        val xml = String(TestScores.resource("two-parts.musicxml")).replace("<work><work-title>Test Piece</work-title></work>", "")
        val id = store.import(xml.toByteArray(), "my-file")
        assertEquals("my-file", store.entry(id)?.title)
        assertTrue("<work-title>" !in store.file(id).readText())
        assertEquals("", store.load(id).title)
        // Saving edits keeps the listed name.
        store.save(id, store.load(id))
        assertEquals("my-file", store.entry(id)?.title)
    }

    @Test
    fun `synced writes keep the remote timestamp`() {
        val store = ScoreStore(tempDir())
        store.writeSynced("abc", TestScores.resource("two-parts.musicxml"), 42L)
        assertEquals(42L, store.entry("abc")?.updatedAt)
    }
}
