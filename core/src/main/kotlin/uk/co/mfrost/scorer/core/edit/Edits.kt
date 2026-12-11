package uk.co.mfrost.scorer.core.edit

import uk.co.mfrost.scorer.core.model.Attributes
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Event
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.Measure
import uk.co.mfrost.scorer.core.model.Note
import uk.co.mfrost.scorer.core.model.NoteDuration
import uk.co.mfrost.scorer.core.model.Part
import uk.co.mfrost.scorer.core.model.Pitch
import uk.co.mfrost.scorer.core.model.Rest
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.Voice

/** Points at one event: which part, measure, staff, voice number and index within that voice. */
data class EventAddress(val part: Int, val measure: Int, val staff: Int, val voice: Int, val event: Int)

/** Where the next note goes when entering music: a time position in one voice. */
data class InputPosition(val part: Int, val measure: Int, val staff: Int, val voice: Int, val onset: Fraction)

/** A successful edit: the new score, plus where selection and input cursor should move. */
data class EditResult(
    val score: Score,
    val selection: EventAddress? = null,
    val cursor: InputPosition? = null,
)

/**
 * Pure score-editing operations. Each takes a [Score] and returns a new one
 * (or null when the edit isn't possible), never mutating anything, so the
 * caller can keep the old score for undo.
 *
 * Note entry follows the "overwrite" model used by most notation programs:
 * measures always stay exactly full, so entering a note replaces whatever
 * occupied that span of time, and anything partially covered becomes rests.
 */
object Edits {

    // ---- Note entry -----------------------------------------------------------

    /**
     * Enters a note (or a rest, if [pitch] is null) of [duration] at [pos],
     * overwriting what was there. If the note would cross the barline it is
     * shortened to fit. Moving past the last measure appends a new one, so you
     * can keep writing.
     */
    fun enterNote(score: Score, pos: InputPosition, pitch: Pitch?, duration: NoteDuration): EditResult? {
        val part = score.parts.getOrNull(pos.part) ?: return null
        val measure = part.measures.getOrNull(pos.measure) ?: return null
        val measureLength = measure.length(part.contextAt(pos.measure).time)
        val remaining = measureLength - pos.onset
        if (!remaining.isPositive) return null

        val voice = measure.voice(pos.staff, pos.voice) ?: Voice(pos.voice, pos.staff, emptyList())
        val existingIndex = voice.onsets().indexOf(pos.onset)
        val existing = voice.events.getOrNull(existingIndex)

        val fitted = if (duration.length <= remaining) duration
        else NoteDuration.decomposeAllowingTriplets(remaining)?.firstOrNull() ?: return null
        val newEvent: Event = if (pitch != null) Chord(listOf(Note(pitch)), fitted) else Rest(fitted)

        val tuplet = fitted.tuplet
        val insert: List<Event> = if (tuplet != null && existing?.duration != fitted) {
            // Start a fresh tuplet group: the note followed by rests completing it.
            val group = listOf(newEvent) + List(tuplet.actual - 1) { Rest(fitted) }
            if (group.map { it.length }.fold(Fraction.ZERO) { a, b -> a + b } > remaining) return null
            group
        } else {
            listOf(newEvent)
        }

        val events = overwrite(voice.events, measureLength, pos.onset, insert) ?: return null
        var newScore = score.withVoice(pos.part, pos.measure, voice.copy(events = events.autoBeamed()))
        val eventIndex = Voice(pos.voice, pos.staff, events).onsets().indexOf(pos.onset)
        val selection = EventAddress(pos.part, pos.measure, pos.staff, pos.voice, eventIndex)

        var next = pos.copy(onset = pos.onset + fitted.length)
        if (next.onset >= measureLength) {
            if (pos.measure + 1 >= newScore.measureCount) newScore = appendMeasures(newScore, 1)
            next = next.copy(measure = pos.measure + 1, onset = Fraction.ZERO)
        }
        return EditResult(newScore, selection, next)
    }

    /** Adds [pitch] to the chord at [addr] (no-op if already present). Rests become a note. */
    fun addToChord(score: Score, addr: EventAddress, pitch: Pitch): EditResult? {
        val event = score.eventAt(addr) ?: return null
        val updated = when (event) {
            is Chord -> if (event.notes.any { it.pitch == pitch }) event else event.copy(notes = (event.notes + Note(pitch)).sortedBy { it.pitch })
            is Rest -> if (event.measureLength != null) return null else Chord(listOf(Note(pitch)), event.duration)
        }
        return EditResult(score.withEvent(addr, updated), addr)
    }

    /**
     * Turns the event at [addr] into a rest, or, if [noteIndex] is given and the
     * chord has other notes, removes just that note.
     */
    fun delete(score: Score, addr: EventAddress, noteIndex: Int? = null): EditResult? {
        val event = score.eventAt(addr) ?: return null
        if (event is Chord && noteIndex != null && event.notes.size > 1) {
            return EditResult(score.withEvent(addr, event.copy(notes = event.notes.filterIndexed { i, _ -> i != noteIndex })), addr)
        }
        if (event is Rest) return null
        val voice = score.voiceAt(addr) ?: return null
        val events = voice.events.toMutableList().also { it[addr.event] = Rest(event.duration) }
        return EditResult(score.withVoice(addr.part, addr.measure, voice.copy(events = events.autoBeamed())), addr)
    }

    /** Changes the event's length, overwriting following events or filling with rests. */
    fun setDuration(score: Score, addr: EventAddress, duration: NoteDuration): EditResult? {
        val event = score.eventAt(addr) ?: return null
        if (event.duration == duration && !(event is Rest && event.measureLength != null)) return null
        val voice = score.voiceAt(addr) ?: return null
        val onset = voice.onsets()[addr.event]
        val part = score.parts[addr.part]
        val measureLength = part.measures[addr.measure].length(part.contextAt(addr.measure).time)
        if (onset + duration.length > measureLength) return null
        val replaced = when (event) {
            is Chord -> event.copy(duration = duration)
            is Rest -> Rest(duration, hidden = event.hidden)
        }
        // Shrinking leaves a gap; overwrite only covers [onset, onset+new), so
        // remove the old event first by overwriting its whole span with rests.
        val cleared = overwrite(voice.events, measureLength, onset, restsFor(onset, event.length) ?: return null) ?: return null
        val events = overwrite(cleared, measureLength, onset, listOf(replaced)) ?: return null
        val newScore = score.withVoice(addr.part, addr.measure, voice.copy(events = events.autoBeamed()))
        val index = Voice(voice.number, voice.staff, events).onsets().indexOf(onset)
        return EditResult(newScore, addr.copy(event = index))
    }

    /** Toggles one augmentation dot on the event at [addr]. */
    fun toggleDot(score: Score, addr: EventAddress): EditResult? {
        val event = score.eventAt(addr) ?: return null
        val d = event.duration
        val toggled = d.copy(dots = if (d.dots > 0) 0 else 1)
        if (toggled.dots > 0 && d.type == DurationType.SIXTY_FOURTH) return null
        return setDuration(score, addr, toggled)
    }

    /**
     * Moves notes by diatonic [steps] (keeping to the key signature) or, when
     * [chromatic], by semitones. Applies to one note if [noteIndex] is given,
     * else the whole chord.
     */
    fun transpose(score: Score, addr: EventAddress, steps: Int, chromatic: Boolean = false, noteIndex: Int? = null): EditResult? {
        val chord = score.eventAt(addr) as? Chord ?: return null
        val key = score.contextAt(addr.part, addr.measure).key
        val notes = chord.notes.mapIndexed { i, n ->
            if (noteIndex != null && i != noteIndex) return@mapIndexed n
            val p = if (chromatic) {
                Pitch.fromMidi(n.pitch.midi + steps, preferFlats = steps < 0 || key.fifths < 0)
            } else {
                val d = n.pitch.diatonic + steps
                val base = Pitch.fromDiatonic(d)
                base.copy(alter = key.alterFor(base.step))
            }
            n.copy(pitch = p)
        }
        if (notes.any { it.pitch.midi !in 0..127 }) return null
        return EditResult(score.withEvent(addr, chord.copy(notes = notes.sortedBy { it.pitch })), addr)
    }

    /** Sets the alteration (-2..2) of the chosen note(s). */
    fun setAlter(score: Score, addr: EventAddress, alter: Int, noteIndex: Int? = null): EditResult? {
        val chord = score.eventAt(addr) as? Chord ?: return null
        val notes = chord.notes.mapIndexed { i, n ->
            if (noteIndex != null && i != noteIndex) n else n.copy(pitch = n.pitch.copy(alter = alter.coerceIn(-2, 2)))
        }
        return EditResult(score.withEvent(addr, chord.copy(notes = notes)), addr)
    }

    /** Toggles a tie from the chord at [addr] to the next one. */
    fun toggleTie(score: Score, addr: EventAddress): EditResult? {
        val chord = score.eventAt(addr) as? Chord ?: return null
        val tie = !chord.notes.all { it.tieStart }
        return EditResult(score.withEvent(addr, chord.copy(notes = chord.notes.map { it.copy(tieStart = tie) })), addr)
    }

    // ---- Measures ------------------------------------------------------------

    fun appendMeasures(score: Score, count: Int): Score = insertMeasures(score, score.measureCount, count)

    /** Inserts [count] empty measures before measure index [at] (== measureCount to append). */
    fun insertMeasures(score: Score, at: Int, count: Int): Score {
        if (count <= 0) return score
        val parts = score.parts.map { part ->
            val ctx = part.contextAt((at - 1).coerceAtLeast(0))
            val empty = List(count) { emptyMeasure(part, ctx.time) }
            val measures = part.measures.toMutableList()
            // A final barline belongs at the very end; move it if appending.
            if (at == measures.size && measures.isNotEmpty() && measures.last().barline == Barline.FINAL) {
                measures[measures.lastIndex] = measures.last().copy(barline = Barline.REGULAR)
                measures.addAll(at, empty.dropLast(1) + empty.last().copy(barline = Barline.FINAL))
            } else {
                measures.addAll(at.coerceIn(0, measures.size), empty)
            }
            part.copy(measures = measures)
        }
        return renumber(score.copy(parts = parts))
    }

    /** Deletes measures [from]..[to] inclusive, keeping any key/time/clef change they introduced. */
    fun deleteMeasures(score: Score, from: Int, to: Int): Score? {
        if (from < 0 || to < from || to >= score.measureCount) return null
        if (to - from + 1 >= score.measureCount) return null
        val parts = score.parts.map { part ->
            val carried = (from..to).fold(null as Attributes?) { acc, i ->
                val a = part.measures[i].attributes
                if (a == null) acc else (acc ?: Attributes()).merge(a)
            }
            val measures = part.measures.toMutableList()
            val lastBarline = measures[to].barline
            repeat(to - from + 1) { measures.removeAt(from) }
            if (carried != null && from < measures.size) {
                val next = measures[from]
                measures[from] = next.copy(attributes = carried.merge(next.attributes))
            }
            if (from == measures.size && lastBarline == Barline.FINAL) {
                measures[measures.lastIndex] = measures.last().copy(barline = Barline.FINAL)
            }
            part.copy(measures = measures)
        }
        return renumber(score.copy(parts = parts))
    }

    // ---- Attributes ------------------------------------------------------------

    fun setKey(score: Score, measure: Int, key: KeySignature): Score =
        score.copy(parts = score.parts.map { part -> part.updateAttributes(measure) { it.copy(key = key) } })

    fun setClef(score: Score, part: Int, staff: Int, measure: Int, clef: Clef): Score =
        score.copy(
            parts = score.parts.mapIndexed { pi, p ->
                if (pi != part) p else p.updateAttributes(measure) { it.copy(clefs = it.clefs + (staff to clef)) }
            },
        )

    fun setTempo(score: Score, measure: Int, bpm: Double?): Score =
        score.copy(
            parts = score.parts.map { part ->
                part.copy(measures = part.measures.mapIndexed { i, m -> if (i == measure) m.copy(tempo = bpm) else m })
            },
        )

    /**
     * Changes the time signature from [measure] until the next existing time
     * change. Affected measures are re-filled: voices are cut at the new length
     * or padded with rests (notes past the new barline are lost).
     */
    fun setTime(score: Score, measure: Int, time: TimeSignature): Score {
        val parts = score.parts.map { part ->
            val withAttr = part.updateAttributes(measure) { it.copy(time = time) }
            val measures = withAttr.measures.toMutableList()
            var i = measure
            while (i < measures.size) {
                if (i > measure && measures[i].attributes?.time != null) break
                val m = measures[i]
                val newLength = time.measureLength
                measures[i] = m.copy(
                    implicit = false,
                    voices = m.voices.map { v ->
                        v.copy(events = refit(v.events, newLength, isPrimary = v.number == part.defaultVoice(v.staff)))
                    },
                )
                i++
            }
            withAttr.copy(measures = measures)
        }
        return score.copy(parts = parts)
    }

    // ---- Helpers ---------------------------------------------------------------

    /**
     * Drops hand-made beam marks once a voice's rhythm changes: a beam group
     * from an imported file no longer fits, so the voice is beamed by the time
     * signature instead.
     */
    private fun List<Event>.autoBeamed(): List<Event> = map { if (it is Chord && it.beam != null) it.copy(beam = null) else it }

    /**
     * Replaces the span [start, start + length of insert) of a voice with
     * [insert]. Events straddling the start are shortened (chords stay tied
     * across the cut); events straddling the end turn into rests for their
     * remaining time. Returns null if a leftover length can't be notated.
     */
    internal fun overwrite(events: List<Event>, measureLength: Fraction, start: Fraction, insert: List<Event>): List<Event>? {
        val end = start + insert.fold(Fraction.ZERO) { a, e -> a + e.length }
        val out = mutableListOf<Event>()
        val tail = mutableListOf<Event>()
        var t = Fraction.ZERO
        for (e in events) {
            val eEnd = t + e.length
            when {
                eEnd <= start -> out += e
                t < start -> out += truncate(e, start - t) ?: return null
            }
            when {
                t >= end -> tail += e
                eEnd > end -> tail += restsFor(end, eEnd - end) ?: return null
            }
            t = eEnd
        }
        if (t < start) out += restsFor(t, start - t) ?: return null
        out += insert
        out += tail
        val total = out.fold(Fraction.ZERO) { a, e -> a + e.length }
        if (total < measureLength) out += restsFor(total, measureLength - total) ?: return null
        return out
    }

    /** The first [length] of an event: tied chord pieces, or rests. */
    private fun truncate(e: Event, length: Fraction): List<Event>? {
        val pieces = NoteDuration.decomposeAllowingTriplets(length) ?: return null
        return when (e) {
            is Rest -> pieces.map { Rest(it, hidden = e.hidden) }
            is Chord -> pieces.mapIndexed { i, d ->
                val tied = i < pieces.lastIndex
                Chord(e.notes.map { it.copy(tieStart = tied) }, d, lyrics = if (i == 0) e.lyrics else emptyList(), stem = e.stem)
            }
        }
    }

    /**
     * Rests covering [length] starting at [onset], split at natural boundaries
     * (each rest starts on a multiple of its own value), so a quarter note on
     * beat 1 of 4/4 leaves a quarter rest and a half rest, not a dotted half.
     */
    internal fun restsFor(onset: Fraction, length: Fraction): List<Rest>? {
        val out = mutableListOf<Rest>()
        var t = onset
        var remaining = length
        while (remaining.isPositive) {
            val type = DurationType.entries.firstOrNull { it.length <= remaining && (t / it.length).den == 1L }
            if (type == null) {
                return NoteDuration.decomposeAllowingTriplets(remaining)?.let { ds -> out + ds.map { Rest(it) } }
            }
            out += Rest(NoteDuration(type))
            t += type.length
            remaining -= type.length
        }
        return out
    }

    /** Cuts or pads a voice to [length]; padding of secondary voices is hidden. */
    private fun refit(events: List<Event>, length: Fraction, isPrimary: Boolean): List<Event> {
        val out = mutableListOf<Event>()
        var t = Fraction.ZERO
        for (e in events) {
            if (t >= length) break
            if (e is Rest && e.measureLength != null) {
                out += e.copy(measureLength = length)
                t = length
                break
            }
            if (t + e.length <= length) out += e else out += truncate(e, length - t).orEmpty()
            t += e.length
        }
        val total = out.fold(Fraction.ZERO) { a, e -> a + e.length }
        if (total < length) {
            out += restsFor(total, length - total).orEmpty().map { if (isPrimary) it else it.copy(hidden = true) }
        }
        return out
    }

    fun emptyMeasure(part: Part, time: TimeSignature): Measure = Measure(
        number = "",
        voices = (1..part.staves).map { s ->
            Voice(part.defaultVoice(s), s, listOf(Rest(NoteDuration(DurationType.WHOLE), measureLength = time.measureLength)))
        },
    )

    private fun renumber(score: Score): Score {
        val pickup = score.parts.firstOrNull()?.measures?.firstOrNull()?.implicit == true
        return score.copy(
            parts = score.parts.map { part ->
                part.copy(measures = part.measures.mapIndexed { i, m -> m.copy(number = "${if (pickup) i else i + 1}") })
            },
        )
    }

    private fun Part.updateAttributes(measure: Int, change: (Attributes) -> Attributes): Part =
        copy(
            measures = measures.mapIndexed { i, m ->
                if (i == measure) m.copy(attributes = change(m.attributes ?: Attributes())) else m
            },
        )
}

fun Score.voiceAt(addr: EventAddress): Voice? =
    parts.getOrNull(addr.part)?.measures?.getOrNull(addr.measure)?.voice(addr.staff, addr.voice)

fun Score.eventAt(addr: EventAddress): Event? = voiceAt(addr)?.events?.getOrNull(addr.event)

/** Replaces (or adds) the voice with [voice]'s staff and number in one measure. */
fun Score.withVoice(part: Int, measure: Int, voice: Voice): Score = copy(
    parts = parts.mapIndexed { pi, p ->
        if (pi != part) p else p.copy(
            measures = p.measures.mapIndexed { mi, m ->
                if (mi != measure) m else {
                    val others = m.voices.filterNot { it.staff == voice.staff && it.number == voice.number }
                    m.copy(voices = (others + voice).sortedWith(compareBy({ it.staff }, { it.number })))
                }
            },
        )
    },
)

fun Score.withEvent(addr: EventAddress, event: Event): Score {
    val voice = voiceAt(addr) ?: return this
    val events = voice.events.toMutableList().also { it[addr.event] = event }
    return withVoice(addr.part, addr.measure, voice.copy(events = events))
}
