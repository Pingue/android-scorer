package uk.co.mfrost.scorer.core.layout

import uk.co.mfrost.scorer.core.edit.EventAddress
import uk.co.mfrost.scorer.core.model.Accidentals
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.ClefSign
import uk.co.mfrost.scorer.core.model.Direction
import uk.co.mfrost.scorer.core.model.DirectionContent
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.Grouping
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.Lyric
import uk.co.mfrost.scorer.core.model.Placement
import uk.co.mfrost.scorer.core.model.Rest
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.StemDirection
import uk.co.mfrost.scorer.core.model.Step
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.TimeSymbol
import uk.co.mfrost.scorer.core.model.Voice
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** @param width available page width in staff spaces. */
data class LayoutOptions(val width: Float, val showHeader: Boolean = true)

/**
 * Lays a score out as a continuous column of systems ("lines") that wrap to
 * the screen width, the way score apps present music on phones and tablets
 * rather than as fixed pages.
 *
 * Steps: shape every chord (stem direction, accidental columns, second
 * offsets), space each measure by the durations between rhythmic positions,
 * break measures into systems greedily and justify them, then draw each
 * staff and stack the staves using their actual vertical extents.
 */
object LayoutEngine {

    fun layout(score: Score, options: LayoutOptions): ScoreLayout {
        if (score.parts.isEmpty() || score.measureCount == 0) return ScoreLayout(header(score, options), emptyList())
        val shapes = Shapes(score)
        val specs = (0 until score.measureCount).map { measureSpec(score, shapes, it) }
        val names = score.parts.size > 1
        val hasBrace = score.parts.any { it.staves > 1 }
        val leftMargin = MARGIN + if (hasBrace) BRACE_ROOM else 0f
        val nameIndent = if (names) min(MAX_NAME_INDENT, score.parts.maxOf { it.name.length } * NAME_CHAR_WIDTH + 1f) else 0f

        val systems = mutableListOf<SystemLayout>()
        var m = 0
        while (m < specs.size) {
            val first = systems.isEmpty()
            val x0 = leftMargin + if (first) nameIndent else 0f
            val available = options.width - x0 - MARGIN
            val prefix = systemPrefixWidth(score, m)
            var used = prefix
            var end = m
            while (end < specs.size) {
                val w = specs[end].naturalWidth(atSystemStart = end == m)
                if (end > m && used + w > available) break
                used += w
                end++
            }
            val range = m until end
            val isLast = end == specs.size
            systems += drawSystem(score, shapes, specs, range, x0, options.width - MARGIN, prefix, isLast, showNames = first && names)
            m = end
        }
        return ScoreLayout(header(score, options), systems)
    }

    // ---- Chord shapes ------------------------------------------------------

    /** Precomputed geometry of a chord relative to its rhythmic position x. */
    internal class ChordShape(
        val chord: Chord,
        /** y of each note (in chord.notes order) relative to the staff's top line. */
        val ys: List<Float>,
        val stemUp: Boolean,
        /** Horizontal offset of each notehead (non-zero for the displaced note of a second). */
        val headOffsets: List<Float>,
        /** note index -> (alteration shown, x offset of the accidental). */
        val accidentals: Map<Int, Pair<Int, Float>>,
        val beamed: Boolean,
    ) {
        val headWidth = Glyphs.noteheadWidth(chord.duration.type)
        val top = ys.min()
        val bottom = ys.max()
        val leftExtent: Float
            get() = -min(min(0f, headOffsets.min()), accidentals.values.minOfOrNull { it.second } ?: 0f)
        val rightExtent: Float
            get() {
                var r = headWidth + max(0f, headOffsets.max())
                if (chord.duration.dots > 0) r += DOT_GAP + chord.duration.dots * DOT_ADVANCE
                if (!beamed && stemUp && chord.duration.type.flags > 0) r = max(r, headWidth + Glyphs.FLAG_WIDTH)
                return r
            }
    }

    /** Shapes for every chord in the score, keyed by address, plus voice stem policy. */
    internal class Shapes(score: Score) {
        val chords = HashMap<EventAddress, ChordShape>()
        /** For multi-voice staves: voice number -> stems up? (absent = choose per chord). */
        val forcedStems = HashMap<Triple<Int, Int, Int>, Map<Int, Boolean>>() // (part, measure, staff)
        val beamGroups = HashMap<Triple<Int, Int, Int>, List<Grouping.Group>>() // (part, measure, voice)

        init {
            score.parts.forEachIndexed { pi, part ->
                var tiedIn: Map<Int, Set<Int>> = emptyMap()
                part.measures.forEachIndexed { mi, measure ->
                    val ctx = part.contextAt(mi)
                    for (staff in 1..part.staves) {
                        val clef = ctx.clef(staff)
                        val voices = measure.voices.filter { it.staff == staff }
                        val visible = voices.filter { v -> v.events.any { it !is Rest || !it.hidden } }
                        val forced = if (visible.size > 1) visible.mapIndexed { i, v -> v.number to (i == 0) }.toMap() else emptyMap()
                        forcedStems[Triple(pi, mi, staff)] = forced
                        val accidentals = Accidentals.resolve(measure, staff, ctx.key, tiedIn)
                        for (voice in voices) {
                            val groups = Grouping.beams(voice, ctx.time)
                            beamGroups[Triple(pi, mi, voice.number)] = groups
                            val groupDir = HashMap<Int, Boolean>()
                            for (g in groups) {
                                val marked = g.indices.firstNotNullOfOrNull { (voice.events[it] as Chord).stem }
                                val up = marked?.let { it == StemDirection.UP } ?: forced[voice.number] ?: run {
                                    val mean = g.indices.map { i ->
                                        val c = voice.events[i] as Chord
                                        val ys = c.notes.map { yOf(it.pitch.diatonic, clef) }
                                        (ys.min() + ys.max()) / 2f - 2f
                                    }.average()
                                    mean > 0
                                }
                                g.indices.forEach { groupDir[it] = up }
                            }
                            voice.events.forEachIndexed { ei, e ->
                                if (e !is Chord) return@forEachIndexed
                                val addr = EventAddress(pi, mi, staff, voice.number, ei)
                                val ys = e.notes.map { yOf(it.pitch.diatonic, clef) }
                                val up = groupDir[ei] ?: e.stem?.let { it == StemDirection.UP } ?: forced[voice.number]
                                    ?: ((ys.max() - 2f) > (2f - ys.min()))
                                val acc = e.notes.indices.mapNotNull { ni ->
                                    accidentals[uk.co.mfrost.scorer.core.model.NoteKey(voice.number, ei, ni)]?.let { ni to it }
                                }.toMap()
                                chords[addr] = shape(e, ys, up, acc, beamed = ei in groupDir)
                            }
                        }
                    }
                    tiedIn = Accidentals.tiesOut(measure)
                }
            }
        }

        private fun shape(chord: Chord, ys: List<Float>, up: Boolean, acc: Map<Int, Int>, beamed: Boolean): ChordShape {
            val w = Glyphs.noteheadWidth(chord.duration.type)
            val diatonics = chord.notes.map { it.pitch.diatonic }
            val offsets = MutableList(chord.notes.size) { 0f }
            val order = chord.notes.indices.sortedBy { diatonics[it] }.let { if (up) it else it.reversed() }
            var prev: Int? = null
            var prevShifted = false
            for (i in order) {
                val p = prev
                if (p != null && abs(diatonics[i] - diatonics[p]) == 1 && !prevShifted) {
                    offsets[i] = if (up) w else -w
                    prevShifted = true
                } else {
                    prevShifted = false
                }
                prev = i
            }
            // Accidental columns, top to bottom; each takes the first column it fits in.
            val leftEdge = min(0f, offsets.min()) - ACCIDENTAL_GAP
            val columns = mutableListOf<MutableList<Float>>()
            val columnWidths = mutableListOf<Float>()
            val placed = HashMap<Int, Pair<Int, Float>>()
            for (ni in acc.keys.sortedBy { ys[it] }) {
                val y = ys[ni]
                val alter = acc.getValue(ni)
                var c = columns.indexOfFirst { col -> col.all { abs(it - y) >= ACCIDENTAL_CLEARANCE } }
                if (c < 0) {
                    columns += mutableListOf<Float>()
                    columnWidths += 0f
                    c = columns.lastIndex
                }
                columns[c] += y
                columnWidths[c] = max(columnWidths[c], Glyphs.accidentalWidth(alter) + ACCIDENTAL_GAP)
                placed[ni] = alter to c.toFloat()
            }
            val acc2 = placed.mapValues { (_, v) ->
                val c = v.second.toInt()
                val x = leftEdge - columnWidths.take(c + 1).sum() + ACCIDENTAL_GAP
                v.first to x
            }
            return ChordShape(chord, ys, up, offsets, acc2, beamed)
        }
    }

    /** y (relative to the top staff line) of a diatonic pitch on a staff with [clef]. */
    fun yOf(diatonic: Int, clef: Clef): Float = (clef.topLineDiatonic - diatonic) * 0.5f

    // ---- Horizontal spacing ------------------------------------------------

    internal class MeasureSpec(
        val index: Int,
        val onsets: List<Fraction>,
        /** Unstretchable room before each onset (accidentals, displaced heads). */
        val pre: FloatArray,
        /** Stretchable room after each onset. */
        val widths: FloatArray,
        /** Room for key/time/clef changes when the measure isn't first on its system. */
        val changes: Float,
        val isRestOnly: Boolean,
    ) {
        fun naturalWidth(atSystemStart: Boolean): Float =
            MEASURE_LEFT_PAD + (if (atSystemStart) 0f else changes) + pre.sum() + widths.sum()
    }

    private fun measureSpec(score: Score, shapes: Shapes, mi: Int): MeasureSpec {
        val onsetSet = sortedSetOf<Fraction>()
        var measureLength = Fraction.ZERO
        val pre = HashMap<Fraction, Float>()
        val minWidth = HashMap<Fraction, Float>()
        var restOnly = true
        score.parts.forEachIndexed { pi, part ->
            val measure = part.measures[mi]
            measureLength = maxOf(measureLength, measure.length(part.contextAt(mi).time))
            for (voice in measure.voices) {
                val onsets = voice.onsets()
                voice.events.forEachIndexed { ei, e ->
                    val t = onsets[ei]
                    onsetSet += t
                    if (e is Rest && e.measureLength != null) return@forEachIndexed
                    if (!(e is Rest && e.hidden)) restOnly = false
                    var w = if (e is Rest) Glyphs.restWidth(e.duration.type) + e.duration.dots * DOT_ADVANCE else 0f
                    if (e is Chord) {
                        val s = shapes.chords[EventAddress(pi, mi, voice.staff, voice.number, ei)]
                        if (s != null) {
                            w = s.rightExtent
                            if (s.leftExtent > 0f) pre[t] = max(pre[t] ?: 0f, s.leftExtent)
                        }
                        // Syllables are centred on their notes, so neighbours share the room between them.
                        for (l in e.lyrics) {
                            w = max(w, textWidth(l.text, LYRIC_SIZE) + if (l.syllabic.continues) LYRIC_HYPHEN_ROOM else LYRIC_GAP)
                        }
                    }
                    minWidth[t] = max(minWidth[t] ?: 0f, w + MIN_NOTE_GAP)
                }
            }
        }
        if (onsetSet.isEmpty()) onsetSet += Fraction.ZERO
        val onsets = onsetSet.toList()
        val widths = FloatArray(onsets.size) { i ->
            val next = if (i + 1 < onsets.size) onsets[i + 1] else maxOf(measureLength, onsets[i] + Fraction.of(1, 64))
            max(spaceFor(next - onsets[i]), minWidth[onsets[i]] ?: 0f)
        }
        if (restOnly && onsets.size == 1) widths[0] = max(widths[0], REST_MEASURE_WIDTH)
        val preArr = FloatArray(onsets.size) { pre[onsets[it]] ?: 0f }
        return MeasureSpec(mi, onsets, preArr, widths, changeWidth(score, mi), restOnly)
    }

    /** Ideal space after a note, growing logarithmically with the time until the next one. */
    internal fun spaceFor(gap: Fraction): Float =
        (2.0 + 1.5 * (ln(1.0 + 4.0 * gap.toDouble()) / ln(2.0))).toFloat()

    private fun keyWidth(key: KeySignature): Float =
        if (key.fifths == 0) 0f else abs(key.fifths) * (if (key.fifths > 0) 1.0f else 0.9f) + 0.6f

    /**
     * How many of [previous]'s accidentals need a natural sign when the key
     * changes to [next]: all of them when the new key has none or uses the
     * other kind of accidental, otherwise just those it drops (D major to
     * G major cancels the C sharp).
     */
    internal fun cancelledAccidentals(previous: KeySignature?, next: KeySignature): Int {
        val prev = previous?.fifths ?: return 0
        if (prev == 0) return 0
        val sameKind = (prev > 0) == (next.fifths > 0) && next.fifths != 0
        return if (sameKind) max(0, abs(prev) - abs(next.fifths)) else abs(prev)
    }

    /** Width of a key change from [previous] (null = no change, e.g. the first system) to [next], naturals included. */
    private fun keyChangeWidth(previous: KeySignature?, next: KeySignature): Float {
        val naturals = cancelledAccidentals(previous, next)
        return keyWidth(next) + if (naturals > 0) naturals * NATURAL_ADVANCE + 0.6f else 0f
    }

    /** The key a measure changes from, or null if [mi] doesn't change key in [part]. */
    private fun keyChangedFrom(part: uk.co.mfrost.scorer.core.model.Part, mi: Int): KeySignature? {
        if (mi == 0) return null
        val prev = part.contextAt(mi - 1).key
        return part.measures[mi].attributes?.key?.takeIf { it != prev }?.let { prev }
    }

    private fun timeWidth(time: TimeSignature): Float =
        if (time.symbol != TimeSymbol.NORMAL) 2.3f
        else max("${time.beats}".length, "${time.beatType}".length) * Glyphs.TIME_DIGIT_WIDTH + 0.6f

    private fun timeChangeAt(score: Score, mi: Int): TimeSignature? =
        score.parts.firstNotNullOfOrNull { it.measures[mi].attributes?.time }

    private fun systemPrefixWidth(score: Score, mi: Int): Float {
        val keyW = score.parts.maxOf { keyChangeWidth(keyChangedFrom(it, mi), it.contextAt(mi).key) }
        val time = if (mi == 0) score.parts.first().contextAt(0).time else timeChangeAt(score, mi)
        return CLEF_LEFT + Glyphs.CLEF_WIDTH + 0.6f + keyW + (time?.let { timeWidth(it) } ?: 0f) + 0.4f
    }

    private fun changeWidth(score: Score, mi: Int): Float {
        if (mi == 0) return 0f
        var w = 0f
        val clefChange = score.parts.any { p -> p.measures[mi].attributes?.clefs?.any { (s, c) -> p.contextAt(mi - 1).clef(s) != c } == true }
        if (clefChange) w += Glyphs.CLEF_WIDTH * CHANGE_CLEF_SCALE + 0.6f
        val keyChanges = score.parts.mapNotNull { p -> keyChangedFrom(p, mi)?.let { prev -> prev to p.contextAt(mi).key } }
        if (keyChanges.isNotEmpty()) w += keyChanges.maxOf { (prev, next) -> max(keyChangeWidth(prev, next), 1f) } + 0.4f
        timeChangeAt(score, mi)?.let { w += timeWidth(it) + 0.4f }
        return w
    }

    // ---- Drawing -------------------------------------------------------------

    /** Collects primitives for one staff in staff-local coordinates and tracks their vertical extent. */
    private class StaffCanvas(val part: Int, val staff: Int) {
        val prims = mutableListOf<Prim>()
        val hits = mutableListOf<EventHit>()
        var minY = 0f
        var maxY = 4f
        /** Extent since the last [startMeasure], so text can sit close to the music under it. */
        var measureMinY = 0f
        var measureMaxY = 4f
        val extents = mutableListOf<MeasureExtent>()
        val directions = mutableListOf<PlacedDirection>()
        val lyricNotes = mutableListOf<LyricNote>()

        fun extend(vararg ys: Float) {
            for (y in ys) {
                minY = min(minY, y)
                maxY = max(maxY, y)
                measureMinY = min(measureMinY, y)
                measureMaxY = max(measureMaxY, y)
            }
        }

        fun startMeasure() {
            measureMinY = 0f
            measureMaxY = 4f
        }

        fun endMeasure(x0: Float, x1: Float) {
            extents += MeasureExtent(x0, x1, measureMinY, measureMaxY)
        }
    }

    private class MeasureExtent(val x0: Float, val x1: Float, val top: Float, val bottom: Float)

    /** A direction and the x of the rhythmic position it belongs to. */
    private class PlacedDirection(val direction: Direction, val x: Float)

    /** A chord drawn on a staff, with its syllables (if any), for laying out lyric lines. */
    private class LyricNote(val voice: Int, val center: Float, val right: Float, val lyrics: List<Lyric>)

    private class PendingTie(val midi: Int, val x: Float, val y: Float, val up: Boolean, val tag: Tag)

    private fun drawSystem(
        score: Score,
        shapes: Shapes,
        specs: List<MeasureSpec>,
        range: IntRange,
        x0: Float,
        xEnd: Float,
        prefix: Float,
        isLast: Boolean,
        showNames: Boolean,
    ): SystemLayout {
        // Justify: stretch the flexible widths so the system fills the line.
        val fixed = prefix + range.sumOf { i ->
            val s = specs[i]
            (MEASURE_LEFT_PAD + (if (i == range.first) 0f else s.changes) + s.pre.sum()).toDouble()
        }.toFloat()
        val flexible = range.sumOf { specs[it].widths.sum().toDouble() }.toFloat()
        var stretch = if (flexible > 0f) (xEnd - x0 - fixed) / flexible else 1f
        if (isLast && stretch > 1f && (fixed + flexible) / (xEnd - x0) < LAST_SYSTEM_FILL) stretch = 1f
        stretch = max(stretch, MIN_STRETCH)

        // Horizontal positions shared by every staff.
        class MeasurePos(val index: Int, val start: Float, val contentStart: Float, val end: Float, val onsetX: List<Pair<Fraction, Float>>)

        val positions = mutableListOf<MeasurePos>()
        var x = x0 + prefix
        for (i in range) {
            val s = specs[i]
            val start = x
            x += MEASURE_LEFT_PAD + if (i == range.first) 0f else s.changes
            val contentStart = x
            val onsetX = s.onsets.indices.map { oi ->
                x += s.pre[oi]
                val ox = x
                x += s.widths[oi] * stretch
                s.onsets[oi] to ox
            }
            positions += MeasurePos(i, start, contentStart, x, onsetX)
        }
        val systemEnd = x

        val canvases = mutableListOf<StaffCanvas>()
        score.parts.forEachIndexed { pi, part ->
            for (staff in 1..part.staves) {
                val c = StaffCanvas(pi, staff)
                canvases += c
                for (line in 0..4) {
                    c.prims += Prim.Line(x0, line.toFloat(), systemEnd, line.toFloat(), Glyphs.STAFF_LINE_THICKNESS)
                }
                // System prefix: clef, key, time.
                val ctx = part.contextAt(range.first)
                var px = x0 + CLEF_LEFT
                drawClef(c, ctx.clef(staff), px, 1f)
                px += Glyphs.CLEF_WIDTH + 0.6f
                drawKeyChange(c, keyChangedFrom(part, range.first), ctx.key, ctx.clef(staff), px)
                px += score.parts.maxOf { keyChangeWidth(keyChangedFrom(it, range.first), it.contextAt(range.first).key) }
                val time = if (range.first == 0) ctx.time else part.measures[range.first].attributes?.time
                if (time != null) drawTime(c, time, px)

                val pendingTies = HashMap<Int, List<PendingTie>>()
                // Ties continuing from the previous system start just after the prefix.
                if (range.first > 0) {
                    val prev = part.measures[range.first - 1]
                    for (voice in prev.voices.filter { it.staff == staff }) {
                        val ei = voice.events.lastIndex
                        val chord = voice.events.getOrNull(ei) as? Chord ?: continue
                        val shape = shapes.chords[EventAddress(pi, range.first - 1, staff, voice.number, ei)] ?: continue
                        val clef = ctx.clef(staff)
                        val ties = chord.notes.mapIndexedNotNull { ni, n ->
                            if (!n.tieStart) return@mapIndexedNotNull null
                            val up = if (chord.notes.size == 1) !shape.stemUp else shape.ys[ni] < (shape.top + shape.bottom) / 2f
                            val y = yOf(n.pitch.diatonic, clef) + if (up) -TIE_OFFSET else TIE_OFFSET
                            PendingTie(n.pitch.midi, x0 + prefix - 0.3f, y, up, Tag(EventAddress(pi, range.first - 1, staff, voice.number, ei), ni))
                        }
                        if (ties.isNotEmpty()) pendingTies[voice.number] = ties
                    }
                }
                for (pos in positions) {
                    val mi = pos.index
                    val measure = part.measures[mi]
                    val mctx = part.contextAt(mi)
                    val clef = mctx.clef(staff)
                    if (mi != range.first) {
                        var cx = pos.start + MEASURE_LEFT_PAD * 0.5f
                        val prevCtx = part.contextAt(mi - 1)
                        measure.attributes?.clefs?.get(staff)?.takeIf { it != prevCtx.clef(staff) }?.let {
                            drawClef(c, it, cx, CHANGE_CLEF_SCALE)
                            cx += Glyphs.CLEF_WIDTH * CHANGE_CLEF_SCALE + 0.6f
                        }
                        keyChangedFrom(part, mi)?.let { prev ->
                            drawKeyChange(c, prev, mctx.key, clef, cx)
                            cx += max(keyChangeWidth(prev, mctx.key), 1f) + 0.4f
                        }
                        measure.attributes?.time?.let { drawTime(c, it, cx) }
                    }
                    if (staff == 1 && pi == 0 && mi == range.first && mi > 0) {
                        c.prims += Prim.Text(measure.number, x0, -1.6f, MEASURE_NUMBER_SIZE, italic = true)
                        c.extend(-2.8f)
                    }
                    c.startMeasure()
                    if (staff == 1 && pi == 0) measure.tempo?.let { drawTempo(c, it, pos.contentStart) }
                    val slot = MeasureSlot(mi, pos.start, pos.end, pos.onsetX)
                    val forced = shapes.forcedStems[Triple(pi, mi, staff)].orEmpty()
                    for (voice in measure.voices.filter { it.staff == staff }) {
                        drawVoice(c, shapes, pi, mi, voice, clef, slot, pos.contentStart, forced[voice.number], pendingTies)
                    }
                    c.endMeasure(pos.start, pos.end)
                    for (d in measure.directions) {
                        if (d.staff == staff) c.directions += PlacedDirection(d, xAt(slot, d.offset, measure.length(mctx.time)))
                    }
                }
                // Ties that continue onto the next system run to the end of this one.
                for (ties in pendingTies.values) for (t in ties) {
                    c.prims += Prim.Arc(t.x, t.y, systemEnd + 0.5f, t.y, t.up, t.tag)
                }
                drawDirections(c)
                drawLyrics(c, systemEnd)
            }
        }

        // Stack the staves using their real extents.
        val tops = FloatArray(canvases.size)
        var y = -canvases.first().minY + SYSTEM_TOP_PAD
        canvases.forEachIndexed { i, c ->
            if (i > 0) {
                val prev = canvases[i - 1]
                val samePart = prev.part == c.part
                val minGap = if (samePart) STAFF_GAP_IN_PART else STAFF_GAP_BETWEEN_PARTS
                y = tops[i - 1] + max(4f + minGap, prev.maxY - c.minY + STAFF_CLEARANCE)
            }
            tops[i] = y
        }
        val height = tops.last() + canvases.last().maxY + SYSTEM_BOTTOM_PAD

        val prims = mutableListOf<Prim>()
        val hits = mutableListOf<EventHit>()
        canvases.forEachIndexed { i, c ->
            val dy = tops[i]
            c.prims.mapTo(prims) { it.offset(dy) }
            c.hits.mapTo(hits) { it.copy(y0 = it.y0 + dy, y1 = it.y1 + dy) }
        }

        // Barlines span each part's staves; a system line and brackets join everything.
        val firstTop = tops.first()
        val lastBottom = tops.last() + 4f
        if (canvases.size > 1) prims += Prim.Line(x0, firstTop, x0, lastBottom, Glyphs.THIN_BARLINE)
        score.parts.forEachIndexed { pi, part ->
            val partStaves = canvases.indices.filter { canvases[it].part == pi }
            val top = tops[partStaves.first()]
            val bottom = tops[partStaves.last()] + 4f
            for (pos in positions) {
                val barline = part.measures[pos.index].barline
                drawBarline(prims, pos.end, top, bottom, barline)
            }
            if (part.staves > 1) {
                val scale = (bottom - top) / 4f
                prims += Prim.Glyph(Glyphs.BRACE, x0 - BRACE_ROOM + 0.1f, bottom, scale)
            }
            if (showNames) {
                prims += Prim.Text(part.name, x0 - 1f, (top + bottom) / 2f + 0.6f, NAME_SIZE, Prim.Align.RIGHT)
            }
        }

        val staves = canvases.mapIndexed { i, c ->
            val part = score.parts[c.part]
            StaffSlot(c.part, c.staff, tops[i], range.associateWith { part.contextAt(it).clef(c.staff).topLineDiatonic })
        }
        val measures = positions.map { MeasureSlot(it.index, it.start, it.end, it.onsetX) }
        return SystemLayout(height, prims, staves, measures, hits)
    }

    private fun drawVoice(
        c: StaffCanvas,
        shapes: Shapes,
        pi: Int,
        mi: Int,
        voice: Voice,
        clef: Clef,
        slot: MeasureSlot,
        contentStart: Float,
        forcedUp: Boolean?,
        pendingTies: HashMap<Int, List<PendingTie>>,
    ) {
        val onsets = voice.onsets()
        val stemEnds = HashMap<Int, Pair<Float, Float>>() // event -> (stemX, stemEndY)
        voice.events.forEachIndexed { ei, e ->
            val addr = EventAddress(pi, mi, voice.staff, voice.number, ei)
            val x = slot.xOf(onsets[ei])
            val incoming = pendingTies.remove(voice.number).orEmpty()
            when (e) {
                is Rest -> {
                    for (t in incoming) c.prims += Prim.Arc(t.x, t.y, t.x + 1.5f, t.y, t.up, t.tag)
                    if (e.hidden) return@forEachIndexed
                    val tag = Tag(addr)
                    val shift = when (forcedUp) {
                        true -> -2f
                        false -> 2f
                        null -> 0f
                    }
                    if (e.measureLength != null) {
                        val rx = (contentStart + slot.x1) / 2f - 0.56f
                        val ry = 1f + shift
                        c.prims += Prim.Glyph(Glyphs.rest(DurationType.WHOLE), rx, ry, tag = tag)
                        c.hits += EventHit(addr, null, rx, ry, rx + 1.13f, ry + 0.6f)
                    } else {
                        val type = e.duration.type
                        val ry = (if (type == DurationType.WHOLE) 1f else 2f) + shift
                        c.prims += Prim.Glyph(Glyphs.rest(type), x, ry, tag = tag)
                        val w = Glyphs.restWidth(type)
                        repeat(e.duration.dots) { d ->
                            c.prims += Prim.Glyph(Glyphs.AUGMENTATION_DOT, x + w + DOT_GAP + d * DOT_ADVANCE, 1.5f + shift, tag = tag)
                        }
                        c.hits += EventHit(addr, null, x, ry - 1.5f, x + w, ry + 1.5f)
                    }
                    c.extend(shift - 1f, 4f + shift)
                }

                is Chord -> {
                    val s = shapes.chords[addr] ?: return@forEachIndexed
                    val end = drawChord(c, s, addr, x, voice, ei)
                    if (end != null) stemEnds[ei] = end
                    c.lyricNotes += LyricNote(voice.number, x + s.headWidth / 2, x + s.headWidth + max(0f, s.headOffsets.max()), e.lyrics)
                    // Ties into this chord from the previous one. Each ends on the note of the same
                    // pitch, or else the nearest remaining note, at that note's own height (a clef
                    // change or a tie between different pitches moves the end point).
                    val targets = tieTargets(incoming, e, s)
                    incoming.forEachIndexed { i, t ->
                        val target = targets[i]
                        val endY = s.ys[target] + if (t.up) -TIE_OFFSET else TIE_OFFSET
                        c.prims += Prim.Arc(t.x, t.y, x + s.headOffsets[target] - 0.15f, endY, t.up, t.tag)
                    }
                    val outgoing = e.notes.mapIndexedNotNull { ni, n ->
                        if (!n.tieStart) return@mapIndexedNotNull null
                        val up = if (e.notes.size == 1) !s.stemUp else s.ys[ni] < (s.top + s.bottom) / 2f
                        val ty = s.ys[ni] + if (up) -TIE_OFFSET else TIE_OFFSET
                        PendingTie(n.pitch.midi, x + s.headWidth + s.headOffsets[ni].coerceAtLeast(0f) + 0.15f, ty, up, Tag(addr, ni))
                    }
                    if (outgoing.isNotEmpty()) pendingTies[voice.number] = outgoing
                }
            }
        }

        for (g in shapes.beamGroups[Triple(pi, mi, voice.number)].orEmpty()) {
            drawBeams(c, shapes, pi, mi, voice, g, slot, onsets, stemEnds)
        }
        drawTuplets(c, shapes, pi, mi, voice, slot, onsets, stemEnds)
    }

    /**
     * Which note of [chord] each incoming tie ends on: the note with the same
     * pitch if there is one, otherwise the nearest note not already taken.
     */
    private fun tieTargets(incoming: List<PendingTie>, chord: Chord, shape: ChordShape): List<Int> {
        val taken = HashSet<Int>()
        val out = IntArray(incoming.size) { -1 }
        incoming.forEachIndexed { i, t ->
            val exact = chord.notes.indexOfFirst { it.pitch.midi == t.midi }
            if (exact >= 0 && taken.add(exact)) out[i] = exact
        }
        incoming.forEachIndexed { i, t ->
            if (out[i] >= 0) return@forEachIndexed
            val startY = t.y + if (t.up) TIE_OFFSET else -TIE_OFFSET
            val free = chord.notes.indices.filter { it !in taken }.ifEmpty { chord.notes.indices.toList() }
            val nearest = free.minBy { abs(shape.ys[it] - startY) }
            taken += nearest
            out[i] = nearest
        }
        return out.toList()
    }

    /** Draws noteheads, accidentals, ledger lines, dots and (unbeamed) stems and flags. Returns (stemX, stemEndY). */
    private fun drawChord(c: StaffCanvas, s: ChordShape, addr: EventAddress, x: Float, voice: Voice, ei: Int): Pair<Float, Float>? {
        val type = s.chord.duration.type
        val head = Glyphs.notehead(type)
        s.chord.notes.forEachIndexed { ni, _ ->
            val tag = Tag(addr, ni)
            val hx = x + s.headOffsets[ni]
            val y = s.ys[ni]
            c.prims += Prim.Glyph(head, hx, y, tag = tag)
            c.hits += EventHit(addr, ni, hx, y - 0.5f, hx + s.headWidth, y + 0.5f)
            s.accidentals[ni]?.let { (alter, ax) -> c.prims += Prim.Glyph(Glyphs.accidental(alter), x + ax, y, tag = tag) }
            repeat(s.chord.duration.dots) { d ->
                val dotY = if ((y * 2).toInt() % 2 == 0) y - 0.5f else y
                val dotX = x + s.headWidth + max(0f, s.headOffsets.max()) + DOT_GAP + d * DOT_ADVANCE
                c.prims += Prim.Glyph(Glyphs.AUGMENTATION_DOT, dotX, dotY, tag = tag)
            }
        }
        // Ledger lines, once per chord, wide enough for displaced heads.
        val lx0 = x + min(0f, s.headOffsets.min()) - Glyphs.LEDGER_EXTENSION
        val lx1 = x + s.headWidth + max(0f, s.headOffsets.max()) + Glyphs.LEDGER_EXTENSION
        var ly = -1f
        while (ly >= s.top - 0.01f) {
            c.prims += Prim.Line(lx0, ly, lx1, ly, Glyphs.LEDGER_THICKNESS)
            ly -= 1f
        }
        ly = 5f
        while (ly <= s.bottom + 0.01f) {
            c.prims += Prim.Line(lx0, ly, lx1, ly, Glyphs.LEDGER_THICKNESS)
            ly += 1f
        }
        c.extend(s.top - 0.6f, s.bottom + 0.6f)

        if (type == DurationType.WHOLE) return null
        val tag = Tag(addr)
        val extra = max(0, type.flags - 2) * 0.75f
        val stemX: Float
        val stemStart: Float
        val stemEnd: Float
        if (s.stemUp) {
            stemX = x + s.headWidth - Glyphs.STEM_THICKNESS / 2
            stemStart = s.bottom - Glyphs.STEM_ATTACH_Y
            stemEnd = min(s.top - Glyphs.STEM_LENGTH - extra, 2f)
        } else {
            stemX = x + Glyphs.STEM_THICKNESS / 2
            stemStart = s.top + Glyphs.STEM_ATTACH_Y
            stemEnd = max(s.bottom + Glyphs.STEM_LENGTH + extra, 2f)
        }
        if (!s.beamed) {
            c.prims += Prim.Line(stemX, stemStart, stemX, stemEnd, Glyphs.STEM_THICKNESS, tag)
            if (type.flags > 0) {
                c.prims += Prim.Glyph(Glyphs.flag(type.flags, s.stemUp), stemX - Glyphs.STEM_THICKNESS / 2, stemEnd, tag = tag)
            }
            c.extend(stemEnd)
        }
        return stemX to (if (s.beamed) stemStart else stemEnd)
    }

    private fun drawBeams(
        c: StaffCanvas,
        shapes: Shapes,
        pi: Int,
        mi: Int,
        voice: Voice,
        g: Grouping.Group,
        slot: MeasureSlot,
        onsets: List<Fraction>,
        stems: HashMap<Int, Pair<Float, Float>>,
    ) {
        val shapesIn = g.indices.map { shapes.chords.getValue(EventAddress(pi, mi, voice.staff, voice.number, it)) }
        val up = shapesIn.first().stemUp
        val xs = g.indices.map { i -> stems[i]?.first ?: slot.xOf(onsets[i]) }
        val levels = shapesIn.maxOf { it.chord.duration.type.flags }
        val reach = Glyphs.STEM_LENGTH - 1f + (levels - 1) * (Glyphs.BEAM_THICKNESS + Glyphs.BEAM_SPACING)
        val ideal = shapesIn.map { if (up) it.top - Glyphs.STEM_LENGTH else it.bottom + Glyphs.STEM_LENGTH }
        val dx = xs.last() - xs.first()
        val slope = if (dx > 0f) ((ideal.last() - ideal.first()) / dx).coerceIn(-MAX_BEAM_SLOPE, MAX_BEAM_SLOPE) else 0f
        var base = ideal.first()
        fun beamY(x: Float) = base + slope * (x - xs.first())
        // Every stem must be at least `reach` long, and reach the middle line.
        var shift = 0f
        shapesIn.forEachIndexed { i, s ->
            val by = beamY(xs[i])
            shift = if (up) max(shift, by - min(s.top - reach, 2f)) else max(shift, max(s.bottom + reach, 2f) - by)
        }
        base += if (up) -shift else shift

        g.indices.forEachIndexed { k, i ->
            val addr = EventAddress(pi, mi, voice.staff, voice.number, i)
            val start = stems[i]?.second ?: return@forEachIndexed
            c.prims += Prim.Line(xs[k], start, xs[k], beamY(xs[k]), Glyphs.STEM_THICKNESS, Tag(addr))
        }
        val kinds = Grouping.beamKinds(voice.events, g)
        val half = Glyphs.STEM_THICKNESS / 2
        val tag = Tag(EventAddress(pi, mi, voice.staff, voice.number, g.first))
        for (level in 1..levels) {
            val offset = (Glyphs.BEAM_THICKNESS / 2 + (level - 1) * (Glyphs.BEAM_THICKNESS + Glyphs.BEAM_SPACING)) * if (up) 1f else -1f
            var segStart: Float? = null
            g.indices.forEachIndexed { k, i ->
                val kind = kinds[i]?.getOrNull(level - 1) ?: return@forEachIndexed
                val bx = xs[k]
                when (kind) {
                    Grouping.BeamKind.BEGIN -> segStart = bx - half
                    Grouping.BeamKind.CONTINUE -> Unit
                    Grouping.BeamKind.END -> {
                        val sx = segStart ?: (bx - half)
                        c.prims += Prim.Beam(sx, beamY(sx) + offset, bx + half, beamY(bx + half) + offset, Glyphs.BEAM_THICKNESS, tag)
                        segStart = null
                    }
                    Grouping.BeamKind.FORWARD_HOOK ->
                        c.prims += Prim.Beam(bx - half, beamY(bx) + offset, bx + HOOK_LENGTH, beamY(bx + HOOK_LENGTH) + offset, Glyphs.BEAM_THICKNESS, tag)
                    Grouping.BeamKind.BACKWARD_HOOK ->
                        c.prims += Prim.Beam(bx - HOOK_LENGTH, beamY(bx - HOOK_LENGTH) + offset, bx + half, beamY(bx) + offset, Glyphs.BEAM_THICKNESS, tag)
                }
            }
        }
        c.extend(beamY(xs.first()), beamY(xs.last()))
        g.indices.forEachIndexed { k, i -> stems[i] = xs[k] to beamY(xs[k]) }
    }

    private fun drawTuplets(
        c: StaffCanvas,
        shapes: Shapes,
        pi: Int,
        mi: Int,
        voice: Voice,
        slot: MeasureSlot,
        onsets: List<Fraction>,
        stems: HashMap<Int, Pair<Float, Float>>,
    ) {
        val beams = shapes.beamGroups[Triple(pi, mi, voice.number)].orEmpty()
        for (t in Grouping.tuplets(voice)) {
            val idx = t.first..t.last
            val chordShapes = idx.mapNotNull { shapes.chords[EventAddress(pi, mi, voice.staff, voice.number, it)] }
            val up = chordShapes.count { it.stemUp } * 2 >= chordShapes.size
            val ends = idx.mapNotNull { i -> stems[i]?.second }
            val heads = chordShapes.flatMap { it.ys }
            val y = if (up) min(ends.minOrNull() ?: 0f, heads.minOrNull() ?: 0f).coerceAtMost(-0.5f) - 0.6f
            else max(ends.maxOrNull() ?: 4f, heads.maxOrNull() ?: 4f).coerceAtLeast(4.5f) + 2.1f
            val x1 = slot.xOf(onsets[t.first])
            val x2 = slot.xOf(onsets[t.last]) + 1.2f
            val mid = (x1 + x2) / 2f
            val digits = "${t.tuplet.actual}"
            val digitsWidth = digits.length * 1.2f
            digits.forEachIndexed { i, ch ->
                c.prims += Prim.Glyph(Glyphs.TUPLET_0 + (ch - '0'), mid - digitsWidth / 2 + i * 1.2f, y)
            }
            val beamedTogether = beams.any { it.first == t.first && it.last == t.last }
            if (!beamedTogether) {
                val by = y - 0.75f
                val hook = if (up) 0.6f else -0.6f
                c.prims += Prim.Line(x1, by + hook, x1, by, TUPLET_BRACKET)
                c.prims += Prim.Line(x1, by, mid - digitsWidth / 2 - 0.3f, by, TUPLET_BRACKET)
                c.prims += Prim.Line(mid + digitsWidth / 2 + 0.3f, by, x2, by, TUPLET_BRACKET)
                c.prims += Prim.Line(x2, by, x2, by + hook, TUPLET_BRACKET)
            }
            c.extend(y - 1.6f, y + 0.2f)
        }
    }

    /** x of a point in a measure, between rhythmic positions if it falls between them (e.g. beat 2 under a half note). */
    private fun xAt(slot: MeasureSlot, t: Fraction, measureLength: Fraction): Float {
        val before = slot.onsets.lastOrNull { it.first <= t } ?: return slot.onsets.firstOrNull()?.second ?: slot.x0
        if (before.first == t) return before.second
        val (t1, x1) = slot.onsets.firstOrNull { it.first > t } ?: (measureLength to slot.x1)
        if (t1 <= before.first) return before.second
        return before.second + (x1 - before.second) * ((t - before.first) / (t1 - before.first)).toDouble().toFloat()
    }

    /**
     * Dynamics and words, above or below the staff as the score asks. Each
     * clears the music in the measures it spans; items that would collide on
     * one line move to the next line out.
     */
    private fun drawDirections(c: StaffCanvas) {
        val lineEnds = HashMap<Placement, MutableList<Float>>()
        for (item in c.directions) {
            val content = item.direction.content
            val width = when (content) {
                is DirectionContent.Dynamic -> dynamicWidth(content.marking)
                is DirectionContent.Words -> textWidth(content.text, WORDS_SIZE, content.bold)
            }
            // Dynamics centre on the note; words start at it.
            val x0 = if (content is DirectionContent.Dynamic) item.x + Glyphs.noteheadWidth(DurationType.QUARTER) / 2 - width / 2 else item.x
            val x1 = x0 + width
            val placement = item.direction.placement
            val ends = lineEnds.getOrPut(placement) { mutableListOf() }
            var line = ends.indexOfFirst { it + DIRECTION_GAP <= x0 }
            if (line < 0) {
                ends += x1
                line = ends.lastIndex
            } else {
                ends[line] = x1
            }
            val under = c.extents.filter { it.x1 > x0 && it.x0 < x1 }
            val baseline = if (placement == Placement.ABOVE) {
                min(under.minOfOrNull { it.top } ?: 0f, 0f) - ABOVE_CLEARANCE - line * DIRECTION_LINE
            } else {
                max(under.maxOfOrNull { it.bottom } ?: 4f, 4f) + BELOW_CLEARANCE + line * DIRECTION_LINE
            }
            when (content) {
                is DirectionContent.Dynamic -> drawDynamic(c, content.marking, x0, baseline)
                is DirectionContent.Words ->
                    c.prims += Prim.Text(content.text, x0, baseline, WORDS_SIZE, bold = content.bold, italic = content.italic)
            }
            c.extend(baseline - 1.8f, baseline + 0.7f)
        }
    }

    private fun dynamicWidth(marking: String): Float =
        marking.sumOf { ch -> Glyphs.dynamicBounds(ch)?.let { (l, r) -> (r - l - DYNAMIC_KERN).toDouble() } ?: (WORDS_SIZE * 0.5) }.toFloat()

    /** Spells a dynamic with SMuFL's dynamic letters (letters without a glyph fall back to text). */
    private fun drawDynamic(c: StaffCanvas, marking: String, x: Float, baseline: Float) {
        var cursor = x
        for (ch in marking) {
            val glyph = Glyphs.dynamic(ch)
            val bounds = Glyphs.dynamicBounds(ch)
            if (glyph == null || bounds == null) {
                c.prims += Prim.Text("$ch", cursor, baseline, WORDS_SIZE, bold = true, italic = true)
                cursor += WORDS_SIZE * 0.5f
                continue
            }
            val (left, right) = bounds
            c.prims += Prim.Glyph(glyph, cursor - left, baseline)
            cursor += right - left - DYNAMIC_KERN
        }
    }

    /**
     * Lyric lines below the staff, one per verse, level across the system.
     * Syllables centre on their notes; a hyphen joins the parts of a word and
     * an extender line runs under a melisma.
     */
    private fun drawLyrics(c: StaffCanvas, systemEnd: Float) {
        val verses = c.lyricNotes.flatMap { n -> n.lyrics.map { it.number } }.distinct().sorted()
        if (verses.isEmpty()) return
        val firstBaseline = c.maxY + LYRIC_CLEARANCE
        val hyphenY = -LYRIC_SIZE * 0.25f
        verses.forEachIndexed { vi, verse ->
            val y = firstBaseline + vi * LYRIC_LINE
            for ((_, notes) in c.lyricNotes.groupBy { it.voice }) {
                var prev: Lyric? = null
                var prevRight = 0f
                var lastNoteRight = 0f
                fun finishPrevious(nextLeft: Float?) {
                    val p = prev ?: return
                    if (p.syllabic.continues) {
                        val mid = if (nextLeft != null) (prevRight + nextLeft) / 2 else min(prevRight + LYRIC_HYPHEN_ROOM / 2, systemEnd)
                        c.prims += Prim.Line(mid - HYPHEN_WIDTH / 2, y + hyphenY, mid + HYPHEN_WIDTH / 2, y + hyphenY, HYPHEN_THICKNESS)
                    } else if (p.extend && lastNoteRight > prevRight + 0.4f) {
                        c.prims += Prim.Line(prevRight + 0.2f, y, lastNoteRight, y, HYPHEN_THICKNESS)
                    }
                }
                for (n in notes) {
                    val lyric = n.lyrics.firstOrNull { it.number == verse }
                    if (lyric != null) {
                        val w = textWidth(lyric.text, LYRIC_SIZE)
                        finishPrevious(n.center - w / 2)
                        c.prims += Prim.Text(lyric.text, n.center, y, LYRIC_SIZE, Prim.Align.CENTER)
                        prev = lyric
                        prevRight = n.center + w / 2
                    }
                    lastNoteRight = n.right
                }
                finishPrevious(null)
            }
        }
        c.extend(firstBaseline + (verses.size - 1) * LYRIC_LINE + 0.8f)
    }

    /** Rough advance of [text] in the renderer's serif face; there are no font metrics in `:core`. */
    internal fun textWidth(text: String, size: Float, bold: Boolean = false): Float =
        text.length * size * if (bold) 0.56f else 0.5f

    private fun drawBarline(prims: MutableList<Prim>, x: Float, top: Float, bottom: Float, barline: Barline) {
        when (barline) {
            Barline.REGULAR -> prims += Prim.Line(x, top, x, bottom, Glyphs.THIN_BARLINE)
            Barline.DOUBLE -> {
                prims += Prim.Line(x - Glyphs.BARLINE_SEPARATION - Glyphs.THIN_BARLINE, top, x - Glyphs.BARLINE_SEPARATION - Glyphs.THIN_BARLINE, bottom, Glyphs.THIN_BARLINE)
                prims += Prim.Line(x, top, x, bottom, Glyphs.THIN_BARLINE)
            }
            Barline.FINAL -> {
                val thickX = x - Glyphs.THICK_BARLINE / 2
                val thinX = thickX - Glyphs.THICK_BARLINE / 2 - Glyphs.BARLINE_SEPARATION - Glyphs.THIN_BARLINE / 2
                prims += Prim.Line(thinX, top, thinX, bottom, Glyphs.THIN_BARLINE)
                prims += Prim.Line(thickX, top, thickX, bottom, Glyphs.THICK_BARLINE)
            }
        }
    }

    private fun drawClef(c: StaffCanvas, clef: Clef, x: Float, scale: Float) {
        val y = if (clef.sign == ClefSign.PERCUSSION) 2f else (5 - clef.line).toFloat()
        c.prims += Prim.Glyph(Glyphs.clef(clef), x, y, scale)
    }

    /** Naturals cancelling [previous] (if any), then the new key signature. */
    private fun drawKeyChange(c: StaffCanvas, previous: KeySignature?, key: KeySignature, clef: Clef, x: Float) {
        var kx = x
        val naturals = cancelledAccidentals(previous, key)
        if (previous != null && naturals > 0 && clef.sign != ClefSign.PERCUSSION) {
            // The cancelled accidentals are the last ones of the old signature.
            val ys = keySignatureYs(previous, clef).takeLast(naturals)
            ys.forEachIndexed { i, y -> c.prims += Prim.Glyph(Glyphs.NATURAL, kx + i * NATURAL_ADVANCE, y) }
            kx += naturals * NATURAL_ADVANCE + 0.6f
        }
        drawKey(c, key, clef, kx)
    }

    private fun drawKey(c: StaffCanvas, key: KeySignature, clef: Clef, x: Float) {
        if (key.fifths == 0 || clef.sign == ClefSign.PERCUSSION) return
        val ys = keySignatureYs(key, clef)
        val sharp = key.fifths > 0
        ys.forEachIndexed { i, y ->
            c.prims += Prim.Glyph(if (sharp) Glyphs.SHARP else Glyphs.FLAT, x + i * (if (sharp) 1.0f else 0.9f), y)
        }
    }

    /**
     * Staff positions of key-signature accidentals: the treble-clef pattern,
     * shifted for other clefs to the nearest octave (so bass sharps sit one
     * space lower, alto half a space lower, and so on).
     */
    fun keySignatureYs(key: KeySignature, clef: Clef): List<Float> {
        val sharps = listOf(Step.F to 5, Step.C to 5, Step.G to 5, Step.D to 5, Step.A to 4, Step.E to 5, Step.B to 4)
        val flats = listOf(Step.B to 4, Step.E to 5, Step.A to 4, Step.D to 5, Step.G to 4, Step.C to 5, Step.F to 4)
        val pattern = if (key.fifths > 0) sharps else flats
        val trebleTop = Clef.TREBLE.topLineDiatonic
        val diff = trebleTop - clef.topLineDiatonic
        val shiftSteps = Math.round(diff / 7f) * 7 - diff
        return pattern.take(abs(key.fifths)).map { (step, octave) ->
            val d = octave * 7 + step.ordinal
            (trebleTop - d + shiftSteps) * 0.5f
        }
    }

    private fun drawTime(c: StaffCanvas, time: TimeSignature, x: Float) {
        when (time.symbol) {
            TimeSymbol.COMMON -> c.prims += Prim.Glyph(Glyphs.TIME_SIG_COMMON, x, 2f)
            TimeSymbol.CUT -> c.prims += Prim.Glyph(Glyphs.TIME_SIG_CUT, x, 2f)
            TimeSymbol.NORMAL -> {
                val top = "${time.beats}"
                val bottom = "${time.beatType}"
                val w = max(top.length, bottom.length) * Glyphs.TIME_DIGIT_WIDTH
                fun digits(s: String, y: Float) {
                    val sx = x + (w - s.length * Glyphs.TIME_DIGIT_WIDTH) / 2
                    s.forEachIndexed { i, ch -> c.prims += Prim.Glyph(Glyphs.TIME_SIG_0 + (ch - '0'), sx + i * Glyphs.TIME_DIGIT_WIDTH, y) }
                }
                digits(top, 1f)
                digits(bottom, 3f)
            }
        }
    }

    private fun drawTempo(c: StaffCanvas, bpm: Double, x: Float) {
        val text = if (bpm == Math.floor(bpm)) "${bpm.toInt()}" else String.format("%.1f", bpm)
        c.prims += Prim.Glyph(Glyphs.MET_NOTE_QUARTER_UP, x, -3f, 0.75f)
        c.prims += Prim.Text("= $text", x + 1.2f, -3f, TEMPO_SIZE, bold = true)
        c.extend(-5.5f)
    }

    private fun header(score: Score, options: LayoutOptions): Block {
        if (!options.showHeader || (score.title.isBlank() && score.composer.isBlank())) return Block(1f, emptyList())
        val prims = mutableListOf<Prim>()
        var y = 1f
        if (score.title.isNotBlank()) {
            y += TITLE_SIZE
            prims += Prim.Text(score.title, options.width / 2, y, TITLE_SIZE, Prim.Align.CENTER)
        }
        if (score.composer.isNotBlank()) {
            y += COMPOSER_SIZE + 0.8f
            prims += Prim.Text(score.composer, options.width - MARGIN, y, COMPOSER_SIZE, Prim.Align.RIGHT)
        }
        return Block(y + 1.5f, prims)
    }

    private fun Prim.offset(dy: Float): Prim = when (this) {
        is Prim.Glyph -> copy(y = y + dy)
        is Prim.Line -> copy(y1 = y1 + dy, y2 = y2 + dy)
        is Prim.Beam -> copy(y1 = y1 + dy, y2 = y2 + dy)
        is Prim.Arc -> copy(y1 = y1 + dy, y2 = y2 + dy)
        is Prim.Text -> copy(y = y + dy)
    }

    private const val MARGIN = 1f
    private const val LYRIC_SIZE = 1.8f
    private const val LYRIC_LINE = 2.6f
    private const val LYRIC_CLEARANCE = 2.6f
    private const val LYRIC_GAP = 0.6f
    private const val LYRIC_HYPHEN_ROOM = 1.6f
    private const val HYPHEN_WIDTH = 0.6f
    private const val HYPHEN_THICKNESS = 0.12f
    private const val WORDS_SIZE = 1.7f
    private const val DIRECTION_GAP = 0.6f
    private const val DIRECTION_LINE = 2.4f
    private const val ABOVE_CLEARANCE = 1.2f
    private const val BELOW_CLEARANCE = 2.2f
    private const val DYNAMIC_KERN = 0.1f
    private const val NATURAL_ADVANCE = 0.8f
    private const val TIE_OFFSET = 0.6f
    private const val BRACE_ROOM = 1.6f
    private const val NAME_CHAR_WIDTH = 0.85f
    private const val MAX_NAME_INDENT = 12f
    private const val NAME_SIZE = 1.7f
    private const val TITLE_SIZE = 3.2f
    private const val COMPOSER_SIZE = 1.7f
    private const val TEMPO_SIZE = 1.5f
    private const val MEASURE_NUMBER_SIZE = 1.3f
    private const val CLEF_LEFT = 0.6f
    private const val CHANGE_CLEF_SCALE = 0.8f
    private const val MEASURE_LEFT_PAD = 1.2f
    private const val MIN_NOTE_GAP = 0.5f
    private const val REST_MEASURE_WIDTH = 6f
    private const val DOT_GAP = 0.35f
    private const val DOT_ADVANCE = 0.5f
    private const val ACCIDENTAL_GAP = 0.15f
    private const val ACCIDENTAL_CLEARANCE = 2.5f
    private const val LAST_SYSTEM_FILL = 0.75f
    private const val MIN_STRETCH = 0.5f
    private const val STAFF_GAP_IN_PART = 5f
    private const val STAFF_GAP_BETWEEN_PARTS = 6f
    private const val STAFF_CLEARANCE = 1.5f
    private const val SYSTEM_TOP_PAD = 1.5f
    private const val SYSTEM_BOTTOM_PAD = 2.5f
    private const val MAX_BEAM_SLOPE = 0.15f
    private const val HOOK_LENGTH = 1.1f
    private const val TUPLET_BRACKET = 0.16f
}
