package app.radar.bolla.sources

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.radar.bolla.async
import app.radar.bolla.core.AlertEvent
import java.security.MessageDigest
import java.util.UUID

/** Codice segreto che le altre app devono presentare. */
object HookToken {
    private fun prefs(c: Context) = c.getSharedPreferences("hook", Context.MODE_PRIVATE)

    fun get(c: Context): String = prefs(c).getString("token", null) ?: renew(c)

    fun renew(c: Context): String =
        UUID.randomUUID().toString().also { prefs(c).edit().putString("token", it).apply() }

    fun check(c: Context, given: String?) =
        given != null && MessageDigest.isEqual(given.toByteArray(), get(c).toByteArray())
}

/**
 * Sorgente 2: "webhook" locale, come broadcast esplicito con extra token, label, text.
 * Rispetto a un server HTTP su localhost non chiede INTERNET né un servizio sempre acceso.
 */
class HookReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != ACTION || !HookToken.check(c, i.getStringExtra("token"))) return
        val label = i.getStringExtra("label")?.trim()?.take(80).orEmpty()
        if (label.isEmpty()) return
        val text = i.getStringExtra("text")?.trim()?.take(300).orEmpty()
        async(c) { dispatch(AlertEvent(label, text)) }
    }

    companion object {
        const val ACTION = "app.radar.bolla.ALERT"
    }
}
