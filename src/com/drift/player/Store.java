/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;

/**
 * Everything the user makes or the app learns: playlists (songs or videos), Liked songs, Recently
 * played, play counts for Most played, and where each video was left. Saved as one small JSON file.
 * Items are kept by file path, so a playlist can mix the unit and a USB drive; a drive that isn't
 * plugged in just makes its items unavailable.
 */
public final class Store {
    public static final String MUSIC = "music", VIDEO = "video";

    public static final class Playlist {
        public String name;
        public final String type;
        public final List<String> items = new ArrayList<>();
        Playlist(String name, String type) { this.name = name; this.type = type; }
    }

    private static Store instance;
    public static synchronized Store get(Context c) {
        if (instance == null) instance = new Store(c.getApplicationContext());
        return instance;
    }

    private static final int RECENT_MAX = 50;
    private final File file;
    public final List<String> liked = new ArrayList<>();
    public final List<String> recent = new ArrayList<>();
    public final HashMap<String, Integer> plays = new HashMap<>();
    public final HashMap<String, Long> videoPos = new HashMap<>();
    public final List<Playlist> lists = new ArrayList<>();

    private Store(Context c) {
        file = new File(c.getFilesDir(), "store.json");
        load();
    }

    public boolean isLiked(String path) { return path != null && liked.contains(path); }

    public boolean toggleLiked(String path) {
        if (path == null) return false;
        boolean now = !liked.remove(path);
        if (now) liked.add(0, path);
        save();
        return now;
    }

    public void played(String path) {
        if (path == null) return;
        recent.remove(path);
        recent.add(0, path);
        while (recent.size() > RECENT_MAX) recent.remove(recent.size() - 1);
        Integer n = plays.get(path);
        plays.put(path, n == null ? 1 : n + 1);
        save();
    }

    public List<String> mostPlayed(int max) {
        List<String> out = new ArrayList<>(plays.keySet());
        Collections.sort(out, new Comparator<String>() {
            @Override public int compare(String a, String b) { return plays.get(b) - plays.get(a); }
        });
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    public long videoPosition(String path) { Long p = videoPos.get(path); return p == null ? 0 : p; }

    public void setVideoPosition(String path, long ms, long dur) {
        if (dur > 0 && (ms < 5000 || ms > dur - 15000)) videoPos.remove(path); // start or finished: no resume point
        else videoPos.put(path, ms);
        save();
    }

    public Playlist create(String name, String type) {
        Playlist p = new Playlist(name, type);
        lists.add(p);
        save();
        return p;
    }

    public String nextName() {
        int n = lists.size() + 1;
        while (true) {
            String cand = "Playlist " + n;
            boolean used = false;
            for (Playlist p : lists) if (p.name.equalsIgnoreCase(cand)) used = true;
            if (!used) return cand;
            n++;
        }
    }

    public void add(Playlist p, String path) { if (!p.items.contains(path)) { p.items.add(path); save(); } }
    public void remove(Playlist p, String path) { p.items.remove(path); save(); }
    public void delete(Playlist p) { lists.remove(p); save(); }
    public void rename(Playlist p, String name) { p.name = name; save(); }

    // ------------------------------------------------------------ file

    private void load() {
        try {
            if (!file.exists()) return;
            FileInputStream in = new FileInputStream(file);
            byte[] b = new byte[(int) file.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            in.close();
            JSONObject j = new JSONObject(new String(b, 0, n, "UTF-8"));
            fill(liked, j.optJSONArray("liked"));
            fill(recent, j.optJSONArray("recent"));
            JSONObject pl = j.optJSONObject("plays");
            if (pl != null) for (Iterator<String> it = pl.keys(); it.hasNext(); ) { String k = it.next(); plays.put(k, pl.optInt(k)); }
            JSONObject vp = j.optJSONObject("videoPos");
            if (vp != null) for (Iterator<String> it = vp.keys(); it.hasNext(); ) { String k = it.next(); videoPos.put(k, vp.optLong(k)); }
            JSONArray ls = j.optJSONArray("lists");
            if (ls != null) for (int i = 0; i < ls.length(); i++) {
                JSONObject o = ls.getJSONObject(i);
                Playlist p = new Playlist(o.optString("name", "Playlist"), o.optString("type", MUSIC));
                fill(p.items, o.optJSONArray("items"));
                lists.add(p);
            }
        } catch (Throwable ignored) { }
    }

    private static void fill(List<String> out, JSONArray a) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) { String s = a.optString(i, null); if (s != null) out.add(s); }
    }

    private static final java.util.concurrent.ExecutorService DISK = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable saver = new Runnable() { @Override public void run() { saveNow(); } };

    /** Save shortly (several changes in a row are written once, off the main thread). */
    public void save() {
        main.removeCallbacks(saver);
        main.postDelayed(saver, 800);
    }

    private void saveNow() {
        if (plays.size() > 600) { // keep Most played small: drop the least played
            List<String> keep = mostPlayed(500);
            plays.keySet().retainAll(keep);
        }
        try {
            JSONObject j = new JSONObject();
            j.put("liked", new JSONArray(liked));
            j.put("recent", new JSONArray(recent));
            JSONObject pl = new JSONObject();
            for (String k : plays.keySet()) pl.put(k, plays.get(k));
            j.put("plays", pl);
            JSONObject vp = new JSONObject();
            for (String k : videoPos.keySet()) vp.put(k, videoPos.get(k));
            j.put("videoPos", vp);
            JSONArray ls = new JSONArray();
            for (Playlist p : lists) {
                JSONObject o = new JSONObject();
                o.put("name", p.name);
                o.put("type", p.type);
                o.put("items", new JSONArray(p.items));
                ls.put(o);
            }
            j.put("lists", ls);
            final byte[] data = j.toString().getBytes("UTF-8");
            DISK.execute(new Runnable() {
                @Override public void run() {
                    try {
                        File tmp = new File(file.getParentFile(), "store.tmp");
                        FileOutputStream out = new FileOutputStream(tmp);
                        out.write(data);
                        out.close();
                        tmp.renameTo(file);
                    } catch (Throwable ignored) { }
                }
            });
        } catch (Throwable ignored) { }
    }
}
