package app.radar.lavagna;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.File;

/** Tutto ciò che appare fuori dall'app: file, preferenze e notifica sul blocco. */
final class LockScreen {
    private static final String CHANNEL = "blocco";
    private static final int ID = 1;

    static File drawingFile(Context c) {
        return new File(c.getFilesDir(), "disegno.bin");
    }

    static File thumbFile(Context c) {
        return new File(c.getFilesDir(), "miniatura.png");
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("lavagna", Context.MODE_PRIVATE);
    }

    static PendingIntent open(Context c) {
        Intent i = new Intent(c, DrawActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void updateNotification(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!prefs(c).getBoolean("notifica", true)) {
            nm.cancel(ID);
            return;
        }
        // Importanza normale ma muta: quelle "silenziose" molti telefoni le nascondono sul blocco.
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Lavagna sul blocco schermo",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);

        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_pen)
                .setContentTitle(c.getString(R.string.app_name))
                .setContentText(c.getString(R.string.hint))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(open(c));
        Bitmap thumb = BitmapFactory.decodeFile(thumbFile(c).getPath());
        if (thumb != null) {
            b.setLargeIcon(fit(c, thumb, 256, 256));
            b.setStyle(new Notification.BigPictureStyle()
                    .bigPicture(fit(c, thumb, 900, 450)).bigLargeIcon((Bitmap) null));
        }
        nm.notify(ID, b.build());
    }

    private static Bitmap fit(Context c, Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(c.getColor(R.color.bg));
        float pad = h * 0.06f;
        float s = Math.min((w - 2 * pad) / src.getWidth(), (h - 2 * pad) / src.getHeight());
        float dw = src.getWidth() * s, dh = src.getHeight() * s;
        canvas.drawBitmap(src, null, new RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    private LockScreen() {}
}
