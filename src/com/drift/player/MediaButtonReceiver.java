/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Receives media keys (steering wheel, hardware buttons) when Drift Player isn't running yet,
 * e.g. right after the car starts, and passes them to the player service.
 */
public class MediaButtonReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MEDIA_BUTTON.equals(i.getAction())) return;
        Intent s = new Intent(c, PlayerService.class).setAction(Intent.ACTION_MEDIA_BUTTON);
        android.view.KeyEvent k = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (k == null) return;
        s.putExtra(Intent.EXTRA_KEY_EVENT, k);
        try { c.startService(s); } catch (Throwable ignored) { }
    }
}
