package app.radar.bolla

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import app.radar.bolla.core.AlertEvent
import app.radar.bolla.core.Alerts
import app.radar.bolla.core.matching
import app.radar.bolla.data.BollaDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BollaApp : Application() {
    val dao by lazy { BollaDb.open(this).dao() }
    val alerts by lazy { Alerts(this) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Punto unico d'ingresso per gli eventi: senza una regola che corrisponde non succede nulla. */
    suspend fun dispatch(e: AlertEvent) {
        val rule = dao.rules().matching(e) ?: return
        alerts.show(e, rule)
    }
}

val Context.bolla get() = applicationContext as BollaApp

/** Tiene vivo il receiver finché il lavoro asincrono non è finito. */
fun BroadcastReceiver.async(c: Context, block: suspend BollaApp.() -> Unit) {
    val pending: BroadcastReceiver.PendingResult? = goAsync()
    c.bolla.scope.launch {
        try {
            c.bolla.block()
        } finally {
            pending?.finish()
        }
    }
}
