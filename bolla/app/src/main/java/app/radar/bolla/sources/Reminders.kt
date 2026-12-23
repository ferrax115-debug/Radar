package app.radar.bolla.sources

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.radar.bolla.async
import app.radar.bolla.bolla
import app.radar.bolla.core.AlertEvent
import app.radar.bolla.data.Reminder

/** Sorgente 3: promemoria. Sveglie non esatte: nessun permesso speciale, ma possono tardare. */
object Reminders {
    private fun intent(c: Context, id: Long) = PendingIntent.getBroadcast(
        c, id.toInt(), Intent(c, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun schedule(c: Context, r: Reminder) = c.getSystemService(AlarmManager::class.java)
        .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, intent(c, r.id))

    suspend fun add(c: Context, r: Reminder) = schedule(c, r.copy(id = c.bolla.dao.save(r)))

    suspend fun delete(c: Context, r: Reminder) {
        c.getSystemService(AlarmManager::class.java).cancel(intent(c, r.id))
        c.bolla.dao.delete(r)
    }

    /** Il riavvio cancella le sveglie. Quelle già scadute scattano subito. */
    suspend fun rescheduleAll(c: Context) = c.bolla.dao.reminders().forEach { schedule(c, it) }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = async(c) {
        val r = dao.reminder(i.getLongExtra("id", -1)) ?: return@async
        dao.delete(r)
        val rule = dao.rule(r.ruleId) ?: return@async
        if (rule.enabled) alerts.show(AlertEvent(rule.name, r.text), rule)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = async(c) { Reminders.rescheduleAll(this) }
}
