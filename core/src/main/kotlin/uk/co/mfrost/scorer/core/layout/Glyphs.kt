package uk.co.mfrost.scorer.core.layout

import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.ClefSign
import uk.co.mfrost.scorer.core.model.DurationType

/**
 * SMuFL code points and metrics (in staff spaces) for the Bravura font,
 * taken from Bravura's `glyphBBoxes`/`engravingDefaults` metadata. Font size
 * is 4 staff spaces per em, so a glyph drawn at a staff space of `s` pixels
 * uses a font size of `4s`.
 */
object Glyphs {
    const val G_CLEF = ''
    const val G_CLEF_8VB = ''
    const val C_CLEF = ''
    const val F_CLEF = ''
    const val PERCUSSION_CLEF = ''

    const val BRACE = ''

    const val NOTEHEAD_WHOLE = ''
    const val NOTEHEAD_HALF = ''
    const val NOTEHEAD_BLACK = ''

    const val TIME_SIG_0 = ''
    const val TIME_SIG_COMMON = ''
    const val TIME_SIG_CUT = ''

    const val TUPLET_0 = ''

    const val AUGMENTATION_DOT = ''

    const val FLAT = ''
    const val NATURAL = ''
    const val SHARP = ''
    const val DOUBLE_SHARP = ''
    const val DOUBLE_FLAT = ''

    const val MET_NOTE_QUARTER_UP = ''

    const val STAFF_LINE_THICKNESS = 0.13f
    const val STEM_THICKNESS = 0.12f
    const val LEDGER_THICKNESS = 0.16f
    const val LEDGER_EXTENSION = 0.4f
    const val THIN_BARLINE = 0.16f
    const val THICK_BARLINE = 0.5f
    const val BARLINE_SEPARATION = 0.4f
    const val BEAM_THICKNESS = 0.5f
    const val BEAM_SPACING = 0.25f
    const val STEM_LENGTH = 3.5f

    /** Stem attachment y offset from the notehead's centre (stemUpSE / stemDownNW anchors). */
    const val STEM_ATTACH_Y = 0.168f

    fun notehead(type: DurationType): Char = when (type) {
        DurationType.WHOLE -> NOTEHEAD_WHOLE
        DurationType.HALF -> NOTEHEAD_HALF
        else -> NOTEHEAD_BLACK
    }

    fun noteheadWidth(type: DurationType): Float = if (type == DurationType.WHOLE) 1.688f else 1.18f

    fun rest(type: DurationType): Char = '' + type.ordinal

    fun restWidth(type: DurationType): Float = when (type) {
        DurationType.WHOLE, DurationType.HALF -> 1.128f
        DurationType.QUARTER -> 1.08f
        DurationType.EIGHTH -> 0.988f
        DurationType.SIXTEENTH -> 1.28f
        DurationType.THIRTY_SECOND -> 1.452f
        DurationType.SIXTY_FOURTH -> 1.692f
    }

    /** Flag glyph for a stem with [flags] flags, pointing [up] or down. */
    fun flag(flags: Int, up: Boolean): Char = '' + (flags - 1) * 2 + if (up) 0 else 1

    const val FLAG_WIDTH = 1.1f

    fun accidental(alter: Int): Char = when (alter) {
        -2 -> DOUBLE_FLAT
        -1 -> FLAT
        1 -> SHARP
        2 -> DOUBLE_SHARP
        else -> NATURAL
    }

    fun accidentalWidth(alter: Int): Float = when (alter) {
        -2 -> 1.644f
        -1 -> 0.904f
        1 -> 0.996f
        2 -> 0.988f
        else -> 0.672f
    }

    fun clef(clef: Clef): Char = when (clef.sign) {
        ClefSign.G -> if (clef.octaveChange == -1) G_CLEF_8VB else G_CLEF
        ClefSign.F -> F_CLEF
        ClefSign.C -> C_CLEF
        ClefSign.PERCUSSION -> PERCUSSION_CLEF
    }

    /** SMuFL dynamic letter (`dynamicPiano` and friends) for p, m, f, r, s, z or n, or null. */
    fun dynamic(letter: Char): Char? = DYNAMIC_LETTERS.indexOf(letter).takeIf { it >= 0 }?.let { '\uE520' + it }

    /** Left and right edges of a dynamic letter relative to its origin (Bravura's glyph bounding boxes). */
    fun dynamicBounds(letter: Char): Pair<Float, Float>? = when (letter) {
        'p' -> -0.356f to 1.464f
        'm' -> -0.08f to 1.784f
        'f' -> -0.564f to 1.456f
        'r' -> -0.08f to 1.108f
        's' -> 0f to 0.916f
        'z' -> -0.12f to 0.976f
        'n' -> -0.092f to 1.232f
        else -> null
    }

    private const val DYNAMIC_LETTERS = "pmfrszn"

    const val CLEF_WIDTH = 2.8f
    const val TIME_DIGIT_WIDTH = 1.8f
}
