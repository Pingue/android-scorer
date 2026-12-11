package uk.co.mfrost.scorer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import uk.co.mfrost.scorer.core.layout.Block
import uk.co.mfrost.scorer.core.layout.LayoutEngine
import uk.co.mfrost.scorer.core.layout.LayoutOptions
import uk.co.mfrost.scorer.core.layout.SystemLayout
import uk.co.mfrost.scorer.core.midi.PlaybackTimeline
import uk.co.mfrost.scorer.render.ScoreRenderer

/** Staff-space size at zoom 1.0. */
private const val BASE_SPACE_DP = 7f

const val MIN_ZOOM = 0.5f
const val MAX_ZOOM = 4f

/**
 * The score as a vertically scrolling column of systems that wrap to the
 * screen width. Each system is its own lazy item, so long scores only draw
 * what's on screen. Taps are hit-tested in layout (staff-space) coordinates
 * and handed to [EditorState.onTap].
 *
 * Pinch to zoom: while fingers are down the rendered music is just scaled
 * (cheap), and the score is re-laid out at the new size when they lift, then
 * scrolled back to the system that was at the top.
 */
@Composable
fun ScoreView(
    editor: EditorState,
    cue: PlaybackTimeline.Cue?,
    zoom: Float,
    onZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val renderer = remember { ScoreRenderer(context) }
    val space = with(LocalDensity.current) { (BASE_SPACE_DP * zoom).dp.toPx() }
    val ink = MaterialTheme.colorScheme.onSurface
    val highlight = MaterialTheme.colorScheme.primary
    val overlay = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)

    var pinch by remember { mutableFloatStateOf(1f) }
    var pivot by remember { mutableStateOf(Offset.Zero) }
    var topMeasure by remember { mutableStateOf<Int?>(null) }
    val listState = rememberLazyListState()
    val currentZoom by rememberUpdatedState(zoom)
    val currentOnZoom by rememberUpdatedState(onZoom)

    BoxWithConstraints(
        modifier
            .clipToBounds()
            .pointerInput(Unit) {
                detectPinch(
                    onPinch = { change, centroid ->
                        pivot = centroid
                        pinch = (pinch * change).coerceIn(MIN_ZOOM / currentZoom, MAX_ZOOM / currentZoom)
                    },
                    onEnd = {
                        val newZoom = (currentZoom * pinch).coerceIn(MIN_ZOOM, MAX_ZOOM)
                        pinch = 1f
                        if (newZoom != currentZoom) currentOnZoom(newZoom)
                    },
                )
            },
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val score = editor.score
        val layout = remember(score, widthPx, space) { LayoutEngine.layout(score, LayoutOptions(widthPx / space)) }

        // Track the measure at the top of the screen, and bring it back into view
        // after a zoom re-flows the systems (topMeasure still holds the old one then).
        val currentLayout by rememberUpdatedState(layout)
        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
                topMeasure = currentLayout.systems.getOrNull(index - 1)?.firstMeasure
            }
        }
        LaunchedEffect(zoom) {
            val m = topMeasure ?: return@LaunchedEffect
            val system = layout.systemOf(m)
            if (system >= 0) listState.scrollToItem(system + 1)
        }

        // Keep the playing system on screen.
        LaunchedEffect(cue?.measureIndex) {
            val measure = cue?.measureIndex ?: return@LaunchedEffect
            val system = layout.systemOf(measure)
            if (system < 0) return@LaunchedEffect
            val item = system + 1 // the header is item 0
            val visible = listState.layoutInfo.visibleItemsInfo.map { it.index }
            if (item !in visible.dropLast(1)) listState.animateScrollToItem(item)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.graphicsLayer {
                scaleX = pinch
                scaleY = pinch
                transformOrigin = TransformOrigin(
                    if (size.width > 0f) pivot.x / size.width else 0.5f,
                    if (size.height > 0f) pivot.y / size.height else 0.5f,
                )
            },
        ) {
            item(key = "header") { HeaderBlock(layout.header, renderer, space, ink.toArgb()) }
            itemsIndexed(layout.systems) { _, system ->
                val height = with(LocalDensity.current) { (system.height * space).toDp() }
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .height(height)
                        .pointerInput(system, space) {
                            detectTapGestures { o -> editor.onTap(system.hitTest(o.x / space, o.y / space)) }
                        },
                ) {
                    drawOverlays(system, editor, cue, space, overlay)
                    drawIntoCanvas {
                        renderer.draw(it.nativeCanvas, system.prims, space, ink.toArgb(), highlight.toArgb(), editor::isSelected)
                    }
                }
            }
            item(key = "footer") { Spacer(Modifier.height(160.dp)) }
        }
    }
}

/**
 * Two-finger pinch, seen before the list scrolls (Initial pass) and consumed,
 * so pinching never scrolls or taps; one finger is left alone for scrolling.
 */
private suspend fun PointerInputScope.detectPinch(onPinch: (Float, Offset) -> Unit, onEnd: () -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                pinching = true
                val change = event.calculateZoom()
                if (change != 1f) onPinch(change, event.calculateCentroid(useCurrent = true))
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (pinching) onEnd()
    }
}

@Composable
private fun HeaderBlock(block: Block, renderer: ScoreRenderer, space: Float, ink: Int) {
    val height = with(LocalDensity.current) { (block.height * space).toDp() }
    Canvas(Modifier.fillMaxWidth().height(height)) {
        drawIntoCanvas { renderer.draw(it.nativeCanvas, block.prims, space, ink, ink) { false } }
    }
}

/** The note-input caret and the playback position, drawn under the music. */
private fun DrawScope.drawOverlays(
    system: SystemLayout,
    editor: EditorState,
    cue: PlaybackTimeline.Cue?,
    space: Float,
    color: androidx.compose.ui.graphics.Color,
) {
    val cursor = editor.cursor
    if (editor.inputMode && cursor != null) {
        val slot = system.measures.firstOrNull { it.index == cursor.measure }
        val staff = system.staves.firstOrNull { it.part == cursor.part && it.staff == cursor.staff }
        if (slot != null && staff != null) {
            val x = slot.xOf(cursor.onset)
            drawRect(color, Offset((x - 0.4f) * space, (staff.top - 1f) * space), Size(2f * space, 6f * space))
        }
    }
    if (cue != null) {
        val slot = system.measures.firstOrNull { it.index == cue.measureIndex } ?: return
        val top = system.staves.first().top - 1f
        val bottom = system.staves.last().top + 5f
        val x = slot.xOf(cue.onset)
        drawRect(color, Offset((x - 0.4f) * space, top * space), Size(2f * space, (bottom - top) * space))
    }
}
