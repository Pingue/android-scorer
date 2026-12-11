package uk.co.mfrost.scorer.core.layout

import uk.co.mfrost.scorer.core.edit.EventAddress
import uk.co.mfrost.scorer.core.model.Fraction

/**
 * Which score element a drawing primitive belongs to, so the renderer can
 * highlight the selection. [note] is null for parts of an event shared by all
 * its notes (stem, flag, rest glyph).
 */
data class Tag(val address: EventAddress, val note: Int? = null)

/**
 * Platform-neutral drawing instructions. Coordinates are in staff spaces,
 * y pointing down, relative to the top-left of the block they belong to.
 */
sealed interface Prim {
    val tag: Tag?

    /** A music-font glyph with its SMuFL origin at (x, y). */
    data class Glyph(val char: Char, val x: Float, val y: Float, val scale: Float = 1f, override val tag: Tag? = null) : Prim

    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val thickness: Float, override val tag: Tag? = null) : Prim

    /** A beam: a parallelogram whose vertical thickness is [thickness], centred on the line. */
    data class Beam(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val thickness: Float, override val tag: Tag? = null) : Prim

    /** A tie: a thin arc between two points, bulging up or down. */
    data class Arc(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val up: Boolean, override val tag: Tag? = null) : Prim

    data class Text(
        val text: String,
        val x: Float,
        val y: Float,
        val size: Float,
        val align: Align = Align.LEFT,
        val bold: Boolean = false,
        val italic: Boolean = false,
        override val tag: Tag? = null,
    ) : Prim

    enum class Align { LEFT, CENTER, RIGHT }
}

/**
 * A staff within a system: [top] is the y of its top line. [topLineDiatonic]
 * gives, per measure index, the pitch of the top line under the clef in force.
 */
data class StaffSlot(val part: Int, val staff: Int, val top: Float, val topLineDiatonic: Map<Int, Int>)

/** A measure's horizontal span within a system and the x of each rhythmic position in it. */
data class MeasureSlot(val index: Int, val x0: Float, val x1: Float, val onsets: List<Pair<Fraction, Float>>) {
    fun xOf(onset: Fraction): Float = onsets.firstOrNull { it.first == onset }?.second
        ?: onsets.lastOrNull { it.first < onset }?.second
        ?: x0
}

/** Bounds of one note (or rest) for hit testing. */
data class EventHit(val address: EventAddress, val note: Int?, val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    fun contains(x: Float, y: Float, slop: Float) = x in (x0 - slop)..(x1 + slop) && y in (y0 - slop)..(y1 + slop)
}

/** What a tap landed on. */
data class HitResult(
    val staff: StaffSlot,
    val measure: Int,
    /** The rhythmic position nearest the tap (at or before it). */
    val onset: Fraction,
    /** The diatonic pitch index ([uk.co.mfrost.scorer.core.model.Pitch.diatonic]) at the tapped height. */
    val diatonic: Int,
    /** The event under the tap, if any. */
    val event: EventHit?,
)

class Block(val height: Float, val prims: List<Prim>)

class SystemLayout(
    val height: Float,
    val prims: List<Prim>,
    val staves: List<StaffSlot>,
    val measures: List<MeasureSlot>,
    val hits: List<EventHit>,
) {
    val firstMeasure: Int get() = measures.first().index
    val lastMeasure: Int get() = measures.last().index

    fun hitTest(x: Float, y: Float): HitResult? {
        val staff = staves.minByOrNull { kotlin.math.abs(y - (it.top + 2f)) } ?: return null
        if (kotlin.math.abs(y - (staff.top + 2f)) > 9f) return null
        val measure = measures.firstOrNull { x >= it.x0 && x < it.x1 } ?: return null
        val event = hits
            .filter { it.address.part == staff.part && it.address.staff == staff.staff && it.address.measure == measure.index }
            .filter { it.contains(x, y, HIT_SLOP) }
            .minByOrNull { kotlin.math.abs((it.y0 + it.y1) / 2 - y) + kotlin.math.abs((it.x0 + it.x1) / 2 - x) }
        val onset = measure.onsets.lastOrNull { it.second <= x + ONSET_SLOP }?.first ?: Fraction.ZERO
        val halfSteps = Math.round((y - staff.top) * 2f)
        val topLine = staff.topLineDiatonic[measure.index] ?: return null
        return HitResult(staff, measure.index, onset, topLine - halfSteps, event)
    }

    private companion object {
        const val HIT_SLOP = 0.5f
        const val ONSET_SLOP = 1.0f
    }
}

class ScoreLayout(val header: Block, val systems: List<SystemLayout>) {
    fun systemOf(measure: Int): Int = systems.indexOfFirst { measure in it.firstMeasure..it.lastMeasure }
}
