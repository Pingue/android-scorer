package uk.co.mfrost.scorer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.co.mfrost.scorer.core.edit.EditResult
import uk.co.mfrost.scorer.core.edit.Edits
import uk.co.mfrost.scorer.core.edit.EventAddress
import uk.co.mfrost.scorer.core.edit.History
import uk.co.mfrost.scorer.core.edit.InputPosition
import uk.co.mfrost.scorer.core.edit.eventAt
import uk.co.mfrost.scorer.core.edit.voiceAt
import uk.co.mfrost.scorer.core.layout.HitResult
import uk.co.mfrost.scorer.core.layout.Tag
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.NoteDuration
import uk.co.mfrost.scorer.core.model.Pitch
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.Tuplet

/**
 * State of the score editor: the score (with undo history), what is
 * selected, the note-input cursor and the palette choices. All score changes
 * go through [commit], which records undo and notifies [onChanged] (used for
 * debounced autosave).
 *
 * Two modes, as in desktop notation programs:
 *  - **Select** (default): tapping a note selects it; palette buttons change it.
 *  - **Note input**: tapping a staff enters a note of the chosen duration at
 *    the tapped beat and pitch, then the cursor moves on.
 */
class EditorState(val id: String, initial: Score, private val onChanged: () -> Unit) {

    private val history = History(initial)

    var score by mutableStateOf(initial)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    var selection by mutableStateOf<EventAddress?>(null)
        private set
    var selectedNote by mutableStateOf<Int?>(null)
        private set
    var cursor by mutableStateOf<InputPosition?>(null)
        private set

    var inputMode by mutableStateOf(false)
    var durationType by mutableStateOf(DurationType.QUARTER)
    var dotted by mutableStateOf(false)
    var triplet by mutableStateOf(false)
    /** Forced alteration for entered notes, or null to follow the key signature. */
    var accidental by mutableStateOf<Int?>(null)
    var chordMode by mutableStateOf(false)
    /** 1 or 2: which voice on the staff note input writes to. */
    var voice by mutableStateOf(1)

    var dirty by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)

    val duration: NoteDuration
        get() = NoteDuration(durationType, if (dotted) 1 else 0, if (triplet) Tuplet.TRIPLET else null)

    fun isSelected(tag: Tag?): Boolean {
        val sel = selection ?: return false
        if (tag?.address != sel) return false
        return selectedNote == null || tag.note == null || tag.note == selectedNote
    }

    // ---- Tapping ------------------------------------------------------------

    fun onTap(hit: HitResult?) {
        if (hit == null) {
            clearSelection()
            return
        }
        val part = score.parts[hit.staff.part]
        val voiceNumber = part.defaultVoice(hit.staff.staff) + voice - 1
        if (inputMode) {
            val key = score.contextAt(hit.staff.part, hit.measure).key
            val natural = Pitch.fromDiatonic(hit.diatonic)
            val pitch = natural.copy(alter = accidental ?: key.alterFor(natural.step))
            // In chord mode the tap adds a pitch to the chord at that beat: you tap
            // above or below the existing notes, not on them, so look it up by time.
            val target = if (chordMode) {
                hit.event?.address?.takeIf { score.eventAt(it) is Chord }
                    ?: chordAt(hit.staff.part, hit.measure, hit.staff.staff, voiceNumber, hit.onset)
            } else {
                null
            }
            if (target != null) {
                commit(Edits.addToChord(score, target, pitch))
            } else {
                val pos = InputPosition(hit.staff.part, hit.measure, hit.staff.staff, voiceNumber, hit.onset)
                commit(Edits.enterNote(score, pos, pitch, duration))
            }
        } else {
            val event = hit.event
            if (event != null) {
                select(event.address, event.note)
            } else {
                clearSelection()
                cursor = InputPosition(hit.staff.part, hit.measure, hit.staff.staff, voiceNumber, hit.onset)
            }
        }
    }

    /** The chord starting at [onset] in the given voice, if there is one. */
    private fun chordAt(part: Int, measure: Int, staff: Int, voice: Int, onset: Fraction): EventAddress? {
        val v = score.parts.getOrNull(part)?.measures?.getOrNull(measure)?.voice(staff, voice) ?: return null
        val index = v.onsets().indexOf(onset)
        if (index < 0 || v.events[index] !is Chord) return null
        return EventAddress(part, measure, staff, voice, index)
    }

    fun toggleChordMode() {
        chordMode = !chordMode
        if (chordMode) {
            inputMode = true
            message = "Chord mode: tap above or below a note to add that pitch to it. Tap an empty beat to start a new chord."
        }
    }

    fun chooseVoice(v: Int) {
        if (voice == v) return
        voice = v
        message = if (v == 2) {
            "Voice 2: a second, independent line on the same staff (stems down), e.g. an alto part under a melody."
        } else {
            "Voice 1: the main line on the staff (stems up when a second voice is present)."
        }
    }

    private fun select(addr: EventAddress, note: Int?) {
        selection = addr
        selectedNote = note
        val onset = score.voiceAt(addr)?.onsets()?.getOrNull(addr.event) ?: Fraction.ZERO
        cursor = InputPosition(addr.part, addr.measure, addr.staff, addr.voice, onset)
        score.eventAt(addr)?.duration?.let {
            durationType = it.type
            dotted = it.dots > 0
            triplet = it.tuplet != null
        }
    }

    fun clearSelection() {
        selection = null
        selectedNote = null
    }

    // ---- Palette ------------------------------------------------------------

    fun chooseDuration(type: DurationType) {
        durationType = type
        if (!inputMode) selection?.let { commit(Edits.setDuration(score, it, duration)) }
    }

    fun toggleDot() {
        dotted = !dotted
        if (!inputMode) selection?.let { commit(Edits.toggleDot(score, it)) }
    }

    fun toggleTriplet() {
        triplet = !triplet
    }

    fun chooseAccidental(alter: Int) {
        val sel = selection
        if (!inputMode && sel != null) {
            commit(Edits.setAlter(score, sel, alter, selectedNote))
        } else {
            accidental = if (accidental == alter) null else alter
        }
    }

    /** Enters a rest at the cursor (input mode), or turns the selection into a rest. */
    fun rest() {
        val c = cursor
        if (inputMode && c != null) {
            commit(Edits.enterNote(score, c, null, duration))
        } else {
            delete()
        }
    }

    fun delete() {
        selection?.let { commit(Edits.delete(score, it, selectedNote)) }
    }

    fun move(steps: Int, chromatic: Boolean = false) {
        selection?.let { commit(Edits.transpose(score, it, steps, chromatic, selectedNote)) }
    }

    fun toggleTie() {
        selection?.let { commit(Edits.toggleTie(score, it)) }
    }

    // ---- Measures and attributes ----------------------------------------

    /** The measure the selection or cursor is in, else the first one. */
    val currentMeasure: Int get() = selection?.measure ?: cursor?.measure ?: 0

    fun appendMeasures(count: Int) = update(Edits.appendMeasures(score, count))

    fun insertMeasureBefore() = update(Edits.insertMeasures(score, currentMeasure, 1))

    fun deleteMeasure() {
        val m = currentMeasure
        val result = Edits.deleteMeasures(score, m, m)
        if (result == null) {
            message = "A score needs at least one measure"
            return
        }
        clearSelection()
        cursor = null
        update(result)
    }

    fun update(newScore: Score) = commit(EditResult(newScore, selection, cursor))

    // ---- History ------------------------------------------------------------

    fun commit(result: EditResult?) {
        if (result == null) {
            message = "That edit isn't possible here"
            return
        }
        history.push(result.score)
        score = result.score
        result.selection?.let { addr ->
            selection = addr
            val notes = (score.eventAt(addr) as? Chord)?.notes?.size ?: 0
            if ((selectedNote ?: -1) >= notes) selectedNote = null
        }
        result.cursor?.let { cursor = it }
        changed()
    }

    fun undo() {
        history.undo()?.let { restore(it) }
    }

    fun redo() {
        history.redo()?.let { restore(it) }
    }

    private fun restore(s: Score) {
        score = s
        // An old selection may point past the end of a voice in the restored score.
        if (selection?.let { s.eventAt(it) } == null) clearSelection()
        changed()
    }

    /** Replaces the score after it changed on another device, dropping undo history. */
    fun reload(s: Score) {
        history.reset(s)
        score = s
        clearSelection()
        cursor = null
        dirty = false
        canUndo = false
        canRedo = false
    }

    private fun changed() {
        canUndo = history.canUndo
        canRedo = history.canRedo
        dirty = true
        onChanged()
    }
}
