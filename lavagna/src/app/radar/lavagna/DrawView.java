package app.radar.lavagna;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.MotionEvent;
import android.view.View;

final class DrawView extends View {
    Drawing drawing = new Drawing();
    int color = Color.WHITE;
    float strokeWidth = 12f;
    boolean eraser;
    boolean dirty;
    Runnable onChange;

    private Bitmap bitmap;
    private Canvas canvas;
    private Drawing.Stroke current;

    DrawView(Context c) {
        super(c);
        setContentDescription("Area da disegno");
    }

    void redraw() {
        if (canvas == null) return;
        bitmap.eraseColor(Color.TRANSPARENT);
        drawing.render(canvas);
        invalidate();
    }

    private void changed() {
        dirty = true;
        if (onChange != null) onChange.run();
    }

    void undo() {
        if (current == null && drawing.undo()) {
            redraw();
            changed();
        }
    }

    void redo() {
        if (current == null && drawing.redo()) {
            redraw();
            changed();
        }
    }

    void clear() {
        if (current != null || drawing.isBlank()) return;
        drawing.add(new Drawing.Stroke(Drawing.CLEAR, 0, 0));
        redraw();
        changed();
    }

    /** Chiude il tratto in corso (dito alzato, o schermo spento a metà tratto). */
    void finishStroke() {
        if (current == null) return;
        int points = current.n / 2;
        if (points > 1) {
            // Le curve si fermano al punto medio: ripetere l'ultimo punto porta il tratto fino al dito.
            current.add(current.xy[current.n - 2], current.xy[current.n - 1]);
            Drawing.drawFrom(canvas, current, points);
            invalidate();
        }
        drawing.add(current);
        current = null;
        changed();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w == 0 || h == 0) return;
        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        canvas = new Canvas(bitmap);
        redraw();
        if (current != null) Drawing.drawFrom(canvas, current, 0);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (bitmap != null) c.drawBitmap(bitmap, 0, 0, null);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (canvas == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                finishStroke();
                current = new Drawing.Stroke(eraser ? Drawing.ERASER : Drawing.PEN, color,
                        eraser ? strokeWidth * 2.5f : strokeWidth);
                current.add(e.getX(), e.getY());
                Drawing.drawFrom(canvas, current, 0);
                break;
            case MotionEvent.ACTION_MOVE:
                if (current == null) return true;
                int from = current.n / 2;
                for (int i = 0; i < e.getHistorySize(); i++) {
                    current.add(e.getHistoricalX(i), e.getHistoricalY(i));
                }
                current.add(e.getX(), e.getY());
                Drawing.drawFrom(canvas, current, from);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                finishStroke();
                break;
            default:
                return true;
        }
        invalidate();
        return true;
    }
}
