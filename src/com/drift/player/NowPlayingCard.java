/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.FrameLayout;

/**
 * The Now Playing card on the right: cover, title, waveform, seek bar and the transport controls,
 * laid out as in the design handoff (474 x 610 design px). Everything reads from the player service.
 */
public class NowPlayingCard extends FrameLayout {
    public interface Host { void openQueue(); void toast(String s); void liked(); }

    private static final float W = 474, H = 610;
    private final Host host;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title, by, times, pill;
    private final RectF r = new RectF(), cover = new RectF(127, 44, 347, 264);
    private final float[] wave = new float[46];
    private final float[] btnX = new float[5];
    private final float btnY = 554;
    private int down = -1; // which control is pressed
    private boolean dragging;
    private long dragPos;
    private float vinylAngle;
    private long lastFrame;
    private Shader waveShader;
    private Theme waveTheme;
    private final RectF tmp = new RectF();
    private final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    static final int B_SHUF = 0, B_PREV = 1, B_PLAY = 2, B_NEXT = 3, B_REP = 4, B_QUEUE = 5, B_LIKE = 6, B_SEEK = 7;

    public NowPlayingCard(Context c, Host host) {
        super(c);
        this.host = host;
        setWillNotDraw(false);
        title = Ui.paint(c, 30, 700, 0);
        title.setLetterSpacing(-0.02f);
        by = Ui.paint(c, 19, 400, 0);
        times = Ui.paint(c, 17, 400, 0);
        times.setFontFeatureSettings("tnum");
        pill = Ui.paint(c, 14, 600, 0);
        for (int i = 0; i < wave.length; i++) {
            float e = (float) Math.sin(i / (float) (wave.length - 1) * Math.PI);
            float rr = (float) ((Math.sin(i * 2.3) + Math.sin(i * .7 + 1) + 2) / 4);
            wave[i] = Math.max(.08f, e * (.25f + .75f * rr));
        }
        float left = 24 + 30, right = W - 24 - 30, step = (right - left) / 4f;
        for (int i = 0; i < 5; i++) btnX[i] = left + step * i;
    }

    /** Something changed (song, setting, theme): redraw, and re-read the settings the card uses. */
    public void refresh() { vinylOn = getContext().getSharedPreferences("player", 0).getBoolean("vinyl", true); invalidate(); }

    private boolean vinylOn = true;

    @Override protected void onDraw(Canvas c) {
        Theme t = Theme.t;
        PlayerService ps = PlayerService.get();
        Library.Song s = ps == null ? null : ps.current();
        boolean playing = ps != null && ps.uiPlayingIntent();
        boolean reallyPlaying = ps != null && ps.uiPlaying(); // read once per frame, not once per waveform bar
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0 : Math.min(100, now - lastFrame) / 1000f;
        lastFrame = now;

        // backdrop (gradient, glow, ribbons, border) is drawn once per theme into a bitmap
        if (backdrop == null || Theme.t != backdropTheme) { backdrop = makeBackdrop(); backdropTheme = Theme.t; }
        c.drawBitmap(backdrop, 0, 0, null);

        // pill: another app is speaking (ducked), or streaming from OneDrive
        if (ps != null && (ps.ducked() || ps.streaming())) {
            String txt = ps.ducked() ? "Another app is speaking" : "Streaming from OneDrive";
            float tw = pill.measureText(txt);
            r.set(16, 16, 16 + 14 + 18 + 8 + tw + 14, 56);
            p.setColor(t.accSurf); c.drawRoundRect(r, 20, 20, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(t.accBorder); c.drawRoundRect(r, 20, 20, p); p.setStyle(Paint.Style.FILL);
            Ico.draw(c, ps.ducked() ? Ico.NAV : Ico.CLOUD, 16 + 14 + 9, 36, 18, t.accFg);
            pill.setColor(t.accFg); c.drawText(txt, 16 + 14 + 18 + 8, 41, pill);
        }

        // queue button
        if (down == B_QUEUE) { p.setColor(t.hover); r.set(W - 62, 14, W - 14, 62); c.drawRoundRect(r, 12, 12, p); }
        Ico.draw(c, Ico.QUEUE, W - 38, 38, 24, t.text2);

        // cover
        Bitmap art = ps == null ? null : ps.art();
        boolean vinyl = s != null && art == null && vinylOn;
        if (!vinyl) { // the square cover's shadow (a round record doesn't get one)
            p.setColor(0x55050310);
            r.set(cover.left + 6, cover.top + 16, cover.right - 6, cover.bottom + 20);
            c.drawRoundRect(r, 20, 20, p);
        }
        if (art != null) Art.drawCover(c, art, cover, 20);
        else if (vinyl) {
            if (playing) vinylAngle = (vinylAngle + dt * 60) % 360;
            c.save();
            c.rotate(vinylAngle, cover.centerX(), cover.centerY());
            c.drawBitmap(Art.vinyl((int) cover.width()), null, cover, bp); // drawn once, then only turned
            c.restore();
        } else Art.drawFallback(c, cover, 20);

        // title + byline
        String tt = s == null ? "Nothing playing" : s.title;
        title.setColor(t.text);
        Ui.drawEllipsized(c, tt, 32, 290 + 30, W - 32 - 86, title);
        String b;
        int bc = t.text2;
        if (ps != null && ps.error() != null) { b = ps.error(); bc = t.error; }
        else if (ps != null && ps.pausedForOtherApp()) b = "Paused while another app plays sound";
        else if (ps != null && ps.buffering()) b = "Buffering… slow connection";
        else if (ps != null && ps.loading()) b = ps.streaming() ? "Connecting to OneDrive…" : "Loading…";
        else b = s == null ? "Choose a song to start" : s.byline();
        by.setColor(bc);
        Ui.drawEllipsized(c, b, 32, 330 + 20, W - 32 - 86, by);

        // like
        boolean liked = s != null && Store.get(getContext()).isLiked(s.path);
        if (down == B_LIKE) { p.setColor(t.hover); r.set(W - 78, 296, W - 22, 352); c.drawRoundRect(r, 12, 12, p); }
        Ico.draw(c, liked ? Ico.HEART_F : Ico.HEART, W - 50, 324, 34, s == null ? t.disabled : liked ? t.accFg : t.text);

        // waveform: gently moving while music plays, still when paused
        float wl = 44, wr = W - 44, wy = 374 + 27, gap = (wr - wl) / (wave.length - 1);
        if (waveShader == null || t != waveTheme) { waveShader = new LinearGradient(0, 374, 0, 428, t.wave2, t.wave1, Shader.TileMode.CLAMP); waveTheme = t; }
        p.setShader(waveShader);
        p.setAlpha(s == null ? 90 : 255);
        double ph = now / 1100.0 * Math.PI;
        float duckK = ps != null && ps.ducked() ? .45f : 1f;
        for (int i = 0; i < wave.length; i++) {
            float k = reallyPlaying ? (float) (0.78 + 0.22 * Math.sin(ph + i * 0.9)) : 0.78f;
            float h = Math.max(3, 54 * wave[i] * k * duckK);
            float x = wl + gap * i;
            tmp.set(x - 1.75f, wy - h / 2, x + 1.75f, wy + h / 2);
            c.drawRoundRect(tmp, 2, 2, p);
        }
        p.setShader(null);
        p.setAlpha(255);

        // seek bar
        long dur = ps == null ? 0 : ps.duration();
        long pos = dragging ? dragPos : ps == null ? 0 : ps.uiPosition();
        float sl = 24 + 8, sr = W - 24 - 8, sy = 440 + 20;
        float frac = dur > 0 ? Math.min(1f, pos / (float) dur) : 0;
        p.setColor(t.seekRest);
        r.set(sl, sy - 3.5f, sr, sy + 3.5f);
        c.drawRoundRect(r, 4, 4, p);
        if (s != null) {
            float fx = sl + (sr - sl) * frac;
            p.setShader(seekShader(t, sl, sr));
            r.set(sl, sy - 3.5f, Math.max(sl + 7, fx), sy + 3.5f);
            c.drawRoundRect(r, 4, 4, p);
            p.setShader(null);
            p.setColor(0x59000000); c.drawCircle(fx, sy + 2, 12.5f, p);
            p.setColor(0xFFFFFFFF); c.drawCircle(fx, sy, 12, p);
        }
        times.setColor(t.text2);
        String a = s == null ? "–:––" : Ui.time(pos), z = s == null || dur <= 0 ? "–:––" : Ui.time(dur);
        c.drawText(a, 32, 482 + 17, times);
        c.drawText(z, W - 32 - times.measureText(z), 482 + 17, times);

        // transport
        boolean shuf = ps != null && ps.shuffle();
        int rep = ps == null ? PlayerService.REPEAT_OFF : ps.repeat();
        drawBtn(c, B_SHUF, Ico.SHUFFLE, 30, shuf ? t.accFg : t.text, shuf);
        drawBtn(c, B_PREV, Ico.PREV, 34, s == null ? t.disabled : t.text, false);
        drawBtn(c, B_NEXT, Ico.NEXT, 34, ps != null && ps.hasNext() ? t.text : t.disabled, false);
        drawBtn(c, B_REP, Ico.REPEAT, 30, rep != PlayerService.REPEAT_OFF ? t.accFg : t.text, rep != PlayerService.REPEAT_OFF);
        if (rep == PlayerService.REPEAT_ONE) {
            if (onePaint == null) { onePaint = Ui.paint(getContext(), 11, 700, t.accFg); onePaint.setTextAlign(Paint.Align.CENTER); }
            onePaint.setColor(t.accFg);
            c.drawText("1", btnX[B_REP], btnY + 4, onePaint);
        }
        // play / pause
        float px = btnX[B_PLAY], rad = 41;
        if (s == null) { p.setColor(t.surface); c.drawCircle(px, btnY, rad, p); }
        else {
            // soft glow under the button (a blurred shadow; hard-edged shadows aren't available on Android 8's renderer)
            playShaders(t, px, btnY, rad);
            p.setShader(glowShader);
            c.drawCircle(px, btnY + 7, rad + 18, p);
            p.setShader(playShader);
            c.drawCircle(px, btnY, rad, p);
            p.setShader(null);
            if (down == B_PLAY) { p.setColor(0x26000000); c.drawCircle(px, btnY, rad, p); }
        }
        int pc = s == null ? t.disabled : t.playIcon;
        if (ps != null && ps.loading()) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.5f); p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor((pc & 0x00FFFFFF) | 0x4D000000); c.drawCircle(px, btnY, 16, p);
            p.setColor(pc);
            float st = (now % 900) / 900f * 360;
            r.set(px - 16, btnY - 16, px + 16, btnY + 16);
            c.drawArc(r, st, 90, false, p);
            p.setStyle(Paint.Style.FILL);
        } else Ico.draw(c, playing ? Ico.PAUSE : Ico.PLAY, px, btnY, 38, pc);

        // 25 frames a second while something moves (record, waveform, spinner); nothing at all when paused
        if (playing || dragging || (ps != null && ps.loading())) postInvalidateDelayed(40);
        else lastFrame = 0;
    }

    private Bitmap backdrop;
    private Theme backdropTheme;

    // Gradients are made once per theme (and size), not on every frame: the card redraws about 30 times a second.
    private Shader seekFill, glowShader, playShader;
    private Theme seekTheme, playTheme;
    private float seekL, seekR, playX, playY;
    private Paint onePaint;

    private Shader seekShader(Theme t, float sl, float sr) {
        if (seekFill == null || t != seekTheme || sl != seekL || sr != seekR) {
            seekFill = new LinearGradient(sl, 0, sr, 0, t.wave1, t.accFill, Shader.TileMode.CLAMP);
            seekTheme = t; seekL = sl; seekR = sr;
        }
        return seekFill;
    }

    private void playShaders(Theme t, float px, float py, float rad) {
        if (playShader != null && t == playTheme && px == playX && py == playY) return;
        playTheme = t; playX = px; playY = py;
        int glow = Theme.MONO.equals(t.id) ? 0x70000000 : (t.playB & 0x00FFFFFF) | 0x66000000; // a soft glow: hard shadows aren't available on Android 8's renderer
        glowShader = new RadialGradient(px, py + 7, rad + 18, new int[] { glow, glow, 0 }, new float[] { 0f, 0.62f, 1f }, Shader.TileMode.CLAMP);
        playShader = new LinearGradient(px - rad, py - rad, px + rad, py + rad, t.playA, t.playB, Shader.TileMode.CLAMP);
    }

    private Bitmap makeBackdrop() {
        Theme t = Theme.t;
        Bitmap b = Bitmap.createBitmap((int) W, (int) H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF rr = new RectF(0, 0, W, H);
        q.setShader(new LinearGradient(0, 0, 0, H, t.card1, t.card2, Shader.TileMode.CLAMP));
        c.drawRoundRect(rr, 20, 20, q);
        q.setShader(new RadialGradient(W / 2, H * .3f, 300, t.cardGlow, 0, Shader.TileMode.CLAMP));
        c.drawRoundRect(rr, 20, 20, q);
        q.setShader(new LinearGradient(0, 0, W, 0, new int[] { 0, (t.wave2 & 0x00FFFFFF) | 0x5A000000, 0 }, null, Shader.TileMode.CLAMP));
        Path ribbon = new Path();
        ribbon.moveTo(0, 224); ribbon.cubicTo(90, 204, 120, 94, 237, 144); ribbon.cubicTo(354, 194, 394, 94, 474, 74);
        ribbon.lineTo(474, 104); ribbon.cubicTo(394, 134, 354, 184, 237, 174); ribbon.cubicTo(120, 164, 80, 234, 0, 254); ribbon.close();
        c.drawPath(ribbon, q);
        q.setShader(null);
        q.setStyle(Paint.Style.STROKE); q.setStrokeWidth(1); q.setColor(t.divider);
        c.drawRoundRect(new RectF(0.5f, 0.5f, W - 0.5f, H - 0.5f), 20, 20, q);
        return b;
    }

    private void drawBtn(Canvas c, int which, int icon, float size, int color, boolean dot) {
        float x = btnX[which];
        if (down == which) { p.setColor(Theme.t.hover); r.set(x - 30, btnY - 30, x + 30, btnY + 30); c.drawRoundRect(r, 12, 12, p); }
        Ico.draw(c, icon, x, btnY, size, color);
        if (dot) { p.setColor(Theme.t.accFg); c.drawCircle(x, btnY + 26, 2.5f, p); }
    }

    private int hit(float x, float y) {
        if (x > W - 66 && y < 66) return B_QUEUE;
        if (x > W - 82 && y > 290 && y < 356) return B_LIKE;
        if (y > 430 && y < 480 && x > 16 && x < W - 16) return B_SEEK;
        if (y > btnY - 44 && y < btnY + 44) {
            for (int i = 0; i < 5; i++) if (Math.abs(x - btnX[i]) < (i == B_PLAY ? 46 : 36)) return i;
        }
        return -1;
    }

    private long seekValue(float x) {
        PlayerService ps = PlayerService.get();
        long dur = ps == null ? 0 : ps.duration();
        float sl = 32, sr = W - 32;
        float f = Math.max(0, Math.min(1, (x - sl) / (sr - sl)));
        return (long) (f * dur);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        PlayerService ps = PlayerService.get();
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = hit(x, y);
                if (down == B_SEEK) {
                    if (ps == null || ps.current() == null || ps.duration() <= 0) { down = -1; return true; }
                    dragging = true; dragPos = seekValue(x);
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) { dragPos = seekValue(x); invalidate(); }
                else if (down >= 0 && hit(x, y) != down) { down = -1; invalidate(); }
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false; down = -1; invalidate(); return true;
            case MotionEvent.ACTION_UP:
                int d = down;
                down = -1;
                if (dragging) { dragging = false; if (ps != null) ps.seekTo(dragPos); invalidate(); return true; }
                if (ps != null && d >= 0) act(ps, d);
                invalidate();
                return true;
        }
        return true;
    }

    private void act(PlayerService ps, int d) {
        Library.Song s = ps.current();
        switch (d) {
            case B_SHUF: ps.setShuffle(!ps.shuffle()); break;
            case B_PREV: ps.previous(); break;
            case B_PLAY: if (s != null) ps.toggle(); break;
            case B_NEXT: ps.next(); break;
            case B_REP: ps.cycleRepeat(); break;
            case B_QUEUE: host.openQueue(); break;
            case B_LIKE:
                if (s != null) {
                    boolean on = Store.get(getContext()).toggleLiked(s.path);
                    host.toast(on ? "Added to Liked songs" : "Removed from Liked songs");
                    host.liked();
                }
                break;
        }
    }
}
