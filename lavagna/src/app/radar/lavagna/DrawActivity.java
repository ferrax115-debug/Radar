package app.radar.lavagna;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.WallpaperManager;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DrawActivity extends Activity {
    private static final String TAG = "Lavagna";
    private static final int ACCENT = 0xFFFFD54A;
    private static final int[] COLORS = {
            0xFFFFFFFF, 0xFFFFD54A, 0xFFFF8A3D, 0xFFFF5252, 0xFFFF7AC6, 0xFF4FC3F7, 0xFF66D97A};
    private static final String[] COLOR_NAMES = {
            "Bianco", "Giallo", "Arancione", "Rosso", "Rosa", "Azzurro", "Verde"};
    /** Un solo thread: gli sfondi si impostano nell'ordine in cui sono stati disegnati. */
    private static final ExecutorService WALLPAPER = Executors.newSingleThreadExecutor();

    DrawView view;
    private final List<View> swatches = new ArrayList<>();
    private ImageButton eraser, undo, redo, clear;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        view = new DrawView(this);
        try {
            view.drawing = Drawing.load(LockScreen.drawingFile(this));
        } catch (IOException e) {
            Log.e(TAG, "disegno illeggibile", e);
            Toast.makeText(this, "Il disegno salvato non si apre", Toast.LENGTH_LONG).show();
        }
        FrameLayout root = new FrameLayout(this);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));
        root.addView(buildToolbar(), new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);

        view.onChange = new Runnable() {
            @Override public void run() { refresh(); }
        };
        pick(LockScreen.prefs(this).getInt("colore", COLORS[0]));

        if (Build.VERSION.SDK_INT >= 33 && !isLocked()
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        LockScreen.updateNotification(this);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        LockScreen.updateNotification(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        view.finishStroke();
        LockScreen.prefs(this).edit().putInt("colore", view.color)
                .putFloat("spessore", view.strokeWidth).apply();
        if (view.dirty) save();
        // Da Android 14 la notifica si può scacciare: uscendo dall'app torna.
        LockScreen.updateNotification(this);
    }

    private void save() {
        try {
            view.drawing.save(LockScreen.drawingFile(this));
            Bitmap thumb = view.drawing.thumbnail(700);
            File f = LockScreen.thumbFile(this);
            if (thumb == null) {
                f.delete();
            } else {
                try (FileOutputStream o = new FileOutputStream(f)) {
                    thumb.compress(Bitmap.CompressFormat.PNG, 100, o);
                }
            }
            view.dirty = false;
        } catch (IOException e) {
            Log.e(TAG, "salvataggio fallito", e);
            Toast.makeText(this, "Disegno non salvato: spazio pieno?", Toast.LENGTH_LONG).show();
            return;
        }
        DrawWidget.updateAll(this);
        if (LockScreen.prefs(this).getBoolean("sfondo", false)) setLockWallpaper(false);
    }

    // ---- barra strumenti ----

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1A222B);
        float r = dp(22);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bar.setBackground(bg);
        bar.setClickable(true); // i tocchi sulla barra non disegnano sotto

        LinearLayout colors = new LinearLayout(this);
        for (int i = 0; i < COLORS.length; i++) {
            final int c = COLORS[i];
            FrameLayout cell = new FrameLayout(this);
            cell.setContentDescription(COLOR_NAMES[i]);
            View dot = new View(this);
            dot.setTag(c);
            cell.addView(dot, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { pick(c); }
            });
            swatches.add(dot);
            colors.addView(cell, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        bar.addView(colors);

        SeekBar size = new SeekBar(this);
        size.setContentDescription("Spessore");
        size.setMax(38);
        view.strokeWidth = LockScreen.prefs(this).getFloat("spessore", dp(5));
        size.setProgress(Math.round(view.strokeWidth / dp(1)) - 2);
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                view.strokeWidth = dp(2 + v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        bar.addView(size, new LinearLayout.LayoutParams(-1, dp(40)));

        LinearLayout tools = new LinearLayout(this);
        undo = tool(tools, R.drawable.ic_undo, "Annulla", new View.OnClickListener() {
            @Override public void onClick(View v) { view.undo(); }
        });
        redo = tool(tools, R.drawable.ic_redo, "Rifai", new View.OnClickListener() {
            @Override public void onClick(View v) { view.redo(); }
        });
        eraser = tool(tools, R.drawable.ic_eraser, "Gomma", new View.OnClickListener() {
            @Override public void onClick(View v) {
                view.eraser = !view.eraser;
                refresh();
            }
        });
        clear = tool(tools, R.drawable.ic_clear, "Svuota", new View.OnClickListener() {
            @Override public void onClick(View v) { view.clear(); }
        });
        tool(tools, R.drawable.ic_more, "Altro", new View.OnClickListener() {
            @Override public void onClick(View v) { showMenu(); }
        });
        bar.addView(tools);
        return bar;
    }

    private ImageButton tool(ViewGroup parent, int icon, String label, View.OnClickListener l) {
        ImageButton b = new ImageButton(this, null, android.R.attr.borderlessButtonStyle);
        b.setImageResource(icon);
        b.setContentDescription(label);
        b.setTooltipText(label);
        b.setOnClickListener(l);
        parent.addView(b, new LinearLayout.LayoutParams(0, dp(48), 1));
        return b;
    }

    private void pick(int color) {
        view.color = color;
        view.eraser = false;
        refresh();
    }

    private void refresh() {
        for (View dot : swatches) {
            int c = (Integer) dot.getTag();
            boolean on = c == view.color && !view.eraser;
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(c);
            g.setStroke(dp(on ? 5 : 9), on ? 0xFF5B6B7C : 0xFF1A222B);
            dot.setBackground(g);
        }
        eraser.setImageTintList(ColorStateList.valueOf(view.eraser ? ACCENT : Color.WHITE));
        enable(undo, !view.drawing.done.isEmpty());
        enable(redo, !view.drawing.undone.isEmpty());
        enable(clear, !view.drawing.isBlank());
    }

    private static void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.35f);
    }

    // ---- menu ----

    private boolean isLocked() {
        return getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    void showMenu() {
        if (isLocked()) {
            Toast.makeText(this, "Sblocca il telefono per le opzioni", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean wall = LockScreen.prefs(this).getBoolean("sfondo", false);
        final boolean notif = LockScreen.prefs(this).getBoolean("notifica", true);
        String[] items = {
                wall ? "Togli il disegno dallo sfondo del blocco" : "Usa il disegno come sfondo del blocco",
                notif ? "Togli la notifica dal blocco" : "Mostra la notifica sul blocco",
                "Aggiungi il widget",
                "Permessi dell'app"};
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                if (which == 0) {
                    if (wall) removeWallpaper(); else confirmWallpaper();
                } else if (which == 1) {
                    LockScreen.prefs(DrawActivity.this).edit().putBoolean("notifica", !notif).apply();
                    LockScreen.updateNotification(DrawActivity.this);
                } else if (which == 2) {
                    addWidget();
                } else {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null)));
                }
            }
        }).show();
    }

    private void addWidget() {
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        if (m == null || !m.isRequestPinAppWidgetSupported()
                || !m.requestPinAppWidget(new ComponentName(this, DrawWidget.class), null, null)) {
            Toast.makeText(this, "Tieni premuto sulla Home, poi Widget, poi Lavagna", Toast.LENGTH_LONG).show();
        }
    }

    private void confirmWallpaper() {
        new AlertDialog.Builder(this)
                .setMessage("Il disegno prende il posto dello sfondo attuale del blocco e si aggiorna ogni volta che "
                        + "esci dalla Lavagna. Lo sfondo di adesso non viene salvato.")
                .setNegativeButton("Annulla", null)
                .setPositiveButton("Usa il disegno", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { setLockWallpaper(true); }
                }).show();
    }

    private void setLockWallpaper(final boolean first) {
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        final Bitmap img = view.drawing.fullScreen(dm.widthPixels, dm.heightPixels, at[1], getColor(R.color.bg));
        final Context app = getApplicationContext();
        WALLPAPER.execute(new Runnable() {
            @Override public void run() {
                boolean ok;
                try {
                    ok = WallpaperManager.getInstance(app)
                            .setBitmap(img, null, false, WallpaperManager.FLAG_LOCK) != 0;
                } catch (IOException | RuntimeException e) {
                    Log.e(TAG, "sfondo non impostato", e);
                    ok = false;
                }
                if (ok && first) LockScreen.prefs(app).edit().putBoolean("sfondo", true).apply();
                if (first || !ok) toast(ok ? "Fatto: guarda il blocco schermo" : "Il telefono non ha accettato lo sfondo");
            }
        });
    }

    private void removeWallpaper() {
        LockScreen.prefs(this).edit().putBoolean("sfondo", false).apply();
        final Context app = getApplicationContext();
        WALLPAPER.execute(new Runnable() {
            @Override public void run() {
                try {
                    WallpaperManager.getInstance(app).clear(WallpaperManager.FLAG_LOCK);
                    toast("Sul blocco torna lo sfondo della Home");
                } catch (IOException | RuntimeException e) {
                    Log.e(TAG, "sfondo non tolto", e);
                    toast("Cambia lo sfondo dalle impostazioni");
                }
            }
        });
    }

    private void toast(final String text) {
        final Context app = getApplicationContext();
        runOnUiThread(new Runnable() {
            @Override public void run() { Toast.makeText(app, text, Toast.LENGTH_LONG).show(); }
        });
    }
}
