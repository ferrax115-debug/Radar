package app.radar.lavagna;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Rimette la notifica dopo un riavvio o un aggiornamento. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        LockScreen.updateNotification(c);
    }
}
