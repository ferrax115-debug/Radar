package app.radar.lavagna;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Il disegno come lista di tratti: permette annulla/rifai e si ridisegna a qualsiasi misura. */
final class Drawing {
    static final int PEN = 0, ERASER = 1, CLEAR = 2;
    private static final int FORMAT = 1;

    static final class Stroke {
        final int kind;
        final int color;
        final float width;
        float[] xy = new float[32];
        int n; // numero di float usati

        Stroke(int kind, int color, float width) {
            this.kind = kind;
            this.color = color;
            this.width = width;
        }

        void add(float x, float y) {
            if (n + 2 > xy.length) xy = Arrays.copyOf(xy, xy.length * 2);
            xy[n++] = x;
            xy[n++] = y;
        }
    }

    final List<Stroke> done = new ArrayList<>();
    final List<Stroke> undone = new ArrayList<>();

    void add(Stroke s) {
        done.add(s);
        undone.clear();
    }

    boolean undo() {
        if (done.isEmpty()) return false;
        undone.add(done.remove(done.size() - 1));
        return true;
    }

    boolean redo() {
        if (undone.isEmpty()) return false;
        done.add(undone.remove(undone.size() - 1));
        return true;
    }

    boolean isBlank() {
        for (int i = done.size() - 1; i >= 0; i--) {
            if (done.get(i).kind == CLEAR) return true;
            if (done.get(i).kind == PEN) return false;
        }
        return true;
    }

    /** Il canvas deve appartenere a un bitmap trasparente: la gomma cancella i pixel. */
    void render(Canvas c) {
        for (Stroke s : done) drawFrom(c, s, 0);
    }

    static Paint paint(Stroke s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(s.width);
        p.setColor(s.color);
        if (s.kind == ERASER) p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        return p;
    }

    /** Disegna il tratto a partire dal punto {@code from}, con curve fra i punti medi. */
    static void drawFrom(Canvas c, Stroke s, int from) {
        if (s.kind == CLEAR) {
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            return;
        }
        int points = s.n / 2;
        if (points == 0) return;
        Paint p = paint(s);
        if (points == 1) {
            c.drawPoint(s.xy[0], s.xy[1], p);
            return;
        }
        Path path = new Path();
        int i = Math.max(1, from);
        if (i == 1) path.moveTo(s.xy[0], s.xy[1]);
        else path.moveTo(mid(s, i - 1, 0), mid(s, i - 1, 1));
        for (; i < points; i++) {
            path.quadTo(s.xy[2 * i - 2], s.xy[2 * i - 1], mid(s, i, 0), mid(s, i, 1));
        }
        c.drawPath(path, p);
    }

    private static float mid(Stroke s, int i, int axis) {
        return (s.xy[2 * i + axis] + s.xy[2 * i - 2 + axis]) / 2f;
    }

    /** Miniatura ritagliata attorno al disegno, o null se la lavagna è vuota. */
    Bitmap thumbnail(int maxSide) {
        if (isBlank()) return null;
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (Stroke s : done) {
            if (s.kind == CLEAR) {
                l = t = Float.MAX_VALUE;
                r = b = -Float.MAX_VALUE;
            }
            if (s.kind != PEN) continue;
            float pad = s.width / 2f + 4f;
            for (int i = 0; i < s.n; i += 2) {
                l = Math.min(l, s.xy[i] - pad);
                r = Math.max(r, s.xy[i] + pad);
                t = Math.min(t, s.xy[i + 1] - pad);
                b = Math.max(b, s.xy[i + 1] + pad);
            }
        }
        float scale = Math.min(1f, maxSide / Math.max(r - l, b - t));
        int w = Math.max(1, Math.round((r - l) * scale));
        int h = Math.max(1, Math.round((b - t) * scale));
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.scale(scale, scale);
        c.translate(-l, -t);
        render(c);
        return out;
    }

    /** Immagine a tutto schermo per lo sfondo del blocco. */
    Bitmap fullScreen(int w, int h, int offsetY, int background) {
        Bitmap layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas lc = new Canvas(layer);
        lc.translate(0, offsetY);
        render(lc);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(background);
        c.drawBitmap(layer, null, new Rect(0, 0, w, h), null);
        layer.recycle();
        return out;
    }

    void save(File f) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            o.writeInt(FORMAT);
            o.writeInt(done.size());
            for (Stroke s : done) {
                o.writeInt(s.kind);
                o.writeInt(s.color);
                o.writeFloat(s.width);
                o.writeInt(s.n);
                for (int i = 0; i < s.n; i++) o.writeFloat(s.xy[i]);
            }
        }
        if (!tmp.renameTo(f)) throw new IOException("rename " + f);
    }

    static Drawing load(File f) throws IOException {
        Drawing d = new Drawing();
        if (!f.exists()) return d;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            if (in.readInt() != FORMAT) throw new IOException("formato sconosciuto");
            int count = in.readInt();
            for (int k = 0; k < count; k++) {
                Stroke s = new Stroke(in.readInt(), in.readInt(), in.readFloat());
                int n = in.readInt();
                for (int i = 0; i < n; i += 2) s.add(in.readFloat(), in.readFloat());
                // Ciò che precede uno "svuota" non serve più dopo la chiusura.
                if (s.kind == CLEAR) d.done.clear();
                else d.done.add(s);
            }
        }
        return d;
    }
}
