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
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * The library list: songs, groups (albums, artists, folders), section titles, grids of video and
 * playlist tiles, and action buttons, all as rows of one recycled list. Row sizes follow the design.
 */
public final class Rows {
    public static final int SONG = 0, GROUP = 1, SECTION = 2, TILES = 3, ACTIONS = 4, EMPTY = 5;

    public static final class Item {
        public int type;
        public Library.Song song;
        public String title, sub, key, badge;
        public int icon = -1;
        public boolean round;
        public List<Tile> tiles;
        public List<Ui.Btn> buttons;
        public Object data;
        public int cols;
    }

    public static final class Tile {
        public String title, sub, key, badge;
        public Library.Video video;
        public List<String> mosaic;   // song paths for a playlist mosaic
        public int smartIcon = -1;     // automatic playlists
        public boolean smartAlt, isNew;
        public float progress = -1;
    }

    public interface Host {
        void onSong(Item it);
        void onMore(Item it, View anchor);
        void onDownload(Item it);
        void onGroup(Item it);
        void onTile(Tile t);
        void onTileLong(Tile t);
        int currentSongHash();
        boolean playing();
    }

    // ------------------------------------------------------------ adapter

    public static final class Adapter extends BaseAdapter {
        private final Context ctx;
        private final Host host;
        public final List<Item> items = new ArrayList<>();
        public Adapter(Context c, Host h) { ctx = c; host = h; }
        public void set(List<Item> list) { items.clear(); items.addAll(list); notifyDataSetChanged(); }
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 6; }
        @Override public int getItemViewType(int i) { return items.get(i).type; }
        @Override public boolean isEnabled(int i) { return false; } // rows handle their own taps
        @Override public View getView(int i, View v, ViewGroup parent) {
            Item it = items.get(i);
            switch (it.type) {
                case SONG: { SongRow r = v instanceof SongRow ? (SongRow) v : new SongRow(ctx, host); r.bind(it); return r; }
                case GROUP: { GroupRow r = v instanceof GroupRow ? (GroupRow) v : new GroupRow(ctx, host); r.bind(it); return r; }
                case SECTION: { SectionRow r = v instanceof SectionRow ? (SectionRow) v : new SectionRow(ctx); r.bind(it); return r; }
                case TILES: { TileRow r = v instanceof TileRow ? (TileRow) v : new TileRow(ctx, host); r.bind(it); return r; }
                case ACTIONS: return actions(it);
                default: { EmptyRow r = v instanceof EmptyRow ? (EmptyRow) v : new EmptyRow(ctx); r.bind(it); return r; }
            }
        }
        private View actions(Item it) {
            LinearLayout l = new LinearLayout(ctx);
            l.setOrientation(LinearLayout.HORIZONTAL);
            l.setPadding(0, 2, 0, 16);
            for (Ui.Btn b : it.buttons) {
                if (b.getParent() != null) ((ViewGroup) b.getParent()).removeView(b);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(b.want(), 52);
                lp.rightMargin = 10;
                l.addView(b, lp);
            }
            l.setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 70));
            return l;
        }
    }

    // ------------------------------------------------------------ shared drawing

    static void thumb(Context c, Canvas cv, Library.Song s, RectF r, float radius, final View owner) {
        Bitmap b = s == null ? null : Art.cover(s.path, 120, new Art.Callback() { public void onArt() { owner.invalidate(); } });
        if (b != null) Art.drawCover(cv, b, r, radius);
        else Art.drawFallback(cv, r, radius);
    }

    // ------------------------------------------------------------ rows

    static class SongRow extends View {
        private final Host host;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t1, t2, du, badge;
        private Item it;
        private boolean pressed, morePressed, dlPressed;
        private Shader curShader;
        private Theme curTheme;
        private float curW;
        SongRow(Context c, Host h) {
            super(c);
            host = h;
            t1 = Ui.paint(c, 21, 600, 0);
            t2 = Ui.paint(c, 17, 400, 0);
            du = Ui.paint(c, 17, 400, 0);
            du.setTextAlign(Paint.Align.RIGHT);
            du.setFontFeatureSettings("tnum");
            badge = Ui.paint(c, 12, 700, 0);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 81));
        }
        void bind(Item i) { it = i; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            Library.Song s = it.song;
            float w = getWidth(), h = 78;
            boolean cur = s != null && s.path.hashCode() == host.currentSongHash();
            RectF r = new RectF(0, 0, w, h);
            if (cur) {
                if (curShader == null || curTheme != t || curW != w) { curShader = new LinearGradient(0, 0, w, 0, t.curA, t.curB, Shader.TileMode.CLAMP); curTheme = t; curW = w; }
                p.setShader(curShader);
                c.drawRoundRect(r, 12, 12, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(t.accBorder);
                c.drawRoundRect(new RectF(.5f, .5f, w - .5f, h - .5f), 12, 12, p);
                p.setStyle(Paint.Style.FILL);
            } else { p.setColor(pressed ? t.hover : t.rowBg); c.drawRoundRect(r, 12, 12, p); }
            thumb(getContext(), c, s, new RectF(16, 10, 74, 68), 8, this);
            float x = 90;
            if (cur) {
                boolean pl = host.playing();
                drawEq(c, x, 39, pl, t.text);
                x += 21 + 16;
                if (pl) postInvalidateDelayed(80); // the equaliser bars: about 12 frames a second is enough
            }
            boolean dl = "dl".equals(it.key);
            float shift = dl ? 52 : 0;
            float right = w - 6 - 52 - 12 - 52 - shift;
            if (it.badge != null) {
                float bw = badge.measureText(it.badge) + 14;
                RectF b = new RectF(right - bw - 12, 28, right - 12, 50);
                p.setColor(t.surface); c.drawRoundRect(b, 6, 6, p);
                badge.setColor(t.muted); c.drawText(it.badge, b.left + 7, 44, badge);
                right = b.left - 4;
            }
            t1.setColor(t.text);
            Ui.drawEllipsized(c, s.title, x, 36, right - x - 8, t1);
            t2.setColor(t.text2);
            Ui.drawEllipsized(c, s.byline(), x, 62, right - x - 8, t2);
            du.setColor(t.text2);
            c.drawText(s.durationMs > 0 ? Ui.time(s.durationMs) : "", w - 6 - 52 - 12 - shift, 46, du);
            if (dl) {
                OneDrive od = OneDrive.get(getContext());
                String id = OneDrive.idOf(s.path);
                float cx = w - 6 - 52 - 26, cy = 39;
                int pr = od.progress(id);
                if (dlPressed) { p.setColor(t.hover); c.drawRoundRect(new RectF(cx - 24, 15, cx + 24, 63), 12, 12, p); }
                if (od.downloaded(id)) Ico.draw(c, Ico.CHECK, cx, cy, 24, t.accFg);
                else if (pr >= 0) {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4);
                    p.setColor(t.seekRest); c.drawCircle(cx, cy, 11, p);
                    p.setColor(t.accFill); c.drawArc(new RectF(cx - 11, cy - 11, cx + 11, cy + 11), -90, 360 * pr / 100f, false, p);
                    p.setStyle(Paint.Style.FILL);
                } else Ico.draw(c, Ico.CLOUD_DL, cx, cy, 24, t.text2);
            }
            if (morePressed) { p.setColor(t.hover); c.drawRoundRect(new RectF(w - 58, 13, w - 6, 65), 12, 12, p); }
            Ico.draw(c, Ico.DOTS, w - 32, 39, 26, t.text);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            boolean onMore = e.getX() > getWidth() - 64;
            boolean onDl = "dl".equals(it.key) && !onMore && e.getX() > getWidth() - 64 - 56;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: if (onMore) morePressed = true; else if (onDl) dlPressed = true; else pressed = true; invalidate(); return true;
                case MotionEvent.ACTION_MOVE: return true;
                case MotionEvent.ACTION_CANCEL: pressed = morePressed = dlPressed = false; invalidate(); return true;
                case MotionEvent.ACTION_UP:
                    if (morePressed && onMore) host.onMore(it, this);
                    else if (dlPressed && onDl) host.onDownload(it);
                    else if (pressed && !onMore && !onDl) host.onSong(it);
                    pressed = morePressed = dlPressed = false; invalidate(); return true;
            }
            return true;
        }
    }

    private static final Paint EQ = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF EQR = new RectF();

    static void drawEq(Canvas c, float x, float cy, boolean playing, int color) {
        Paint p = EQ;
        p.setColor(color);
        float[] still = { 8, 16, 10 };
        long now = SystemClock.uptimeMillis();
        for (int i = 0; i < 3; i++) {
            float h = playing ? (float) (6 + 16 * (0.5 + 0.5 * Math.sin(now / 640.0 * Math.PI + i * 1.2))) : still[i];
            float bx = x + i * 8;
            EQR.set(bx, cy + 11 - h, bx + 5, cy + 11);
            c.drawRoundRect(EQR, 2, 2, p);
        }
    }

    static class GroupRow extends View {
        private final Host host;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t1, t2;
        private Item it;
        private boolean pressed;
        GroupRow(Context c, Host h) {
            super(c);
            host = h;
            t1 = Ui.paint(c, 21, 600, 0);
            t2 = Ui.paint(c, 17, 400, 0);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 81));
        }
        void bind(Item i) { it = i; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float w = getWidth();
            p.setColor(pressed ? t.hover : t.rowBg);
            c.drawRoundRect(new RectF(0, 0, w, 78), 12, 12, p);
            RectF th = new RectF(16, 10, 74, 68);
            if (it.icon >= 0) {
                p.setColor(t.surface); c.drawRoundRect(th, 8, 8, p);
                Ico.draw(c, it.icon, th.centerX(), th.centerY(), 28, t.accFg);
            } else if (it.round) {
                c.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addCircle(th.centerX(), th.centerY(), 29, android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                thumb(getContext(), c, it.song, th, 0, this);
                c.restore();
            } else thumb(getContext(), c, it.song, th, 8, this);
            t1.setColor(t.text);
            Ui.drawEllipsized(c, it.title, 90, 36, w - 90 - 60, t1);
            t2.setColor(t.text2);
            Ui.drawEllipsized(c, it.sub, 90, 62, w - 90 - 60, t2);
            Ico.draw(c, Ico.CHEV, w - 30, 39, 24, t.muted);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: pressed = true; invalidate(); return true;
                case MotionEvent.ACTION_CANCEL: pressed = false; invalidate(); return true;
                case MotionEvent.ACTION_UP: if (pressed) host.onGroup(it); pressed = false; invalidate(); return true;
            }
            return true;
        }
    }

    static class SectionRow extends View {
        private final Paint tp;
        private String text = "";
        SectionRow(Context c) {
            super(c);
            tp = Ui.paint(c, 13, 600, 0);
            tp.setLetterSpacing(0.09f);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40));
        }
        void bind(Item i) { text = i.title.toUpperCase(java.util.Locale.ROOT); invalidate(); }
        @Override protected void onDraw(Canvas c) { tp.setColor(Theme.t.muted); c.drawText(text, 6, 28, tp); }
    }

    static class EmptyRow extends View {
        private final Paint tp;
        private String text = "";
        EmptyRow(Context c) {
            super(c);
            tp = Ui.paint(c, 18, 400, 0);
            tp.setTextAlign(Paint.Align.CENTER);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 160));
        }
        void bind(Item i) { text = i.title; invalidate(); }
        @Override protected void onDraw(Canvas c) { tp.setColor(Theme.t.text2); c.drawText(text, getWidth() / 2f, 90, tp); }
    }

    /** A row of 2 video tiles or 3 playlist tiles. */
    static class TileRow extends View {
        private final Host host;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t1, t2, small;
        private Item it;
        private int pressed = -1;
        private boolean longFired;
        private final Runnable longPress = new Runnable() {
            @Override public void run() {
                if (pressed >= 0 && it != null && pressed < it.tiles.size()) { longFired = true; host.onTileLong(it.tiles.get(pressed)); }
                pressed = -1; invalidate();
            }
        };
        TileRow(Context c, Host h) {
            super(c);
            host = h;
            t1 = Ui.paint(c, 18, 600, 0);
            t2 = Ui.paint(c, 15, 400, 0);
            small = Ui.paint(c, 12, 700, 0xFFFFFFFF);
            small.setFontFeatureSettings("tnum");
        }
        void bind(Item i) {
            removeCallbacks(longPress); // the row is being reused for other tiles: drop a pending long-press
            pressed = -1;
            it = i;
            boolean video = it.tiles.size() > 0 && it.tiles.get(0).video != null || "video".equals(it.key);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, video ? (it.cols == 3 ? 290 : 240) : 262));
            invalidate();
        }
        private int cols() { return it.cols > 0 ? it.cols : "video".equals(it.key) ? 2 : 3; }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            int n = cols();
            float gap = 18, tw = (getWidth() - gap * (n - 1)) / n;
            for (int i = 0; i < it.tiles.size(); i++) {
                Tile tl = it.tiles.get(i);
                float x = i * (tw + gap);
                float ph = "video".equals(it.key) ? tw * 9 / 16f : tw;
                RectF pic = new RectF(x, 0, x + tw, ph);
                if (tl.isNew) {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(pressed == i ? t.accBorder : t.divider);
                    c.drawRoundRect(new RectF(x + 1, 1, x + tw - 1, ph - 1), 12, 12, p);
                    p.setStyle(Paint.Style.FILL);
                    Ico.draw(c, Ico.PLUS, pic.centerX(), pic.centerY() - 14, 36, t.accFg);
                    t2.setColor(t.text2);
                    float lw = t1.measureText(tl.title);
                    t1.setColor(t.text2);
                    c.drawText(tl.title, pic.centerX() - lw / 2, pic.centerY() + 30, t1);
                    continue;
                }
                if (tl.video != null) {
                    Bitmap b = Art.video(tl.video.path, new Art.Callback() { public void onArt() { invalidate(); } });
                    if (b != null) Art.drawCover(c, b, pic, 12);
                    else { p.setColor(t.surface); c.drawRoundRect(pic, 12, 12, p); Ico.draw(c, Ico.VIDEO, pic.centerX(), pic.centerY(), 40, t.muted); }
                    String badgeText = tl.badge;
                    if (OneDrive.isOd(tl.video.path)) { // live, so download progress needs only a redraw
                        OneDrive od = OneDrive.get(getContext());
                        String id = OneDrive.idOf(tl.video.path);
                        int pr = od.progress(id);
                        badgeText = od.downloaded(id) ? "Downloaded" : pr >= 0 ? "Downloading " + pr + "%" : "OneDrive";
                    }
                    if (badgeText != null) label(c, badgeText, pic.left + 8, pic.top + 8, false);
                    if (tl.video.durationMs > 0) label(c, Ui.time(tl.video.durationMs), pic.right - 8, pic.bottom - 8, true);
                    if (tl.progress > 0) {
                        p.setColor(t.accFill);
                        c.save(); android.graphics.Path cl = new android.graphics.Path(); cl.addRoundRect(pic, 12, 12, android.graphics.Path.Direction.CW); c.clipPath(cl);
                        c.drawRect(pic.left, pic.bottom - 4, pic.left + pic.width() * tl.progress, pic.bottom, p);
                        c.restore();
                    }
                } else if (tl.smartIcon >= 0) {
                    if (tl.smartAlt) { p.setShader(new LinearGradient(pic.left, pic.top, pic.right, pic.bottom, t.accSurf, t.rowBg, Shader.TileMode.CLAMP)); }
                    else p.setShader(new LinearGradient(pic.left, pic.top, pic.right, pic.bottom, t.selA, t.selB, Shader.TileMode.CLAMP));
                    c.drawRoundRect(pic, 12, 12, p);
                    p.setShader(null);
                    if (tl.smartAlt) { p.setStyle(Paint.Style.STROKE); p.setColor(t.divider); c.drawRoundRect(pic, 12, 12, p); p.setStyle(Paint.Style.FILL); }
                    Ico.draw(c, tl.smartIcon, pic.centerX(), pic.centerY(), 56, tl.smartAlt ? t.accFg : 0xFFFFFFFF);
                } else {
                    c.save();
                    android.graphics.Path cl = new android.graphics.Path();
                    cl.addRoundRect(pic, 12, 12, android.graphics.Path.Direction.CW);
                    c.clipPath(cl);
                    float hw = tw / 2;
                    for (int k = 0; k < 4; k++) {
                        RectF cell = new RectF(x + (k % 2) * hw, (k / 2) * hw, x + (k % 2) * hw + hw, (k / 2) * hw + hw);
                        if (tl.mosaic != null && k < tl.mosaic.size()) {
                            Library.Song s = Library.get(getContext()).find(tl.mosaic.get(k));
                            thumb(getContext(), c, s, cell, 0, this);
                        } else { p.setColor(t.surface); c.drawRect(cell, p); }
                    }
                    c.restore();
                }
                if (pressed == i) { p.setColor(0x33000000); c.drawRoundRect(pic, 12, 12, p); }
                t1.setColor(t.text);
                Ui.drawEllipsized(c, tl.title, x + 2, ph + 30, tw - 4, t1);
                t2.setColor(t.text2);
                Ui.drawEllipsized(c, tl.sub, x + 2, ph + 54, tw - 4, t2);
            }
        }
        private void label(Canvas c, String s, float x, float y, boolean alignRight) {
            float w = small.measureText(s) + 14;
            RectF r = alignRight ? new RectF(x - w, y - 22, x, y) : new RectF(x, y, x + w, y + 22);
            p.setColor(0xA8000000);
            c.drawRoundRect(r, 6, 6, p);
            c.drawText(s, r.left + 7, r.bottom - 6.5f, small);
        }
        private int hit(float x) {
            int n = cols();
            float gap = 18, tw = (getWidth() - gap * (n - 1)) / n;
            int i = (int) (x / (tw + gap));
            return i < it.tiles.size() && x - i * (tw + gap) <= tw ? i : -1;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: pressed = hit(e.getX()); longFired = false; if (pressed >= 0) postDelayed(longPress, 550); invalidate(); return true;
                case MotionEvent.ACTION_CANCEL: removeCallbacks(longPress); pressed = -1; invalidate(); return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPress);
                    int h = hit(e.getX());
                    if (!longFired && h >= 0 && h == pressed) host.onTile(it.tiles.get(h));
                    pressed = -1; invalidate(); return true;
            }
            return true;
        }
    }
}
