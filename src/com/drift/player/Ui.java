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
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

/**
 * Small building blocks shared by every screen. All sizes are design pixels on the 1280 x 720
 * canvas (the whole screen is scaled to fit the unit), so they match the design handoff exactly.
 */
public final class Ui {
    private Ui() { }

    public static TextView text(Context c, float size, int weight, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        t.setTypeface(weight >= 700 ? Fonts.bold(c) : weight >= 600 ? Fonts.semibold(c) : Fonts.regular(c));
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static GradientDrawable box(int fill, float radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (stroke != 0) g.setStroke(1, stroke);
        return g;
    }

    public static Typeface font(Context c, int weight) { return weight >= 700 ? Fonts.bold(c) : weight >= 600 ? Fonts.semibold(c) : Fonts.regular(c); }

    /** Text paint with the app font. */
    public static Paint paint(Context c, float size, int weight, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(font(c, weight));
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }

    /** Draw text truncated with an ellipsis to fit max width; returns the drawn width. */
    public static float drawEllipsized(Canvas c, String s, float x, float y, float max, Paint p) {
        if (s == null) return 0;
        if (p.measureText(s) <= max) { c.drawText(s, x, y, p); return p.measureText(s); }
        String e = "…";
        int n = p.breakText(s, true, Math.max(0, max - p.measureText(e)), null);
        String t = s.substring(0, Math.max(0, n)).trim() + e;
        c.drawText(t, x, y, p);
        return p.measureText(t);
    }

    /** A pressable view: subclasses draw themselves; a click fires on tap with a short pressed state. */
    public abstract static class Tap extends View {
        protected boolean pressed;
        protected boolean enabled = true;
        public Tap(Context c) { super(c); setClickable(true); }
        public void setOn(boolean e) { enabled = e; invalidate(); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!enabled) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: pressed = true; invalidate(); return true;
                case MotionEvent.ACTION_CANCEL: pressed = false; invalidate(); return true;
                case MotionEvent.ACTION_MOVE:
                    boolean in = e.getX() >= 0 && e.getY() >= 0 && e.getX() <= getWidth() && e.getY() <= getHeight();
                    if (in != pressed) { pressed = in; invalidate(); }
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean was = pressed;
                    pressed = false; invalidate();
                    if (was) performClick();
                    return true;
            }
            return true;
        }
    }

    /** Pill button: filled (accent gradient) or ghost (outline), optional leading icon. */
    public static class Btn extends Tap {
        public String label;
        public int icon = -1;
        public boolean ghost;
        private final Paint tp, bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        public Btn(Context c, String label, int icon, boolean ghost) {
            super(c);
            this.label = label; this.icon = icon; this.ghost = ghost;
            tp = paint(c, 17, 700, 0);
        }
        public int want() { return (int) (48 + tp.measureText(label) + (icon >= 0 ? 32 : 0)); }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float h = getHeight(), w = getWidth();
            r.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            bp.setShader(null);
            if (!enabled) { bp.setStyle(Paint.Style.FILL); bp.setColor(t.surface); c.drawRoundRect(r, h / 2, h / 2, bp); }
            else if (ghost) {
                bp.setStyle(Paint.Style.FILL); bp.setColor(pressed ? t.hover : 0);
                c.drawRoundRect(r, h / 2, h / 2, bp);
                bp.setStyle(Paint.Style.STROKE); bp.setStrokeWidth(1); bp.setColor(t.divider);
                c.drawRoundRect(r, h / 2, h / 2, bp);
            } else {
                bp.setStyle(Paint.Style.FILL);
                bp.setShader(new LinearGradient(0, 0, w, h, t.selA, t.selB, Shader.TileMode.CLAMP));
                c.drawRoundRect(r, h / 2, h / 2, bp);
                bp.setShader(null);
                if (pressed) { bp.setColor(0x22000000); c.drawRoundRect(r, h / 2, h / 2, bp); }
            }
            int fg = !enabled ? t.disabled : ghost ? t.text : 0xFFFFFFFF;
            tp.setColor(fg);
            float tw = tp.measureText(label), iw = icon >= 0 ? 32 : 0, x = (w - tw - iw) / 2;
            if (icon >= 0) Ico.draw(c, icon, x + 11, h / 2, 22, fg);
            c.drawText(label, x + iw, h / 2 + 6, tp);
        }
    }

    /** Square icon button with a thin outline (search, back, close). */
    public static class IconBtn extends Tap {
        public int icon;
        public boolean outline = true;
        public int size = 26;
        private final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        public IconBtn(Context c, int icon) { super(c); this.icon = icon; }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            r.set(0.5f, 0.5f, getWidth() - 0.5f, getHeight() - 0.5f);
            if (pressed) { bp.setStyle(Paint.Style.FILL); bp.setColor(t.hover); c.drawRoundRect(r, 12, 12, bp); }
            if (outline) { bp.setStyle(Paint.Style.STROKE); bp.setStrokeWidth(1); bp.setColor(t.divider); c.drawRoundRect(r, 12, 12, bp); }
            Ico.draw(c, icon, getWidth() / 2f, getHeight() / 2f, size, enabled ? t.text : t.disabled);
        }
    }

    /** On/off switch. */
    public static class Toggle extends Tap {
        public boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        public Toggle(Context c, boolean on) { super(c); this.on = on; }
        @Override public boolean performClick() { on = !on; invalidate(); return super.performClick(); }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float w = getWidth(), h = getHeight();
            p.setColor(on ? t.accFill : t.seekRest);
            c.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, p);
            // knob: white, or dark when the track itself is very light (Monochrome's white accent)
            p.setColor(on && light(t.accFill) ? t.canvas : 0xFFFFFFFF);
            float r = h / 2 - 4;
            c.drawCircle(on ? w - 4 - r : 4 + r, h / 2, r, p);
        }
    }

    /** True for very light colours (white text or knobs wouldn't show on them). */
    public static boolean light(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return (0.299 * r + 0.587 * g + 0.114 * b) > 200;
    }

    /** Centre text vertically in a TextView row. */
    public static TextView label(Context c, String s, float size, int weight, int color) {
        TextView t = text(c, size, weight, color);
        t.setText(s);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    public static String time(long ms) {
        if (ms < 0) return "–:––";
        long s = ms / 1000, h = s / 3600, m = (s % 3600) / 60, x = s % 60;
        return h > 0 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, x) : String.format(java.util.Locale.ROOT, "%d:%02d", m, x);
    }
}
