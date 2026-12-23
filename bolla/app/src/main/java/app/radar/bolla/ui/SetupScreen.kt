package app.radar.bolla.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.radar.bolla.sources.HookToken
import app.radar.bolla.sources.NotificationSource

data class SetupStatus(val overlay: Boolean, val notifications: Boolean, val listener: Boolean, val battery: Boolean)

private fun readStatus(c: Context): SetupStatus {
    val nm = c.getSystemService(NotificationManager::class.java)
    return SetupStatus(
        overlay = Settings.canDrawOverlays(c),
        notifications = nm.areNotificationsEnabled(),
        listener = if (Build.VERSION.SDK_INT >= 27) {
            nm.isNotificationListenerAccessGranted(ComponentName(c, NotificationSource::class.java))
        } else {
            Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners").orEmpty().contains(c.packageName)
        },
        battery = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName),
    )
}

/** I permessi cambiano fuori dall'app: si rileggono a ogni ritorno. */
@Composable
fun rememberSetupStatus(): SetupStatus {
    val c = LocalContext.current
    var status by remember { mutableStateOf(readStatus(c)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { status = readStatus(c) }
    return status
}

@Composable
fun SetupScreen(modifier: Modifier) {
    val c = LocalContext.current
    val s = rememberSetupStatus()
    val pkg = Uri.fromParts("package", c.packageName, null)
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)

    fun open(i: Intent) = try {
        c.startActivity(i)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(c, "Aprilo dalle impostazioni del telefono", Toast.LENGTH_LONG).show()
    }
    val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
    // Dopo due rifiuti Android non mostra più la richiesta: restano le impostazioni.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) open(notificationSettings)
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Permessi", style = MaterialTheme.typography.headlineLarge)
        Permission("Pillola sopra le app", "Per mostrare la pillola mentre usi altro.", s.overlay) {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
        }
        Permission("Notifiche", "Per gli avvisi come notifica, anche a schermo bloccato.", s.notifications) {
            if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            else open(notificationSettings)
        }
        Permission(
            "Lettura notifiche",
            "Per reagire alle notifiche di altre app. Restano sul telefono: Bolla non usa internet." +
                if (Build.VERSION.SDK_INT >= 33) " Se la voce è grigia: Impostazioni app, menu in alto, \"Consenti impostazioni con restrizioni\"." else "",
            s.listener,
        ) { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        Permission(
            "Batteria senza limiti",
            "Consigliato: evita che il telefono chiuda Bolla. Su alcune marche serve anche l'avvio automatico.",
            s.battery,
        ) { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        OutlinedButton({ open(appDetails) }, Modifier.fillMaxWidth()) { Text("Impostazioni app") }

        Section("Avvisi da altre app")
        Text("Tasker, MacroDroid o adb possono inviarti un avviso con questo codice segreto.")
        var token by remember { mutableStateOf(HookToken.get(c)) }
        Text(token, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Codice Bolla", token))
            }) { Text("Copia") }
            OutlinedButton({ token = HookToken.renew(c) }) { Text("Cambia codice") }
        }
    }
}

@Composable
private fun Permission(title: String, why: String, granted: Boolean, request: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (granted) Text("Attivo", color = MaterialTheme.colorScheme.primary)
        else Button(request) { Text("Attiva") }
    }
}
