package uk.co.mfrost.scorer.core.midi

import uk.co.mfrost.scorer.core.TestScores
import uk.co.mfrost.scorer.core.model.Fraction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MidiWriterTest {

    /** Minimal SMF parser for assertions: returns (track -> list of (absTick, status, data1, data2)). */
    private fun parse(bytes: ByteArray): List<List<IntArray>> {
        var p = 0
        fun u8() = bytes[p++].toInt() and 0xFF
        fun u32() = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
        fun u16() = (u8() shl 8) or u8()
        fun vlq(): Int {
            var v = 0
            while (true) {
                val b = u8()
                v = (v shl 7) or (b and 0x7F)
                if (b and 0x80 == 0) return v
            }
        }
        check(String(bytes, 0, 4) == "MThd")
        p = 8
        u16()
        val tracks = u16()
        assertEquals(MidiWriter.PPQ, u16())
        return List(tracks) {
            check(String(bytes, p, 4) == "MTrk")
            p += 4
            val end = u32() + p
            val events = mutableListOf<IntArray>()
            var tick = 0
            while (p < end) {
                tick += vlq()
                val status = u8()
                if (status == 0xFF) {
                    val type = u8()
                    val len = vlq()
                    val data = (0 until len).map { u8() }
                    events += intArrayOf(tick, 0xFF, type, if (data.size >= 3) (data[0] shl 16) or (data[1] shl 8) or data[2] else 0)
                } else if (status and 0xF0 == 0xC0) {
                    events += intArrayOf(tick, status, u8(), 0)
                } else {
                    events += intArrayOf(tick, status, u8(), u8())
                }
            }
            events
        }
    }

    @Test
    fun `renders tempo track and one track per part`() {
        val rendered = MidiWriter.render(TestScores.twoParts())
        val tracks = parse(rendered.bytes)
        assertEquals(3, tracks.size)
        val tempo = tracks[0].first { it[1] == 0xFF && it[2] == 0x51 }
        assertEquals(60_000_000 / 96, tempo[3])
        val program = tracks[1].first { it[1] and 0xF0 == 0xC0 }
        assertEquals(73, program[2])
    }

    @Test
    fun `ties merge into one sounding note`() {
        val tracks = parse(MidiWriter.render(TestScores.twoParts()).bytes)
        val ons = tracks[1].filter { it[1] and 0xF0 == 0x90 }
        // D5 quarter, F#5, E5, D5 (tied through measure 2's half) = 4 note-ons, not 5.
        assertEquals(listOf(74, 78, 76, 74), ons.map { it[2] })
        val lastOn = ons.last()[0]
        val lastOff = tracks[1].last { it[1] and 0xF0 == 0x80 }[0]
        assertEquals(MidiWriter.PPQ * 3, lastOff - lastOn)
    }

    @Test
    fun `chords and triplets land on the right ticks`() {
        val tracks = parse(MidiWriter.render(TestScores.twoParts()).bytes)
        val ons = tracks[2].filter { it[1] and 0xF0 == 0x90 }
        assertEquals(3, ons.count { it[0] == 0 && it[2] != 50 }) // D-F#-A chord (plus LH D3=50)
        val tripletTicks = ons.filter { it[2] in listOf(69, 71, 73) && it[0] >= MidiWriter.PPQ }.map { it[0] }
        assertEquals(listOf(480, 640, 800), tripletTicks)
    }

    @Test
    fun `playing from a later measure starts at zero`() {
        val rendered = MidiWriter.render(TestScores.twoParts(), fromMeasure = 1)
        val tracks = parse(rendered.bytes)
        val firstOn = tracks[2].first { it[1] and 0xF0 == 0x90 }
        // Measure 2 left hand: hidden quarter rest, then A2.
        assertEquals(MidiWriter.PPQ, firstOn[0])
        assertEquals(45, firstOn[2])
        assertTrue(tracks[1].none { it[1] and 0xF0 == 0x90 && it[0] == 0 && it[2] == 74 })
    }

    @Test
    fun `timeline maps time to position`() {
        val timeline = MidiWriter.render(TestScores.twoParts()).timeline
        // 96 bpm: a quarter is 625ms, a measure of 3/4 is 1875ms.
        assertEquals(3750, timeline.durationMs)
        assertEquals(PlaybackTimeline.Cue(0, 0, Fraction.ZERO), timeline.cueAt(10))
        assertEquals(1, timeline.cueAt(1900)?.measureIndex)
        val cue = timeline.cueAt(700)!!
        assertEquals(0, cue.measureIndex)
        assertEquals(Fraction.of(1, 4), cue.onset)
    }
}
