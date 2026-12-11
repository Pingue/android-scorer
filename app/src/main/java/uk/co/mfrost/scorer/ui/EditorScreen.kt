package uk.co.mfrost.scorer.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import uk.co.mfrost.scorer.R
import uk.co.mfrost.scorer.core.edit.Edits
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.DurationType
import java.io.File

private val MusicFont = FontFamily(Font(R.font.bravura))

private enum class EditorDialog { PROPERTIES, TEMPO, KEY, TIME, CLEF, ADD_MEASURES }

private val CLEF_CHOICES = listOf(
    "Treble" to Clef.TREBLE,
    "Treble 8vb" to Clef.TREBLE_8VB,
    "Bass" to Clef.BASS,
    "Alto" to Clef.ALTO,
    "Tenor" to Clef.TENOR,
    "Percussion" to Clef.PERCUSSION,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: AppViewModel, editor: EditorState) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<EditorDialog?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val snackbar = remember { SnackbarHostState() }
    val score = editor.score
    val name = score.title.ifBlank { vm.entries.firstOrNull { it.id == editor.id }?.title ?: "Untitled score" }
    val fileBase = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "score" }

    LaunchedEffect(editor.message) {
        editor.message?.let {
            snackbar.showSnackbar(it)
            editor.message = null
        }
    }
    LaunchedEffect(vm.statusMessage) {
        vm.statusMessage?.let {
            snackbar.showSnackbar(it)
            vm.statusMessage = null
        }
    }

    val exportXml = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.MUSICXML.mimeType)) { uri ->
        if (uri != null) vm.exportTo(uri, ExportFormat.MUSICXML)
    }
    val exportMidi = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.MIDI.mimeType)) { uri ->
        if (uri != null) vm.exportTo(uri, ExportFormat.MIDI)
    }
    val exportPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.PDF.mimeType)) { uri ->
        if (uri != null) vm.exportTo(uri, ExportFormat.PDF)
    }
    val share: (ExportFormat) -> Unit = { format ->
        vm.exportBytes(format)?.let { bytes ->
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, "$fileBase.${format.extension}").apply { writeBytes(bytes) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, "Share score"))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { vm.close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = editor::undo, enabled = editor.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                    IconButton(onClick = editor::redo, enabled = editor.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                    IconButton(onClick = vm::togglePlayback) {
                        if (vm.playing) Icon(Icons.Filled.Stop, "Stop") else Icon(Icons.Filled.PlayArrow, "Play")
                    }
                    IconToggleButton(checked = editor.inputMode, onCheckedChange = {
                        editor.inputMode = it
                        if (!it) editor.chordMode = false
                    }) {
                        Icon(
                            Icons.Filled.Edit,
                            "Note input",
                            tint = if (editor.inputMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            val items: List<Pair<String, () -> Unit>?> = listOf(
                                "Zoom in" to { zoom = (zoom * 1.2f).coerceAtMost(MAX_ZOOM) },
                                "Zoom out" to { zoom = (zoom / 1.2f).coerceAtLeast(MIN_ZOOM) },
                                null,
                                "Title & composer…" to { dialog = EditorDialog.PROPERTIES },
                                "Tempo…" to { dialog = EditorDialog.TEMPO },
                                "Key signature…" to { dialog = EditorDialog.KEY },
                                "Time signature…" to { dialog = EditorDialog.TIME },
                                "Clef…" to { dialog = EditorDialog.CLEF },
                                null,
                                "Add measures at end…" to { dialog = EditorDialog.ADD_MEASURES },
                                "Insert measure before" to { editor.insertMeasureBefore() },
                                "Delete measure" to { editor.deleteMeasure() },
                                null,
                                "Export MusicXML…" to { exportXml.launch("$fileBase.musicxml") },
                                "Export PDF…" to { exportPdf.launch("$fileBase.pdf") },
                                "Export MIDI…" to { exportMidi.launch("$fileBase.mid") },
                                "Share MusicXML" to { share(ExportFormat.MUSICXML) },
                                "Share PDF" to { share(ExportFormat.PDF) },
                            )
                            for (entry in items) {
                                if (entry == null) {
                                    HorizontalDivider()
                                } else {
                                    DropdownMenuItem(text = { Text(entry.first) }, onClick = {
                                        menu = false
                                        entry.second()
                                    })
                                }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = { Palette(editor) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        ScoreView(editor, vm.playbackCue, zoom, { zoom = it }, Modifier.fillMaxSize().padding(padding))
    }

    val measure = editor.currentMeasure
    when (dialog) {
        EditorDialog.PROPERTIES -> PropertiesDialog(
            title = score.title,
            composer = score.composer,
            onDismiss = { dialog = null },
            onConfirm = { t, c ->
                dialog = null
                editor.update(score.copy(title = t, composer = c))
            },
        )
        EditorDialog.TEMPO -> TextInputDialog(
            title = "Tempo from measure ${measure + 1}",
            label = "Quarter notes per minute",
            initial = score.tempoAt(measure).toInt().toString(),
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                it.toDoubleOrNull()?.takeIf { bpm -> bpm in 20.0..400.0 }?.let { bpm ->
                    editor.update(Edits.setTempo(score, measure, bpm))
                } ?: run { editor.message = "Enter a tempo between 20 and 400" }
            },
        )
        EditorDialog.KEY -> ChoiceDialog("Key signature from measure ${measure + 1}", KEY_CHOICES, { it.label() }, { dialog = null }) {
            dialog = null
            editor.update(Edits.setKey(score, measure, it))
        }
        EditorDialog.TIME -> ChoiceDialog("Time signature from measure ${measure + 1}", TIME_CHOICES, { it.label() }, { dialog = null }) {
            dialog = null
            editor.update(Edits.setTime(score, measure, it))
        }
        EditorDialog.CLEF -> {
            val part = editor.selection?.part ?: editor.cursor?.part ?: 0
            val staff = editor.selection?.staff ?: editor.cursor?.staff ?: 1
            ChoiceDialog("Clef from measure ${measure + 1}", CLEF_CHOICES, { it.first }, { dialog = null }) {
                dialog = null
                editor.update(Edits.setClef(score, part, staff, measure, it.second))
            }
        }
        EditorDialog.ADD_MEASURES -> TextInputDialog(
            title = "Add measures",
            label = "How many",
            initial = "4",
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                it.toIntOrNull()?.takeIf { n -> n in 1..500 }?.let(editor::appendMeasures)
            },
        )
        null -> Unit
    }
}

/**
 * The note palette. In note-input mode it sets what the next tap enters;
 * otherwise it changes the selected note.
 */
@Composable
private fun Palette(editor: EditorState) {
    val durations = listOf(
        DurationType.WHOLE to "",
        DurationType.HALF to "",
        DurationType.QUARTER to "",
        DurationType.EIGHTH to "",
        DurationType.SIXTEENTH to "",
        DurationType.THIRTY_SECOND to "",
    )
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((type, glyph) in durations) {
                    PaletteButton(glyph, "${type.musicXml} note", editor.durationType == type, music = true) { editor.chooseDuration(type) }
                }
                PaletteButton("", "Dot", editor.dotted, music = true) { editor.toggleDot() }
                PaletteButton("", "Triplet", editor.triplet, music = true) { editor.toggleTriplet() }
                PaletteButton("", "Rest", false, music = true) { editor.rest() }
                PaletteButton("", "Flat", editor.accidental == -1, music = true) { editor.chooseAccidental(-1) }
                PaletteButton("", "Natural", editor.accidental == 0, music = true) { editor.chooseAccidental(0) }
                PaletteButton("", "Sharp", editor.accidental == 1, music = true) { editor.chooseAccidental(1) }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PaletteButton("Tie", "Tie", false) { editor.toggleTie() }
                PaletteButton("+ Chord note", "Add notes to a chord", editor.chordMode) { editor.toggleChordMode() }
                PaletteButton("Voice 1", "Write in voice 1", editor.voice == 1) { editor.chooseVoice(1) }
                PaletteButton("Voice 2", "Write in voice 2", editor.voice == 2) { editor.chooseVoice(2) }
                PaletteIcon(Icons.Filled.KeyboardArrowUp, "Up a step") { editor.move(1) }
                PaletteIcon(Icons.Filled.KeyboardArrowDown, "Down a step") { editor.move(-1) }
                PaletteButton("+½", "Up a semitone", false) { editor.move(1, chromatic = true) }
                PaletteButton("−½", "Down a semitone", false) { editor.move(-1, chromatic = true) }
                PaletteIcon(Icons.Filled.Delete, "Delete") { editor.delete() }
            }
        }
    }
}

@Composable
private fun PaletteButton(text: String, description: String, selected: Boolean, music: Boolean = false, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .clickable(onClickLabel = description, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.defaultMinSize(44.dp, 44.dp).padding(horizontal = 6.dp)) {
            if (music) {
                Text(text, fontFamily = MusicFont, fontSize = 24.sp, lineHeight = 24.sp, modifier = Modifier.padding(top = 10.dp))
            } else {
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun PaletteIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, description) }
}

@Composable
private fun PropertiesDialog(title: String, composer: String, onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var t by remember { mutableStateOf(title) }
    var c by remember { mutableStateOf(composer) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Score details") },
        text = {
            Column {
                OutlinedTextField(t, { t = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(c, { c = it }, label = { Text("Composer") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(t.trim(), c.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<T>, label: (T) -> String, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn {
                items(options) { option ->
                    Text(
                        label(option),
                        modifier = Modifier.fillMaxWidth().clickable { onPick(option) }.padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
