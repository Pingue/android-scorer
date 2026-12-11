package uk.co.mfrost.scorer.core.musicxml

import org.w3c.dom.Element
import org.xml.sax.InputSource
import uk.co.mfrost.scorer.core.model.Attributes
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.BeamMark
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.ClefSign
import uk.co.mfrost.scorer.core.model.Direction
import uk.co.mfrost.scorer.core.model.DirectionContent
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Event
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.Grouping
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.Lyric
import uk.co.mfrost.scorer.core.model.Measure
import uk.co.mfrost.scorer.core.model.Note
import uk.co.mfrost.scorer.core.model.NoteDuration
import uk.co.mfrost.scorer.core.model.Part
import uk.co.mfrost.scorer.core.model.Pitch
import uk.co.mfrost.scorer.core.model.Placement
import uk.co.mfrost.scorer.core.model.Rest
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.StemDirection
import uk.co.mfrost.scorer.core.model.Step
import uk.co.mfrost.scorer.core.model.Syllabic
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.TimeSymbol
import uk.co.mfrost.scorer.core.model.Tuplet
import uk.co.mfrost.scorer.core.model.Voice
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.roundToInt

class MusicXmlException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads MusicXML (`score-partwise`, plain `.musicxml`/`.xml` or compressed
 * `.mxl`) into a [Score].
 *
 * Only what the model represents survives: notes, rests, chords, voices,
 * ties, dots, tuplets, beams, stem directions, lyrics, dynamics, text
 * directions, clefs, key/time signatures, tempo and final/double barlines.
 * Grace notes, articulations, slurs and layout positions are skipped.
 */
object MusicXmlReader {

    fun read(bytes: ByteArray): Score {
        val xml = if (isZip(bytes)) extractFromMxl(bytes) else bytes
        val root = parse(xml)
        return when (root.tagName) {
            "score-partwise" -> readPartwise(root)
            "score-timewise" -> throw MusicXmlException("Timewise MusicXML isn't supported yet; please export as partwise")
            else -> throw MusicXmlException("Not a MusicXML score (root element <${root.tagName}>)")
        }
    }

    private fun isZip(bytes: ByteArray) = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()

    private fun extractFromMxl(bytes: ByteArray): ByteArray {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
            }
        }
        val rootPath = entries["META-INF/container.xml"]?.let { container ->
            runCatching {
                val root = parse(container)
                root.getElementsByTagName("rootfile").let { list ->
                    (0 until list.length).map { list.item(it) as Element }
                        .firstOrNull { it.getAttribute("media-type").let { t -> t.isEmpty() || t.contains("musicxml") } }
                        ?.getAttribute("full-path")
                }
            }.getOrNull()
        }
        val data = rootPath?.let { entries[it] }
            ?: entries.entries.firstOrNull { (name, _) ->
                !name.startsWith("META-INF") && (name.endsWith(".xml") || name.endsWith(".musicxml"))
            }?.value
        return data ?: throw MusicXmlException("Compressed MusicXML file contains no score")
    }

    private fun parse(bytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            isExpandEntityReferences = false
            // MusicXML files declare an external DTD; never fetch it (it's slow,
            // fails offline, and is an XXE vector). Not every platform parser
            // supports this feature, hence runCatching; the resolver below is the
            // backstop that works everywhere.
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        builder.setErrorHandler(null)
        return try {
            builder.parse(ByteArrayInputStream(bytes)).documentElement
        } catch (e: Exception) {
            throw MusicXmlException("Couldn't parse XML: ${e.message}", e)
        }
    }

    private fun readPartwise(root: Element): Score {
        val title = root.child("work")?.childText("work-title")
            ?: root.childText("movement-title")
            ?: ""
        val composer = root.child("identification")?.children("creator")
            ?.firstOrNull { it.getAttribute("type") == "composer" }?.text() ?: ""

        val partInfo = root.child("part-list")?.children("score-part").orEmpty().associate { sp ->
            val program = sp.child("midi-instrument")?.childText("midi-program")?.toIntOrNull()
            sp.getAttribute("id") to PartInfo(
                name = sp.childText("part-name") ?: "",
                abbreviation = sp.childText("part-abbreviation") ?: "",
                program = ((program ?: 1) - 1).coerceIn(0, 127),
            )
        }

        val parts = root.children("part").map { readPart(it, partInfo[it.getAttribute("id")]) }
        if (parts.isEmpty()) throw MusicXmlException("Score has no parts")
        return Score(title = title.trim(), composer = composer.trim(), parts = equalizeMeasureCounts(parts))
    }

    private data class PartInfo(val name: String, val abbreviation: String, val program: Int)

    /** Parts must all have the same number of measures; pad short ones with rests. */
    private fun equalizeMeasureCounts(parts: List<Part>): List<Part> {
        val count = parts.maxOf { it.measures.size }
        return parts.map { part ->
            if (part.measures.size == count) part
            else part.copy(
                measures = part.measures + (part.measures.size until count).map { i ->
                    val ctx = part.contextAt(part.measures.lastIndex)
                    Measure(
                        number = "${i + 1}",
                        voices = (1..part.staves).map { s ->
                            Voice(part.defaultVoice(s), s, listOf(measureRest(ctx.time)))
                        },
                    )
                },
            )
        }
    }

    private fun readPart(el: Element, info: PartInfo?): Part {
        var divisions = 1
        var staves = 1
        var transpose = 0
        var time = TimeSignature(4, 4)
        val measures = mutableListOf<Measure>()
        // A part that beams anything by hand beams everything by hand: its
        // unbeamed eighths are meant to have flags.
        val handBeamed = el.getElementsByTagName("beam").length > 0

        for (m in el.children("measure")) {
            var attributes: Attributes? = null
            var tempo: Double? = null
            var barline = Barline.REGULAR
            var pos = 0 // in divisions
            // (staff, voice) -> placed events
            val voiceEvents = LinkedHashMap<Pair<Int, Int>, MutableList<Placed>>()
            var lastEvent: Placed? = null
            val directions = mutableListOf<Direction>()

            for (child in m.childElements()) {
                when (child.tagName) {
                    "attributes" -> {
                        child.childText("divisions")?.toIntOrNull()?.let { if (it > 0) divisions = it }
                        child.childText("staves")?.toIntOrNull()?.let { staves = it.coerceIn(1, 4) }
                        child.child("transpose")?.childText("chromatic")?.toIntOrNull()?.let { transpose = it }
                        val parsed = readAttributes(child)
                        parsed.time?.let { time = it }
                        if (!parsed.isEmpty) attributes = (attributes ?: Attributes()).merge(parsed)
                    }

                    "note" -> {
                        if (child.child("grace") != null) continue
                        val isChord = child.child("chord") != null
                        val divs = child.childText("duration")?.toIntOrNull() ?: 0
                        val staff = child.childText("staff")?.toIntOrNull() ?: 1
                        val voice = child.childText("voice")?.trim()?.toIntOrNull() ?: 1
                        val pitch = readPitch(child)
                        val tieStart = child.children("tie").any { it.getAttribute("type") == "start" } ||
                            child.child("notations")?.children("tied")?.any { it.getAttribute("type") == "start" } == true

                        val lyrics = readLyrics(child)

                        if (isChord && pitch != null && lastEvent?.event is Chord) {
                            val prev = lastEvent!!
                            val chord = prev.event as Chord
                            prev.event = chord.copy(
                                notes = chord.notes + Note(pitch, tieStart),
                                lyrics = chord.lyrics.ifEmpty { lyrics },
                            )
                            continue
                        }

                        val start = pos
                        pos += divs
                        val length = Fraction.of(divs, divisions * 4)
                        val duration = readDuration(child, length)
                        val event: Event = if (pitch == null) {
                            val rest = child.child("rest")
                            val isMeasureRest = rest?.getAttribute("measure") == "yes" ||
                                (child.child("type") == null && length == time.measureLength)
                            val hidden = child.getAttribute("print-object") == "no"
                            if (isMeasureRest) measureRest(time).copy(hidden = hidden)
                            else Rest(duration ?: NoteDuration.decomposeAllowingTriplets(length)?.first() ?: NoteDuration.QUARTER, hidden = hidden)
                        } else {
                            val d = duration ?: NoteDuration.decomposeAllowingTriplets(length)?.first() ?: NoteDuration.QUARTER
                            Chord(
                                notes = listOf(Note(pitch, tieStart)),
                                duration = d,
                                lyrics = lyrics,
                                beam = readBeam(child) ?: if (handBeamed && d.type.flags > 0) BeamMark.NONE else null,
                                stem = when (child.childText("stem")) {
                                    "up" -> StemDirection.UP
                                    "down" -> StemDirection.DOWN
                                    else -> null
                                },
                            )
                        }
                        val placed = Placed(Fraction.of(start, divisions * 4), event)
                        voiceEvents.getOrPut(staff to voice) { mutableListOf() } += placed
                        lastEvent = placed
                    }

                    "backup" -> pos -= child.childText("duration")?.toIntOrNull() ?: 0
                    "forward" -> pos += child.childText("duration")?.toIntOrNull() ?: 0
                    "direction" -> {
                        child.child("sound")?.tempo()?.let { tempo = tempo ?: it }
                        directions += readDirection(child, Fraction.of(pos, divisions * 4), divisions, staves)
                    }
                    "sound" -> child.tempo()?.let { tempo = tempo ?: it }
                    "barline" -> when (child.childText("bar-style")) {
                        "light-heavy" -> barline = Barline.FINAL
                        "light-light" -> barline = Barline.DOUBLE
                    }
                }
                if (pos < 0) pos = 0
            }

            val voices = voiceEvents
                .map { (key, events) -> Grouping.withoutRedundantBeams(buildVoice(key.second, key.first.coerceIn(1, staves), events), time) }
                .sortedWith(compareBy({ it.staff }, { it.number }))
                .toMutableList()
            for (s in 1..staves) {
                if (voices.none { it.staff == s }) voices += Voice((s - 1) * 4 + 1, s, listOf(measureRest(time)))
            }
            voices.sortWith(compareBy({ it.staff }, { it.number }))

            measures += Measure(
                number = m.getAttribute("number").ifEmpty { "${measures.size + 1}" },
                attributes = attributes,
                voices = voices,
                tempo = tempo,
                barline = barline,
                implicit = m.getAttribute("implicit") == "yes",
                directions = directions.sortedBy { it.offset },
            )
        }

        return Part(
            id = el.getAttribute("id"),
            name = info?.name ?: el.getAttribute("id"),
            abbreviation = info?.abbreviation ?: "",
            staves = staves,
            midiProgram = info?.program ?: 0,
            transposeChromatic = transpose,
            measures = measures,
        )
    }

    private class Placed(val start: Fraction, var event: Event)

    /**
     * Lays placed events end to end, filling gaps with hidden rests (from
     * `<forward>` or voices that start late) and dropping anything that would
     * overlap what's already there.
     */
    private fun buildVoice(number: Int, staff: Int, placed: List<Placed>): Voice {
        val out = mutableListOf<Event>()
        var t = Fraction.ZERO
        for (p in placed.sortedBy { it.start }) {
            val gap = p.start - t
            if (gap > EPSILON) {
                NoteDuration.decomposeAllowingTriplets(gap)?.forEach { out += Rest(it, hidden = true) }
                t = p.start
            } else if (gap < -EPSILON) {
                continue
            }
            out += p.event
            t += p.event.length
        }
        return Voice(number, staff, out)
    }

    private fun readBeam(note: Element): BeamMark? =
        when (note.children("beam").firstOrNull { it.getAttribute("number").ifEmpty { "1" } == "1" }?.text()) {
            "begin" -> BeamMark.BEGIN
            "continue" -> BeamMark.CONTINUE
            "end" -> BeamMark.END
            else -> null
        }

    private fun readLyrics(note: Element): List<Lyric> =
        note.children("lyric").mapIndexedNotNull { i, l ->
            val texts = l.children("text").map { it.textContent }
            if (texts.isEmpty() || l.getAttribute("print-object") == "no") return@mapIndexedNotNull null
            Lyric(
                text = texts.joinToString("‿"),
                syllabic = Syllabic.parse(l.childText("syllabic")),
                number = l.getAttribute("number").toIntOrNull() ?: (i + 1),
                extend = l.child("extend")?.getAttribute("type")?.let { it.isEmpty() || it == "start" } ?: false,
            )
        }

    /**
     * Dynamics and words from a `<direction>` at [at] in the measure. Other
     * direction types (wedges, pedal marks, metronome marks) are skipped.
     */
    private fun readDirection(el: Element, at: Fraction, divisions: Int, staves: Int): List<Direction> {
        val offset = el.childText("offset")?.toIntOrNull()?.let { Fraction.of(it, divisions * 4) } ?: Fraction.ZERO
        val start = (at + offset).let { if (it.isPositive) it else Fraction.ZERO }
        val staff = (el.childText("staff")?.toIntOrNull() ?: 1).coerceIn(1, staves)
        val placement = when (el.getAttribute("placement")) {
            "above" -> Placement.ABOVE
            "below" -> Placement.BELOW
            else -> null
        }
        val out = mutableListOf<Direction>()
        for (type in el.children("direction-type")) {
            for (d in type.children("dynamics")) {
                val marking = d.childElements().joinToString("") { m ->
                    if (m.tagName == "other-dynamics") m.text() else m.tagName
                }
                if (marking.isNotEmpty()) {
                    out += Direction(start, staff, placement ?: Placement.BELOW, DirectionContent.Dynamic(marking))
                }
            }
            val words = type.children("words").filter { it.text().isNotEmpty() }
            if (words.isNotEmpty()) {
                val first = words.first()
                out += Direction(
                    start,
                    staff,
                    placement ?: Placement.ABOVE,
                    DirectionContent.Words(
                        text = words.joinToString("") { it.textContent }.trim(),
                        bold = first.getAttribute("font-weight") == "bold",
                        italic = first.getAttribute("font-style") == "italic",
                    ),
                )
            }
        }
        return out
    }

    private fun measureRest(time: TimeSignature) =
        Rest(NoteDuration(DurationType.WHOLE), measureLength = time.measureLength)

    private fun readDuration(note: Element, actualLength: Fraction): NoteDuration? {
        val type = note.childText("type")?.let { DurationType.parse(it) } ?: return null
        val dots = note.children("dot").size
        val tm = note.child("time-modification")
        val tuplet = tm?.let {
            val actual = it.childText("actual-notes")?.toIntOrNull()
            val normal = it.childText("normal-notes")?.toIntOrNull()
            if (actual != null && normal != null && actual > 0 && normal > 0) Tuplet(actual, normal) else null
        }
        val d = NoteDuration(type, dots, tuplet)
        // A malformed <type> that disagrees wildly with <duration> loses to the duration.
        if (actualLength.isPositive && abs(d.length.toDouble() - actualLength.toDouble()) > actualLength.toDouble() * 0.5) {
            return NoteDuration.decomposeAllowingTriplets(actualLength)?.singleOrNull() ?: d
        }
        return d
    }

    private fun readPitch(note: Element): Pitch? {
        note.child("pitch")?.let { p ->
            val step = p.childText("step")?.let { Step.parse(it) } ?: return null
            val alter = p.childText("alter")?.toDoubleOrNull()?.roundToInt() ?: 0
            val octave = p.childText("octave")?.toIntOrNull() ?: return null
            return Pitch(step, alter, octave)
        }
        note.child("unpitched")?.let { p ->
            val step = p.childText("display-step")?.let { Step.parse(it) } ?: return null
            val octave = p.childText("display-octave")?.toIntOrNull() ?: return null
            return Pitch(step, 0, octave)
        }
        return null
    }

    private fun readAttributes(el: Element): Attributes {
        val key = el.child("key")?.let { k ->
            k.childText("fifths")?.toIntOrNull()?.let { KeySignature(it.coerceIn(-7, 7), k.childText("mode") == "minor") }
        }
        val time = el.child("time")?.let { t ->
            val beats = t.childText("beats")?.split("+")?.sumOf { it.trim().toIntOrNull() ?: 0 }
            val beatType = t.childText("beat-type")?.toIntOrNull()
            if (beats != null && beats > 0 && beatType != null && beatType > 0) {
                val symbol = when (t.getAttribute("symbol")) {
                    "common" -> TimeSymbol.COMMON
                    "cut" -> TimeSymbol.CUT
                    else -> TimeSymbol.NORMAL
                }
                TimeSignature(beats, beatType, symbol)
            } else {
                null
            }
        }
        val clefs = el.children("clef").mapNotNull { c ->
            val staff = c.getAttribute("number").toIntOrNull() ?: 1
            val sign = when (c.childText("sign")) {
                "G" -> ClefSign.G
                "F" -> ClefSign.F
                "C" -> ClefSign.C
                "percussion" -> ClefSign.PERCUSSION
                else -> return@mapNotNull null
            }
            val defaultLine = when (sign) {
                ClefSign.G -> 2
                ClefSign.F -> 4
                else -> 3
            }
            val line = c.childText("line")?.toIntOrNull() ?: defaultLine
            staff to Clef(sign, line, c.childText("clef-octave-change")?.toIntOrNull() ?: 0)
        }.toMap()
        return Attributes(key, time, clefs)
    }

    private fun Element.tempo(): Double? = getAttribute("tempo").toDoubleOrNull()?.takeIf { it > 0 }

    private val EPSILON = Fraction.of(1, 1024)
}

internal fun Element.childElements(): List<Element> {
    val nodes = childNodes
    return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
}

internal fun Element.children(name: String): List<Element> = childElements().filter { it.tagName == name }

internal fun Element.child(name: String): Element? = childElements().firstOrNull { it.tagName == name }

internal fun Element.text(): String = textContent.trim()

internal fun Element.childText(name: String): String? = child(name)?.text()
