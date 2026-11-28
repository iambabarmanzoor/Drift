/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/** The navigation rail: brand mark, Music / Videos / Playlists / Settings, and the playing source. */
public class RailView extends View {
    public interface Host { void go(int page); }

    public static final String[] LABELS = { "Music", "Videos", "Playlists", "Settings" };
    private static final int[] ICONS = { Ico.MUSIC, Ico.VIDEO, Ico.PLIST, Ico.GEAR };
    private static final float[] TOPS = { 113, 220, 320, 423 };

    private final Host host;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), label, status;
    private final Path brandOuter = SvgPath.parse("M8 6.5c0-3 3.2-4.8 5.8-3.3l30 17.2c2.6 1.5 2.6 5.2 0 6.7l-30 17.2C11.2 45.8 8 44 8 41V6.5z");
    private final Path brandInner = SvgPath.parse("M19 17.5v12.6c0 1 1.1 1.6 2 1.1l11-6.3c.9-.5.9-1.7 0-2.2l-11-6.3c-.9-.5-2 .1-2 1.1z");
    private int page, pressed = -1;
    private String source = "No source";
    private int sourceIcon = Ico.UNIT;
    private boolean sourceLive;

    public RailView(Context c, Host host) {
        super(c);
        this.host = host;
        label = Ui.paint(c, 14, 600, 0);
        label.setTextAlign(Paint.Align.CENTER);
        status = Ui.paint(c, 14, 600, 0);
        status.setTextAlign(Paint.Align.CENTER);
    }

    public void setPage(int p) { page = p; invalidate(); }
    public void setSource(String name, int icon, boolean live) { source = name; sourceIcon = icon; sourceLive = live; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        Theme t = Theme.t;
        c.drawColor(t.rail);
        p.setColor(t.divider);
        c.drawRect(getWidth() - 1, 0, getWidth(), getHeight(), p);

        // brand mark (decorative)
        c.save();
        c.translate(34, 28);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5.5f);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setShader(new LinearGradient(0, 0, 50, 46, new int[] { 0xFFE8DAFF, 0xFFA875FF, 0xFF6A35C9 }, new float[] { 0, .55f, 1 }, Shader.TileMode.CLAMP));
        c.drawPath(brandOuter, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF4ECFF);
        c.drawPath(brandInner, p);
        c.restore();

        for (int i = 0; i < 4; i++) {
            RectF r = new RectF(11, TOPS[i], 107, TOPS[i] + 88);
            boolean on = i == page;
            if (on) {
                p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, t.selA, t.selB, Shader.TileMode.CLAMP));
                c.drawRoundRect(r, 16, 16, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(0x24FFFFFF);
                c.drawRoundRect(r, 16, 16, p);
                p.setStyle(Paint.Style.FILL);
            } else if (pressed == i) { p.setColor(t.hover); c.drawRoundRect(r, 16, 16, p); }
            int fg = on ? 0xFFFFFFFF : t.text2;
            Ico.draw(c, ICONS[i], r.centerX(), r.top + 34, 30, fg);
            label.setColor(fg);
            c.drawText(LABELS[i], r.centerX(), r.top + 70, label);
        }

        // source of the current song
        p.setColor(t.divider);
        c.drawRect(21, 594, 97, 595, p);
        Ico.draw(c, sourceIcon, 59, 630, 26, sourceLive ? t.text : t.text2);
        status.setColor(t.text2);
        float tw = status.measureText(source);
        c.drawText(source, 59 - (sourceLive ? 7 : 0), 668, status);
        if (sourceLive) { p.setColor(t.ok); c.drawCircle(59 - 7 + tw / 2 + 10, 663, 4, p); }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int hit = -1;
        for (int i = 0; i < 4; i++) if (e.getY() >= TOPS[i] && e.getY() <= TOPS[i] + 88) hit = i;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: pressed = hit; invalidate(); return true;
            case MotionEvent.ACTION_MOVE: if (hit != pressed) { pressed = -1; invalidate(); } return true;
            case MotionEvent.ACTION_UP:
                if (hit >= 0 && hit == pressed) host.go(hit);
                pressed = -1; invalidate(); return true;
            case MotionEvent.ACTION_CANCEL: pressed = -1; invalidate(); return true;
        }
        return true;
    }
}
