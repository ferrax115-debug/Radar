package app.radar.lavagna;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;
import android.widget.RemoteViews;

public class DrawWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        m.updateAppWidget(ids, views(c));
    }

    static void updateAll(Context c) {
        AppWidgetManager m = c.getSystemService(AppWidgetManager.class);
        if (m != null) m.updateAppWidget(new ComponentName(c, DrawWidget.class), views(c));
    }

    static RemoteViews views(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        Bitmap thumb = BitmapFactory.decodeFile(LockScreen.thumbFile(c).getPath());
        v.setImageViewBitmap(R.id.image, thumb);
        v.setViewVisibility(R.id.hint, thumb == null ? View.VISIBLE : View.GONE);
        v.setOnClickPendingIntent(R.id.root, LockScreen.open(c));
        return v;
    }
}
