package app.radar.bolla.core

import android.app.PendingIntent
import android.graphics.drawable.Icon
import app.radar.bolla.data.Rule

/** Un evento da mostrare, qualunque sia la sorgente. */
data class AlertEvent(
    val title: String,
    val text: String,
    /** Nomi con cui l'evento può corrispondere a una regola (mittente, gruppo, etichetta). */
    val names: List<String> = listOf(title),
    val appPackage: String? = null,
    val icon: Icon? = null,
    val open: PendingIntent? = null,
)

/** Prima regola attiva che corrisponde; una regola col nome vince su una generica dell'app. */
fun List<Rule>.matching(e: AlertEvent): Rule? {
    val usable = filter { it.enabled && (it.appPackage == null || it.appPackage == e.appPackage) }
    val keys = e.names.map(::nameKey)
    return usable.firstOrNull { !it.anyTitle && nameKey(it.name) in keys }
        ?: usable.firstOrNull { it.anyTitle && it.appPackage != null }
}

/** Le app aggiungono spesso caratteri invisibili o spazi diversi attorno ai nomi. */
fun nameKey(s: String) = s.replace(Regex("\\p{Cf}"), "").replace(Regex("[\\s\\u00A0]+"), " ").trim().lowercase()
