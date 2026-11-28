/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.graphics.Typeface;

/** Inter (SIL Open Font License), bundled so the screens match the design. */
public final class Fonts {
    private static Typeface regular, semibold, bold;

    private static Typeface load(Context c, String file, String fallback) {
        try { return Typeface.createFromAsset(c.getAssets(), file); }
        catch (Throwable t) { return Typeface.create(fallback, Typeface.NORMAL); }
    }

    public static Typeface regular(Context c) { if (regular == null) regular = load(c, "Inter-400.ttf", "sans-serif"); return regular; }
    public static Typeface semibold(Context c) { if (semibold == null) semibold = load(c, "Inter-600.ttf", "sans-serif-medium"); return semibold; }
    public static Typeface bold(Context c) { if (bold == null) bold = load(c, "Inter-700.ttf", "sans-serif-medium"); return bold; }
}
