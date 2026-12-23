package app.radar.bolla.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.radar.bolla.bolla
import app.radar.bolla.data.Reminder
import app.radar.bolla.sources.Reminders
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Prossima volta che l'orologio segna quell'ora: oggi, oppure domani se è già passata. */
fun nextTime(hour: Int, minute: Int, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()): Long {
    val today = now.toLocalDate().atTime(LocalTime.of(hour, minute))
    val at = if (today.isAfter(now)) today else today.plusDays(1)
    return at.atZone(zone).toInstant().toEpochMilli()
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RemindersScreen(modifier: Modifier) {
    val c = LocalContext.current
    val app = c.bolla
    val rules by remember { app.dao.rulesFlow() }.collectAsStateWithLifecycle(emptyList())
    val list by remember { app.dao.remindersFlow() }.collectAsStateWithLifecycle(emptyList())
    var text by rememberSaveable { mutableStateOf("") }
    var ruleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var askTime by remember { mutableStateOf(false) }
    val rule = rules.firstOrNull { it.id == ruleId } ?: rules.firstOrNull()

    fun add(at: Long) {
        val r = Reminder(ruleId = rule?.id ?: return, text = text.trim(), at = at)
        app.scope.launch { Reminders.add(app, r) }
        text = ""
    }

    LazyColumn(
        modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Promemoria", style = MaterialTheme.typography.headlineLarge) }
        if (rule == null) {
            item { Text("Prima aggiungi una regola: decide come compare il promemoria.") }
        } else {
            item {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Cosa ricordarti") }, singleLine = true)
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rules.forEach { FilterChip(it.id == rule.id, { ruleId = it.id }, { Text(it.name) }) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val ok = text.isNotBlank()
                    listOf(5, 30).forEach { m ->
                        Button({ add(System.currentTimeMillis() + m * 60_000L) }, enabled = ok) { Text("Tra $m min") }
                    }
                    Button({ askTime = true }, enabled = ok) { Text("A un'ora") }
                }
            }
        }
        items(list, key = { it.id }) { r ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.text, style = MaterialTheme.typography.titleMedium)
                        Text(
                            DateUtils.formatDateTime(c, r.at, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton({ app.scope.launch { Reminders.delete(app, r) } }) {
                        Icon(Icons.Default.Delete, "Elimina ${r.text}")
                    }
                }
            }
        }
    }
    if (askTime) {
        val state = rememberTimePickerState(is24Hour = true)
        AlertDialog(
            onDismissRequest = { askTime = false },
            title = { Text("A che ora") },
            text = { TimeInput(state) },
            confirmButton = {
                TextButton({ add(nextTime(state.hour, state.minute)); askTime = false }) { Text("Aggiungi") }
            },
            dismissButton = { TextButton({ askTime = false }) { Text("Annulla") } },
        )
    }
}
