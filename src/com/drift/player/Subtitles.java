/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SubRip (.srt) subtitles found next to a video with the same name ("Movie.mp4" + "Movie.srt" or "Movie.en.srt"). */
public final class Subtitles {
    private static final Pattern TIME = Pattern.compile("(\\d+):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d+):(\\d{2}):(\\d{2})[,.](\\d{1,3})");

    private final long[] start, end;
    private final String[] text;

    private Subtitles(List<long[]> t, List<String> s) {
        start = new long[t.size()]; end = new long[t.size()]; text = new String[t.size()];
        for (int i = 0; i < t.size(); i++) { start[i] = t.get(i)[0]; end[i] = t.get(i)[1]; text[i] = s.get(i); }
    }

    public static File fileFor(String videoPath) {
        File v = new File(videoPath), dir = v.getParentFile();
        if (dir == null) return null;
        String n = v.getName();
        int dot = n.lastIndexOf('.');
        String base = (dot > 0 ? n.substring(0, dot) : n).toLowerCase(Locale.ROOT);
        String[] kids = dir.list();
        if (kids == null) return null;
        String best = null;
        for (String k : kids) {
            String low = k.toLowerCase(Locale.ROOT);
            if (!low.endsWith(".srt")) continue;
            String stem = low.substring(0, low.length() - 4);
            if (stem.equals(base)) return new File(dir, k);
            if (stem.startsWith(base + ".") && best == null) best = k; // Movie.en.srt
        }
        return best == null ? null : new File(dir, best);
    }

    public static Subtitles load(File f) {
        if (f == null) return null;
        List<long[]> times = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            long[] cur = null;
            StringBuilder b = new StringBuilder();
            while ((line = r.readLine()) != null) {
                line = line.replace("﻿", "");
                Matcher m = TIME.matcher(line);
                if (m.find()) {
                    if (cur != null && b.length() > 0) { times.add(cur); lines.add(b.toString().trim()); }
                    cur = new long[] { ms(m, 1), ms(m, 5) };
                    b.setLength(0);
                } else if (cur != null) {
                    if (line.trim().isEmpty()) { if (b.length() > 0) { times.add(cur); lines.add(b.toString().trim()); cur = null; b.setLength(0); } }
                    else { if (b.length() > 0) b.append('\n'); b.append(line.replaceAll("<[^>]+>", "").replaceAll("\\{[^}]+\\}", "")); }
                }
            }
            if (cur != null && b.length() > 0) { times.add(cur); lines.add(b.toString().trim()); }
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (r != null) r.close(); } catch (Throwable ignored) { }
        }
        return times.isEmpty() ? null : new Subtitles(times, lines);
    }

    private static long ms(Matcher m, int g) {
        String frac = m.group(g + 3);
        while (frac.length() < 3) frac += "0";
        return ((Long.parseLong(m.group(g)) * 60 + Long.parseLong(m.group(g + 1))) * 60 + Long.parseLong(m.group(g + 2))) * 1000 + Long.parseLong(frac);
    }

    /** The cue showing at position ms, or null. */
    public String at(long ms) {
        int lo = 0, hi = start.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (start[mid] <= ms) lo = mid + 1; else hi = mid - 1;
        }
        int i = hi;
        return i >= 0 && ms <= end[i] ? text[i] : null;
    }
}
