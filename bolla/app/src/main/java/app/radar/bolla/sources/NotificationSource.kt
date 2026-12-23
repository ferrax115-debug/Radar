package app.radar.bolla.sources

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.radar.bolla.bolla
import app.radar.bolla.core.AlertEvent
import kotlinx.coroutines.launch

/**
 * Sorgente 1: notifiche che altre app hanno già mostrato su questo telefono.
 * Funziona solo dopo il consenso dell'utente nelle impostazioni di sistema.
 */
class NotificationSource : NotificationListenerService() {
    /** Ultimo contenuto visto per notifica: le app ripubblicano spesso la stessa. */
    private val seen = HashMap<String, Pair<Long, String>>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val (event, time) = read(sbn.packageName, sbn.notification) ?: return
        val old = seen[sbn.key]
        if (old != null && (time < old.first || (time == old.first && event.text == old.second))) return
        seen[sbn.key] = time to event.text
        bolla.scope.launch { bolla.dispatch(event) }
    }

    companion object {
        private val COUNTER = Regex("\\s*\\(\\d+ [^)]*\\)$") // "Marco (3 messaggi)"

        /** null per riepiloghi, notifiche fisse (musica, download...) e risposte scritte da noi. */
        fun read(pkg: String, n: Notification): Pair<AlertEvent, Long>? {
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
            val incomingCall = n.category == Notification.CATEGORY_CALL && (n.actions?.size ?: 0) >= 2
            if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 && !incomingCall) return null

            val x = n.extras
            var text = x.string(Notification.EXTRA_TEXT)
            var time = n.`when`
            var sender = ""
            @Suppress("DEPRECATION")
            val messages = x.getParcelableArray(Notification.EXTRA_MESSAGES)?.filterIsInstance<Bundle>().orEmpty()
            messages.lastOrNull()?.let { last ->
                sender = last.string("sender")
                // Senza mittente = nostra risposta, se gli altri messaggi un mittente ce l'hanno.
                if (sender.isEmpty() && messages.any { it.string("sender").isNotEmpty() }) return null
                text = last.string("text").ifEmpty { text }
                time = last.getLong("time", time)
            }
            val title = x.string(Notification.EXTRA_TITLE).replace(COUNTER, "")
            val group = if (x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) {
                x.string(Notification.EXTRA_CONVERSATION_TITLE).replace(COUNTER, "").ifEmpty { title }
            } else ""
            val shown = when {
                group.isEmpty() -> title.ifEmpty { sender }
                sender.isEmpty() || sender == group -> group
                else -> "$sender · $group"
            }
            if (shown.isEmpty()) return null
            val names = if (group.isEmpty()) listOf(shown) else listOf(group, sender).filter { it.isNotEmpty() }
            return AlertEvent(shown, text, names, pkg, n.getLargeIcon(), n.contentIntent) to time
        }

        private fun Bundle.string(key: String) = getCharSequence(key)?.toString()?.trim().orEmpty()
    }
}
