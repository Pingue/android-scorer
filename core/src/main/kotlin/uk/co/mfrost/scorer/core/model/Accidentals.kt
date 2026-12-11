package uk.co.mfrost.scorer.core.model

/** Identifies one note within a measure: voice number, event index in that voice, note index in that chord. */
data class NoteKey(val voice: Int, val event: Int, val note: Int)

/**
 * Decides which notes need a printed accidental, using the conventional rule:
 * an accidental lasts until the barline for that letter name and octave on
 * that staff, and starts from what the key signature implies. Notes continued
 * by a tie never show one.
 *
 * Used both by layout (what to draw) and the MusicXML writer (the optional
 * `<accidental>` element), so the two always agree.
 */
object Accidentals {

    /**
     * @param tiedIn MIDI numbers of notes tied into this measure from the
     *   previous one, keyed by voice number.
     * @return the alteration to print for each note that needs an accidental
     *   (0 means a natural sign).
     */
    fun resolve(
        measure: Measure,
        staff: Int,
        key: KeySignature,
        tiedIn: Map<Int, Set<Int>> = emptyMap(),
    ): Map<NoteKey, Int> {
        data class Entry(val onset: Fraction, val key: NoteKey, val pitch: Pitch, val tiedOver: Boolean)

        val entries = mutableListOf<Entry>()
        for (voice in measure.voices.filter { it.staff == staff }) {
            val onsets = voice.onsets()
            var tiedFromPrevious: Set<Int> = tiedIn[voice.number].orEmpty()
            voice.events.forEachIndexed { ei, event ->
                if (event is Chord) {
                    event.notes.forEachIndexed { ni, note ->
                        val tied = note.pitch.midi in tiedFromPrevious
                        entries += Entry(onsets[ei], NoteKey(voice.number, ei, ni), note.pitch, tied)
                    }
                    tiedFromPrevious = event.notes.filter { it.tieStart }.map { it.pitch.midi }.toSet()
                } else {
                    tiedFromPrevious = emptySet()
                }
            }
        }
        entries.sortWith(compareBy<Entry> { it.onset }.thenBy { it.key.voice })

        val state = HashMap<Int, Int>() // diatonic index -> current alteration
        val out = HashMap<NoteKey, Int>()
        for (e in entries) {
            val current = state[e.pitch.diatonic] ?: key.alterFor(e.pitch.step)
            if (!e.tiedOver && current != e.pitch.alter) out[e.key] = e.pitch.alter
            state[e.pitch.diatonic] = e.pitch.alter
        }
        return out
    }

    /** MIDI numbers each voice ties over the end of [measure], for passing as `tiedIn` to the next one. */
    fun tiesOut(measure: Measure): Map<Int, Set<Int>> =
        measure.voices.associate { voice ->
            val last = voice.events.lastOrNull() as? Chord
            voice.number to (last?.notes?.filter { it.tieStart }?.map { it.pitch.midi }?.toSet() ?: emptySet())
        }
}
