/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/** The source switch (All / This unit / USB) and the tab bar (Songs / Albums / ...). */
public final class Segments {
    private Segments() { }

    public interface Pick { void picked(int i); }

    public static class Source extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp;
        public String[] labels = {};
        public int[] icons = {};
        public boolean[] enabled = {};
        public int sel;
        private int pressed = -1;
        private final Pick pick;

        public Source(Context c, Pick pick) { super(c); this.pick = pick; tp = Ui.paint(c, 18, 600, 0); }

        public void set(String[] labels, int[] icons, boolean[] enabled, int sel) {
            this.labels = labels; this.icons = icons; this.enabled = enabled; this.sel = sel; invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float w = getWidth(), h = getHeight();
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(t.divider);
            c.drawRoundRect(new RectF(.5f, .5f, w - .5f, h - .5f), 14, 14, p);
            p.setStyle(Paint.Style.FILL);
            int n = labels.length;
            if (n == 0) return;
            float seg = (w - 6) / n;
            for (int i = 0; i < n; i++) {
                RectF r = new RectF(3 + seg * i, 3, 3 + seg * (i + 1), h - 3);
                boolean on = i == sel;
                if (on) {
                    p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, t.selA, t.selB, Shader.TileMode.CLAMP));
                    c.drawRoundRect(r, 11, 11, p);
                    p.setShader(null);
                } else if (pressed == i && enabled[i]) { p.setColor(t.hover); c.drawRoundRect(r, 11, 11, p); }
                if (i > 0 && !on && sel != i - 1) { p.setColor(t.divider); c.drawRect(r.left - .5f, 12, r.left + .5f, h - 12, p); }
                int fg = !enabled[i] ? t.disabled : on ? 0xFFFFFFFF : t.text;
                tp.setColor(fg);
                float tw = tp.measureText(labels[i]), x = r.centerX() - (tw + 34) / 2;
                Ico.draw(c, icons[i], x + 12, h / 2, 24, fg);
                c.drawText(labels[i], x + 34, h / 2 + 6.5f, tp);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int n = labels.length;
            if (n == 0) return true;
            int i = (int) Math.max(0, Math.min(n - 1, (e.getX() - 3) / ((getWidth() - 6f) / n)));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: pressed = i; invalidate(); return true;
                case MotionEvent.ACTION_UP:
                    if (i == pressed && enabled[i] && i != sel) { sel = i; pick.picked(i); }
                    pressed = -1; invalidate(); return true;
                case MotionEvent.ACTION_CANCEL: pressed = -1; invalidate(); return true;
            }
            return true;
        }
    }

    public static class Tabs extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp;
        public String[] labels = {};
        public int sel;
        private final Pick pick;
        private float[] lx = new float[0], lw = new float[0];

        public Tabs(Context c, Pick pick) { super(c); this.pick = pick; tp = Ui.paint(c, 20, 600, 0); }

        public void set(String[] labels, int sel) { this.labels = labels; this.sel = sel; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float h = getHeight();
            p.setColor(t.divider);
            c.drawRect(0, h - 1, getWidth(), h, p);
            lx = new float[labels.length]; lw = new float[labels.length];
            float x = 4;
            for (int i = 0; i < labels.length; i++) {
                float w = tp.measureText(labels[i]);
                lx[i] = x; lw[i] = w;
                tp.setColor(i == sel ? t.text : t.text2);
                c.drawText(labels[i], x, h / 2 + 4, tp);
                if (i == sel) { p.setColor(t.accFill); c.drawRoundRect(new RectF(x - 4, h - 5, x + w + 4, h), 3, 3, p); }
                x += w + 44;
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                for (int i = 0; i < lx.length; i++) {
                    if (e.getX() >= lx[i] - 20 && e.getX() <= lx[i] + lw[i] + 20) { if (i != sel) { sel = i; invalidate(); pick.picked(i); } break; }
                }
            }
            return true;
        }
    }
}
