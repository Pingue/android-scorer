package uk.co.mfrost.scorer.core.model

/**
 * Beam and tuplet grouping for a voice. Beams are computed from the time
 * signature unless an imported file marked them by hand ([Chord.beam]), and
 * the MusicXML writer emits the same beams the screen shows.
 */
object Grouping {

    /** Inclusive index range of events in a voice. */
    data class Group(val first: Int, val last: Int) {
        val indices: IntRange get() = first..last
    }

    data class TupletGroup(val first: Int, val last: Int, val tuplet: Tuplet)

    /** How a beam of a given level behaves at one note, mirroring MusicXML's `<beam>` values. */
    enum class BeamKind(val musicXml: String) {
        BEGIN("begin"), CONTINUE("continue"), END("end"), FORWARD_HOOK("forward hook"), BACKWARD_HOOK("backward hook")
    }

    /**
     * Beam groups for a voice. Chords carrying a [BeamMark] from an imported
     * file are grouped exactly as marked; the rest are grouped automatically
     * (see [autoBeams]). Groups come back in order.
     */
    fun beams(voice: Voice, time: TimeSignature): List<Group> =
        (explicitBeams(voice) + autoBeams(voice, time)).sortedBy { it.first }

    /**
     * Clears beam marks that say no more than automatic beaming would, so a
     * file this app wrote reads back as the same model, and only genuinely
     * hand-beamed voices keep their marks.
     */
    fun withoutRedundantBeams(voice: Voice, time: TimeSignature): Voice {
        if (voice.events.none { it is Chord && it.beam != null }) return voice
        val cleared = voice.copy(events = voice.events.map { if (it is Chord) it.copy(beam = null) else it })
        return if (beams(cleared, time) == beams(voice, time)) cleared else voice
    }

    private fun beamable(e: Event) = e is Chord && e.duration.type.flags >= 1

    private fun explicitBeams(voice: Voice): List<Group> {
        val groups = mutableListOf<Group>()
        var start = -1
        fun close(end: Int) {
            if (start >= 0 && end > start) groups += Group(start, end)
            start = -1
        }
        voice.events.forEachIndexed { i, e ->
            val mark = (e as? Chord)?.beam
            if (mark == null || mark == BeamMark.NONE || !beamable(e)) {
                close(i - 1)
                return@forEachIndexed
            }
            when (mark) {
                BeamMark.BEGIN -> {
                    close(i - 1)
                    start = i
                }
                BeamMark.CONTINUE -> if (start < 0) start = i
                BeamMark.END -> if (start >= 0) close(i)
                BeamMark.NONE -> Unit
            }
        }
        close(voice.events.lastIndex)
        return groups
    }

    /**
     * Groups of 2+ consecutive unmarked chords of an eighth or shorter that
     * fall in the same beat group of [time]. Rests and marked chords break beams.
     */
    private fun autoBeams(voice: Voice, time: TimeSignature): List<Group> {
        val onsets = voice.onsets()
        val unit = time.beamGroup
        val groups = mutableListOf<Group>()
        var start = -1
        var startBeat = -1L

        fun close(end: Int) {
            if (start >= 0 && end > start) groups += Group(start, end)
            start = -1
        }

        voice.events.forEachIndexed { i, e ->
            if (!beamable(e) || (e as Chord).beam != null) {
                close(i - 1)
                return@forEachIndexed
            }
            val beat = (onsets[i] / unit).let { Math.floorDiv(it.num, it.den) }
            val endBeat = ((onsets[i] + e.length) / unit).let { f -> Math.floorDiv(f.num - 1, f.den) }
            if (start >= 0 && beat != startBeat) close(i - 1)
            if (start < 0) {
                start = i
                startBeat = beat
            }
            // A note that runs past the beat closes the group after it.
            if (endBeat != beat) close(i)
        }
        close(voice.events.lastIndex)
        return groups
    }

    /**
     * For each note in a beam group, its beam state at levels 1..maxFlags
     * (index 0 = level 1). Levels beyond the note's own flag count are null.
     */
    fun beamKinds(events: List<Event>, group: Group): Map<Int, List<BeamKind?>> {
        val flags = group.indices.associateWith { events[it].duration.type.flags }
        val maxLevel = flags.values.maxOrNull() ?: 0
        return group.indices.associateWith { i ->
            (1..maxLevel).map { level ->
                if (flags.getValue(i) < level) return@map null
                if (level == 1) {
                    return@map when (i) {
                        group.first -> BeamKind.BEGIN
                        group.last -> BeamKind.END
                        else -> BeamKind.CONTINUE
                    }
                }
                val prev = i > group.first && flags.getValue(i - 1) >= level
                val next = i < group.last && flags.getValue(i + 1) >= level
                when {
                    prev && next -> BeamKind.CONTINUE
                    prev -> BeamKind.END
                    next -> BeamKind.BEGIN
                    i == group.last -> BeamKind.BACKWARD_HOOK
                    else -> BeamKind.FORWARD_HOOK
                }
            }
        }
    }

    /**
     * Groups consecutive events sharing a tuplet ratio. A group closes once it
     * spans `normal` of its shortest written value, e.g. a triplet of eighths
     * closes after one quarter's worth.
     */
    fun tuplets(voice: Voice): List<TupletGroup> {
        val out = mutableListOf<TupletGroup>()
        var start = -1
        var acc = Fraction.ZERO
        var shortest = Fraction.ONE
        var current: Tuplet? = null
        voice.events.forEachIndexed { i, e ->
            val t = e.duration.tuplet
            if (t == null || (current != null && t != current)) {
                start = -1
                current = null
                if (t == null) return@forEachIndexed
            }
            if (start < 0) {
                start = i
                acc = Fraction.ZERO
                shortest = Fraction.ONE
                current = t
            }
            acc += e.length
            shortest = minOf(shortest, e.duration.type.length)
            if (acc >= shortest * t.normal) {
                out += TupletGroup(start, i, t)
                start = -1
                current = null
            }
        }
        return out
    }
}
