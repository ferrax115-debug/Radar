package app.radar.bolla.ui

import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.radar.bolla.bolla
import app.radar.bolla.core.AlertEvent
import app.radar.bolla.data.Mode
import app.radar.bolla.data.Rule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val MODES = listOf(Mode.PILL to "Pillola", Mode.NOTIFICATION to "Notifica", Mode.BOTH to "Tutte e due")
private val COLORS = listOf(
    0xFF000000 to "Nero", 0xFF2B333C to "Grafite", 0xFF0B5D3B to "Verde",
    0xFF1D4ED8 to "Blu", 0xFF6D28D9 to "Viola", 0xFFB4233C to "Rosso",
)

@Composable
fun RulesScreen(modifier: Modifier, openPermissions: () -> Unit) {
    val app = LocalContext.current.bolla
    val rules by remember { app.dao.rulesFlow() }.collectAsStateWithLifecycle(null)
    var editing by remember { mutableStateOf<Rule?>(null) }

    editing?.let { rule ->
        EditRule(modifier, rule, close = { editing = null })
        return
    }
    val status = rememberSetupStatus()
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Regole", style = MaterialTheme.typography.headlineLarge) }
        if (!status.overlay) item {
            Card(onClick = openPermissions, Modifier.fillMaxWidth()) {
                Text("La pillola non può ancora comparire. Tocca per dare i permessi.", Modifier.padding(16.dp))
            }
        }
        if (rules?.isEmpty() == true) item {
            Text("Aggiungi un contatto o un'etichetta e scegli come avvisarti.")
        }
        items(rules.orEmpty(), key = { it.id }) { r ->
            Card(onClick = { editing = r }, Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${MODES.first { it.first == r.mode }.second}, ${r.seconds} secondi",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        r.enabled,
                        { on -> app.scope.launch { app.dao.save(r.copy(enabled = on)) } },
                        Modifier.semantics { contentDescription = "${r.name} attiva" },
                    )
                }
            }
        }
        item { Button({ editing = Rule(name = "") }, Modifier.fillMaxWidth()) { Text("Aggiungi") } }
    }
}

@Composable
fun EditRule(modifier: Modifier, initial: Rule, close: () -> Unit) {
    val c = LocalContext.current
    val app = c.bolla
    var r by remember { mutableStateOf(initial) }
    var pickApp by remember { mutableStateOf(false) }
    BackHandler(onBack = close)

    // Il selettore dà accesso solo al contatto toccato: READ_CONTACTS non serve.
    val contact = rememberLauncherForActivityResult(ActivityResultContracts.PickContact()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = runCatching {
            c.contentResolver.query(uri, arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        if (name != null) r = r.copy(name = name)
        else Toast.makeText(c, "Contatto non leggibile: scrivi il nome", Toast.LENGTH_LONG).show()
    }

    Column(
        modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (initial.id == 0L) "Nuova regola" else "Modifica regola", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            r.name, { r = r.copy(name = it) }, Modifier.fillMaxWidth(),
            label = { Text("Nome o etichetta") },
            supportingText = { Text("Uguale al titolo della notifica, per esempio il nome in chat") },
            singleLine = true,
        )
        OutlinedButton({ contact.launch(null) }, Modifier.fillMaxWidth()) { Text("Scegli dalla rubrica") }

        Section("Da quale app")
        OutlinedButton({ pickApp = true }, Modifier.fillMaxWidth()) {
            Text(r.appPackage?.let { appName(c, it) } ?: "Tutte le app")
        }
        if (r.appPackage != null) {
            Toggle("Ogni notifica di questa app", r.anyTitle) { r = r.copy(anyTitle = it) }
        }

        Section("Come avvisarti")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MODES.forEach { (m, label) -> FilterChip(r.mode == m, { r = r.copy(mode = m) }, { Text(label) }) }
        }
        Toggle("Mostra il testo", r.showText) { r = r.copy(showText = it) }

        Section("Colore della pillola")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            COLORS.forEach { (argb, label) ->
                val on = r.color == argb.toInt()
                Box(
                    Modifier.size(48.dp)
                        .selectable(on, role = Role.RadioButton) { r = r.copy(color = argb.toInt()) }
                        .semantics { contentDescription = label },
                    Alignment.Center,
                ) {
                    val ring = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    Spacer(Modifier.size(36.dp).clip(CircleShape).background(Color(argb)).border(if (on) 3.dp else 1.dp, ring, CircleShape))
                }
            }
        }
        Section("Durata: ${r.seconds} secondi")
        Slider(r.seconds.toFloat(), { r = r.copy(seconds = it.toInt()) }, valueRange = 2f..15f, steps = 12)

        val valid = r.name.isNotBlank()
        OutlinedButton(
            { app.alerts.show(AlertEvent(r.name.trim(), "Ecco come ti avviso"), r) },
            Modifier.fillMaxWidth(), enabled = valid,
        ) { Text("Prova") }
        Button(
            {
                val saved = r.copy(name = r.name.trim(), anyTitle = r.anyTitle && r.appPackage != null)
                app.scope.launch { app.dao.save(saved) }
                close()
            },
            Modifier.fillMaxWidth(), enabled = valid,
        ) { Text("Salva") }
        if (initial.id != 0L) {
            TextButton({ app.scope.launch { app.dao.delete(initial) }; close() }, Modifier.fillMaxWidth()) {
                Text("Elimina", color = MaterialTheme.colorScheme.error)
            }
        }
        TextButton(close, Modifier.fillMaxWidth()) { Text("Annulla") }
    }

    if (pickApp) AppPicker(dismiss = { pickApp = false }) {
        r = r.copy(appPackage = it)
        pickApp = false
    }
}

@Composable
fun Section(text: String) = Text(
    text, Modifier.padding(top = 8.dp),
    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
)

@Composable
fun Toggle(label: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch, onValueChange = change),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f))
    Switch(on, null)
}

private fun appName(c: Context, pkg: String): String = try {
    c.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
} catch (_: android.content.pm.PackageManager.NameNotFoundException) {
    pkg
}

@Composable
private fun AppPicker(dismiss: () -> Unit, pick: (String?) -> Unit) {
    val c = LocalContext.current
    val apps by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            c.packageManager.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName to it.loadLabel(c.packageManager).toString() }
                .filter { it.first != c.packageName }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(dismiss) { Text("Chiudi") } },
        title = { Text("Scegli l'app") },
        text = {
            LazyColumn {
                items(listOf<Pair<String?, String>>(null to "Tutte le app") + apps) { (pkg, name) ->
                    Text(name, Modifier.fillMaxWidth().clickable { pick(pkg) }.padding(vertical = 14.dp))
                }
            }
        },
    )
}
