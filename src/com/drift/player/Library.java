/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The media library: every song and video on the unit's own storage and on plugged-in USB drives.
 * Files are found by walking the folders (no dependence on Android's media index, which many head
 * units don't keep up to date for USB drives). Names start as file-name guesses and are replaced by
 * the real tags as they're read in the background; tags are cached so each file is read once.
 */
public final class Library {
    public static final String UNIT = "unit", USB = "usb", OD = "od";
    static final String[] AUDIO = { ".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".wma", ".amr", ".mka" };
    static final String[] VIDEO = { ".mp4", ".mkv", ".m4v", ".3gp", ".webm", ".mov", ".avi", ".ts", ".mpg", ".mpeg", ".wmv", ".flv" };

    public static final class Song {
        public final String path, src, folder;
        public volatile String title, artist, album;
        public volatile long durationMs;
        public volatile boolean tagged;
        Song(String path, String src) {
            this.path = path; this.src = src;
            File f = new File(path);
            folder = f.getParentFile() == null ? "" : f.getParentFile().getName();
            String name = f.getName();
            int dot = name.lastIndexOf('.');
            if (dot > 0) name = name.substring(0, dot);
            name = name.replaceFirst("^\\d{1,3}\\s*[-._)]?\\s+", "").trim();
            int dash = name.indexOf(" - ");
            if (dash > 0) { artist = name.substring(0, dash).trim(); title = name.substring(dash + 3).trim(); }
            else { title = name; artist = ""; }
            if (title.isEmpty()) title = f.getName();
            album = "";
        }
        /** A OneDrive song (path "od:<id>"). */
        Song(OneDrive.Item it) {
            path = it.path(); src = OD; folder = it.parent == null ? "" : it.parent;
            title = it.title; artist = it.artist == null ? "" : it.artist; album = it.album == null ? "" : it.album;
            durationMs = it.durationMs; tagged = true;
        }
        public boolean exists() { return instance != null ? instance.available(path) : new File(path).exists(); }
        public String byline() {
            StringBuilder b = new StringBuilder();
            if (artist != null && !artist.isEmpty()) b.append(artist);
            if (album != null && !album.isEmpty()) { if (b.length() > 0) b.append(" · "); b.append(album); }
            return b.toString();
        }
    }

    public static final class Video {
        public final String path, src, folder, title;
        public final boolean subs;
        public volatile long durationMs;
        /** A OneDrive video (path "od:<id>"). */
        Video(OneDrive.Item it) {
            path = it.path(); src = OD; folder = it.parent == null ? "" : it.parent; title = it.title; subs = false;
            durationMs = it.durationMs;
        }
        Video(String path, String src) {
            this.path = path; this.src = src;
            File f = new File(path);
            folder = f.getParentFile() == null ? "" : f.getParentFile().getName();
            String n = f.getName();
            int dot = n.lastIndexOf('.');
            title = dot > 0 ? n.substring(0, dot) : n;
            subs = Subtitles.fileFor(path) != null;
        }
    }

    public interface Listener { void onLibraryChanged(); }

    private static Library instance;
    public static synchronized Library get(Context c) {
        if (instance == null) instance = new Library(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService tags = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final HashMap<String, Song> byPath = new HashMap<>();
    private final HashMap<String, String[]> tagCache = new HashMap<>(); // path -> {title, artist, album, durMs, mtime}
    private volatile List<Song> songs = new ArrayList<>();
    private volatile List<Video> videos = new ArrayList<>();
    private volatile List<File> usbRoots = new ArrayList<>();
    private volatile boolean scanning, scanned;
    private boolean cacheLoaded, cacheDirty;
    private int scanGen;

    private Library(Context c) {
        ctx = c;
        io.execute(new Runnable() { @Override public void run() { loadCache(); } }); // off the main thread, before anything needs it
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public List<Song> songs() { return songs; }
    public List<Video> videos() { return videos; }
    public boolean usbPresent() { return !usbRoots.isEmpty(); }
    public boolean scanning() { return scanning; }
    public boolean scanned() { return scanned; }

    public synchronized Song find(String path) { return byPath.get(path); }

    /** The Song for a saved path (e.g. the queue restored at start-up, before the scan finishes). */
    public Song songFor(String path) {
        Song s;
        synchronized (this) { s = byPath.get(path); }
        if (s != null) return s;
        if (OneDrive.isOd(path)) {
            OneDrive.Item it = OneDrive.get(ctx).item(OneDrive.idOf(path));
            if (it == null) { // not known yet (catalog still loading): a temporary entry, not remembered
                it = new OneDrive.Item(); it.id = OneDrive.idOf(path); it.name = "OneDrive"; it.title = "OneDrive song"; it.audio = true;
                return new Song(it);
            }
            s = new Song(it);
            synchronized (this) { byPath.put(path, s); }
            return s;
        }
        String internal = internalRoot().getAbsolutePath();
        return song(path, path.startsWith(internal) || path.startsWith("/storage/emulated") || path.startsWith("/sdcard") ? UNIT : USB);
    }

    /** The Video for a path (OneDrive or local). */
    public Video videoFor(String path) {
        if (OneDrive.isOd(path)) {
            OneDrive.Item it = OneDrive.get(ctx).item(OneDrive.idOf(path));
            if (it == null) { it = new OneDrive.Item(); it.id = OneDrive.idOf(path); it.name = "OneDrive"; it.title = "OneDrive video"; it.video = true; }
            return new Video(it);
        }
        for (Video v : videos) if (v.path.equals(path)) return v;
        return video(path, path.startsWith(internalRoot().getAbsolutePath()) ? UNIT : USB);
    }

    /** Can this song or video be played right now? (file present, or OneDrive downloaded / signed in) */
    public boolean available(String path) {
        if (OneDrive.isOd(path)) return OneDrive.get(ctx).available(OneDrive.idOf(path));
        return new File(path).exists();
    }

    /** A local file to play for this path, or null if it has to be streamed. */
    public String localFile(String path) {
        if (!OneDrive.isOd(path)) return path;
        File f = OneDrive.get(ctx).localFile(OneDrive.idOf(path));
        return f == null ? null : f.getAbsolutePath();
    }

    /** Read one song's tags now if they aren't known yet (call off the main thread). */
    public void ensureTags(Song s) { if (!s.tagged) { readSong(s); saveSoon(); } }

    // ------------------------------------------------------------ sources

    public File internalRoot() {
        try { return Environment.getExternalStorageDirectory(); } catch (Throwable t) { return new File("/sdcard"); }
    }

    /** Mounted removable drives we can read (USB sticks, SD cards). */
    public List<File> findUsbRoots() {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<File> out = new ArrayList<>();
        String internal;
        try { internal = internalRoot().getCanonicalPath(); } catch (Exception e) { internal = internalRoot().getAbsolutePath(); }
        for (String base : new String[] { "/storage", "/mnt", "/mnt/media_rw", "/mnt/usb", "/storage/usb" }) {
            File[] kids = new File(base).listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                String n = k.getName();
                if (n.equals("self") || n.equals("emulated") || n.equals("secure") || n.equals("asec") || n.equals("obb")
                        || n.equals("runtime") || n.equals("user") || n.equals("appfuse") || n.equals("sdcard0")
                        || n.equals("sdcard") || n.equals("media_rw") || n.equals("expand") || n.equals("vendor")) continue;
                if (!k.isDirectory() || !k.canRead()) continue;
                String path;
                try { path = k.getCanonicalPath(); } catch (Exception e) { path = k.getAbsolutePath(); }
                if (path.equals(internal) || path.startsWith("/storage/emulated") || seen.contains(path)) continue;
                boolean nested = false; // the same drive can show up as /mnt/usb and /mnt/usb/<id>, or /storage/X and /mnt/media_rw/X: keep one
                for (String q : seen) if (path.startsWith(q + "/") || q.startsWith(path + "/") || new File(q).getName().equals(k.getName())) nested = true;
                if (nested) continue;
                File[] inside = k.listFiles();
                if (inside == null || inside.length == 0) continue;
                seen.add(path);
                out.add(k);
            }
        }
        return out;
    }

    // ------------------------------------------------------------ scanning

    /** Rescan everything in the background (on start, and when a drive is plugged in or removed). */
    public void rescan() {
        final int gen = ++scanGen;
        scanning = true;
        notifyChanged();
        io.execute(new Runnable() {
            @Override public void run() {
                loadCache();
                List<File> usb = findUsbRoots();
                List<Song> s = new ArrayList<>();
                List<Video> v = new ArrayList<>();
                walk(internalRoot(), UNIT, 0, s, v, gen);
                for (File r : usb) walk(r, USB, 0, s, v, gen);
                if (gen != scanGen) return;
                s = sortedSongs(s);
                Collections.sort(v, new Comparator<Video>() {
                    @Override public int compare(Video a, Video b) { return a.title.compareToIgnoreCase(b.title); }
                });
                usbRoots = usb;
                songs = s;
                videos = v;
                scanning = false;
                scanned = true;
                notifyChanged();
                readTags(s, v);
            }
        });
    }

    /** Sort by title. Titles change while tags are read, so sort a snapshot of the keys, not the live fields. */
    private static List<Song> sortedSongs(List<Song> in) {
        final String[] keys = new String[in.size()];
        Integer[] order = new Integer[in.size()];
        for (int i = 0; i < keys.length; i++) { keys[i] = in.get(i).title.toLowerCase(Locale.ROOT); order[i] = i; }
        java.util.Arrays.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) { return keys[a].compareTo(keys[b]); }
        });
        List<Song> out = new ArrayList<>(in.size());
        for (Integer i : order) out.add(in.get(i));
        return out;
    }

    private void walk(File dir, String src, int depth, List<Song> s, List<Video> v, int gen) {
        if (depth > 8 || s.size() + v.size() > 30000 || gen != scanGen) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        if (depth > 0) for (File f : kids) if (f.getName().equals(".nomedia")) return; // Android's "not media" marker (voice notes, app sounds)
        for (File f : kids) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth == 0 && (n.equals("Android") || n.equals("LOST.DIR") || n.equals("System Volume Information")
                        || n.equalsIgnoreCase("Notifications") || n.equalsIgnoreCase("Ringtones") || n.equalsIgnoreCase("Alarms"))) continue;
                walk(f, src, depth + 1, s, v, gen);
            } else {
                String low = n.toLowerCase(Locale.ROOT);
                if (endsWith(low, AUDIO)) s.add(song(f.getAbsolutePath(), src));
                else if (endsWith(low, VIDEO)) v.add(video(f.getAbsolutePath(), src));
            }
        }
    }

    private static boolean endsWith(String low, String[] ext) { for (String e : ext) if (low.endsWith(e)) return true; return false; }

    private final HashMap<String, Video> videoByPath = new HashMap<>();

    private synchronized Video video(String path, String src) {
        Video v = videoByPath.get(path);
        if (v == null) {
            v = new Video(path, src);
            String[] t = tagCache.get(path);
            if (t != null && fresh(path, t)) try { v.durationMs = Long.parseLong(t[3]); } catch (Exception ignored) { }
            videoByPath.put(path, v);
        }
        return v;
    }

    private synchronized Song song(String path, String src) {
        Song s = byPath.get(path);
        if (s != null) return s;
        s = new Song(path, src);
        String[] t = tagCache.get(path);
        if (t != null && fresh(path, t)) {
            if (!t[0].isEmpty()) s.title = t[0];
            if (!t[1].isEmpty()) s.artist = t[1];
            s.album = t[2];
            try { s.durationMs = Long.parseLong(t[3]); } catch (Exception ignored) { }
            s.tagged = true;
        }
        byPath.put(path, s);
        return s;
    }

    private static boolean fresh(String path, String[] t) { return String.valueOf(new File(path).lastModified()).equals(t[4]); }

    // ------------------------------------------------------------ tags

    private void readTags(final List<Song> s, final List<Video> v) {
        tags.execute(new Runnable() {
            @Override public void run() {
                int n = 0;
                long last = System.currentTimeMillis();
                for (Song x : s) {
                    if (x.tagged) continue;
                    readSong(x);
                    n++;
                    if (System.currentTimeMillis() - last > 3000) { last = System.currentTimeMillis(); announce(true); }
                }
                for (Video x : v) {
                    if (x.durationMs > 0) continue;
                    readVideo(x);
                    n++;
                    if (System.currentTimeMillis() - last > 3000) { last = System.currentTimeMillis(); announce(true); }
                }
                if (n > 0) {
                    if (songs == s) songs = sortedSongs(s); // real titles are in: put the list back in order
                    notifyChanged();
                    saveCache();
                }
            }
        });
    }

    private void readSong(Song s) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(s.path);
            String t = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String a = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (a == null) a = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
            String al = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            synchronized (this) {
                if (good(t)) s.title = t.trim();
                if (good(a)) s.artist = a.trim();
                if (good(al)) s.album = al.trim();
                if (d != null) try { s.durationMs = Long.parseLong(d.trim()); } catch (Exception ignored) { }
                s.tagged = true;
                tagCache.put(s.path, new String[] { s.title, s.artist, s.album, String.valueOf(s.durationMs), String.valueOf(new File(s.path).lastModified()) });
                cacheDirty = true;
            }
        } catch (Throwable ignored) {
            s.tagged = true;
        } finally {
            try { m.release(); } catch (Throwable ignored) { }
        }
    }

    private void readVideo(Video v) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(v.path);
            String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) v.durationMs = Long.parseLong(d.trim());
            synchronized (this) {
                tagCache.put(v.path, new String[] { "", "", "", String.valueOf(v.durationMs), String.valueOf(new File(v.path).lastModified()) });
                cacheDirty = true;
            }
        } catch (Throwable ignored) {
        } finally {
            try { m.release(); } catch (Throwable ignored) { }
        }
    }

    private static boolean good(String s) { return s != null && !s.trim().isEmpty() && !s.trim().equalsIgnoreCase("<unknown>"); }

    /** Embedded cover, or cover.jpg / folder.jpg next to the song. Call off the main thread. */
    public static Bitmap cover(String path, int max) {
        if (OneDrive.isOd(path)) {
            if (instance == null) return null;
            String local = instance.localFile(path);
            Bitmap e = local == null ? null : Art.embedded(local, max);
            return e != null ? e : OneDrive.get(instance.ctx).thumbnail(OneDrive.idOf(path), max);
        }
        Bitmap b = Art.embedded(path, max);
        if (b != null) return b;
        File dir = new File(path).getParentFile();
        if (dir == null) return null;
        for (String n : new String[] { "cover.jpg", "folder.jpg", "Folder.jpg", "Cover.jpg", "cover.png", "AlbumArt.jpg" }) {
            File f = new File(dir, n);
            if (f.isFile()) return Art.decode(f, max);
        }
        return null;
    }

    /** True while listeners are told only that more tags were read (names/lengths changed, the list itself didn't). */
    public volatile boolean tagsOnly;

    private void notifyChanged() { announce(false); }

    private void announce(final boolean tagsOnlyEvent) {
        main.post(new Runnable() {
            @Override public void run() {
                tagsOnly = tagsOnlyEvent;
                for (Listener l : new ArrayList<>(listeners)) try { l.onLibraryChanged(); } catch (Throwable ignored) { }
                tagsOnly = false;
            }
        });
    }

    // ------------------------------------------------------------ tag cache on disk (tab-separated lines)

    private File cacheFile() { return new File(ctx.getFilesDir(), "tags.tsv"); }

    private synchronized void loadCache() {
        if (cacheLoaded) return;
        cacheLoaded = true;
        File f = cacheFile();
        if (!f.exists()) return;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length == 6) tagCache.put(p[0], new String[] { p[1], p[2], p[3], p[4], p[5] });
            }
        } catch (Throwable ignored) {
        } finally {
            try { if (r != null) r.close(); } catch (Throwable ignored) { }
        }
    }

    /** Save the tag cache soon (several songs played in a row are saved once). */
    private void saveSoon() {
        main.removeCallbacks(saveRunner);
        main.postDelayed(saveRunner, 5000);
    }
    private final Runnable saveRunner = new Runnable() {
        @Override public void run() { tags.execute(new Runnable() { @Override public void run() { saveCache(); } }); }
    };

    private void saveCache() {
        StringBuilder b = new StringBuilder();
        synchronized (this) { // snapshot under the lock, write without it so the screen never waits on the disk
            if (!cacheDirty) return;
            cacheDirty = false;
            for (java.util.Map.Entry<String, String[]> e : tagCache.entrySet()) {
                String[] v = e.getValue();
                b.append(clean(e.getKey())).append('\t').append(clean(v[0])).append('\t').append(clean(v[1])).append('\t')
                        .append(clean(v[2])).append('\t').append(v[3]).append('\t').append(v[4]).append('\n');
            }
        }
        FileWriter w = null;
        try {
            File tmp = new File(ctx.getFilesDir(), "tags.tmp");
            w = new FileWriter(tmp);
            w.write(b.toString());
            w.close(); w = null;
            tmp.renameTo(cacheFile());
        } catch (Throwable ignored) {
        } finally {
            try { if (w != null) w.close(); } catch (Throwable ignored) { }
        }
    }

    private static String clean(String s) { return s == null ? "" : s.replace('\t', ' ').replace('\n', ' '); }
}
