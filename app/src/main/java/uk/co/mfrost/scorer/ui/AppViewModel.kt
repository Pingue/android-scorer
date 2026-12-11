package uk.co.mfrost.scorer.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.mfrost.scorer.ScorerApp
import uk.co.mfrost.scorer.core.edit.Instrument
import uk.co.mfrost.scorer.core.edit.Templates
import uk.co.mfrost.scorer.core.library.ScoreEntry
import uk.co.mfrost.scorer.core.library.ScoreStore
import uk.co.mfrost.scorer.core.midi.MidiWriter
import uk.co.mfrost.scorer.core.midi.PlaybackTimeline
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.musicxml.MusicXmlException
import uk.co.mfrost.scorer.core.musicxml.MusicXmlWriter
import uk.co.mfrost.scorer.export.PdfExporter
import uk.co.mfrost.scorer.playback.MidiPlayer
import uk.co.mfrost.scorer.sync.DriveSync
import uk.co.mfrost.scorer.sync.SyncCoordinator
import uk.co.mfrost.scorer.ui.theme.ThemeMode
import uk.co.mfrost.scorer.ui.theme.ThemePreferences

/** Export formats offered from the editor. */
enum class ExportFormat(val extension: String, val mimeType: String) {
    MUSICXML("musicxml", "application/vnd.recordare.musicxml+xml"),
    MIDI("mid", "audio/midi"),
    PDF("pdf", "application/pdf"),
}

/**
 * App-wide state: the score library, the open editor, playback, and Google
 * Drive sign-in/sync. File and network work runs on [Dispatchers.IO].
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val store = ScorerApp.store(app)
    val drive = DriveSync(app, store)
    private val player = MidiPlayer(app)
    private val themePreferences = ThemePreferences(app)

    var themeMode by mutableStateOf(themePreferences.load())
        private set
    var entries by mutableStateOf<List<ScoreEntry>>(emptyList())
        private set
    var editor by mutableStateOf<EditorState?>(null)
        private set
    var statusMessage by mutableStateOf<String?>(null)
    var signedInEmail by mutableStateOf<String?>(null)
        private set
    var syncing by mutableStateOf(false)
        private set

    var playing by mutableStateOf(false)
        private set
    var playbackCue by mutableStateOf<PlaybackTimeline.Cue?>(null)
        private set

    private var saveJob: Job? = null
    private var playbackJob: Job? = null

    init {
        refresh()
        refreshAccount()
        if (drive.isSignedIn()) {
            SyncCoordinator.schedulePeriodicSync(app)
            sync(silent = true)
        }
        viewModelScope.launch {
            while (isActive) {
                delay(AUTO_SYNC_INTERVAL_MS)
                if (drive.isSignedIn()) sync(silent = true)
            }
        }
    }

    fun refresh() = viewModelScope.launch {
        entries = withContext(Dispatchers.IO) { store.list() }
    }

    fun refreshAccount() {
        signedInEmail = drive.currentAccount()?.name
    }

    // ---- Library --------------------------------------------------------------

    fun create(
        title: String,
        composer: String,
        instruments: List<Instrument>,
        key: KeySignature,
        time: TimeSignature,
        tempo: Double,
        measures: Int,
    ) = viewModelScope.launch {
        val score = Templates.newScore(title.ifBlank { "Untitled score" }, composer, instruments, key, time, tempo, measures)
        val id = withContext(Dispatchers.IO) { store.create(score) }
        refresh()
        open(id)
    }

    /** Imports a MusicXML/MXL file from a content URI (file picker or "Open with") and opens it. */
    fun import(uri: Uri) = viewModelScope.launch {
        val app = getApplication<Application>()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: "Imported score"
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Couldn't read the file")
                store.import(bytes, name.substringBeforeLast('.'))
            }
        }
        result.fold(
            onSuccess = { id ->
                refresh()
                open(id)
            },
            onFailure = { e ->
                statusMessage = when (e) {
                    is MusicXmlException -> "Not a readable MusicXML file: ${e.message}"
                    else -> "Import failed: ${e.message}"
                }
            },
        )
    }

    fun selectTheme(mode: ThemeMode) {
        themeMode = mode
        themePreferences.save(mode)
    }

    fun open(id: String) = viewModelScope.launch {
        val score = withContext(Dispatchers.IO) { runCatching { store.load(id) } }
        score.fold(
            onSuccess = { editor = EditorState(id, it) { scheduleSave() } },
            onFailure = { statusMessage = "Couldn't open score: ${it.message}" },
        )
    }

    fun close() = viewModelScope.launch {
        stopPlayback()
        flushSave()
        editor = null
        refresh()
        if (drive.isSignedIn()) sync(silent = true)
    }

    fun delete(id: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { store.delete(id) }
        refresh()
    }

    fun duplicate(id: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) {
            val score = store.load(id)
            if (score.title.isBlank()) store.create(score, "${store.entry(id)?.title ?: ScoreStore.UNTITLED} (copy)")
            else store.create(score.copy(title = "${score.title} (copy)"))
        }
        refresh()
    }

    // ---- Saving -------------------------------------------------------------

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            flushSave()
        }
    }

    private suspend fun flushSave() {
        val e = editor ?: return
        if (!e.dirty) return
        val score = e.score
        withContext(Dispatchers.IO) { store.save(e.id, score) }
        e.dirty = false
    }

    // ---- Export -------------------------------------------------------------

    fun exportBytes(format: ExportFormat): ByteArray? {
        val score = editor?.score ?: return null
        return when (format) {
            ExportFormat.MUSICXML -> MusicXmlWriter.write(score).toByteArray(Charsets.UTF_8)
            ExportFormat.MIDI -> MidiWriter.render(score).bytes
            ExportFormat.PDF -> PdfExporter(getApplication()).export(score)
        }
    }

    fun exportTo(uri: Uri, format: ExportFormat) = viewModelScope.launch {
        val bytes = withContext(Dispatchers.Default) { exportBytes(format) } ?: return@launch
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
            }.getOrDefault(false)
        }
        statusMessage = if (ok) "Exported" else "Export failed"
    }

    // ---- Playback -----------------------------------------------------------

    /** Plays from the measure containing the selection/cursor. */
    fun togglePlayback() {
        if (playing) {
            stopPlayback()
            return
        }
        val e = editor ?: return
        val from = e.currentMeasure.coerceIn(0, (e.score.measureCount - 1).coerceAtLeast(0))
        val rendered = MidiWriter.render(e.score, from)
        try {
            player.play(rendered.bytes) { viewModelScope.launch { stopPlayback() } }
        } catch (ex: Exception) {
            statusMessage = "Playback failed: ${ex.message}"
            return
        }
        playing = true
        playbackJob = viewModelScope.launch {
            while (isActive && playing) {
                player.positionMs?.let { playbackCue = rendered.timeline.cueAt(it) }
                delay(PLAYBACK_POLL_MS)
            }
        }
    }

    fun stopPlayback() {
        player.stop()
        playing = false
        playbackJob?.cancel()
        playbackCue = null
    }

    override fun onCleared() {
        player.stop()
    }

    // ---- Drive --------------------------------------------------------------

    fun sync(silent: Boolean = false) = viewModelScope.launch {
        if (!drive.isSignedIn()) {
            if (!silent) statusMessage = "Sign in to Google Drive to sync"
            return@launch
        }
        if (syncing) return@launch
        syncing = true
        flushSave()
        val result = SyncCoordinator.exclusive { drive.sync() }
        syncing = false
        refresh()
        val open = editor
        if (open != null && open.id in result.changedIds) {
            val reloaded = withContext(Dispatchers.IO) { runCatching { store.load(open.id) }.getOrNull() }
            if (reloaded != null) {
                open.reload(reloaded)
                statusMessage = "This score was updated from Google Drive"
            } else {
                editor = null
                statusMessage = "This score was deleted on another device"
            }
        }
        when {
            result.error != null -> if (!silent) statusMessage = "Sync failed: ${result.error}"
            !silent -> statusMessage = "Synced: ↑${result.uploaded} ↓${result.downloaded} ✕${result.deleted}"
        }
    }

    fun onDriveAuthorized() {
        refreshAccount()
        statusMessage = "Signed in as $signedInEmail"
        SyncCoordinator.schedulePeriodicSync(getApplication())
        sync()
    }

    fun onDriveAuthorizationFailed(error: Throwable? = null, cancelled: Boolean = false) {
        statusMessage = when {
            cancelled -> "Sign-in cancelled."
            error is ApiException && error.statusCode == 10 ->
                "Drive sign-in failed (error 10): this APK's signing certificate isn't registered for the OAuth client. See the README."
            error is ApiException && error.statusCode == 7 -> "Sign-in failed: network error."
            error is ApiException -> "Drive sign-in failed (error ${error.statusCode})."
            else -> "Drive sign-in failed: ${error?.message ?: "unknown error"}"
        }
    }

    fun signOut() {
        drive.signOut()
        SyncCoordinator.cancelPeriodicSync(getApplication())
        refreshAccount()
        statusMessage = "Signed out of Google Drive"
    }

    fun setSyncFolderPath(path: String) {
        drive.setSyncFolderPath(path)
        if (drive.isSignedIn()) sync()
    }

    private companion object {
        const val SAVE_DEBOUNCE_MS = 1500L
        const val AUTO_SYNC_INTERVAL_MS = 5 * 60 * 1000L
        const val PLAYBACK_POLL_MS = 40L
    }
}
