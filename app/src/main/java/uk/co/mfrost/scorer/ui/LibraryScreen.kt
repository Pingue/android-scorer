package uk.co.mfrost.scorer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uk.co.mfrost.scorer.core.library.ScoreEntry
import uk.co.mfrost.scorer.ui.theme.ThemeDialog
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(vm: AppViewModel, onImport: () -> Unit, onSignIn: () -> Unit) {
    var showNew by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showFolder by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showTheme by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<ScoreEntry?>(null) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(vm.statusMessage) {
        vm.statusMessage?.let {
            snackbar.showSnackbar(it)
            vm.statusMessage = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Scores") },
                actions = {
                    IconButton(onClick = onImport) { Icon(Icons.Filled.FileOpen, "Import MusicXML") }
                    if (vm.syncing) {
                        Box(Modifier.padding(12.dp)) { CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) }
                    } else {
                        IconButton(onClick = { if (vm.signedInEmail == null) onSignIn() else vm.sync() }) {
                            Icon(Icons.Filled.CloudSync, "Sync with Google Drive")
                        }
                    }
                    IconButton(onClick = { showMenu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        val email = vm.signedInEmail
                        if (email == null) {
                            DropdownMenuItem(text = { Text("Sign in to Google Drive") }, onClick = {
                                showMenu = false
                                onSignIn()
                            })
                        } else {
                            DropdownMenuItem(text = { Text("Sign out ($email)") }, onClick = {
                                showMenu = false
                                vm.signOut()
                            })
                            DropdownMenuItem(text = { Text("Google Drive sync folder") }, onClick = {
                                showMenu = false
                                showFolder = true
                            })
                        }
                        DropdownMenuItem(text = { Text("Sync log") }, onClick = {
                            showMenu = false
                            showLog = true
                        })
                        DropdownMenuItem(text = { Text("Theme") }, onClick = {
                            showMenu = false
                            showTheme = true
                        })
                        DropdownMenuItem(text = { Text("About") }, onClick = {
                            showMenu = false
                            showAbout = true
                        })
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showNew = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("New score") },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (vm.entries.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No scores yet", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Create a new score, or import a MusicXML (.musicxml, .xml, .mxl) file.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 260.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(vm.entries, key = { it.id }) { entry ->
                    ScoreCard(
                        entry = entry,
                        onOpen = { vm.open(entry.id) },
                        onDuplicate = { vm.duplicate(entry.id) },
                        onDelete = { confirmDelete = entry },
                    )
                }
            }
        }
    }

    if (showNew) {
        NewScoreDialog(
            onDismiss = { showNew = false },
            onCreate = { title, composer, instruments, key, time, tempo, measures ->
                showNew = false
                vm.create(title, composer, instruments, key, time, tempo, measures)
            },
        )
    }
    confirmDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete \"${entry.title}\"?") },
            text = { Text("It is also removed from Google Drive at the next sync.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(entry.id)
                    confirmDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
    if (showFolder) {
        TextInputDialog(
            title = "Google Drive sync folder",
            label = "Folder path, e.g. Music/Scores",
            initial = vm.drive.syncFolderPath(),
            onDismiss = { showFolder = false },
            onConfirm = {
                showFolder = false
                vm.setSyncFolderPath(it)
            },
        )
    }
    if (showLog) {
        AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text("Sync log") },
            text = {
                SelectionContainer {
                    Text(
                        vm.drive.logText().ifEmpty { "Nothing logged yet." },
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showLog = false }) { Text("Close") } },
            dismissButton = {
                TextButton(onClick = {
                    vm.drive.clearLog()
                    showLog = false
                }) { Text("Clear") }
            },
        )
    }
    if (showAbout) AboutDialog(onDismiss = { showAbout = false })
    if (showTheme) {
        ThemeDialog(current = vm.themeMode, onDismiss = { showTheme = false }) {
            vm.selectTheme(it)
            showTheme = false
        }
    }
}

@Composable
private fun ScoreCard(entry: ScoreEntry, onOpen: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 48.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (entry.composer.isNotBlank()) {
                    Text(entry.composer, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.updatedAt)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Box(Modifier.align(Alignment.TopEnd)) {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Score options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = {
                        menu = false
                        onDuplicate()
                    })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = {
                        menu = false
                        onDelete()
                    })
                }
            }
        }
    }
}

/** A one-field text prompt used for titles, folder paths and similar. */
@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = value, onValueChange = { value = it }, label = { Text(label) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onConfirm(value) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scorer $version") },
        text = {
            Text(
                "Music notation for Android, using MusicXML.\n\n" +
                    "Music symbols use the Bravura font © Steinberg Media Technologies GmbH, " +
                    "licensed under the SIL Open Font License 1.1.",
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
