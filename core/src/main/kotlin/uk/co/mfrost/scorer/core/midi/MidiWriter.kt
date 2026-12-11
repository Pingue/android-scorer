package uk.co.mfrost.scorer.core.midi

import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.musicxml.MusicXmlWriter
import java.io.ByteArrayOutputStream

/**
 * Renders a [Score] as a Standard MIDI File (format 1: a tempo track plus
 * one track per part), which Android's built-in synthesiser can play
 * offline, together with a [PlaybackTimeline] for following along on screen.
 *
 * Repeats aren't expanded; the score plays straight through.
 */
object MidiWriter {

    const val PPQ = 480
    private const val VELOCITY = 80

    class Rendered(val bytes: ByteArray, val timeline: PlaybackTimeline)

    /** @param fromMeasure first measure to play; output time zero is that measure's start. */
    fun render(score: Score, fromMeasure: Int = 0): Rendered {
        val measureTicks = measureStartTicks(score)
        val startTick = measureTicks.getOrElse(fromMeasure) { 0L }
        val tempos = tempoChanges(score, measureTicks, startTick)

        val tracks = mutableListOf<ByteArray>()
        tracks += tempoTrack(score, fromMeasure, tempos)

        score.parts.forEachIndexed { pi, part ->
            val channel = MusicXmlWriter.midiChannelFor(pi)
            val notes = mutableListOf<NoteSpan>()
            // Voices are followed across barlines (by staff+number) so ties can carry over.
            val voiceKeys = part.measures.flatMap { m -> m.voices.map { it.staff to it.number } }.distinct()
            for (key in voiceKeys) {
                val pending = HashMap<Int, NoteSpan>() // sounding pitch -> note held by a tie
                part.measures.forEachIndexed { mi, measure ->
                    val voice = measure.voice(key.first, key.second) ?: return@forEachIndexed
                    var tick = measureTicks[mi]
                    for (event in voice.events) {
                        val len = toTicks(event.length)
                        val stillTied = HashMap<Int, NoteSpan>()
                        if (event is Chord) {
                            for (note in event.notes) {
                                val pitch = (note.pitch.midi + part.transposeChromatic).coerceIn(0, 127)
                                val span = pending.remove(pitch)?.also { it.end = tick + len }
                                    ?: NoteSpan(pitch, tick, tick + len).also { notes += it }
                                if (note.tieStart) stillTied[pitch] = span
                            }
                        }
                        pending.clear()
                        pending.putAll(stillTied)
                        tick += len
                    }
                }
            }
            tracks += partTrack(part.name, channel, part.midiProgram, notes, startTick)
        }

        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray())
        out.writeInt32(6)
        out.writeInt16(1)
        out.writeInt16(tracks.size)
        out.writeInt16(PPQ)
        for (t in tracks) {
            out.write("MTrk".toByteArray())
            out.writeInt32(t.size)
            out.write(t)
        }
        return Rendered(out.toByteArray(), timeline(score, fromMeasure, measureTicks, startTick, tempos))
    }

    private class NoteSpan(val pitch: Int, val start: Long, var end: Long)

    private data class TempoChange(val tick: Long, val bpm: Double)

    fun measureStartTicks(score: Score): List<Long> {
        val part = score.parts.first()
        var tick = 0L
        return part.measures.indices.map { mi ->
            tick.also { tick += toTicks(part.measures[mi].length(part.contextAt(mi).time)) }
        }
    }

    private fun toTicks(f: Fraction): Long {
        val t = f * (PPQ * 4)
        return Math.round(t.toDouble())
    }

    /** Tempo changes relative to [startTick]; always starts with the tempo in force there. */
    private fun tempoChanges(score: Score, measureTicks: List<Long>, startTick: Long): List<TempoChange> {
        val out = mutableListOf<TempoChange>()
        measureTicks.forEachIndexed { mi, tick ->
            val bpm = score.tempoAt(mi)
            if (tick < startTick) return@forEachIndexed
            if (out.isEmpty() || out.last().bpm != bpm) out += TempoChange(tick - startTick, bpm)
        }
        if (out.isEmpty()) out += TempoChange(0, score.tempoAt(0))
        return out
    }

    private fun tempoTrack(score: Score, fromMeasure: Int, tempos: List<TempoChange>): ByteArray {
        val events = mutableListOf<Pair<Long, ByteArray>>()
        for (t in tempos) {
            val usPerQuarter = (60_000_000.0 / t.bpm).toInt()
            events += t.tick to byteArrayOf(
                0xFF.toByte(), 0x51, 0x03,
                (usPerQuarter shr 16).toByte(), (usPerQuarter shr 8).toByte(), usPerQuarter.toByte(),
            )
        }
        score.parts.firstOrNull()?.contextAt(fromMeasure)?.time?.let { ts ->
            val denomPow = Integer.numberOfTrailingZeros(ts.beatType)
            events += 0L to byteArrayOf(0xFF.toByte(), 0x58, 0x04, ts.beats.toByte(), denomPow.toByte(), 24, 8)
        }
        return encodeTrack(events.sortedBy { it.first })
    }

    private fun partTrack(name: String, channel: Int, program: Int, notes: List<NoteSpan>, startTick: Long): ByteArray {
        val events = mutableListOf<Triple<Long, Int, ByteArray>>() // tick, order (offs first), data
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        events += Triple(0L, -2, byteArrayOf(0xFF.toByte(), 0x03) + vlq(nameBytes.size.toLong()) + nameBytes)
        events += Triple(0L, -1, byteArrayOf((0xC0 or channel).toByte(), program.coerceIn(0, 127).toByte()))
        for (n in notes) {
            if (n.start < startTick) continue
            val on = n.start - startTick
            val off = (n.end - startTick).coerceAtLeast(on + 1)
            events += Triple(on, 1, byteArrayOf((0x90 or channel).toByte(), n.pitch.toByte(), VELOCITY.toByte()))
            events += Triple(off, 0, byteArrayOf((0x80 or channel).toByte(), n.pitch.toByte(), 0))
        }
        events.sortWith(compareBy({ it.first }, { it.second }))
        return encodeTrack(events.map { it.first to it.third })
    }

    private fun encodeTrack(events: List<Pair<Long, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        var last = 0L
        for ((tick, data) in events) {
            out.write(vlq(tick - last))
            out.write(data)
            last = tick
        }
        out.write(vlq(0))
        out.write(byteArrayOf(0xFF.toByte(), 0x2F, 0x00))
        return out.toByteArray()
    }

    private fun timeline(
        score: Score,
        fromMeasure: Int,
        measureTicks: List<Long>,
        startTick: Long,
        tempos: List<TempoChange>,
    ): PlaybackTimeline {
        val cues = sortedSetOf<Pair<Long, Pair<Int, Fraction>>>(compareBy({ it.first }, { it.second.first }, { it.second.second }))
        for (part in score.parts) {
            for (mi in fromMeasure until part.measures.size) {
                val m = part.measures[mi]
                for (v in m.voices) {
                    v.onsets().forEach { onset -> cues += (measureTicks[mi] + toTicks(onset) - startTick) to (mi to onset) }
                }
            }
        }
        val list = cues.distinctBy { it.second }.map { (tick, pos) ->
            PlaybackTimeline.Cue(ticksToMs(tick, tempos), pos.first, pos.second)
        }.sortedBy { it.timeMs }
        val totalTicks = (measureTicks.lastOrNull() ?: 0L) + (score.parts.firstOrNull()?.let {
            val last = it.measures.lastIndex
            if (last >= 0) toTicks(it.measures[last].length(it.contextAt(last).time)) else 0L
        } ?: 0L) - startTick
        return PlaybackTimeline(list, ticksToMs(totalTicks, tempos))
    }

    private fun ticksToMs(tick: Long, tempos: List<TempoChange>): Long {
        var ms = 0.0
        var prevTick = 0L
        var bpm = tempos.first().bpm
        for (t in tempos) {
            if (t.tick >= tick) break
            ms += (t.tick - prevTick) * 60_000.0 / (bpm * PPQ)
            prevTick = t.tick
            bpm = t.bpm
        }
        ms += (tick - prevTick) * 60_000.0 / (bpm * PPQ)
        return Math.round(ms)
    }

    private fun vlq(value: Long): ByteArray {
        var v = value.coerceAtLeast(0)
        val bytes = ArrayDeque<Byte>()
        bytes.addFirst((v and 0x7F).toByte())
        v = v shr 7
        while (v > 0) {
            bytes.addFirst(((v and 0x7F) or 0x80).toByte())
            v = v shr 7
        }
        return bytes.toByteArray()
    }

    private fun ByteArrayOutputStream.writeInt32(v: Int) {
        write(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
    }

    private fun ByteArrayOutputStream.writeInt16(v: Int) {
        write(byteArrayOf((v shr 8).toByte(), v.toByte()))
    }
}

/** Maps playback time to score position, for the cursor that follows playback. */
class PlaybackTimeline(val cues: List<Cue>, val durationMs: Long) {

    data class Cue(val timeMs: Long, val measureIndex: Int, val onset: Fraction)

    /** The last cue at or before [timeMs], or null before the first one. */
    fun cueAt(timeMs: Long): Cue? {
        var lo = 0
        var hi = cues.lastIndex
        var best: Cue? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].timeMs <= timeMs) {
                best = cues[mid]
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }
}
