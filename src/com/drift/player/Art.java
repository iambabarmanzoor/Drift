/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;

import java.io.File;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cover art and video thumbnails, loaded off the main thread and kept in a small memory cache,
 * plus the code-drawn fallback cover and the spinning record used when a song has no artwork.
 */
public final class Art {
    public interface Callback { void onArt(); }

    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static final HashSet<String> NONE = new HashSet<>(), PENDING = new HashSet<>();
    /**
     * Newest request first, and only the latest 48 kept: when you scroll quickly, the covers on screen
     * load first and the ones that scrolled away are dropped.
     */
    private static final java.util.concurrent.LinkedBlockingDeque<Runnable> JOBS = new java.util.concurrent.LinkedBlockingDeque<Runnable>() {
        @Override public boolean offer(Runnable r) {
            boolean ok = super.offerFirst(r);
            while (size() > 48) { Runnable old = pollLast(); if (old instanceof Job) dropPending(((Job) old).key); }
            return ok;
        }
    };
    private static final ExecutorService IO = new java.util.concurrent.ThreadPoolExecutor(2, 2, 30, java.util.concurrent.TimeUnit.SECONDS, JOBS);

    private abstract static class Job implements Runnable { final String key; Job(String k) { key = k; } }

    private static void dropPending(final String key) { MAIN.post(new Runnable() { @Override public void run() { PENDING.remove(key); } }); }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Embedded or folder cover for a song, or null (loading starts in the background; cb runs when ready). */
    public static Bitmap cover(final String path, final int px, final Callback cb) {
        return load("c" + px + ":" + path, cb, new Loader() { public Bitmap run() { return Library.cover(path, px); } });
    }

    /** First-frame thumbnail of a video, or null while it loads. */
    public static Bitmap video(final String path, final Callback cb) {
        return load("v:" + path, cb, new Loader() {
            public Bitmap run() {
                if (OneDrive.isOd(path)) return Library.cover(path, 320);
                try { return ThumbnailUtils.createVideoThumbnail(path, MediaStore.Video.Thumbnails.MINI_KIND); }
                catch (Throwable t) { return null; }
            }
        });
    }

    public static boolean hasNoArt(String path, int px) { return NONE.contains("c" + px + ":" + path); }

    private interface Loader { Bitmap run(); }

    private static Bitmap load(final String key, final Callback cb, final Loader l) {
        Bitmap b = CACHE.get(key);
        if (b != null || NONE.contains(key)) return b;
        if (PENDING.add(key)) {
            IO.execute(new Job(key) {
                @Override public void run() {
                    final Bitmap got = l.run();
                    MAIN.post(new Runnable() {
                        @Override public void run() {
                            PENDING.remove(key);
                            if (got == null) NONE.add(key); else CACHE.put(key, got);
                            if (cb != null) cb.onArt();
                        }
                    });
                }
            });
        }
        return null;
    }

    /** A drive came or went: try covers again. */
    public static void forget() { NONE.clear(); }

    // ------------------------------------------------------------ drawing

    private static final Paint FP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint BP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final android.graphics.Matrix M = new android.graphics.Matrix();

    /**
     * The fallback cover is drawn once per size and theme into a bitmap and then just copied to the screen.
     * Live rounded clipping (clipPath) on a row that redraws many times a second flickers on some GPUs.
     */
    private static final android.util.LongSparseArray<Bitmap> FALLBACKS = new android.util.LongSparseArray<>();
    private static Theme fallbackTheme;

    /** The Drift fallback cover (gradient with fine stripes) with rounded corners. */
    public static void drawFallback(Canvas c, RectF r, float radius) {
        int w = Math.max(1, Math.round(r.width())), h = Math.max(1, Math.round(r.height()));
        if (fallbackTheme != Theme.t) { FALLBACKS.clear(); fallbackTheme = Theme.t; }
        long key = (long) w << 32 | (long) h << 12 | Math.round(radius); // no strings built while drawing
        Bitmap b = FALLBACKS.get(key);
        if (b == null) { b = makeFallback(w, h, radius); FALLBACKS.put(key, b); }
        c.drawBitmap(b, null, r, BP);
    }

    private static Bitmap makeFallback(int w, int h, float radius) {
        Theme t = Theme.t;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b); // software canvas: drawing happens once, off the hot path
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, w, h, new int[] { t.selA, t.curB, t.rowBg }, new float[] { 0f, .56f, 1f }, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(0, 0, w, h), radius, radius, p);
        p.setShader(null);
        p.setColor(0x3DE8D4FF);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)); // stripes stay inside the rounded shape
        float step = h / 11f;
        for (float y = h - step * .9f; y > 0; y -= step) c.drawRect(0, y, w, y + step * .18f, p);
        return b;
    }

    private static Bitmap vinylBmp;
    private static Theme vinylTheme;

    /** The record as a bitmap, drawn once per size and theme; the card only rotates it (cheap on any GPU). */
    public static Bitmap vinyl(int size) {
        if (vinylBmp == null || vinylTheme != Theme.t || vinylBmp.getWidth() != size) {
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            drawVinyl(new Canvas(b), size / 2f, size / 2f, size / 2f, 0);
            vinylBmp = b; vinylTheme = Theme.t;
        }
        return vinylBmp;
    }

    /** A vinyl record (grooves, sheen, accent label) centred at cx, cy. */
    public static void drawVinyl(Canvas c, float cx, float cy, float rad, float angle) {
        Theme t = Theme.t;
        FP.setShader(null);
        FP.setStyle(Paint.Style.FILL);
        FP.setColor(0xFF141218);
        c.drawCircle(cx, cy, rad, FP);
        FP.setStyle(Paint.Style.STROKE);
        FP.setStrokeWidth(Math.max(1f, rad / 90f));
        for (float g = rad * .96f; g > rad * .36f; g -= rad / 26f) {
            FP.setColor(((int) (g / (rad / 26f)) % 2 == 0) ? 0xFF1E1B24 : 0xFF19161E);
            c.drawCircle(cx, cy, g, FP);
        }
        FP.setStyle(Paint.Style.FILL);
        c.save();
        c.rotate(angle, cx, cy);
        FP.setColor(0x12FFFFFF);
        RectF o = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawArc(o, -40, 26, true, FP);
        c.drawArc(o, 140, 18, true, FP);
        c.restore();
        FP.setColor(t.accFill);
        c.drawCircle(cx, cy, rad * .33f, FP);
        FP.setColor(0xFF0D0C12);
        c.drawCircle(cx, cy, rad * .05f, FP);
    }

    /** Draw a bitmap cropped to fill r (cover fit) with rounded corners, without clipping the canvas. */
    public static void drawCover(Canvas c, Bitmap b, RectF r, float radius) {
        float bw = b.getWidth(), bh = b.getHeight(), s = Math.max(r.width() / bw, r.height() / bh);
        M.setScale(s, s);
        M.postTranslate(r.centerX() - bw * s / 2, r.centerY() - bh * s / 2);
        android.graphics.BitmapShader sh = new android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        sh.setLocalMatrix(M);
        BP.setShader(sh);
        c.drawRoundRect(r, radius, radius, BP);
        BP.setShader(null);
    }

    /** Decode an image file scaled to about max px. */
    static Bitmap decode(File f, int max) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        int s = 1;
        while (o.outWidth / (s * 2) >= max && o.outHeight / (s * 2) >= max) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        return fit(BitmapFactory.decodeFile(f.getAbsolutePath(), o2), max);
    }

    /** Scale down to at most max px on the longer side (keeps memory and the media session small). */
    static Bitmap fit(Bitmap b, int max) {
        if (b == null) return null;
        int w = b.getWidth(), h = b.getHeight(), m = Math.max(w, h);
        if (m <= max) return b;
        float sc = max / (float) m;
        Bitmap out = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * sc)), Math.max(1, Math.round(h * sc)), true);
        if (out != b) b.recycle();
        return out;
    }

    static Bitmap embedded(String path, int max) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(path);
            byte[] pic = m.getEmbeddedPicture();
            if (pic == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            int s = 1;
            while (o.outWidth / (s * 2) >= max && o.outHeight / (s * 2) >= max) s *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = s;
            return fit(BitmapFactory.decodeByteArray(pic, 0, pic.length, o2), max);
        } catch (Throwable t) {
            return null;
        } finally {
            try { m.release(); } catch (Throwable ignored) { }
        }
    }
}
