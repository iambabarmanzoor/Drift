/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;

/**
 * Colour tokens for the three themes, matching the design handoff (Midnight Purple is the reference;
 * Monochrome and Calm Sunset use the same roles). Views read the current set from {@link #t}.
 */
public final class Theme {
    public static final String PURPLE = "purple", MONO = "mono", SUNSET = "sunset";

    public final String id, name;
    public int canvas, rail, card1, card2, cardGlow, surface, overlay, hover, divider, text, text2, muted,
            accFg, accSurf, accBorder, accFill, disabled, error, seekRest, rowBg, selA, selB, curA, curB,
            playA, playB, playIcon, wave1, wave2, ok;

    private Theme(String id, String name) { this.id = id; this.name = name; }

    public static Theme t = build(PURPLE);

    public static void load(Context c) { t = build(c.getSharedPreferences("player", Context.MODE_PRIVATE).getString("theme", PURPLE)); }

    public static void set(Context c, String id) {
        c.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putString("theme", id).apply();
        t = build(id);
    }

    public static Theme build(String id) {
        Theme x;
        if (MONO.equals(id)) {
            x = new Theme(MONO, "Monochrome");
            x.canvas = 0xFF0C0C0E; x.rail = 0xFF101013; x.card1 = 0xFF1C1C21; x.card2 = 0xFF111114; x.cardGlow = 0x10FFFFFF;
            x.surface = 0xFF1A1A1E; x.overlay = 0xFF222227; x.hover = 0xFF26262C; x.divider = 0xFF2C2C33;
            x.text = 0xFFFFFFFF; x.text2 = 0xFFC7C7CE; x.muted = 0xFF9C9CA5; x.accFg = 0xFFFFFFFF; x.accSurf = 0xFF2A2A30;
            x.accBorder = 0xFF5C5C66; x.accFill = 0xFFFFFFFF; x.seekRest = 0xFF3A3A42; x.rowBg = 0xFF141417;
            x.selA = 0xFF3A3A42; x.selB = 0xFF2C2C33; x.curA = 0xFF2E2E35; x.curB = 0xFF222227;
            x.playA = 0xFFFFFFFF; x.playB = 0xFFE4E4E8; x.playIcon = 0xFF0C0C0E; x.wave1 = 0xFF8E8E98; x.wave2 = 0xFFE8E8EE;
        } else if (SUNSET.equals(id)) {
            x = new Theme(SUNSET, "Calm Sunset");
            x.canvas = 0xFF14100E; x.rail = 0xFF18120F; x.card1 = 0xFF2A1C15; x.card2 = 0xFF150F0C; x.cardGlow = 0x2EFF8A3D;
            x.surface = 0xFF221A16; x.overlay = 0xFF2B211C; x.hover = 0xFF30251F; x.divider = 0xFF3A2C24;
            x.text = 0xFFFFF8F2; x.text2 = 0xFFD9C8BC; x.muted = 0xFFAE9A8D; x.accFg = 0xFFFFB37E; x.accSurf = 0xFF3A2316;
            x.accBorder = 0xFFB5612E; x.accFill = 0xFFFF8A3D; x.seekRest = 0xFF4A372C; x.rowBg = 0xFF1B1512;
            x.selA = 0xFFE8792F; x.selB = 0xFFB8521B; x.curA = 0xFF5A3018; x.curB = 0xFF351C10;
            x.playA = 0xFFFF9548; x.playB = 0xFFD9631F; x.playIcon = 0xFFFFFFFF; x.wave1 = 0xFFE8692A; x.wave2 = 0xFFFFB074;
        } else {
            x = new Theme(PURPLE, "Midnight Purple");
            x.canvas = 0xFF0D0C15; x.rail = 0xFF100E1B; x.card1 = 0xFF191329; x.card2 = 0xFF100D1B; x.cardGlow = 0x369456FF;
            x.surface = 0xFF1B1728; x.overlay = 0xFF231C34; x.hover = 0xFF28213B; x.divider = 0xFF302741;
            x.text = 0xFFF8F5FF; x.text2 = 0xFFC3BBD3; x.muted = 0xFFA89DBB; x.accFg = 0xFFD0B8FF; x.accSurf = 0xFF2D2047;
            x.accBorder = 0xFF7650BB; x.accFill = 0xFFA875FF; x.seekRest = 0xFF3A3150; x.rowBg = 0xFF15121F;
            x.selA = 0xFF8452E0; x.selB = 0xFF5F31B8; x.curA = 0xFF4B2C86; x.curB = 0xFF2E1D52;
            x.playA = 0xFF9A63F2; x.playB = 0xFF6A35C9; x.playIcon = 0xFFFFFFFF; x.wave1 = 0xFF7C4DFF; x.wave2 = 0xFFB07CFF;
        }
        x.disabled = 0xFF756B86; x.error = 0xFFFFB4C3; x.ok = 0xFF3DDC84;
        return x;
    }

    public static final String[] IDS = { PURPLE, MONO, SUNSET };
}
