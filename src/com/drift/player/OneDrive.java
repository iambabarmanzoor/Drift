/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * OneDrive: sign-in, browsing, streaming and downloads through Microsoft Graph.
 *
 * Sign-in uses the OAuth 2.0 device code flow (the standard for devices without a comfortable
 * keyboard): the unit shows a short code, you enter it at microsoft.com/link on your phone and
 * approve. Access is read-only (Files.Read). The refresh token is kept in the app's private storage
 * and renewed on every use, so you stay signed in as long as Drift Player is used now and then.
 *
 * Items are referred to as "od:&lt;item id&gt;" everywhere else in the app (queue, playlists, history).
 * Streaming uses Graph's short-lived, pre-authenticated download address; downloads go to the app's
 * own storage on the unit and then play offline.
 */
public final class OneDrive {
    public static final String CLIENT_ID = "5a2cfec7-3b7b-4525-a98b-d2318809d6b1";
    private static final String AUTH = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
    private static final String GRAPH = "https://graph.microsoft.com/v1.0";
    private static final String SCOPE = "Files.Read offline_access User.Read";
    public static final String PREFIX = "od:";

    public interface Listener { void onOneDrive(); }
    public interface Result<T> { void done(T value, String error); }

    /** A file or folder in OneDrive. */
    public static final class Item {
        public String id, name, parent, title, artist, album;
        public boolean folder, audio, video;
        public long durationMs, size;
        public int childCount;
        public String path() { return PREFIX + id; }
    }

    /** What the sign-in screen shows. */
    public static final class Code { public String userCode, url, message; public int expiresIn; }

    private static OneDrive instance;
    public static synchronized OneDrive get(Context c) {
        if (instance == null) instance = new OneDrive(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(2);
    private final ExecutorService dl = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new ArrayList<>();
    private final HashMap<String, Item> catalog = new HashMap<>();
    private final HashMap<String, List<Item>> listings = new HashMap<>();
    private final LinkedHashMap<String, Integer> downloading = new LinkedHashMap<>(); // id -> percent
    private volatile String accessToken;
    private volatile long accessExpires;
    private volatile int signInGen, signOutGen;
    private boolean catalogDirty;
    private final Object tokenLock = new Object();            // token refresh only: never held by the screen
    private final java.util.HashSet<String> listing = new java.util.HashSet<>();   // folders being loaded now
    private final HashMap<String, String> listErrors = new HashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, String> dlExt = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> cancelled = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private final java.util.concurrent.CountDownLatch catalogReady = new java.util.concurrent.CountDownLatch(1);

    private OneDrive(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("onedrive", Context.MODE_PRIVATE);
        for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) // downloaded items: id -> file extension, kept in memory
            if (e.getKey().startsWith("dl:") && e.getValue() instanceof String) dlExt.put(e.getKey().substring(3), (String) e.getValue());
        new Thread(new Runnable() {
            @Override public void run() {
                loadCatalog();
                catalogReady.countDown();
                boolean gone = false; // downloads deleted outside the app are forgotten
                for (String id : new ArrayList<>(dlExt.keySet())) {
                    File f = localFile(id);
                    if (f == null || !f.isFile() || f.length() == 0) { dlExt.remove(id); prefs.edit().remove("dl:" + id).apply(); gone = true; }
                }
                if (gone) changed();
            }
        }, "onedrive-catalog").start();
    }

    private void awaitCatalog() { try { catalogReady.await(3, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { } }

    public static boolean isOd(String path) { return path != null && path.startsWith(PREFIX); }
    public static String idOf(String path) { return path.substring(PREFIX.length()); }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    /** True when the last notification was only download progress (the screen just redraws rows). */
    public volatile boolean progressOnly;

    private void progressChanged() {
        main.post(new Runnable() {
            @Override public void run() { progressOnly = true; for (Listener l : new ArrayList<>(listeners)) try { l.onOneDrive(); } catch (Throwable ignored) { } progressOnly = false; }
        });
    }

    private void changed() {
        main.post(new Runnable() {
            @Override public void run() { for (Listener l : new ArrayList<>(listeners)) try { l.onOneDrive(); } catch (Throwable ignored) { } }
        });
    }

    public boolean signedIn() { return prefs.getString("refresh", null) != null; }
    public String account() { return prefs.getString("account", ""); }

    // ------------------------------------------------------------ sign-in (device code flow)

    /** Ask Microsoft for a code; then wait (polling) until the user approves it on their phone. */
    public void signIn(final Result<Code> onCode, final Result<Boolean> onDone) {
        final int gen = ++signInGen;
        new Thread(new Runnable() { // its own thread: polling can last up to 15 minutes
            @Override public void run() {
                JSONObject r;
                try {
                    r = postRaw(AUTH + "devicecode", "client_id=" + enc(CLIENT_ID) + "&scope=" + enc(SCOPE));
                } catch (Throwable t) {
                    if (gen == signInGen) post(onDone, false, Updater.online(ctx) ? "Couldn't reach Microsoft. Try again." : "No internet connection");
                    return;
                }
                if (!r.has("device_code")) { // e.g. a problem with the app registration: show Microsoft's reason
                    if (gen == signInGen) post(onDone, false, describe(r));
                    return;
                }
                final Code c = new Code();
                c.userCode = r.optString("user_code");
                c.url = r.optString("verification_uri", "https://www.microsoft.com/link");
                c.message = r.optString("message", "");
                c.expiresIn = r.optInt("expires_in", 900);
                post(onCode, c, null);
                String device = r.optString("device_code");
                int interval = Math.max(3, r.optInt("interval", 5));
                long until = System.currentTimeMillis() + c.expiresIn * 1000L;
                while (System.currentTimeMillis() < until && gen == signInGen) {
                    try { Thread.sleep(interval * 1000L); } catch (InterruptedException e) { return; }
                    if (gen != signInGen) return;
                    JSONObject t;
                    try {
                        t = postRaw(AUTH + "token", "grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code")
                                + "&client_id=" + enc(CLIENT_ID) + "&device_code=" + enc(device));
                    } catch (Throwable net) { continue; } // a network blip: keep waiting
                    if (t.has("access_token")) {
                        try { saveTokens(t, signOutGen); } catch (Throwable e) { post(onDone, false, "Sign-in failed. Try again."); return; }
                        try {
                            JSONObject me = graphJson(GRAPH + "/me?$select=displayName,userPrincipalName,mail");
                            String who = str(me, "mail");
                            if (who.isEmpty()) who = str(me, "userPrincipalName");
                            if (who.isEmpty()) who = str(me, "displayName");
                            prefs.edit().putString("account", who).apply();
                        } catch (Throwable ignored) { }
                        changed();
                        if (gen == signInGen) post(onDone, true, null);
                        return;
                    }
                    String err = t.optString("error", "");
                    if ("slow_down".equals(err)) interval += 5;
                    else if ("authorization_declined".equals(err)) { if (gen == signInGen) post(onDone, false, "Sign-in was declined"); return; }
                    else if ("expired_token".equals(err)) { if (gen == signInGen) post(onDone, false, "The code expired. Try again."); return; }
                    else if (!"authorization_pending".equals(err) && !err.isEmpty()) { if (gen == signInGen) post(onDone, false, describe(t)); return; }
                }
                if (gen == signInGen) post(onDone, false, "The code expired. Try again.");
            }
        }, "onedrive-signin").start();
    }

    private static String describe(JSONObject err) {
        String d = err.optString("error_description", "");
        int cut = d.indexOf("\r");
        if (cut < 0) cut = d.indexOf("\n");
        if (cut > 0) d = d.substring(0, cut);
        if (d.isEmpty()) d = err.optString("error", "unknown error");
        return "Microsoft says: " + d;
    }

    private static String str(JSONObject o, String k) { return o == null || o.isNull(k) ? "" : o.optString(k, ""); }

    public void cancelSignIn() { signInGen++; }

    public void signOut() {
        signInGen++;
        synchronized (tokenLock) {
            signOutGen++;
            prefs.edit().remove("refresh").remove("account").commit();
            accessToken = null; accessExpires = 0;
        }
        synchronized (this) { listings.clear(); listErrors.clear(); }
        changed();
    }

    private void saveTokens(JSONObject t, int outGen) throws Exception {
        synchronized (tokenLock) {
            if (outGen != signOutGen) throw new Exception("signed-out"); // signed out meanwhile: don't keep the new tokens
            accessToken = t.getString("access_token");
            accessExpires = System.currentTimeMillis() + (t.optLong("expires_in", 3600) - 120) * 1000L;
            String rt = t.optString("refresh_token", null);
            // refresh tokens rotate: keep the newest, written straight away (commit) so a power cut can't lose it
            if (rt != null && !rt.isEmpty() && !"null".equals(rt)) prefs.edit().putString("refresh", rt).commit();
        }
    }

    /** A valid access token, renewed with the refresh token when needed. Call off the main thread. */
    private String token() throws Exception {
        String at = accessToken;
        if (at != null && System.currentTimeMillis() < accessExpires) return at;
        synchronized (tokenLock) { // only token refreshes wait on each other; the screen never takes this lock
            if (accessToken != null && System.currentTimeMillis() < accessExpires) return accessToken;
            String rt = prefs.getString("refresh", null);
            if (rt == null) throw new Exception("signed-out");
            int outGen = signOutGen;
            JSONObject t = postRaw(AUTH + "token", "grant_type=refresh_token&client_id=" + enc(CLIENT_ID)
                    + "&refresh_token=" + enc(rt) + "&scope=" + enc(SCOPE));
            if (!t.has("access_token")) {
                String err = t.optString("error", "");
                if ("invalid_grant".equals(err) || "interaction_required".equals(err)) { // revoked or expired: sign in again
                    prefs.edit().remove("refresh").commit();
                    changed();
                    throw new Exception("signed-out");
                }
                throw new Exception("token");
            }
            saveTokens(t, outGen);
            return accessToken;
        }
    }

    // ------------------------------------------------------------ browsing

    /** Cached listing of a folder (null id = My files), or null if not loaded yet. */
    public synchronized List<Item> cached(String folderId) { return listings.get(folderId == null ? "root" : folderId); }

    /** Why the last load of this folder failed, or null. */
    public synchronized String listError(String folderId) { return listErrors.get(folderId == null ? "root" : folderId); }

    /** Forget a folder's listing so the next look loads it again. */
    public synchronized void refresh(String folderId) { String k = folderId == null ? "root" : folderId; listings.remove(k); listErrors.remove(k); }

    /** Load a folder in the background (ignored if it's already loading); listeners hear when it's done. */
    public void list(final String folderId) {
        final String key = folderId == null ? "root" : folderId;
        synchronized (this) { if (!listing.add(key)) return; listErrors.remove(key); }
        net.execute(new Runnable() {
            @Override public void run() {
                try {
                    List<Item> out = new ArrayList<>();
                    String url = GRAPH + "/me/drive/" + (folderId == null ? "root" : "items/" + folderId) + "/children?$top=200";
                    while (url != null && out.size() < 5000) {
                        JSONObject j = graphJson(url);
                        JSONArray v = j.optJSONArray("value");
                        if (v != null) for (int i = 0; i < v.length(); i++) {
                            Item it = parse(v.getJSONObject(i));
                            if (it != null) out.add(it);
                        }
                        url = j.optString("@odata.nextLink", null);
                        if (url != null && url.isEmpty()) url = null;
                    }
                    java.util.Collections.sort(out, new java.util.Comparator<Item>() {
                        @Override public int compare(Item a, Item b) {
                            if (a.folder != b.folder) return a.folder ? -1 : 1;
                            return a.name.compareToIgnoreCase(b.name);
                        }
                    });
                    synchronized (OneDrive.this) { listings.put(key, out); listing.remove(key); }
                    saveCatalogSoon();
                } catch (Throwable t) {
                    synchronized (OneDrive.this) { listErrors.put(key, message(t)); listing.remove(key); }
                }
                changed();
            }
        });
    }

    private final HashMap<String, List<Item>> searches = new HashMap<>();
    private final java.util.HashSet<String> searching = new java.util.HashSet<>();

    /** Results of a OneDrive search (music and videos), or null while it runs; listeners hear when it's done. */
    public synchronized List<Item> searchResults(String q) { return searches.get(q.toLowerCase(Locale.ROOT)); }

    public void search(final String query) {
        final String key = query.toLowerCase(Locale.ROOT);
        synchronized (this) { if (searches.containsKey(key) || !searching.add(key)) return; }
        net.execute(new Runnable() {
            @Override public void run() {
                List<Item> out = new ArrayList<>();
                try {
                    String q = query.replace("'", "''");
                    JSONObject j = graphJson(GRAPH + "/me/drive/root/search(q='" + enc(q).replace("+", "%20") + "')?$top=100");
                    JSONArray v = j.optJSONArray("value");
                    if (v != null) for (int i = 0; i < v.length(); i++) { Item it = parse(v.getJSONObject(i)); if (it != null && !it.folder) out.add(it); }
                } catch (Throwable ignored) { }
                synchronized (OneDrive.this) { searches.put(key, out); searching.remove(key); if (searches.size() > 30) searches.clear(); }
                changed();
            }
        });
    }

    private Item parse(JSONObject o) {
        Item it = new Item();
        it.id = o.optString("id");
        it.name = o.optString("name");
        JSONObject pr = o.optJSONObject("parentReference");
        it.parent = pr == null ? "" : pr.optString("name", "");
        if (o.has("folder")) { it.folder = true; it.childCount = o.optJSONObject("folder").optInt("childCount"); return it; }
        String low = it.name.toLowerCase(Locale.ROOT);
        it.audio = endsWith(low, Library.AUDIO) || o.has("audio");
        it.video = !it.audio && (endsWith(low, Library.VIDEO) || o.has("video"));
        if (!it.audio && !it.video) return null; // only music and videos are shown
        it.size = o.optLong("size");
        int dot = it.name.lastIndexOf('.');
        it.title = dot > 0 ? it.name.substring(0, dot) : it.name;
        it.artist = ""; it.album = "";
        JSONObject a = o.optJSONObject("audio");
        if (a != null) {
            if (!str(a, "title").isEmpty()) it.title = str(a, "title");
            it.artist = str(a, "artist");
            if (it.artist.isEmpty()) it.artist = str(a, "albumArtist");
            it.album = str(a, "album");
            it.durationMs = a.optLong("duration");
        }
        JSONObject vv = o.optJSONObject("video");
        if (vv != null) it.durationMs = vv.optLong("duration");
        synchronized (this) { catalog.put(it.id, it); catalogDirty = true; }
        return it;
    }

    private static boolean endsWith(String low, String[] ext) { for (String e : ext) if (low.endsWith(e)) return true; return false; }

    public Item item(String id) {
        if (catalogReady.getCount() > 0 && Looper.myLooper() != Looper.getMainLooper()) awaitCatalog(); // never make the screen wait
        synchronized (this) { return catalog.get(id); }
    }

    /** A fresh, pre-authenticated address to stream or download an item (valid for a short time). */
    public String streamUrl(String id) throws Exception {
        String u = null;
        try {
            JSONObject j = graphJson(GRAPH + "/me/drive/items/" + id + "?$select=id,@microsoft.graph.downloadUrl");
            u = j.optString("@microsoft.graph.downloadUrl", null);
        } catch (Exception e) { if ("signed-out".equals(e.getMessage())) throw e; }
        if (u == null || u.isEmpty()) {
            JSONObject j = graphJson(GRAPH + "/me/drive/items/" + id);
            u = j.optString("@microsoft.graph.downloadUrl", null);
        }
        if (u == null || u.isEmpty()) throw new Exception("no-url");
        return u;
    }

    /** Cover or video thumbnail from OneDrive (call off the main thread). */
    public Bitmap thumbnail(String id, int max) {
        try {
            HttpURLConnection h = open(GRAPH + "/me/drive/items/" + id + "/thumbnails/0/" + (max > 200 ? "large" : "medium") + "/content", token());
            if (h.getResponseCode() / 100 != 2) { h.disconnect(); return null; }
            InputStream in = h.getInputStream();
            Bitmap b = BitmapFactory.decodeStream(in);
            in.close(); h.disconnect();
            return Art.fit(b, max);
        } catch (Throwable t) { return null; }
    }

    // ------------------------------------------------------------ downloads

    public File downloadDir() {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File d = new File(base, "OneDrive");
        d.mkdirs();
        return d;
    }

    /** The downloaded file for an item, or null. */
    private File dlDir;

    public File localFile(String id) {
        String e = dlExt.get(id); // the file's extension, saved when it was downloaded
        if (e == null) return null;
        if (dlDir == null) dlDir = downloadDir();
        return new File(dlDir, safe(id) + e);
    }

    /** From memory, no disk access (safe to call while drawing). */
    public boolean downloaded(String id) { return dlExt.containsKey(id); }

    /** -1 when not downloading, otherwise 0..100. */
    public synchronized int progress(String id) { Integer p = downloading.get(id); return p == null ? -1 : p; }

    public void download(final String id) {
        if (downloaded(id)) return;
        cancelled.remove(id);
        synchronized (this) { if (downloading.containsKey(id)) return; downloading.put(id, 0); }
        changed();
        dl.execute(new Runnable() {
            @Override public void run() {
                Item it = item(id);
                File out = new File(downloadDir(), safe(id) + ext(it == null ? "" : it.name));
                File part = new File(out.getPath() + ".part");
                long got = 0;
                boolean ok = false;
                InputStream in = null;
                OutputStream fo = null;
                try {
                    HttpURLConnection h = open(streamUrl(id), null);
                    if (h.getResponseCode() / 100 != 2) throw new Exception("HTTP " + h.getResponseCode());
                    long total = h.getContentLength();
                    if (total <= 0 && it != null) total = it.size;
                    in = h.getInputStream();
                    fo = new FileOutputStream(part);
                    byte[] buf = new byte[65536];
                    int n, lastP = -1;
                    long lastNotify = 0;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled.contains(id)) throw new Exception("cancelled");
                        fo.write(buf, 0, n); got += n;
                        if (total > 0) {
                            int p = (int) Math.min(99, got * 100 / total);
                            if (p != lastP) {
                                lastP = p;
                                synchronized (OneDrive.this) { downloading.put(id, p); }
                                long now = System.currentTimeMillis(); // smooth progress, but at most about 4 screen updates a second
                                if (now - lastNotify > 250) { lastNotify = now; progressChanged(); }
                            }
                        }
                    }
                    fo.close(); fo = null; in.close(); in = null; h.disconnect();
                    if (total > 0 && got < total) throw new Exception("incomplete"); // never keep a cut-off file
                    ok = part.renameTo(out);
                } catch (Throwable t) {
                    part.delete();
                } finally {
                    try { if (fo != null) fo.close(); } catch (Throwable ignored) { }
                    try { if (in != null) in.close(); } catch (Throwable ignored) { }
                }
                synchronized (OneDrive.this) { downloading.remove(id); }
                if (ok && cancelled.remove(id)) { out.delete(); ok = false; lastDownload = null; changed(); return; }
                if (ok) { String e = ext(it == null ? "" : it.name); dlExt.put(id, e); prefs.edit().putString("dl:" + id, e).apply(); saveCatalogSoon(); }
                boolean wasCancelled = cancelled.remove(id);
                lastDownload = ok ? (it == null ? "Download" : it.title) + " downloaded. Plays offline." : wasCancelled ? null : "Download failed. Check the internet connection.";
                changed();
            }
        });
    }

    /** Message about the most recent finished download (the screen shows it once). */
    public volatile String lastDownload;

    public void removeDownload(String id) {
        synchronized (this) { if (downloading.containsKey(id)) cancelled.add(id); } // stop one that's still downloading
        File f = localFile(id);
        if (f != null) f.delete();
        dlExt.remove(id);
        prefs.edit().remove("dl:" + id).apply();
        changed();
    }

    public void removeAllDownloads() {
        synchronized (this) { cancelled.addAll(downloading.keySet()); }
        File[] fs = downloadDir().listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dlExt.clear();
        SharedPreferences.Editor e = prefs.edit();
        for (String k : prefs.getAll().keySet()) if (k.startsWith("dl:")) e.remove(k);
        e.apply();
        changed();
    }

    /** Downloaded items (songs or videos) that are on the unit now. */
    public List<Item> downloads(boolean videos) {
        List<Item> out = new ArrayList<>();
        for (String id : dlExt.keySet()) {
            Item it = item(id);
            if (it != null && (videos ? it.video : it.audio)) out.add(it);
        }
        return out;
    }

    public long downloadBytes() {
        long n = 0;
        File[] fs = downloadDir().listFiles();
        if (fs != null) for (File f : fs) n += f.length();
        return n;
    }

    /** Playable now: downloaded, or streamable because we're signed in. */
    public boolean available(String id) { return downloaded(id) || signedIn(); }

    // ------------------------------------------------------------ catalog of items seen (so playlists and the queue know their names)

    private File catalogFile() { return new File(ctx.getFilesDir(), "onedrive_items.json"); }

    private void loadCatalog() {
        try {
            File f = catalogFile();
            if (!f.exists()) return;
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            in.close();
            JSONArray a = new JSONArray(new String(b, 0, n, "UTF-8"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item it = new Item();
                it.id = o.getString("id"); it.name = o.optString("name"); it.parent = o.optString("parent");
                it.title = o.optString("title"); it.artist = o.optString("artist"); it.album = o.optString("album");
                it.audio = o.optBoolean("audio"); it.video = o.optBoolean("video");
                it.durationMs = o.optLong("dur"); it.size = o.optLong("size");
                synchronized (this) { if (!catalog.containsKey(it.id)) catalog.put(it.id, it); }
            }
        } catch (Throwable ignored) { }
    }

    private final Runnable catalogSaver = new Runnable() {
        @Override public void run() { net.execute(new Runnable() { @Override public void run() { saveCatalog(); } }); }
    };

    private void saveCatalogSoon() { main.removeCallbacks(catalogSaver); main.postDelayed(catalogSaver, 3000); }

    private void saveCatalog() {
        JSONArray a = new JSONArray();
        synchronized (this) {
            if (!catalogDirty) return;
            catalogDirty = false;
            int n = 0;
            List<Item> order = new ArrayList<>();
            for (Item it : catalog.values()) if (prefs.contains("dl:" + it.id)) order.add(it); // downloads are always kept
            for (Item it : catalog.values()) if (!prefs.contains("dl:" + it.id)) order.add(it);
            for (Item it : order) {
                if (++n > 20000) break;
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", it.id); o.put("name", it.name); o.put("parent", it.parent); o.put("title", it.title);
                    o.put("artist", it.artist); o.put("album", it.album); o.put("audio", it.audio); o.put("video", it.video);
                    o.put("dur", it.durationMs); o.put("size", it.size);
                    a.put(o);
                } catch (Throwable ignored) { }
            }
        }
        try {
            File tmp = new File(ctx.getFilesDir(), "onedrive_items.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(a.toString().getBytes("UTF-8"));
            out.close();
            tmp.renameTo(catalogFile());
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ HTTP

    private JSONObject graphJson(String url) throws Exception {
        HttpURLConnection h = open(url, token());
        int code = h.getResponseCode();
        if (code == 401) { synchronized (this) { accessToken = null; } h.disconnect(); h = open(url, token()); code = h.getResponseCode(); }
        if (code / 100 != 2) { h.disconnect(); throw new Exception("HTTP " + code); }
        String s = read(h.getInputStream());
        h.disconnect();
        return new JSONObject(s);
    }

    private static HttpURLConnection open(String url, String bearer) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "Drift-Player");
        if (bearer != null) h.setRequestProperty("Authorization", "Bearer " + bearer);
        return h;
    }

    private static JSONObject post(String url, String body) throws Exception {
        JSONObject j = postRaw(url, body);
        if (j.has("error")) throw new Exception(j.optString("error"));
        return j;
    }

    /** POST a form and return the JSON body, also for 4xx answers (the token endpoint reports "pending" that way). */
    private static JSONObject postRaw(String url, String body) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        h.setRequestMethod("POST");
        h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        OutputStream o = h.getOutputStream();
        o.write(body.getBytes("UTF-8"));
        o.close();
        int code = h.getResponseCode();
        InputStream in = code / 100 == 2 ? h.getInputStream() : h.getErrorStream();
        String s = in == null ? "{}" : read(in);
        h.disconnect();
        return new JSONObject(s);
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    private static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }
    private static String safe(String id) { return id.replaceAll("[^A-Za-z0-9!_-]", "_"); }
    private static String ext(String name) { int d = name.lastIndexOf('.'); return d > 0 ? name.substring(d).toLowerCase(Locale.ROOT) : ""; }

    private String message(Throwable t) {
        if ("signed-out".equals(t.getMessage())) return "Sign in to OneDrive again";
        return Updater.online(ctx) ? "Couldn't load from OneDrive. Try again." : "No internet connection";
    }

    private <T> void post(final Result<T> r, final T v, final String err) {
        if (r == null) return;
        main.post(new Runnable() { @Override public void run() { r.done(v, err); } });
    }
}
