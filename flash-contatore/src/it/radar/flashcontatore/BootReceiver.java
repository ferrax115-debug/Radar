package it.radar.flashcontatore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Riattiva lo scuotimento dopo il riavvio del telefono o un aggiornamento. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean known = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        if (known && new Store(context).shakeEnabled()) {
            TorchService.send(context, TorchService.ACTION_REFRESH);
        }
    }
}
