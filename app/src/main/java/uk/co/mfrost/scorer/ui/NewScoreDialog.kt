package uk.co.mfrost.scorer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import uk.co.mfrost.scorer.core.edit.Instrument
import uk.co.mfrost.scorer.core.edit.Templates
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.TimeSymbol

val KEY_CHOICES: List<KeySignature> = (-7..7).map { KeySignature(it) }

val TIME_CHOICES: List<TimeSignature> = listOf(
    TimeSignature(4, 4),
    TimeSignature(4, 4, TimeSymbol.COMMON),
    TimeSignature(3, 4),
    TimeSignature(2, 4),
    TimeSignature(2, 2),
    TimeSignature(2, 2, TimeSymbol.CUT),
    TimeSignature(6, 8),
    TimeSignature(3, 8),
    TimeSignature(9, 8),
    TimeSignature(12, 8),
    TimeSignature(5, 4),
    TimeSignature(7, 8),
)

fun TimeSignature.label(): String = when (symbol) {
    TimeSymbol.COMMON -> "Common time (4/4)"
    TimeSymbol.CUT -> "Cut time (2/2)"
    TimeSymbol.NORMAL -> "$beats/$beatType"
}

fun KeySignature.label(): String {
    val count = kotlin.math.abs(fifths)
    val sig = when {
        fifths > 0 -> "$count♯"
        fifths < 0 -> "$count♭"
        else -> "no accidentals"
    }
    return "$name ($sig)"
}

@Composable
fun NewScoreDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String, List<Instrument>, KeySignature, TimeSignature, Double, Int) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var composer by remember { mutableStateOf("") }
    val instruments = remember { mutableStateListOf(Templates.INSTRUMENTS.first()) }
    var key by remember { mutableStateOf(KeySignature(0)) }
    var time by remember { mutableStateOf(TimeSignature(4, 4)) }
    var tempo by remember { mutableStateOf("120") }
    var measures by remember { mutableStateOf("16") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New score") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(composer, { composer = it }, label = { Text("Composer") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Text("Instruments", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                instruments.forEachIndexed { i, inst ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(inst.name, modifier = Modifier.weight(1f))
                        if (instruments.size > 1) {
                            TextButton(onClick = { instruments.removeAt(i) }) { Icon(Icons.Filled.Close, "Remove ${inst.name}") }
                        }
                    }
                }
                Picker(
                    label = "Add instrument",
                    options = Templates.INSTRUMENTS,
                    optionLabel = { it.name },
                    onPick = { instruments += it },
                )

                Text("Key signature", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                Picker(key.label(), KEY_CHOICES, { it.label() }) { key = it }
                Text("Time signature", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                Picker(time.label(), TIME_CHOICES, { it.label() }) { time = it }

                Row {
                    OutlinedTextField(
                        tempo, { tempo = it.filter(Char::isDigit).take(3) },
                        label = { Text("Tempo (♩/min)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    OutlinedTextField(
                        measures, { measures = it.filter(Char::isDigit).take(3) },
                        label = { Text("Measures") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = instruments.isNotEmpty(),
                onClick = {
                    onCreate(
                        title.trim(),
                        composer.trim(),
                        instruments.toList(),
                        key,
                        time,
                        (tempo.toDoubleOrNull() ?: 120.0).coerceIn(20.0, 400.0),
                        (measures.toIntOrNull() ?: 16).coerceIn(1, 999),
                    )
                },
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A button showing [label] that opens a menu of [options]. */
@Composable
fun <T> Picker(label: String, options: List<T>, optionLabel: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(optionLabel(option)) }, onClick = {
                    open = false
                    onPick(option)
                })
            }
        }
    }
}
