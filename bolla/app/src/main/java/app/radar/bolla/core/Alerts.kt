package app.radar.bolla.core

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.radar.bolla.MainActivity
import app.radar.bolla.R
import app.radar.bolla.data.Mode
import app.radar.bolla.data.Rule

/** Decide come mostrare un evento. Va usato dal thread principale. */
class Alerts(private val c: Context) {
    val pill = PillOverlay(c)
    private val nm = c.getSystemService(NotificationManager::class.java)

    init {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Avvisi", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Avvisi delle tue regole" },
        )
    }

    fun show(e: AlertEvent, rule: Rule) {
        val shown = if (rule.showText) e else e.copy(text = "Nuovo avviso")
        val pillShown = rule.mode != Mode.NOTIFICATION && pill.show(shown, rule)
        // Senza permesso, o a schermo bloccato, la pillola non può apparire: l'avviso arriva come notifica.
        if (rule.mode != Mode.PILL || !pillShown) notify(shown, rule)
    }

    private fun notify(e: AlertEvent, rule: Rule) {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = e.open ?: PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            rule.id.toInt(),
            Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFF3DDC84.toInt())
                .setLargeIcon(e.icon)
                .setContentTitle(e.title)
                .setContentText(e.text)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        const val CHANNEL = "avvisi"
    }
}
