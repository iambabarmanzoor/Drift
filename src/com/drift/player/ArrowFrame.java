/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.widget.FrameLayout;

/**
 * The screen's root container. When a mouse is attached (emulators, some units with a touchpad),
 * Android asks views which pointer to show; this always answers "arrow", so the pointer never turns
 * into a text cursor over areas that aren't text fields. Touch screens are unaffected.
 */
public class ArrowFrame extends FrameLayout {
    public ArrowFrame(Context c) { super(c); }

    /** Android 7+ (API 24) callback; not an @Override because the app compiles against API 23. */
    public PointerIcon onResolvePointerIcon(MotionEvent e, int pointerIndex) {
        try { return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_ARROW); } catch (Throwable t) { return null; }
    }
}
