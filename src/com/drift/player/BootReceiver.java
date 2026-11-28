/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Car start and switch-off. On start the player loads the last song and, with "Resume when the car
 * starts" on, continues it. On shutdown it saves the exact position.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)) PlayerService.start(c, PlayerService.ACTION_BOOT);
        else if (Intent.ACTION_SHUTDOWN.equals(a)) { // save right here: there may be no time left to start anything
            PlayerService ps = PlayerService.get();
            if (ps != null) ps.saveStateNow();
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) { // just updated: open Drift Player again
            try { c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) { }
        }
    }
}
