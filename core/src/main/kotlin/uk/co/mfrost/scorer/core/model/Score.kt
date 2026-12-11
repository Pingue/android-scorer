package uk.co.mfrost.scorer.core.model

/**
 * The in-memory score. Immutable: every edit produces a new [Score], which
 * makes undo/redo a list of snapshots and lets the UI diff cheaply.
 *
 * The shape follows MusicXML's `score-partwise`: a score has parts, each part
 * has the same number of measures, and each measure holds independent voices.
 * Anything MusicXML can express that isn't modelled here is dropped on import.
 */
data class Score(
    val title: String = "",
    val composer: String = "",
    val parts: List<Part>,
) {
    val measureCount: Int get() = parts.firstOrNull()?.measures?.size ?: 0

    /** The key/time/clef state in force at the start of each measure, per part. */
    fun contextAt(partIndex: Int, measureIndex: Int): MeasureContext =
        parts[partIndex].contextAt(measureIndex)

    /** Tempo (quarter notes per minute) in force at the start of [measureIndex]. */
    fun tempoAt(measureIndex: Int): Double {
        val measures = parts.firstOrNull()?.measures ?: return DEFAULT_TEMPO
        for (i in measureIndex downTo 0) measures[i].tempo?.let { return it }
        return DEFAULT_TEMPO
    }

    companion object {
        const val DEFAULT_TEMPO = 120.0
    }
}

data class Part(
    val id: String,
    val name: String,
    val abbreviation: String = "",
    val staves: Int = 1,
    /** General MIDI program, 0-based (0 = Acoustic Grand Piano). */
    val midiProgram: Int = 0,
    /** Written-to-sounding transposition in semitones (e.g. -2 for a B♭ clarinet). */
    val transposeChromatic: Int = 0,
    val measures: List<Measure>,
) {
    fun contextAt(measureIndex: Int): MeasureContext {
        var key = KeySignature(0)
        var time = TimeSignature(4, 4)
        val clefs = (1..staves).associateWith { Clef.TREBLE }.toMutableMap()
        for (i in 0..measureIndex.coerceAtMost(measures.lastIndex)) {
            val a = measures[i].attributes ?: continue
            a.key?.let { key = it }
            a.time?.let { time = it }
            clefs.putAll(a.clefs)
        }
        return MeasureContext(key, time, clefs)
    }

    /** Default voice number for a staff, following MuseScore's convention (1 on staff 1, 5 on staff 2, ...). */
    fun defaultVoice(staff: Int): Int = (staff - 1) * 4 + 1
}

/** Effective attributes at a point in a part. */
data class MeasureContext(
    val key: KeySignature,
    val time: TimeSignature,
    val clefs: Map<Int, Clef>,
) {
    fun clef(staff: Int): Clef = clefs[staff] ?: Clef.TREBLE
}

data class Measure(
    val number: String,
    /** Attribute changes taking effect at the start of this measure (null = none). */
    val attributes: Attributes? = null,
    val voices: List<Voice>,
    val tempo: Double? = null,
    val barline: Barline = Barline.REGULAR,
    /** A pickup (anacrusis) or other deliberately short measure, MusicXML's `implicit="yes"`. */
    val implicit: Boolean = false,
    /** Dynamics and text attached to this measure, in onset order. */
    val directions: List<Direction> = emptyList(),
) {
    /**
     * How long this measure actually lasts: the time signature's length, or for an
     * [implicit] measure, its longest voice.
     */
    fun length(time: TimeSignature): Fraction =
        if (implicit) voices.maxOfOrNull { it.length }?.takeIf { it.isPositive } ?: time.measureLength
        else time.measureLength

    fun voice(staff: Int, number: Int): Voice? = voices.firstOrNull { it.staff == staff && it.number == number }
}

enum class Barline { REGULAR, DOUBLE, FINAL }

data class Attributes(
    val key: KeySignature? = null,
    val time: TimeSignature? = null,
    /** Clef changes by staff number (1-based). */
    val clefs: Map<Int, Clef> = emptyMap(),
) {
    val isEmpty: Boolean get() = key == null && time == null && clefs.isEmpty()

    fun merge(other: Attributes?): Attributes =
        if (other == null) this else Attributes(other.key ?: key, other.time ?: time, clefs + other.clefs)
}

/** A sequence of events on one staff. Voice numbers are unique within a part, as in MusicXML. */
data class Voice(
    val number: Int,
    val staff: Int,
    val events: List<Event>,
) {
    val length: Fraction get() = events.map { it.length }.sum()

    /** Start offsets of each event within the measure. */
    fun onsets(): List<Fraction> {
        var t = Fraction.ZERO
        return events.map { e -> t.also { t += e.length } }
    }
}

/** Something occupying time in a voice: a chord (one or more notes) or a rest. */
sealed interface Event {
    val duration: NoteDuration
    val length: Fraction get() = duration.length
}

data class Rest(
    override val duration: NoteDuration,
    /** Spacer rests fill gaps (e.g. from a MusicXML `<forward>`) and are not drawn. */
    val hidden: Boolean = false,
    /** A whole-measure rest: drawn centred, lasts [measureLength] regardless of [duration]. */
    val measureLength: Fraction? = null,
) : Event {
    override val length: Fraction get() = measureLength ?: duration.length
}

data class Chord(
    val notes: List<Note>,
    override val duration: NoteDuration,
    val lyrics: List<Lyric> = emptyList(),
    /**
     * The level-1 beam as written in an imported file, or null to beam
     * automatically by the time signature. Edits that change a voice's rhythm
     * clear these marks, so the editor never has to keep hand-made groups consistent.
     */
    val beam: BeamMark? = null,
    /** A stem direction fixed by the file, or null to choose one from the notes. */
    val stem: StemDirection? = null,
) : Event {
    init {
        require(notes.isNotEmpty()) { "a chord needs at least one note" }
    }
}

/** How a chord takes part in a beam, as MusicXML's level-1 `<beam>` says (or [NONE] when a file beams by hand and leaves it out). */
enum class BeamMark { BEGIN, CONTINUE, END, NONE }

enum class StemDirection { UP, DOWN }

/** A syllable under a note. [number] is the verse (1-based). */
data class Lyric(
    val text: String,
    val syllabic: Syllabic = Syllabic.SINGLE,
    val number: Int = 1,
    /** True if a melisma line runs from this syllable over the following notes. */
    val extend: Boolean = false,
)

/** Where a syllable sits in its word; decides whether a hyphen follows it. */
enum class Syllabic(val musicXml: String) {
    SINGLE("single"), BEGIN("begin"), MIDDLE("middle"), END("end");

    /** True if the word continues on a later note, so a hyphen goes between. */
    val continues: Boolean get() = this == BEGIN || this == MIDDLE

    companion object {
        fun parse(s: String?): Syllabic = entries.firstOrNull { it.musicXml == s?.trim() } ?: SINGLE
    }
}

enum class Placement { ABOVE, BELOW }

/** A marking attached to a point in a measure rather than to a note. */
data class Direction(
    /** Position within the measure. */
    val offset: Fraction,
    val staff: Int = 1,
    val placement: Placement,
    val content: DirectionContent,
)

sealed interface DirectionContent {
    /** A dynamic such as `p`, `mf` or `sfz`, spelled with the letters MusicXML uses. */
    data class Dynamic(val marking: String) : DirectionContent

    /** Free text, such as an expression ("Langsam, innig.") or "cresc.". */
    data class Words(val text: String, val bold: Boolean = false, val italic: Boolean = false) : DirectionContent
}

data class Note(
    val pitch: Pitch,
    /** True if this note is tied to the next note of the same pitch in its voice. */
    val tieStart: Boolean = false,
)

enum class Step(val semitone: Int) {
    C(0), D(2), E(4), F(5), G(7), A(9), B(11);

    companion object {
        fun parse(s: String): Step? = entries.firstOrNull { it.name == s.trim().uppercase() }
    }
}

data class Pitch(val step: Step, val alter: Int = 0, val octave: Int) : Comparable<Pitch> {
    /** MIDI note number (middle C, C4, = 60). */
    val midi: Int get() = (octave + 1) * 12 + step.semitone + alter

    /** Diatonic index counting letter names: C4 = 28, D4 = 29, ... */
    val diatonic: Int get() = octave * 7 + step.ordinal

    override fun compareTo(other: Pitch): Int = compareValuesBy(this, other, { it.diatonic }, { it.alter })

    override fun toString(): String =
        step.name + when (alter) { -2 -> "bb"; -1 -> "b"; 1 -> "#"; 2 -> "x"; else -> "" } + octave

    companion object {
        fun fromDiatonic(diatonic: Int, alter: Int = 0): Pitch =
            Pitch(Step.entries[Math.floorMod(diatonic, 7)], alter, Math.floorDiv(diatonic, 7))

        /** Spells a MIDI number using sharps (or flats when [preferFlats]). */
        fun fromMidi(midi: Int, preferFlats: Boolean = false): Pitch {
            val pc = Math.floorMod(midi, 12)
            val octave = Math.floorDiv(midi, 12) - 1
            val natural = Step.entries.firstOrNull { it.semitone == pc }
            if (natural != null) return Pitch(natural, 0, octave)
            return if (preferFlats) {
                val step = Step.entries.first { it.semitone == pc + 1 }
                Pitch(step, -1, octave)
            } else {
                val step = Step.entries.first { it.semitone == pc - 1 }
                Pitch(step, 1, octave)
            }
        }
    }
}

enum class DurationType(val musicXml: String, val denominator: Int) {
    WHOLE("whole", 1),
    HALF("half", 2),
    QUARTER("quarter", 4),
    EIGHTH("eighth", 8),
    SIXTEENTH("16th", 16),
    THIRTY_SECOND("32nd", 32),
    SIXTY_FOURTH("64th", 64);

    val length: Fraction get() = Fraction.of(1, denominator)

    /** Number of flags/beams: 0 for quarter and longer. */
    val flags: Int get() = (ordinal - QUARTER.ordinal).coerceAtLeast(0)

    companion object {
        fun parse(s: String): DurationType? = entries.firstOrNull { it.musicXml == s.trim() }
    }
}

/** e.g. a triplet is `Tuplet(3, 2)`: three notes in the time of two. */
data class Tuplet(val actual: Int, val normal: Int) {
    val ratio: Fraction get() = Fraction.of(normal, actual)

    companion object {
        val TRIPLET = Tuplet(3, 2)
    }
}

data class NoteDuration(
    val type: DurationType,
    val dots: Int = 0,
    val tuplet: Tuplet? = null,
) {
    /** Length without tuplet scaling. */
    val nominalLength: Fraction
        get() {
            var total = type.length
            var add = type.length
            repeat(dots) {
                add /= 2
                total += add
            }
            return total
        }

    val length: Fraction get() = tuplet?.let { nominalLength * it.ratio } ?: nominalLength

    companion object {
        val QUARTER = NoteDuration(DurationType.QUARTER)

        /**
         * Splits [length] into plain (optionally dotted) durations, longest
         * first, or returns null if it cannot be written without tuplets.
         */
        fun decompose(length: Fraction): List<NoteDuration>? {
            val out = mutableListOf<NoteDuration>()
            var remaining = length
            while (remaining.isPositive) {
                val type = DurationType.entries.firstOrNull { it.length <= remaining } ?: return null
                var d = NoteDuration(type)
                // Extend with dots while they still fit, to prefer one dotted value over two tied ones.
                while (d.dots < 2 && type.ordinal + d.dots + 1 < DurationType.entries.size) {
                    val dotted = d.copy(dots = d.dots + 1)
                    if (dotted.length <= remaining) d = dotted else break
                }
                out += d
                remaining -= d.length
            }
            return out
        }

        /** Like [decompose], but falls back to triplet values for lengths like 1/12. */
        fun decomposeAllowingTriplets(length: Fraction): List<NoteDuration>? =
            decompose(length) ?: decompose(length / Tuplet.TRIPLET.ratio)?.map { it.copy(tuplet = Tuplet.TRIPLET) }
    }
}

data class KeySignature(
    /** Positive for sharps, negative for flats (-7..7). */
    val fifths: Int,
    val minor: Boolean = false,
) {
    /** The alteration this key applies to [step]. */
    fun alterFor(step: Step): Int {
        val sharpOrder = listOf(Step.F, Step.C, Step.G, Step.D, Step.A, Step.E, Step.B)
        return when {
            fifths > 0 && sharpOrder.indexOf(step) < fifths -> 1
            fifths < 0 && sharpOrder.reversed().indexOf(step) < -fifths -> -1
            else -> 0
        }
    }

    val name: String
        get() {
            val majors = listOf("C♭", "G♭", "D♭", "A♭", "E♭", "B♭", "F", "C", "G", "D", "A", "E", "B", "F♯", "C♯")
            val minors = listOf("A♭", "E♭", "B♭", "F", "C", "G", "D", "A", "E", "B", "F♯", "C♯", "G♯", "D♯", "A♯")
            val i = fifths + 7
            return if (minor) "${minors[i]} minor" else "${majors[i]} major"
        }
}

data class TimeSignature(
    val beats: Int,
    val beatType: Int,
    val symbol: TimeSymbol = TimeSymbol.NORMAL,
) {
    val measureLength: Fraction get() = Fraction.of(beats, beatType)

    /** Length of a beaming group: a dotted beat in compound time, otherwise one beat. */
    val beamGroup: Fraction
        get() = if (beatType >= 8 && beats % 3 == 0) Fraction.of(3, beatType) else Fraction.of(1, beatType.coerceAtMost(4))

    override fun toString(): String = "$beats/$beatType"
}

enum class TimeSymbol { NORMAL, COMMON, CUT }

enum class ClefSign { G, F, C, PERCUSSION }

data class Clef(val sign: ClefSign, val line: Int, val octaveChange: Int = 0) {
    /**
     * Diatonic index ([Pitch.diatonic]) of the top staff line. Everything about
     * vertical placement on a staff is derived from this one number.
     */
    val topLineDiatonic: Int
        get() {
            val reference = when (sign) {
                ClefSign.G -> Pitch(Step.G, 0, 4).diatonic
                ClefSign.F -> Pitch(Step.F, 0, 3).diatonic
                ClefSign.C, ClefSign.PERCUSSION -> Pitch(Step.C, 0, 4).diatonic
            }
            return reference + (5 - line) * 2 + octaveChange * 7
        }

    companion object {
        val TREBLE = Clef(ClefSign.G, 2)
        val TREBLE_8VB = Clef(ClefSign.G, 2, -1)
        val BASS = Clef(ClefSign.F, 4)
        val ALTO = Clef(ClefSign.C, 3)
        val TENOR = Clef(ClefSign.C, 4)
        val PERCUSSION = Clef(ClefSign.PERCUSSION, 3)
    }
}
