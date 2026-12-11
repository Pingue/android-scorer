package uk.co.mfrost.scorer.core.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.musicxml.MusicXmlReader
import uk.co.mfrost.scorer.core.musicxml.MusicXmlWriter
import java.io.File
import java.util.UUID

/** Library listing entry. [updatedAt] is epoch millis and drives sync conflict resolution. */
@Serializable
data class ScoreEntry(
    val id: String,
    val title: String,
    val composer: String = "",
    val updatedAt: Long,
)

/**
 * The on-device score library: one uncompressed MusicXML file per score in
 * [dir], named `<id>.musicxml`, plus a small `library.json` index so the
 * library screen doesn't have to parse every score to show titles.
 *
 * The index is a cache: if it's missing or stale it is rebuilt from the
 * files themselves. Writes go through a temp file and rename, so a crash
 * mid-save never leaves a half-written score behind.
 */
class ScoreStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {

    private val indexFile = File(dir, INDEX_NAME)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val lock = Any()

    init {
        dir.mkdirs()
    }

    fun list(): List<ScoreEntry> = synchronized(lock) { loadIndex().values.sortedByDescending { it.updatedAt } }

    fun entry(id: String): ScoreEntry? = synchronized(lock) { loadIndex()[id] }

    fun file(id: String): File = File(dir, "$id$EXTENSION")

    fun load(id: String): Score = MusicXmlReader.read(file(id).readBytes())

    fun readBytes(id: String): ByteArray = file(id).readBytes()

    /** Creates a new score and returns its id. [displayName] lists it if it has no title. */
    fun create(score: Score, displayName: String? = null): String {
        val id = UUID.randomUUID().toString()
        save(id, score, displayName = displayName)
        return id
    }

    /**
     * Imports MusicXML bytes (plain or `.mxl`), normalising them to this app's
     * format. A score without a title is listed as [fileName] but keeps no
     * title of its own, so nothing is printed above the music that wasn't in the file.
     */
    fun import(bytes: ByteArray, fileName: String): String = create(MusicXmlReader.read(bytes), fileName)

    /** @param displayName the library name for an untitled score; by default it keeps the name it had. */
    fun save(id: String, score: Score, updatedAt: Long = clock(), displayName: String? = null) = synchronized(lock) {
        writeAtomically(file(id), MusicXmlWriter.write(score).toByteArray(Charsets.UTF_8))
        updateIndex { it[id] = ScoreEntry(id, listedTitle(score, it[id], displayName), score.composer, updatedAt) }
    }

    /**
     * Stores a file downloaded by sync as-is, keeping the remote timestamp so
     * the next sync pass sees both sides as equal.
     */
    fun writeSynced(id: String, bytes: ByteArray, updatedAt: Long, displayName: String? = null) = synchronized(lock) {
        val score = MusicXmlReader.read(bytes)
        writeAtomically(file(id), bytes)
        updateIndex { it[id] = ScoreEntry(id, listedTitle(score, it[id], displayName), score.composer, updatedAt) }
    }

    private fun listedTitle(score: Score, existing: ScoreEntry?, displayName: String?): String =
        score.title.ifBlank { displayName?.takeIf { it.isNotBlank() } ?: existing?.title ?: UNTITLED }

    fun delete(id: String) = synchronized(lock) {
        file(id).delete()
        updateIndex { it.remove(id) }
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(dir, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.delete()
            check(tmp.renameTo(target)) { "Couldn't save ${target.name}" }
        }
    }

    private fun updateIndex(change: (MutableMap<String, ScoreEntry>) -> Unit) {
        val index = loadIndex().toMutableMap()
        change(index)
        writeAtomically(indexFile, json.encodeToString(index.values.toList()).toByteArray())
    }

    /** Reads the index, reconciling it with the files actually present. */
    private fun loadIndex(): Map<String, ScoreEntry> {
        val stored = runCatching {
            json.decodeFromString<List<ScoreEntry>>(indexFile.readText()).associateBy { it.id }
        }.getOrDefault(emptyMap())
        val files = dir.listFiles { f -> f.name.endsWith(EXTENSION) }.orEmpty().associateBy { it.name.removeSuffix(EXTENSION) }
        if (stored.keys == files.keys) return stored
        val rebuilt = files.mapValues { (id, f) ->
            stored[id] ?: runCatching {
                val s = MusicXmlReader.read(f.readBytes())
                ScoreEntry(id, s.title.ifBlank { UNTITLED }, s.composer, f.lastModified())
            }.getOrElse { ScoreEntry(id, UNTITLED, "", f.lastModified()) }
        }
        runCatching { writeAtomically(indexFile, json.encodeToString(rebuilt.values.toList()).toByteArray()) }
        return rebuilt
    }

    companion object {
        const val EXTENSION = ".musicxml"
        const val INDEX_NAME = "library.json"
        const val UNTITLED = "Untitled score"
    }
}
