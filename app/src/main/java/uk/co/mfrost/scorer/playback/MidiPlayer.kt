package uk.co.mfrost.scorer.playback

import android.content.Context
import android.media.MediaPlayer
import java.io.File

/**
 * Plays a Standard MIDI File through Android's built-in synthesiser via
 * [MediaPlayer]: fully offline, no sound font to ship. The file goes in the
 * cache directory because MediaPlayer needs a seekable data source.
 */
class MidiPlayer(private val context: Context) {

    private var player: MediaPlayer? = null

    val isPlaying: Boolean get() = player?.isPlaying == true

    /** Current playback position in milliseconds, or null when stopped. */
    val positionMs: Long? get() = player?.let { runCatching { it.currentPosition.toLong() }.getOrNull() }

    fun play(midi: ByteArray, onComplete: () -> Unit) {
        stop()
        val file = File(context.cacheDir, "playback.mid").apply { writeBytes(midi) }
        player = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                stop()
                onComplete()
            }
            prepare()
            start()
        }
    }

    fun stop() {
        player?.let {
            runCatching { it.stop() }
            it.release()
        }
        player = null
    }
}
