/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.HashMap;

/**
 * The app's icons: the same 24 x 24 vector shapes as the design preview, drawn with 2 px round
 * strokes (outline icons) or filled (transport glyphs). Shapes are parsed once and cached.
 */
public final class Ico {
    public static final int MUSIC = 0, VIDEO = 1, PLIST = 2, GEAR = 3, USB = 4, UNIT = 5, LAYERS = 6, CLOUD = 7, CLOUD_DL = 8,
            CHECK = 9, SEARCH = 10, X = 11, DOTS = 12, CHEV = 13, BACK = 14, QUEUE = 15, SHUFFLE = 16, REPEAT = 17,
            PREV = 18, NEXT = 19, PLAY = 20, PAUSE = 21, HEART = 22, HEART_F = 23, CLOCK = 24, TREND = 25, PLUS = 26,
            PLAY_NEXT = 27, ADD_Q = 28, EDIT = 29, TRASH = 30, FOLDER = 31, LOCK = 32, SUBS = 33, VOL = 34, SUN = 35,
            FIT = 36, RW = 37, FF = 38, NAV = 39;

    private static final String[] D = new String[40];
    private static final boolean[] FILL = new boolean[40];
    static {
        D[MUSIC] = "M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z";
        D[VIDEO] = "M5.5 5.5h8a3 3 0 0 1 3 3v7a3 3 0 0 1-3 3h-8a3 3 0 0 1-3-3v-7a3 3 0 0 1 3-3zM16.5 10.2 21.5 7v10l-5-3.2";
        D[PLIST] = "M3 6h13M3 12h13M3 18h8M19 13v8M15 17h8";
        D[GEAR] = "M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1A1.7 1.7 0 0 0 4.6 9a1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z";
        D[USB] = "M12 3v14M9.5 5.5 12 3l2.5 2.5M14 19a2 2 0 1 1-4 0 2 2 0 0 1 4 0zM12 15l-4.5-2.5V9.6M9.1 8a1.6 1.6 0 1 1-3.2 0 1.6 1.6 0 0 1 3.2 0zM12 12.5l4.5-2.5V8.2M15 5h3v3.2h-3z";
        D[UNIT] = "M5 4.5h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2zM8.5 20h7M12 16.5V20";
        D[LAYERS] = "M12 3 2.5 8 12 13l9.5-5L12 3zM2.5 12.5 12 17.5l9.5-5M2.5 16.5 12 21.5l9.5-5";
        D[CLOUD] = "M7 18.5h10.5a4 4 0 0 0 .6-7.95A6 6 0 0 0 6.6 9.1 4.75 4.75 0 0 0 7 18.5z";
        D[CLOUD_DL] = "M7 17.5a4.75 4.75 0 0 1-.4-9.4 6 6 0 0 1 11.5 1.45A4 4 0 0 1 17.5 17.5M12 11v9M8.8 16.8 12 20l3.2-3.2";
        D[CHECK] = "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM8 12.3l2.7 2.7 5.5-5.5";
        D[SEARCH] = "M18 11a7 7 0 1 1-14 0 7 7 0 0 1 14 0zM20 20l-3.6-3.6";
        D[X] = "M6 6l12 12M18 6 6 18";
        D[DOTS] = "M7 12a2 2 0 1 1-4 0 2 2 0 0 1 4 0zM14 12a2 2 0 1 1-4 0 2 2 0 0 1 4 0zM21 12a2 2 0 1 1-4 0 2 2 0 0 1 4 0z"; FILL[DOTS] = true;
        D[CHEV] = "M9 6l6 6-6 6";
        D[BACK] = "M19 12H5M11 18l-6-6 6-6";
        D[QUEUE] = "M3 6h14M3 12h10M3 18h8M16 14.5v6l5-3z";
        D[SHUFFLE] = "M16 3h5v5M4 20 21 3M21 16v5h-5M15 15l6 6M4 4l5 5";
        D[REPEAT] = "M17 2l4 4-4 4M3 11v-1a4 4 0 0 1 4-4h14M7 22l-4-4 4-4M21 13v1a4 4 0 0 1-4 4H3";
        D[PREV] = "M5.2 4.5h0.4a1.2 1.2 0 0 1 1.2 1.2v12.6a1.2 1.2 0 0 1-1.2 1.2h-0.4A1.2 1.2 0 0 1 4 18.3V5.7a1.2 1.2 0 0 1 1.2-1.2zM19.5 5.6v12.8a1 1 0 0 1-1.6.8L9.4 12.8a1 1 0 0 1 0-1.6l8.5-6.4a1 1 0 0 1 1.6.8z"; FILL[PREV] = true;
        D[NEXT] = "M4.5 5.6v12.8a1 1 0 0 0 1.6.8l8.5-6.4a1 1 0 0 0 0-1.6L6.1 4.8a1 1 0 0 0-1.6.8zM18.4 4.5h0.4a1.2 1.2 0 0 1 1.2 1.2v12.6a1.2 1.2 0 0 1-1.2 1.2h-0.4a1.2 1.2 0 0 1-1.2-1.2V5.7a1.2 1.2 0 0 1 1.2-1.2z"; FILL[NEXT] = true;
        D[PLAY] = "M7.5 4.8v14.4a1.1 1.1 0 0 0 1.7.9l11.2-7.2a1.1 1.1 0 0 0 0-1.8L9.2 3.9a1.1 1.1 0 0 0-1.7.9z"; FILL[PLAY] = true;
        D[PAUSE] = "M7.1 4h1.4a1.6 1.6 0 0 1 1.6 1.6v12.8a1.6 1.6 0 0 1-1.6 1.6H7.1a1.6 1.6 0 0 1-1.6-1.6V5.6A1.6 1.6 0 0 1 7.1 4zM15.5 4h1.4a1.6 1.6 0 0 1 1.6 1.6v12.8a1.6 1.6 0 0 1-1.6 1.6h-1.4a1.6 1.6 0 0 1-1.6-1.6V5.6A1.6 1.6 0 0 1 15.5 4z"; FILL[PAUSE] = true;
        D[HEART] = "M12 20.5S3 15.2 3 9a4.8 4.8 0 0 1 9-2.4A4.8 4.8 0 0 1 21 9c0 6.2-9 11.5-9 11.5z";
        D[HEART_F] = D[HEART]; FILL[HEART_F] = true;
        D[CLOCK] = "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM12 7v5l3 2";
        D[TREND] = "M3 17l6-6 4 4 8-8M15 7h6v6";
        D[PLUS] = "M12 5v14M5 12h14";
        D[PLAY_NEXT] = "M3 6h11M3 12h11M3 18h7M16 13v8l6-4z";
        D[ADD_Q] = "M3 6h14M3 12h14M3 18h8M18 14v7M14.5 17.5h7";
        D[EDIT] = "M4 20h4L19 9l-4-4L4 16v4z";
        D[TRASH] = "M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3";
        D[FOLDER] = "M3 6.5A1.5 1.5 0 0 1 4.5 5H9l2 2.5h8.5A1.5 1.5 0 0 1 21 9v9.5a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18.5z";
        D[LOCK] = "M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2zM8 11V7a4 4 0 0 1 8 0v4";
        D[SUBS] = "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM7 15h4M13 15h4M7 11h10";
        D[VOL] = "M11 5 6 9H2v6h4l5 4V5zM15.5 8.5a5 5 0 0 1 0 7M18.5 5.5a9 9 0 0 1 0 13";
        D[SUN] = "M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0zM12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4";
        D[FIT] = "M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5";
        D[RW] = "M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5";
        D[FF] = "M21 12a9 9 0 1 1-3-6.7L21 8M21 3v5h-5";
        D[NAV] = "M3 11 21 3l-8 18-2-8-8-2z";
    }

    private static final HashMap<Integer, Path> CACHE = new HashMap<>();
    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path QUEUE_TRI = new Path();
    static { QUEUE_TRI.moveTo(16, 14.5f); QUEUE_TRI.lineTo(16, 20.5f); QUEUE_TRI.lineTo(21, 17.5f); QUEUE_TRI.close(); }

    private static Path path(int id) {
        Path p = CACHE.get(id);
        if (p == null) { p = SvgPath.parse(D[id]); CACHE.put(id, p); }
        return p;
    }

    public static boolean filled(int id) { return FILL[id]; }

    /** Draw icon id centred at (cx, cy) at size px (the 24-unit box scaled to px). */
    public static void draw(Canvas c, int id, float cx, float cy, float px, int color) {
        // Scale the canvas, not the path: the same Path object is drawn every time, so the GPU renderer
        // keeps its rasterised copy instead of rebuilding the shape on every frame.
        float k = px / 24f;
        c.save();
        c.translate(cx - px / 2f, cy - px / 2f);
        c.scale(k, k);
        P.setColor(color);
        if (FILL[id]) {
            P.setStyle(Paint.Style.FILL);
        } else {
            P.setStyle(Paint.Style.STROKE);
            P.setStrokeWidth(2f);
            P.setStrokeCap(Paint.Cap.ROUND);
            P.setStrokeJoin(Paint.Join.ROUND);
        }
        c.drawPath(path(id), P);
        if (id == QUEUE) { // the small play triangle inside the queue icon is solid
            P.setStyle(Paint.Style.FILL);
            c.drawPath(QUEUE_TRI, P);
        }
        c.restore();
    }
}
