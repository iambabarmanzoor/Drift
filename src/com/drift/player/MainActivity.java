/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Drift Player's one screen: the navigation rail, the library on the left and the Now Playing card
 * on the right, laid out on the design's 1280 x 720 canvas and scaled to fit the unit.
 */
public class MainActivity extends Activity implements Rows.Host, Library.Listener, PlayerService.Listener,
        RailView.Host, NowPlayingCard.Host, Updater.Listener, OneDrive.Listener {

    static final int MUSIC = 0, VIDEOS = 1, PLAYLISTS = 2, SETTINGS = 3;
    static final String[] SRC_KEYS = { "all", Library.UNIT, Library.USB, Library.OD };
    static final String[] MUSIC_TABS = { "Songs", "Albums", "Artists", "Folders" };
    static final String[] VIDEO_TABS = { "All videos", "Continue watching", "Folders" };

    private final Handler main = new Handler(Looper.getMainLooper());
    private Library lib;
    private Store store;
    private OneDrive od;
    private final List<String[]> odStack = new ArrayList<>(); // open OneDrive folders: {id, name}
    private SharedPreferences prefs;

    private FrameLayout root, stage, header, layer, queueLayer;
    private RailView rail;
    private Segments.Source source;
    private Segments.Tabs tabs;
    private ListView list;
    private ScrollView settingsView;
    private Rows.Adapter adapter;
    private NowPlayingCard card;
    private TextView toastView;
    private float scale = 1;

    // navigation state
    private int page = MUSIC, tab = 0, srcSel = 2;
    private boolean usbWasPresent;
    private Group group;             // an opened album / artist / folder
    private String playlistKey;      // an opened playlist ("liked", "recent", "most" or a playlist index)
    private boolean searching;
    private String query = "";
    private EditText searchBox;
    private final Map<String, Integer> scrollMemo = new LinkedHashMap<>();

    static final class Group { String title, sub, kind; List<String> paths; boolean videos; int scroll; }

    // ------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Theme.load(this);
        lib = Library.get(this);
        store = Store.get(this);
        od = OneDrive.get(this);
        prefs = getSharedPreferences("player", MODE_PRIVATE);
        srcSel = prefs.getInt("src", 0);
        page = prefs.getInt("reopen_page", MUSIC);
        prefs.edit().remove("reopen_page").apply();
        build();
        PlayerService.start(this);
        if (!canReadStorage()) {
            prefs.edit().putBoolean("asked_storage", true).apply();
            requestPermissions(new String[] { Manifest.permission.READ_EXTERNAL_STORAGE }, 1);
        } else if (!lib.scanned()) lib.rescan();
        Updater.cleanup(this);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (ok) lib.rescan();
        else toast("Allow access to storage so Drift Player can find your music and videos");
        refreshList(false);
    }

    private boolean canReadStorage() { return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED; }

    /** Shown instead of the library while storage access is off: one button that fixes it. */
    private void permissionItems(List<Rows.Item> items) {
        items.add(empty("Drift Player needs access to storage to find your music and videos"));
        Rows.Item acts = new Rows.Item(); acts.type = Rows.ACTIONS; acts.buttons = new ArrayList<>();
        Ui.Btn allow = new Ui.Btn(this, "Allow access", -1, false);
        allow.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            if (shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE) || !prefs.getBoolean("asked_storage", false)) {
                prefs.edit().putBoolean("asked_storage", true).apply();
                requestPermissions(new String[] { Manifest.permission.READ_EXTERNAL_STORAGE }, 1);
            } else { // "don't ask again" was chosen: only the app's settings page can turn it on
                try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName()))); }
                catch (Throwable t) { toast("Turn on Storage for Drift Player in the car's Settings > Apps"); }
            }
        } });
        acts.buttons.add(allow);
        items.add(acts);
    }

    @Override protected void onResume() {
        super.onResume();
        immersive();
        lib.addListener(this);
        PlayerService.addListener(this);
        od.addListener(this);
        Updater.autoCheck(this, this);
        usbWasPresent = lib.usbPresent();
        if (canReadStorage() && !lib.scanned() && !lib.scanning()) lib.rescan(); // access may have been turned on in Settings
        rail.setPage(page);
        updateRailSource();
        if (!searching) buildHeader();
        refreshList(true);
        card.refresh();
    }

    @Override protected void onPause() {
        super.onPause();
        lib.removeListener(this);
        PlayerService.removeListener(this);
        od.removeListener(this);
    }

    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); if (has) immersive(); }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onBackPressed() {
        if (layer.getChildCount() > 0) { closeLayer(); return; }
        if (queueLayer.getVisibility() == View.VISIBLE) { queueLayer.setVisibility(View.GONE); return; }
        if (searching) { closeSearch(); return; }
        if (group != null) { closeGroup(); return; }
        if (isOdView() && !odStack.isEmpty()) { odBack(); return; }
        if (playlistKey != null) { playlistKey = null; refreshAll(false); return; }
        if (page != MUSIC) { go(MUSIC); return; }
        moveTaskToBack(true);
    }

    // ------------------------------------------------------------ building the screen

    private void build() {
        root = new FrameLayout(this) {
            @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
                super.onLayout(ch, l, t, r, b);
                float w = r - l, h = b - t;
                scale = Math.min(w / 1280f, h / 720f);
                stage.setPivotX(0); stage.setPivotY(0);
                stage.setScaleX(scale); stage.setScaleY(scale);
                stage.setTranslationX((w - 1280 * scale) / 2);
                stage.setTranslationY((h - 720 * scale) / 2);
            }
        };
        stage = new ArrowFrame(this);
        root.addView(stage, new FrameLayout.LayoutParams(1280, 720));
        setContentView(root);
        // one full-screen background only: the root's (the window's own and the stage's would be painted underneath for nothing)
        getWindow().setBackgroundDrawable(null);
        root.setBackgroundColor(Theme.t.canvas);

        rail = new RailView(this, this);
        add(stage, rail, 0, 0, 118, 720);

        header = new FrameLayout(this);
        add(stage, header, 154, 20, 1104, 56);

        tabs = new Segments.Tabs(this, new Segments.Pick() { @Override public void picked(int i) { tab = i; refreshList(false); } });
        add(stage, tabs, 154, 88, 610, 52);

        adapter = new Rows.Adapter(this, this);
        list = new ListView(this);
        list.setAdapter(adapter);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, 12);
        add(stage, list, 154, 152, 610, 546);

        settingsView = new ScrollView(this);
        settingsView.setVerticalScrollBarEnabled(false);
        settingsView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        add(stage, settingsView, 154, 88, 1104, 610);
        settingsView.setVisibility(View.GONE);

        card = new NowPlayingCard(this, this);
        add(stage, card, 784, 88, 474, 610);

        queueLayer = new FrameLayout(this);
        add(stage, queueLayer, 784, 88, 474, 610);
        queueLayer.setVisibility(View.GONE);

        layer = new FrameLayout(this);
        add(stage, layer, 0, 0, 1280, 720);

        toastView = Ui.text(this, 17, 600, Theme.t.text);
        toastView.setGravity(Gravity.CENTER);
        toastView.setPadding(22, 0, 22, 0);
        toastView.setBackground(Ui.box(Theme.t.overlay, 16, Theme.t.divider));
        toastView.setElevation(12);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 52);
        tl.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tl.bottomMargin = 24;
        stage.addView(toastView, tl);
        toastView.setTranslationX(457 - 640);
        toastView.setVisibility(View.GONE);
    }

    private static void add(FrameLayout parent, View v, float x, float y, float w, float h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) w, (int) h);
        lp.leftMargin = (int) x; lp.topMargin = (int) y;
        parent.addView(v, lp);
    }

    private void place(View v, float x, float y, float w, float h) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        lp.leftMargin = (int) x; lp.topMargin = (int) y; lp.width = (int) w; lp.height = (int) h;
        v.setLayoutParams(lp);
    }

    // ------------------------------------------------------------ refresh

    private void refreshAll(boolean keepScroll) {
        rail.setPage(page);
        updateRailSource();
        buildHeader();
        refreshList(keepScroll);
        card.refresh();
    }

    private void updateRailSource() {
        PlayerService ps = PlayerService.get();
        Library.Song s = ps == null ? null : ps.current();
        if (s != null && ps.streaming()) rail.setSource("OneDrive", Ico.CLOUD, true);
        else if (s != null) rail.setSource(Library.USB.equals(s.src) ? "USB" : "This unit", Library.USB.equals(s.src) ? Ico.USB : Ico.UNIT, Library.USB.equals(s.src) && lib.usbPresent());
        else if (lib.usbPresent()) rail.setSource("USB", Ico.USB, true);
        else rail.setSource("No source", Ico.UNIT, false);
    }

    private String src() {
        if (srcSel == 2 && !lib.usbPresent()) srcSel = 0;
        return SRC_KEYS[srcSel];
    }

    /** Songs for the selected source. OneDrive downloads are on the unit, so they show under All and This unit. */
    private List<Library.Song> visSongs() {
        String s = src();
        List<Library.Song> out = new ArrayList<>();
        if (Library.OD.equals(s)) return out;
        for (Library.Song x : lib.songs()) if ("all".equals(s) || x.src.equals(s)) out.add(x);
        List<OneDrive.Item> dl = Library.USB.equals(s) ? null : od.downloads(false);
        if (dl == null || dl.isEmpty()) return out; // the library list is already in title order
        for (OneDrive.Item it : dl) out.add(lib.songFor(it.path()));
        return byTitle(out);
    }

    /** Sort by title, reading each title once (tags can change while the list is sorted). */
    private static List<Library.Song> byTitle(List<Library.Song> in) {
        final String[] keys = new String[in.size()];
        Integer[] order = new Integer[keys.length];
        for (int i = 0; i < keys.length; i++) { String t = in.get(i).title; keys[i] = t == null ? "" : t; order[i] = i; }
        java.util.Arrays.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) { return keys[a].compareToIgnoreCase(keys[b]); }
        });
        List<Library.Song> out = new ArrayList<>(keys.length);
        for (Integer i : order) out.add(in.get(i));
        return out;
    }

    private List<Library.Video> visVideos() {
        String s = src();
        List<Library.Video> out = new ArrayList<>();
        if (Library.OD.equals(s)) return out;
        for (Library.Video x : lib.videos()) if ("all".equals(s) || x.src.equals(s)) out.add(x);
        if (!Library.USB.equals(s)) for (OneDrive.Item it : od.downloads(true)) out.add(lib.videoFor(it.path()));
        return out;
    }

    private boolean isOdView() { return (page == MUSIC || page == VIDEOS) && Library.OD.equals(src()) && !searching && group == null; }

    private void buildHeader() {
        header.removeAllViews();
        boolean media = page == MUSIC || page == VIDEOS;
        if (searching) {
            buildSearchBox();
            tabs.setVisibility(View.GONE);
            listTop(88);
            return;
        }
        if (isOdView() && !odStack.isEmpty()) {
            Ui.IconBtn back = new Ui.IconBtn(this, Ico.BACK);
            back.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { odBack(); } });
            add(header, back, 0, 2, 56, 52);
            TextView t = Ui.text(this, 26, 700, Theme.t.text);
            t.setText(odStack.get(odStack.size() - 1)[1]);
            add(header, t, 72, 12, 640, 34);
            t.measure(0, 0);
            TextView sub = Ui.text(this, 16, 400, Theme.t.text2);
            sub.setText("OneDrive");
            add(header, sub, 72 + Math.min(640, t.getMeasuredWidth()) + 14, 22, 200, 22);
            tabs.setVisibility(View.GONE);
            listTop(88);
            return;
        }
        if (group != null || (page == PLAYLISTS && playlistKey != null)) {
            Ui.IconBtn back = new Ui.IconBtn(this, Ico.BACK);
            back.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (group != null) closeGroup(); else { playlistKey = null; refreshAll(false); } } });
            add(header, back, 0, 2, 56, 52);
            String title, sub;
            if (group != null) { title = group.title; sub = group.sub; }
            else { PL p = playlist(playlistKey); title = p.name; sub = p.items.size() + (Store.VIDEO.equals(p.type) ? " videos" : (p.items.size() == 1 ? " song" : " songs")); }
            TextView t = Ui.text(this, 26, 700, Theme.t.text);
            t.setText(title);
            t.setLetterSpacing(-0.015f);
            add(header, t, 72, 12, 640, 34);
            t.measure(0, 0);
            TextView s = Ui.text(this, 16, 400, Theme.t.text2);
            s.setText(sub);
            add(header, s, 72 + Math.min(640, t.getMeasuredWidth()) + 14, 22, 240, 22);
            tabs.setVisibility(View.GONE);
            listTop(88);
            return;
        }
        String title = RailView.LABELS[page];
        TextView t = Ui.text(this, 34, 700, Theme.t.text);
        t.setText(title);
        t.setLetterSpacing(-0.023f);
        add(header, t, 0, 6, 300, 44);
        t.measure(0, 0);
        TextView cnt = Ui.text(this, 17, 400, Theme.t.text2);
        String c = "";
        if (page == MUSIC) c = plural(visSongs().size(), "song");
        if (page == VIDEOS) c = plural(visVideos().size(), "video");
        if (media && Library.OD.equals(src())) c = od.signedIn() ? "OneDrive" : "";
        if (page == PLAYLISTS) c = plural(store.lists.size(), "playlist");
        if (lib.scanning() && media && lib.songs().isEmpty()) c = "Looking for music…";
        cnt.setText(c);
        add(header, cnt, t.getMeasuredWidth() + 16, 25, 300, 24);
        if (media) {
            boolean usb = lib.usbPresent();
            if (!usb && srcSel == 2) srcSel = 0;
            source = new Segments.Source(this, new Segments.Pick() {
                @Override public void picked(int i) { srcSel = i; odStack.clear(); prefs.edit().putInt("src", i).apply(); buildHeader(); refreshList(false); }
            });
            source.set(new String[] { "All", "This unit", "USB", "OneDrive" }, new int[] { Ico.LAYERS, Ico.UNIT, Ico.USB, Ico.CLOUD },
                    new boolean[] { true, true, usb, true }, srcSel);
            add(header, source, 1104 - 56 - 20 - 600, 2, 600, 52);
            Ui.IconBtn search = new Ui.IconBtn(this, Ico.SEARCH);
            search.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openSearch(); } });
            add(header, search, 1104 - 56, 2, 56, 52);
            if (Library.OD.equals(src())) { tabs.setVisibility(View.GONE); listTop(88); }
            else {
                tabs.set(page == MUSIC ? MUSIC_TABS : VIDEO_TABS, tab);
                tabs.setVisibility(View.VISIBLE);
                listTop(152);
            }
        } else {
            tabs.setVisibility(View.GONE);
            listTop(88);
        }
    }

    /** The Videos page uses the full width (no music card); everything else shares the screen with Now Playing. */
    private boolean wide() {
        if (searching) return false;
        if (page == VIDEOS || page == SETTINGS) return true;
        return page == PLAYLISTS && playlistKey != null && Store.VIDEO.equals(playlist(playlistKey).type); // a video playlist
    }

    private int listWidth() { return wide() ? 1104 : 610; }

    private void listTop(int top) {
        int w = listWidth();
        place(list, 154, top, w, 720 - 22 - top);
        place(tabs, 154, 88, w, 52);
        boolean showCard = !wide();
        card.setVisibility(showCard ? View.VISIBLE : View.GONE);
        if (!showCard) queueLayer.setVisibility(View.GONE);
    }

    private static String plural(int n, String w) { return n + " " + w + (n == 1 ? "" : "s"); }

    // ------------------------------------------------------------ list content

    private void refreshList(boolean keepScroll) {
        if (page == SETTINGS && !searching) {
            list.setVisibility(View.GONE);
            settingsView.setVisibility(View.VISIBLE);
            buildSettings();
            return;
        }
        settingsView.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        int pos = list.getFirstVisiblePosition();
        View first = list.getChildAt(0);
        int off = first == null ? 0 : first.getTop();
        List<Rows.Item> items = new ArrayList<>();
        if (searching) searchItems(items);
        else if (group != null) groupItems(items);
        else if (isOdView()) odItems(items);
        else if ((page == MUSIC || page == VIDEOS) && !canReadStorage() && visSongs().isEmpty() && visVideos().isEmpty()) permissionItems(items);
        else if (page == MUSIC) musicItems(items);
        else if (page == VIDEOS) videoItems(items);
        else if (page == PLAYLISTS) { if (playlistKey == null) playlistGrid(items); else playlistItems(items); }
        adapter.set(items);
        if (keepScroll) list.setSelectionFromTop(pos, off); else list.setSelection(0);
    }

    private Rows.Item song(Library.Song s) {
        Rows.Item it = new Rows.Item();
        it.type = Rows.SONG;
        it.song = s;
        if ("all".equals(src()) && Library.USB.equals(s.src)) it.badge = "USB";
        if (Library.OD.equals(s.src)) {
            if (Library.OD.equals(src()) && !searching) it.key = "dl"; // show the download button
            else it.badge = od.downloaded(OneDrive.idOf(s.path)) ? "DOWNLOADED" : "ONEDRIVE";
        }
        return it;
    }

    private Rows.Item section(String t) { Rows.Item it = new Rows.Item(); it.type = Rows.SECTION; it.title = t; return it; }
    private Rows.Item empty(String t) { Rows.Item it = new Rows.Item(); it.type = Rows.EMPTY; it.title = t; return it; }

    private void musicItems(List<Rows.Item> items) {
        List<Library.Song> vs = visSongs();
        if (vs.isEmpty()) { items.add(empty(lib.scanning() ? "Looking for music…" : "No songs on this source")); return; }
        if (tab == 0) { for (Library.Song s : vs) items.add(song(s)); return; }
        String kind = tab == 1 ? "album" : tab == 2 ? "artist" : "folder";
        for (Map.Entry<String, List<Library.Song>> e : groupSongs(vs, kind).entrySet()) {
            Rows.Item it = new Rows.Item();
            it.type = Rows.GROUP;
            it.title = e.getKey();
            List<Library.Song> ss = e.getValue();
            it.song = ss.get(0);
            it.sub = plural(ss.size(), "song") + ("album".equals(kind) && !ss.get(0).artist.isEmpty() ? " · " + ss.get(0).artist : "");
            it.round = "artist".equals(kind);
            if ("folder".equals(kind)) it.icon = Ico.FOLDER;
            it.key = kind;
            List<String> paths = new ArrayList<>();
            for (Library.Song s : ss) paths.add(s.path);
            it.data = paths;
            items.add(it);
        }
    }

    private LinkedHashMap<String, List<Library.Song>> groupSongs(List<Library.Song> vs, String kind) {
        LinkedHashMap<String, List<Library.Song>> m = new LinkedHashMap<>();
        // tags may change while sorting: sort a snapshot of the keys
        final String[] keys = new String[vs.size()];
        Integer[] order = new Integer[vs.size()];
        for (int i = 0; i < keys.length; i++) { keys[i] = keyOf(vs.get(i), kind); order[i] = i; }
        java.util.Arrays.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) { return keys[a].compareToIgnoreCase(keys[b]); }
        });
        for (Integer oi : order) {
            Library.Song s = vs.get(oi);
            String key = keys[oi];
            List<Library.Song> l = m.get(key);
            if (l == null) { l = new ArrayList<>(); m.put(key, l); }
            l.add(s);
        }
        if ("album".equals(kind) || "folder".equals(kind)) for (List<Library.Song> l : m.values()) sortByFile(l);
        return m;
    }

    private static void sortByFile(List<Library.Song> l) {
        final java.util.HashMap<Library.Song, String> names = new java.util.HashMap<>(); // one File per song, not per comparison
        for (Library.Song s : l) names.put(s, new File(s.path).getName());
        Collections.sort(l, new Comparator<Library.Song>() {
            @Override public int compare(Library.Song a, Library.Song b) { return names.get(a).compareToIgnoreCase(names.get(b)); }
        });
    }

    private static String keyOf(Library.Song s, String kind) {
        if ("album".equals(kind)) return s.album == null || s.album.isEmpty() ? s.folder : s.album;
        if ("artist".equals(kind)) return s.artist == null || s.artist.isEmpty() ? "Unknown artist" : s.artist;
        return (Library.USB.equals(s.src) ? "USB / " : "") + s.folder;
    }

    private void videoItems(List<Rows.Item> items) {
        List<Library.Video> vv = visVideos();
        if (tab == 2) {
            LinkedHashMap<String, List<String>> m = new LinkedHashMap<>();
            for (Library.Video v : vv) {
                String k = (Library.USB.equals(v.src) ? "USB / " : "") + v.folder;
                List<String> l = m.get(k);
                if (l == null) { l = new ArrayList<>(); m.put(k, l); }
                l.add(v.path);
            }
            for (Map.Entry<String, List<String>> e : m.entrySet()) {
                Rows.Item it = new Rows.Item();
                it.type = Rows.GROUP; it.icon = Ico.FOLDER; it.title = e.getKey(); it.sub = plural(e.getValue().size(), "video");
                it.key = "vfolder"; it.data = e.getValue();
                items.add(it);
            }
            if (items.isEmpty()) items.add(empty("No videos on this source"));
            return;
        }
        if (tab == 1) {
            List<Library.Video> keep = new ArrayList<>();
            for (Library.Video v : vv) if (store.videoPosition(v.path) > 0) keep.add(v);
            vv = keep;
        }
        if (vv.isEmpty()) { items.add(empty(tab == 1 ? "Nothing to continue yet" : lib.scanning() ? "Looking for videos…" : "No videos on this source")); return; }
        addVideoTiles(items, vv);
    }

    private void addVideoTiles(List<Rows.Item> items, List<Library.Video> vv) {
        Rows.Item row = null;
        for (Library.Video v : vv) {
            int cols = wide() ? 3 : 2;
            if (row == null || row.tiles.size() == cols) { row = new Rows.Item(); row.type = Rows.TILES; row.key = "video"; row.cols = cols; row.tiles = new ArrayList<>(); items.add(row); }
            Rows.Tile t = new Rows.Tile();
            t.video = v;
            t.title = v.title;
            long p = store.videoPosition(v.path);
            t.progress = p > 0 && v.durationMs > 0 ? p / (float) v.durationMs : -1;
            t.sub = p > 0 ? "Resume at " + Ui.time(p) : v.subs ? "Subtitles available" : "Not watched";
            t.badge = Library.USB.equals(v.src) ? "USB" : Library.OD.equals(v.src) ? (od.downloaded(OneDrive.idOf(v.path)) ? "Downloaded"
                    : od.progress(OneDrive.idOf(v.path)) >= 0 ? "Downloading " + od.progress(OneDrive.idOf(v.path)) + "%" : "OneDrive") : null;
            t.key = v.path;
            row.tiles.add(t);
        }
    }

    private void searchItems(List<Rows.Item> items) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) { items.add(empty(Library.OD.equals(src()) ? "Type to search your OneDrive" : "Type to search songs, artists and albums")); return; }
        if (Library.OD.equals(src())) { odSearchItems(items, q); return; }
        for (Library.Song s : visSongs()) {
            String hay = (s.title + " " + s.artist + " " + s.album).toLowerCase(Locale.ROOT);
            if (hay.contains(q)) items.add(song(s));
        }
        List<Library.Video> vids = new ArrayList<>();
        for (Library.Video v : visVideos()) if (v.title.toLowerCase(Locale.ROOT).contains(q)) vids.add(v);
        if (!vids.isEmpty()) { items.add(section("Videos")); addVideoTiles(items, vids); }
        if (items.isEmpty()) items.add(empty("No songs found"));
    }

    private final Runnable odSearchRun = new Runnable() {
        @Override public void run() { String q = query.trim(); if (searching && q.length() >= 2) od.search(q); }
    };

    private void odSearchItems(List<Rows.Item> items, String q) {
        if (!od.signedIn()) { items.add(empty("Connect OneDrive in Settings to search it")); return; }
        if (q.length() < 2) { items.add(empty("Keep typing…")); return; }
        List<OneDrive.Item> res = od.searchResults(q);
        if (res == null) { // wait for a pause in typing, so we don't send a request per letter
            items.add(empty("Searching OneDrive…"));
            main.removeCallbacks(odSearchRun);
            main.postDelayed(odSearchRun, 450);
            return;
        }
        List<Library.Video> vids = new ArrayList<>();
        for (OneDrive.Item it : res) {
            if (it.audio) items.add(song(lib.songFor(it.path())));
            else if (it.video) vids.add(lib.videoFor(it.path()));
        }
        if (!vids.isEmpty()) { if (!items.isEmpty()) items.add(section("Videos")); addVideoTiles(items, vids); }
        if (items.isEmpty()) items.add(empty("Nothing on OneDrive matches"));
    }

    private void groupItems(List<Rows.Item> items) {
        if (group.videos) {
            List<Library.Video> vv = new ArrayList<>();
            for (String path : group.paths) vv.add(lib.videoFor(path));
            addVideoTiles(items, vv);
            return;
        }
        Rows.Item acts = new Rows.Item();
        acts.type = Rows.ACTIONS;
        acts.buttons = new ArrayList<>();
        Ui.Btn play = new Ui.Btn(this, "Play", Ico.PLAY, false);
        play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playPaths(group.paths, 0, false); } });
        Ui.Btn shuf = new Ui.Btn(this, "Shuffle", Ico.SHUFFLE, true);
        shuf.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playPaths(group.paths, -1, true); } });
        acts.buttons.add(play); acts.buttons.add(shuf);
        items.add(acts);
        for (String p : group.paths) { Library.Song s = lib.find(p); if (s != null) items.add(song(s)); }
    }

    // playlists ----------------------------------------------------------

    static final class PL { String name, type, key; List<String> items; boolean smart; int icon = -1; boolean alt; }

    private PL playlist(String key) {
        PL p = new PL();
        p.key = key;
        p.type = Store.MUSIC;
        p.items = new ArrayList<>();
        if ("liked".equals(key)) { p.name = "Liked songs"; p.smart = true; p.icon = Ico.HEART_F; avail(store.liked, p.items); }
        else if ("recent".equals(key)) { p.name = "Recently played"; p.smart = true; p.icon = Ico.CLOCK; p.alt = true; avail(store.recent, p.items); }
        else if ("most".equals(key)) { p.name = "Most played"; p.smart = true; p.icon = Ico.TREND; p.alt = true; avail(store.mostPlayed(30), p.items); }
        else {
            int i = Integer.parseInt(key);
            Store.Playlist sp = i < store.lists.size() ? store.lists.get(i) : null;
            if (sp == null) { p.name = "Playlist"; return p; }
            p.name = sp.name; p.type = sp.type; p.items.addAll(sp.items);
        }
        return p;
    }

    private void avail(List<String> in, List<String> out) { for (String s : in) if (lib.available(s)) out.add(s); }

    private void playlistGrid(List<Rows.Item> items) {
        items.add(section("Made for you"));
        Rows.Item row = new Rows.Item();
        row.type = Rows.TILES; row.tiles = new ArrayList<>(); row.key = "pl";
        for (String k : new String[] { "liked", "recent", "most" }) {
            PL p = playlist(k);
            Rows.Tile t = new Rows.Tile();
            t.title = p.name; t.sub = plural(p.items.size(), "song") + " · automatic"; t.key = k; t.smartIcon = p.icon; t.smartAlt = p.alt;
            row.tiles.add(t);
        }
        items.add(row);
        items.add(section("Your playlists"));
        List<Rows.Tile> all = new ArrayList<>();
        Rows.Tile nw = new Rows.Tile(); nw.isNew = true; nw.title = "New playlist"; nw.key = "new";
        all.add(nw);
        for (int i = 0; i < store.lists.size(); i++) {
            Store.Playlist sp = store.lists.get(i);
            Rows.Tile t = new Rows.Tile();
            t.title = sp.name;
            t.sub = Store.VIDEO.equals(sp.type) ? plural(sp.items.size(), "video") : plural(sp.items.size(), "song");
            t.key = String.valueOf(i);
            t.mosaic = Store.VIDEO.equals(sp.type) ? null : sp.items;
            if (Store.VIDEO.equals(sp.type)) { t.smartIcon = Ico.VIDEO; t.smartAlt = true; }
            all.add(t);
        }
        Rows.Item r = null;
        for (Rows.Tile t : all) {
            if (r == null || r.tiles.size() == 3) { r = new Rows.Item(); r.type = Rows.TILES; r.key = "pl"; r.tiles = new ArrayList<>(); items.add(r); }
            r.tiles.add(t);
        }
    }

    private void playlistItems(List<Rows.Item> items) {
        final PL p = playlist(playlistKey);
        Rows.Item acts = new Rows.Item();
        acts.type = Rows.ACTIONS;
        acts.buttons = new ArrayList<>();
        Ui.Btn play = new Ui.Btn(this, "Play", Ico.PLAY, false);
        play.setOn(!p.items.isEmpty());
        play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            if (!Store.VIDEO.equals(p.type)) { playPaths(p.items, 0, false); return; }
            List<String> ok = new ArrayList<>();
            for (String path : p.items) if (lib.available(path)) ok.add(path); // skip videos on a USB drive that's not plugged in
            if (ok.isEmpty()) toast("These videos aren't available right now"); else openVideo(ok.get(0), ok); } });
        acts.buttons.add(play);
        if (!Store.VIDEO.equals(p.type)) {
            Ui.Btn shuf = new Ui.Btn(this, "Shuffle", Ico.SHUFFLE, true);
            shuf.setOn(!p.items.isEmpty());
            shuf.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playPaths(p.items, -1, true); } });
            acts.buttons.add(shuf);
        }
        if (!p.smart) {
            Ui.Btn more = new Ui.Btn(this, "Rename or delete", Ico.EDIT, true);
            more.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playlistMenu(); } });
            acts.buttons.add(more);
        }
        items.add(acts);
        if (p.items.isEmpty()) {
            items.add(empty("liked".equals(p.key) ? "No liked songs yet. Tap the heart on the player." :
                    Store.VIDEO.equals(p.type) ? "Empty. Hold a video to add it here." : "Empty. Use ⋯ on any song to add it."));
            return;
        }
        if (Store.VIDEO.equals(p.type)) {
            List<Library.Video> vv = new ArrayList<>();
            for (String path : p.items) if (lib.available(path)) vv.add(lib.videoFor(path));
            addVideoTiles(items, vv);
        } else for (String path : p.items) { Library.Song s = lib.find(path); if (s == null && lib.available(path)) s = lib.songFor(path); if (s != null) items.add(song(s)); }
    }

    // ------------------------------------------------------------ settings

    private void buildSettings() {
        // two columns: Theme, Playback, Library on the left; Updates, OneDrive, About on the right
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setPadding(0, 0, 0, 24);
        LinearLayout col = new LinearLayout(this), right = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lpl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lpl.rightMargin = 10;
        LinearLayout.LayoutParams lpr = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lpr.leftMargin = 10;
        cols.addView(col, lpl);
        cols.addView(right, lpr);

        // theme
        LinearLayout box = box(col, "Theme");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (final String id : Theme.IDS) {
            ThemeTile tt = new ThemeTile(this, Theme.build(id), id.equals(Theme.t.id));
            tt.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                Theme.set(MainActivity.this, id);
                prefs.edit().putInt("reopen_page", SETTINGS).apply();
                recreate();
            } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 128, 1);
            lp.rightMargin = 12;
            row.addView(tt, lp);
        }
        box.addView(row);

        // updates
        box = box(right, "Updates");
        LinearLayout u = new LinearLayout(this);
        u.setOrientation(LinearLayout.HORIZONTAL);
        u.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout ut = new LinearLayout(this);
        ut.setOrientation(LinearLayout.VERTICAL);
        TextView ver = Ui.text(this, 20, 700, Theme.t.text);
        ver.setSingleLine(true);
        ver.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ver.setText("Drift Player " + Updater.installedName(this));
        ver.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                boolean on = !Updater.beta(MainActivity.this);
                Updater.setBeta(MainActivity.this, on);
                toast(on ? "Beta updates on" : "Beta updates off");
                buildSettings();
                return true;
            }
        });
        ut.addView(ver);
        TextView st = Ui.text(this, 15, 400, Theme.t.text2);
        st.setText(updateStatus());
        st.setPadding(0, 6, 0, 0);
        ut.addView(st);
        u.addView(ut, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        boolean avail = Updater.available(this);
        Ui.Btn ub = new Ui.Btn(this, Updater.state() == Updater.DOWNLOADING ? "Downloading " + Updater.progress() + "%" : avail ? "Install" : "Check now",
                -1, !avail);
        ub.setOn(Updater.state() != Updater.CHECKING && Updater.state() != Updater.DOWNLOADING);
        ub.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (Updater.available(MainActivity.this)) confirmInstall(); else Updater.check(MainActivity.this, MainActivity.this); }
        });
        u.addView(ub, new LinearLayout.LayoutParams(Math.max(190, ub.want()), 52));
        updStatus = st;
        updButton = ub;
        box.addView(u);
        if (avail) {
            TextView w = Ui.text(this, 15, 400, 0xFFF3DCAE);
            w.setSingleLine(false);
            w.setText("Before installing: park and keep the engine running. Don't switch the unit off until Drift Player opens again.");
            w.setBackground(Ui.box(0x14FFBE50, 12, 0x40FFBE50));
            w.setPadding(15, 13, 15, 13);
            w.setLineSpacing(4, 1);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = 14;
            box.addView(w, lp);
        }

        // playback
        box = box(col, "Playback");
        toggleRow(box, "Resume when the car starts", "Same song, same spot", "resume", true, false);
        toggleRow(box, "Gapless playback", "No silence between tracks on live albums and mixes", "gapless", true, true);
        toggleRow(box, "Spinning record for songs without covers", "Otherwise a plain Drift cover", "vinyl", true, true);

        // OneDrive
        box = box(right, "OneDrive");
        if (od.signedIn()) {
            actionRow(box, "Connected", (od.account().isEmpty() ? "Your Microsoft account" : od.account()) + " · read-only", "Sign out", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    LinearLayout m = modal("Sign out of OneDrive?", "Streaming stops. Songs and videos you downloaded stay on this unit.");
                    modalButtons(m, "Cancel", "Sign out", new View.OnClickListener() {
                        @Override public void onClick(View v) { closeLayer(); od.signOut(); toast("Signed out of OneDrive"); buildSettings(); }
                    });
                }
            });
        } else actionRow(box, "Not connected", "Stream and download your music and videos", "Connect", false, new View.OnClickListener() {
            @Override public void onClick(View v) { odSignIn(); }
        });
        int nd = od.downloads(false).size() + od.downloads(true).size();
        long mb = od.downloadBytes() / (1024 * 1024);
        actionRow(box, "Downloads", nd == 0 ? "Nothing downloaded yet" : plural(nd, "item") + " · " + mb + " MB on this unit", nd == 0 ? null : "Remove all", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                LinearLayout m = modal("Remove all downloads?", "This frees up space on the unit. You can download them again from OneDrive.");
                modalButtons(m, "Cancel", "Remove", new View.OnClickListener() {
                    @Override public void onClick(View v) { closeLayer(); od.removeAllDownloads(); toast("Downloads removed"); buildSettings(); }
                });
            }
        });

        // library
        box = box(col, "Library");
        actionRow(box, "Scan for new files", "Runs by itself when a USB drive is plugged in", "Scan now", false, new View.OnClickListener() {
            @Override public void onClick(View v) { lib.rescan(); toast("Looking for new files…"); }
        });
        box = box(right, "About");
        actionRow(box, "Drift Player " + Updater.installedName(this), "Designed and built by Babar Manzoor · tap for website", null, false, null);
        box.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showWebsiteQr(); } });

        settingsView.removeAllViews();
        settingsView.addView(cols);
    }

    /** A QR code to the author's website (scan it with a phone; head units have no browser worth using). */
    private void showWebsiteQr() {
        LinearLayout m = modal("Babar Manzoor", "Scan with your phone's camera to visit meetbabar.com");
        android.widget.ImageView qr = new android.widget.ImageView(this);
        try {
            java.io.InputStream in = getAssets().open("qr_website.png");
            qr.setImageBitmap(android.graphics.BitmapFactory.decodeStream(in));
            in.close();
        } catch (Throwable ignored) { }
        qr.setBackground(Ui.box(0xFFFFFFFF, 16, 0));
        qr.setPadding(10, 10, 10, 10);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(280, 280);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = 6;
        m.addView(qr, lp);
        modalButtons(m, "Close", null, null);
    }

    private String updateStatus() {
        if (Updater.state() == Updater.CHECKING) return "Checking for updates…";
        if (Updater.state() == Updater.DOWNLOADING) return "Downloading the update…";
        if (Updater.state() == Updater.FAILED && Updater.error() != null) return Updater.error();
        if (Updater.available(this)) return "Version " + Updater.latestName(this) + " is ready to install." + (Updater.beta(this) ? " (Beta)" : "");
        long at = Updater.checkedAt(this);
        return (at == 0 ? "Not checked yet" : "Up to date") + (Updater.beta(this) ? " · Beta updates on" : "");
    }

    private LinearLayout box(LinearLayout col, String title) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setBackground(Ui.box(Theme.t.rowBg, 16, Theme.t.divider));
        b.setPadding(22, 20, 22, 14);
        TextView h = Ui.text(this, 13, 600, Theme.t.muted);
        h.setText(title.toUpperCase(Locale.ROOT));
        h.setLetterSpacing(0.09f);
        h.setPadding(0, 0, 0, 14);
        b.addView(h);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = 14;
        col.addView(b, lp);
        return b;
    }

    private void toggleRow(LinearLayout box, String title, String sub, final String key, boolean def, boolean line) {
        LinearLayout r = settingRow(box, title, sub, line);
        final Ui.Toggle tg = new Ui.Toggle(this, prefs.getBoolean(key, def));
        tg.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.edit().putBoolean(key, tg.on).apply();
                PlayerService ps = PlayerService.get();
                if (ps != null) ps.settingsChanged(); // e.g. gapless: drop or prepare the next track now
                card.refresh();
            }
        });
        r.addView(tg, new LinearLayout.LayoutParams(58, 34));
    }

    private void actionRow(LinearLayout box, String title, String sub, String btn, boolean line, View.OnClickListener l) {
        LinearLayout r = settingRow(box, title, sub, line);
        if (btn != null) {
            Ui.Btn b = new Ui.Btn(this, btn, -1, true);
            b.setOnClickListener(l);
            r.addView(b, new LinearLayout.LayoutParams(b.want(), 52));
        }
    }

    private LinearLayout settingRow(LinearLayout box, String title, String sub, boolean line) {
        if (line) { View d = new View(this); d.setBackgroundColor(Theme.t.divider); box.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)); }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(68);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView a = Ui.text(this, 18, 600, Theme.t.text);
        a.setText(title);
        TextView b = Ui.text(this, 15, 400, Theme.t.text2);
        b.setText(sub);
        b.setPadding(0, 5, 0, 0);
        t.addView(a); t.addView(b);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    static class ThemeTile extends Ui.Tap {
        private final Theme th;
        private final boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp;
        ThemeTile(Context c, Theme th, boolean on) { super(c); this.th = th; this.on = on; tp = Ui.paint(c, 16, 600, 0); }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float w = getWidth(), h = getHeight();
            RectF r = new RectF(0, 0, w, h);
            p.setColor(t.surface); c.drawRoundRect(r, 12, 12, p);
            p.setColor(th.canvas); c.drawRoundRect(new RectF(2, 2, w - 2, 82), 10, 10, p); c.drawRect(2, 60, w - 2, 82, p);
            p.setColor(th.accSurf); c.drawCircle(w - 26, 26, 14, p);
            p.setColor(th.accFill); c.drawRoundRect(new RectF(12, 64, 52, 70), 3, 3, p);
            tp.setColor(t.text); c.drawText(th.name, 12, h - 16, tp);
            if (on || pressed) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(on ? t.accFill : t.divider);
                c.drawRoundRect(new RectF(1, 1, w - 1, h - 1), 12, 12, p); p.setStyle(Paint.Style.FILL);
            }
        }
    }

    // ------------------------------------------------------------ search

    private void openSearch() {
        searching = true;
        query = "";
        if (page != MUSIC && page != VIDEOS) page = MUSIC;
        buildHeader();
        refreshList(false);
    }

    private void buildSearchBox() {
        FrameLayout sb = new FrameLayout(this);
        sb.setBackground(Ui.box(Theme.t.surface, 14, Theme.t.accBorder));
        add(header, sb, 0, 0, 1104, 56);
        View icon = new View(this) { @Override protected void onDraw(Canvas c) { Ico.draw(c, Ico.SEARCH, 12, 28, 24, Theme.t.muted); } };
        add(sb, icon, 4, 0, 28, 56);
        searchBox = new EditText(this);
        searchBox.setBackground(null);
        searchBox.setSingleLine(true);
        searchBox.setTextColor(Theme.t.text);
        searchBox.setHintTextColor(Theme.t.muted);
        searchBox.setHint("Search songs, artists, albums");
        searchBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 19);
        searchBox.setTypeface(Fonts.regular(this));
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        searchBox.setPadding(0, 0, 0, 0);
        searchBox.setText(query);
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable e) { query = e.toString(); refreshList(false); }
        });
        searchBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int id, KeyEvent e) { hideKeyboard(); return true; }
        });
        add(sb, searchBox, 48, 0, 1104 - 48 - 60, 56);
        Ui.IconBtn close = new Ui.IconBtn(this, Ico.X);
        close.outline = false;
        close.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeSearch(); } });
        add(sb, close, 1104 - 56, 4, 48, 48);
        searchBox.requestFocus();
        main.postDelayed(new Runnable() { @Override public void run() {
            InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (im != null && searchBox != null) im.showSoftInput(searchBox, InputMethodManager.SHOW_IMPLICIT);
        } }, 150);
    }

    private void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null && getCurrentFocus() != null) im.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
        immersive();
    }

    private void closeSearch() {
        hideKeyboard();
        searching = false;
        query = "";
        searchBox = null;
        buildHeader();
        refreshList(false);
    }

    // ------------------------------------------------------------ navigation

    @Override public void go(int p) {
        if (searching) { hideKeyboard(); searching = false; }
        page = p;
        tab = 0;
        group = null;
        playlistKey = null;
        queueLayer.setVisibility(View.GONE);
        refreshAll(false);
    }

    private void openGroup(String title, String sub, List<String> paths, boolean videos) {
        Group g = new Group();
        g.title = title; g.sub = sub; g.paths = paths; g.videos = videos;
        g.scroll = list.getFirstVisiblePosition();
        group = g;
        buildHeader();
        refreshList(false);
    }

    private void closeGroup() {
        int sc = group == null ? 0 : group.scroll;
        group = null;
        buildHeader();
        refreshList(false);
        list.setSelection(sc);
    }

    // ------------------------------------------------------------ playback

    private void playPaths(List<String> paths, int start, boolean shuffled) {
        PlayerService ps = PlayerService.get();
        if (ps == null || paths.isEmpty()) return;
        List<String> ok = new ArrayList<>();
        for (String p : paths) if (lib.available(p)) ok.add(p);
        if (ok.isEmpty()) { toast("These songs aren't available right now"); return; }
        if (ps.shuffle() != shuffled) ps.setShuffle(shuffled); // Play plays in order; Shuffle shuffles
        if (shuffled) start = (int) (Math.random() * ok.size());
        ps.startFrom(ok, Math.max(0, start));
    }

    @Override public void onSong(Rows.Item it) {
        PlayerService ps = PlayerService.get();
        if (ps == null) return;
        Library.Song cur = ps.current();
        if (cur != null && cur.path.equals(it.song.path)) { if (!ps.playingIntent()) ps.play(); return; }
        List<String> ids = new ArrayList<>();
        for (Rows.Item x : adapter.items) if (x.type == Rows.SONG) ids.add(x.song.path);
        if (searching) hideKeyboard();
        ps.startFrom(ids, Math.max(0, ids.indexOf(it.song.path)));
    }

    @Override public void onGroup(Rows.Item it) {
        if ("odf".equals(it.key)) { odStack.add(new String[] { (String) it.data, it.title }); buildHeader(); refreshList(false); return; }
        @SuppressWarnings("unchecked") List<String> paths = (List<String>) it.data;
        openGroup(it.title, it.sub, paths, "vfolder".equals(it.key));
    }

    @Override public void onTile(Rows.Tile t) {
        if (t.video != null) {
            List<String> seq = new ArrayList<>();
            for (Rows.Item x : adapter.items) if (x.type == Rows.TILES && x.tiles != null)
                for (Rows.Tile y : x.tiles) if (y.video != null && (y == t || lib.available(y.video.path))) seq.add(y.video.path);
            if (!lib.available(t.video.path)) { toast("This video isn't available right now"); return; }
            openVideo(t.video.path, seq);
            return;
        }
        if (t.isNew) { newPlaylist(null); return; }
        playlistKey = t.key;
        buildHeader();
        refreshList(false);
    }

    @Override public void onTileLong(final Rows.Tile t) {
        if (t.video == null) return;
        final String path = t.video.path;
        final boolean isOd = OneDrive.isOd(path);
        final String id = isOd ? OneDrive.idOf(path) : null;
        final boolean have = isOd && od.downloaded(id);
        String where = isOd ? (have ? "Downloaded to this unit" : "On OneDrive") : Library.USB.equals(t.video.src) ? "On the USB drive" : "On this unit";
        LinearLayout m = modal(t.title, where);
        if (isOd) modalOption(m, have ? "Remove download" : "Download to this unit", have ? Ico.TRASH : Ico.CLOUD_DL, have, new View.OnClickListener() {
            @Override public void onClick(View v) { closeLayer(); if (have) { od.removeDownload(id); toast("Download removed"); } else { od.download(id); toast("Downloading " + t.title); } }
        });
        modalOption(m, "Add to playlist", Ico.PLIST, false, new View.OnClickListener() { @Override public void onClick(View v) { pickPlaylist(path, Store.VIDEO, t.title); } });
        if (page == PLAYLISTS && playlistKey != null && !playlist(playlistKey).smart) {
            final Store.Playlist p = store.lists.get(Integer.parseInt(playlistKey));
            modalOption(m, "Remove from this playlist", Ico.TRASH, true, new View.OnClickListener() {
                @Override public void onClick(View v) { closeLayer(); store.remove(p, path); buildHeader(); refreshList(true); toast("Removed from " + p.name); }
            });
        }
        modalButtons(m, "Cancel", null, null);
    }

    @Override public void onDownload(Rows.Item it) {
        String id = OneDrive.idOf(it.song.path);
        if (od.downloaded(id)) toast("Downloaded. Plays offline from this unit.");
        else if (od.progress(id) >= 0) toast("Downloading…");
        else { od.download(id); toast("Downloading " + it.song.title); }
    }

    // ------------------------------------------------------------ OneDrive

    private void odItems(final List<Rows.Item> items) {
        if (!od.signedIn()) {
            items.add(empty("Stream and download your music and videos from OneDrive"));
            Rows.Item acts = new Rows.Item();
            acts.type = Rows.ACTIONS; acts.buttons = new ArrayList<>();
            Ui.Btn c = new Ui.Btn(this, "Connect OneDrive", Ico.CLOUD, false);
            c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { odSignIn(); } });
            acts.buttons.add(c);
            items.add(acts);
            items.add(section("Read-only: Drift Player can never change or delete your files"));
            return;
        }
        final String folder = odStack.isEmpty() ? null : odStack.get(odStack.size() - 1)[0];
        List<OneDrive.Item> list = od.cached(folder);
        if (list == null) {
            String err = od.listError(folder);
            items.add(empty(err != null ? err : "Loading from OneDrive…"));
            if (err == null) od.list(folder); // ignored if it's already loading; we hear back through onOneDrive
            else {
                Rows.Item acts = new Rows.Item(); acts.type = Rows.ACTIONS; acts.buttons = new ArrayList<>();
                Ui.Btn retry = new Ui.Btn(this, "Try again", -1, true);
                retry.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { od.refresh(folder); refreshList(false); } });
                acts.buttons.add(retry); items.add(acts);
            }
            return;
        }
        boolean videos = page == VIDEOS;
        final List<String> media = new ArrayList<>();
        List<Rows.Item> rows = new ArrayList<>();
        List<Library.Video> vids = new ArrayList<>();
        for (OneDrive.Item it : list) {
            if (it.folder) {
                Rows.Item g = new Rows.Item();
                g.type = Rows.GROUP; g.icon = Ico.FOLDER; g.title = it.name; g.key = "odf"; g.data = it.id;
                g.sub = it.childCount == 1 ? "1 item" : it.childCount + " items";
                rows.add(g);
            } else if (!videos && it.audio) { media.add(it.path()); rows.add(song(lib.songFor(it.path()))); }
            else if (videos && it.video) vids.add(lib.videoFor(it.path()));
        }
        if (!media.isEmpty()) {
            Rows.Item acts = new Rows.Item(); acts.type = Rows.ACTIONS; acts.buttons = new ArrayList<>();
            Ui.Btn play = new Ui.Btn(this, "Play", Ico.PLAY, false);
            play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playPaths(media, 0, false); } });
            int left = 0;
            for (String p : media) if (!od.downloaded(OneDrive.idOf(p))) left++;
            Ui.Btn all = new Ui.Btn(this, left == 0 ? "All downloaded" : "Download all", Ico.CLOUD_DL, true);
            all.setOn(left > 0);
            all.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { for (String p : media) od.download(OneDrive.idOf(p)); toast("Downloading " + plural(media.size(), "song")); }
            });
            acts.buttons.add(play); acts.buttons.add(all);
            items.add(acts);
        }
        Rows.Item refreshRow = new Rows.Item(); refreshRow.type = Rows.ACTIONS; refreshRow.buttons = new ArrayList<>();
        Ui.Btn rf = new Ui.Btn(this, "Refresh", -1, true);
        rf.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { od.refresh(folder); refreshList(false); } });
        refreshRow.buttons.add(rf);
        if (media.isEmpty()) items.add(refreshRow); else items.get(items.size() - 1).buttons.add(rf);
        items.addAll(rows);
        if (!vids.isEmpty()) addVideoTiles(items, vids);
        if (rows.isEmpty() && vids.isEmpty()) items.add(empty(videos ? "No videos in this folder" : "No music in this folder"));
    }

    private void odBack() { odStack.remove(odStack.size() - 1); buildHeader(); refreshList(false); }

    private void odSignIn() {
        final LinearLayout m = modal("Connect OneDrive", "Getting a sign-in code…");
        final TextView code = Ui.text(this, 46, 700, Theme.t.text);
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(0.12f);
        m.addView(code, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 70));
        final TextView wait = Ui.text(this, 16, 400, Theme.t.text2);
        wait.setGravity(Gravity.CENTER);
        m.addView(wait, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 30));
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.END);
        r.setPadding(0, 12, 0, 0);
        Ui.Btn cancel = new Ui.Btn(this, "Cancel", -1, true);
        cancel.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeLayer(); } });
        signInOpen = m;
        r.addView(cancel, new LinearLayout.LayoutParams(cancel.want(), 52));
        m.addView(r);
        final TextView intro = (TextView) m.getChildAt(1);
        od.signIn(new OneDrive.Result<OneDrive.Code>() {
            @Override public void done(OneDrive.Code c, String err) {
                if (signInOpen != m) return;
                String url = c.url.replaceFirst("^https?://(www\\.)?", "");
                intro.setText("On your phone, open " + url + " and enter this code. Then approve access for Drift Player.");
                code.setText(c.userCode);
                wait.setText("Waiting for you to approve on your phone…");
            }
        }, new OneDrive.Result<Boolean>() {
            @Override public void done(Boolean ok, String err) {
                if (ok != null && ok) {
                    if (signInOpen == m) closeLayer();
                    toast("OneDrive connected"); odStack.clear(); refreshAll(false);
                    return;
                }
                if (signInOpen != m) return;
                intro.setText(err == null ? "Sign-in failed. Try again." : err); code.setText(""); wait.setText("");
            }
        });
    }

    @Override public void onOneDrive() {
        String msg = od.lastDownload;
        if (msg != null) { od.lastDownload = null; toast(msg); }
        if (od.progressOnly) { if (page != SETTINGS) list.invalidateViews(); return; } // a download ticked: rows draw progress live
        if (page == SETTINGS) { if (layer.getChildCount() == 0) { int y = settingsView.getScrollY(); buildSettings(); settingsView.scrollTo(0, y); } return; }
        if (!searching) buildHeader();
        refreshList(true);
    }

    private void openVideo(String path, List<String> seq) {
        PlayerService ps = PlayerService.get();
        if (ps != null && ps.playingIntent()) ps.pause();
        Intent i = new Intent(this, VideoActivity.class);
        i.putExtra("path", path);
        i.putStringArrayListExtra("seq", new ArrayList<>(seq));
        startActivity(i);
    }

    @Override public int currentSongHash() {
        PlayerService ps = PlayerService.get();
        Library.Song s = ps == null ? null : ps.current();
        return s == null ? 0 : s.path.hashCode();
    }

    @Override public boolean playing() { PlayerService ps = PlayerService.get(); return ps != null && ps.uiPlaying(); }

    // ------------------------------------------------------------ menus, dialogs, queue

    @Override public void onMore(final Rows.Item it, View anchor) {
        final Library.Song s = it.song;
        int[] a = new int[2], st = new int[2];
        anchor.getLocationInWindow(a);
        stage.getLocationInWindow(st);
        float right = (a[0] - st[0]) / scale + anchor.getWidth() - 6, bottom = (a[1] - st[1]) / scale + 62, top = (a[1] - st[1]) / scale + 14;
        boolean inUserList = playlistKey != null && !playlist(playlistKey).smart;
        List<String> labels = new ArrayList<>();
        List<Integer> icons = new ArrayList<>();
        labels.add("Play next"); icons.add(Ico.PLAY_NEXT);
        labels.add("Add to queue"); icons.add(Ico.ADD_Q);
        labels.add("Add to playlist"); icons.add(Ico.PLIST);
        boolean liked = store.isLiked(s.path);
        labels.add(liked ? "Remove from Liked" : "Add to Liked songs"); icons.add(liked ? Ico.HEART_F : Ico.HEART);
        final boolean isOd = OneDrive.isOd(s.path);
        final boolean have = isOd && od.downloaded(OneDrive.idOf(s.path));
        if (isOd) { labels.add(have ? "Remove download" : "Download to this unit"); icons.add(have ? Ico.TRASH : Ico.CLOUD_DL); }
        final int listIdx = inUserList ? labels.size() : -1;
        if (inUserList) { labels.add("Remove from this playlist"); icons.add(Ico.TRASH); }
        float h = labels.size() * 56 + 16, x = right - 250, y = bottom + 4;
        if (y + h > 712) y = top - 4 - h;
        menu(x, y, labels, icons, new Segments.Pick() {
            @Override public void picked(int i) {
                PlayerService ps = PlayerService.get();
                switch (i) {
                    case 0: if (ps != null) { ps.playNext(s.path); toast(s.title + " plays next"); } break;
                    case 1: if (ps != null) { ps.addToQueue(s.path); toast("Added to queue"); } break;
                    case 2: pickPlaylist(s.path, Store.MUSIC, s.title); break;
                    case 3: toast(store.toggleLiked(s.path) ? "Added to Liked songs" : "Removed from Liked songs"); card.refresh(); refreshList(true); break;
                }
                if (i == 4 && isOd) {
                    String id = OneDrive.idOf(s.path);
                    if (have) { od.removeDownload(id); toast("Download removed"); } else { od.download(id); toast("Downloading " + s.title); }
                } else if (i == listIdx) {
                    Store.Playlist p = store.lists.get(Integer.parseInt(playlistKey));
                    store.remove(p, s.path); buildHeader(); refreshList(true); toast("Removed from " + p.name);
                }
            }
        });
    }

    private void menu(float x, float y, List<String> labels, List<Integer> icons, final Segments.Pick pick) {
        closeLayer();
        FrameLayout scrim = new FrameLayout(this);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeLayer(); } });
        layer.addView(scrim, new FrameLayout.LayoutParams(1280, 720));
        LinearLayout m = new LinearLayout(this);
        m.setOrientation(LinearLayout.VERTICAL);
        m.setPadding(8, 8, 8, 8);
        m.setBackground(Ui.box(Theme.t.overlay, 16, Theme.t.divider));
        m.setElevation(16);
        for (int i = 0; i < labels.size(); i++) {
            final int idx = i;
            MenuRow r = new MenuRow(this, labels.get(i), icons.get(i), false);
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeLayer(); pick.picked(idx); } });
            m.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 56));
        }
        add(scrim, m, Math.max(8, x), Math.max(8, y), 250, labels.size() * 56 + 16);
    }

    static class MenuRow extends Ui.Tap {
        private final String label;
        private final int icon;
        private final boolean danger;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp;
        MenuRow(Context c, String label, int icon, boolean danger) { super(c); this.label = label; this.icon = icon; this.danger = danger; tp = Ui.paint(c, 17, 600, 0); }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            if (pressed) { p.setColor(t.hover); c.drawRoundRect(new RectF(0, 0, getWidth(), getHeight()), 12, 12, p); }
            int col = danger ? t.error : t.accFg;
            if (icon >= 0) Ico.draw(c, icon, 24, getHeight() / 2f, 24, col);
            tp.setColor(danger ? t.error : t.text);
            Ui.drawEllipsized(c, label, icon >= 0 ? 50 : 14, getHeight() / 2f + 6, getWidth() - 60, tp);
        }
    }

    /** A centred dialog card on a dimmed background. Returns the content column to fill. */
    private LinearLayout modal(String title, String text) {
        closeLayer();
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0xA308060E);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeLayer(); } });
        layer.addView(scrim, new FrameLayout.LayoutParams(1280, 720));
        LinearLayout m = new LinearLayout(this);
        m.setOrientation(LinearLayout.VERTICAL);
        m.setPadding(24, 24, 24, 20);
        m.setBackground(Ui.box(Theme.t.overlay, 18, Theme.t.divider));
        m.setElevation(20);
        m.setClickable(true);
        TextView h = Ui.text(this, 23, 700, Theme.t.text);
        h.setText(title);
        m.addView(h);
        if (text != null) {
            TextView p = Ui.text(this, 16, 400, Theme.t.text2);
            p.setSingleLine(false);
            p.setText(text);
            p.setLineSpacing(5, 1);
            p.setPadding(0, 8, 0, 14);
            m.addView(p);
        } else { View sp = new View(this); m.addView(sp, new LinearLayout.LayoutParams(1, 14)); }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(540, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        scrim.addView(m, lp);
        return m;
    }

    private void modalOption(LinearLayout m, String label, int icon, boolean danger, View.OnClickListener l) {
        MenuRow r = new MenuRow(this, label, icon, danger);
        r.setOnClickListener(l);
        m.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 58));
    }

    private void modalButtons(LinearLayout m, String cancel, String ok, View.OnClickListener onOk) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.END);
        r.setPadding(0, 12, 0, 0);
        Ui.Btn c = new Ui.Btn(this, cancel, -1, true);
        c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeLayer(); } });
        r.addView(c, new LinearLayout.LayoutParams(c.want(), 52));
        if (ok != null) {
            Ui.Btn o = new Ui.Btn(this, ok, -1, false);
            o.setOnClickListener(onOk);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(110, o.want()), 52);
            lp.leftMargin = 12;
            r.addView(o, lp);
        }
        m.addView(r);
    }

    private LinearLayout signInOpen;

    private void closeLayer() {
        if (signInOpen != null) { od.cancelSignIn(); signInOpen = null; } // however the sign-in box closes, stop waiting
        layer.removeAllViews();
        hideKeyboard();
    }

    private void pickPlaylist(final String path, final String type, String title) {
        LinearLayout m = modal("Add to playlist", title);
        modalOption(m, "New playlist", Ico.PLUS, false, new View.OnClickListener() { @Override public void onClick(View v) { newPlaylist(new String[] { path, type }); } });
        for (final Store.Playlist p : store.lists) {
            if (!p.type.equals(type)) continue;
            modalOption(m, p.name, Store.VIDEO.equals(type) ? Ico.VIDEO : Ico.PLIST, false, new View.OnClickListener() {
                @Override public void onClick(View v) { store.add(p, path); closeLayer(); toast("Added to " + p.name); if (page == PLAYLISTS) { buildHeader(); refreshList(true); } }
            });
        }
        modalButtons(m, "Cancel", null, null);
    }

    /** New playlist: choose songs or videos (unless adding a specific item), then name it. */
    private void newPlaylist(final String[] adding) {
        if (adding == null) {
            LinearLayout m = modal("New playlist", "What will it hold?");
            modalOption(m, "Songs", Ico.MUSIC, false, new View.OnClickListener() { @Override public void onClick(View v) { nameDialog("New playlist", store.nextName(), Store.MUSIC, null, null); } });
            modalOption(m, "Videos", Ico.VIDEO, false, new View.OnClickListener() { @Override public void onClick(View v) { nameDialog("New playlist", store.nextName(), Store.VIDEO, null, null); } });
            modalButtons(m, "Cancel", null, null);
        } else nameDialog("New playlist", store.nextName(), adding[1], adding[0], null);
    }

    private void nameDialog(String title, String initial, final String type, final String addPath, final Store.Playlist renaming) {
        LinearLayout m = modal(title, "Type a name.");
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(initial);
        e.setSelectAllOnFocus(true);
        e.setTextColor(Theme.t.text);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 19);
        e.setTypeface(Fonts.regular(this));
        e.setBackground(Ui.box(Theme.t.surface, 12, Theme.t.accBorder));
        e.setPadding(16, 0, 16, 0);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        m.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 58));
        final boolean[] saved = { false }; // Enter on the keyboard and the Save button must not both create a playlist
        final View.OnClickListener save = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (saved[0]) return;
                saved[0] = true;
                String n = e.getText().toString().trim();
                if (n.isEmpty()) n = store.nextName();
                if (renaming != null) { store.rename(renaming, n); toast("Playlist renamed"); }
                else {
                    Store.Playlist p = store.create(n, type);
                    if (addPath != null) store.add(p, addPath);
                    toast(addPath != null ? "Added to " + n : "Playlist \"" + n + "\" created");
                }
                closeLayer();
                if (page == PLAYLISTS) { buildHeader(); refreshList(true); }
            }
        };
        e.setOnEditorActionListener(new TextView.OnEditorActionListener() { @Override public boolean onEditorAction(TextView v, int id, KeyEvent ev) { save.onClick(v); return true; } });
        modalButtons(m, "Cancel", "Save", save);
        e.requestFocus();
        main.postDelayed(new Runnable() { @Override public void run() {
            InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (im != null) im.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT);
        } }, 150);
    }

    private void playlistMenu() {
        final Store.Playlist p = store.lists.get(Integer.parseInt(playlistKey));
        LinearLayout m = modal(p.name, plural(p.items.size(), Store.VIDEO.equals(p.type) ? "item" : "song"));
        modalOption(m, "Rename", Ico.EDIT, false, new View.OnClickListener() { @Override public void onClick(View v) { nameDialog("Rename playlist", p.name, p.type, null, p); } });
        modalOption(m, "Delete playlist", Ico.TRASH, true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String n = p.name;
                store.delete(p); playlistKey = null; closeLayer(); refreshAll(false); toast("Deleted \"" + n + "\"");
            }
        });
        modalButtons(m, "Cancel", null, null);
    }

    private void confirmInstall() {
        LinearLayout m = modal("Install Drift Player " + Updater.latestName(this) + "?",
                "Park and keep the engine running. The screen goes dark for a few seconds while Android installs it. Don't switch the unit off until Drift Player opens again.");
        modalButtons(m, "Not now", "Install", new View.OnClickListener() {
            @Override public void onClick(View v) { closeLayer(); Updater.download(MainActivity.this, MainActivity.this); toast("Downloading the update…"); }
        });
    }

    @Override public void openQueue() {
        final PlayerService ps = PlayerService.get();
        queueLayer.removeAllViews();
        queueLayer.setBackground(Ui.box(Theme.t.overlay, 20, Theme.t.divider));
        queueLayer.setClickable(true);
        TextView h = Ui.text(this, 24, 700, Theme.t.text);
        h.setText("Up next");
        add(queueLayer, h, 24, 34, 300, 30);
        Ui.IconBtn x = new Ui.IconBtn(this, Ico.X);
        x.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { queueLayer.setVisibility(View.GONE); } });
        add(queueLayer, x, 474 - 22 - 56, 22, 56, 52);
        ListView ql = new ListView(this);
        ql.setDivider(null);
        ql.setSelector(new android.graphics.drawable.ColorDrawable(0));
        ql.setVerticalScrollBarEnabled(false);
        final List<Integer> idx = new ArrayList<>();
        if (ps != null) for (int i = Math.max(0, ps.index()); i < ps.queue().size(); i++) idx.add(i);
        ql.setAdapter(new android.widget.BaseAdapter() {
            public int getCount() { return idx.size(); }
            public Object getItem(int i) { return idx.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup parent) {
                QueueRow r = v instanceof QueueRow ? (QueueRow) v : new QueueRow(MainActivity.this);
                int qi = idx.get(i);
                r.bind(lib.songFor(ps.queue().get(qi)), qi == ps.index(), i == 0 ? "Now playing" : i == 1 ? "Next" : null);
                return r;
            }
        });
        ql.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> a, View v, int pos, long id) {
                if (ps != null) ps.jumpTo(idx.get(pos));
                queueLayer.setVisibility(View.GONE);
            }
        });
        add(queueLayer, ql, 16, 90, 474 - 32, 610 - 106);
        if (idx.isEmpty()) { TextView e = Ui.text(this, 18, 400, Theme.t.text2); e.setText("The queue is empty"); e.setGravity(Gravity.CENTER); add(queueLayer, e, 0, 260, 474, 40); }
        queueLayer.setVisibility(View.VISIBLE);
    }

    static class QueueRow extends View {
        private Library.Song s;
        private boolean cur;
        private String head;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t1, t2, hp;
        QueueRow(Context c) {
            super(c);
            t1 = Ui.paint(c, 17, 600, 0); t2 = Ui.paint(c, 14, 400, 0); hp = Ui.paint(c, 13, 600, 0); hp.setLetterSpacing(.09f);
        }
        void bind(Library.Song s, boolean cur, String head) {
            this.s = s; this.cur = cur; this.head = head;
            setLayoutParams(new android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, head != null ? 100 : 68));
            invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            float y0 = 0;
            if (head != null) { hp.setColor(t.muted); c.drawText(head.toUpperCase(Locale.ROOT), 10, 22, hp); y0 = 32; }
            RectF r = new RectF(0, y0, getWidth(), y0 + 64);
            if (cur) {
                p.setColor(t.accSurf); c.drawRoundRect(r, 12, 12, p);
                p.setStyle(Paint.Style.STROKE); p.setColor(t.accBorder); c.drawRoundRect(r, 12, 12, p); p.setStyle(Paint.Style.FILL);
            }
            Rows.thumb(getContext(), c, s, new RectF(10, y0 + 9, 56, y0 + 55), 8, this);
            t1.setColor(t.text); Ui.drawEllipsized(c, s.title, 70, y0 + 28, getWidth() - 120, t1);
            t2.setColor(t.text2); Ui.drawEllipsized(c, s.artist, 70, y0 + 50, getWidth() - 120, t2);
            if (cur) Rows.drawEq(c, getWidth() - 40, y0 + 32, PlayerService.get() != null && PlayerService.get().uiPlaying(), t.text);
        }
    }

    // ------------------------------------------------------------ toast

    private final Runnable hideToast = new Runnable() { @Override public void run() { toastView.setVisibility(View.GONE); } };

    @Override public void liked() { if (page == PLAYLISTS || playlistKey != null) { buildHeader(); refreshList(true); } }

    @Override public void toast(String s) {
        toastView.setMaxWidth(900); // long messages wrap instead of running off the screen
        toastView.setText(s);
        toastView.setVisibility(View.VISIBLE);
        toastView.bringToFront();
        main.removeCallbacks(hideToast);
        main.postDelayed(hideToast, 3000);
    }

    // ------------------------------------------------------------ callbacks

    private String headerSig = "";

    @Override public void onLibraryChanged() {
        boolean usb = lib.usbPresent();
        if (lib.scanned() && !lib.scanning() && usb != usbWasPresent) {
            if (usb) toast("USB drive connected. " + plural(countUsbSongs(), "song") + " found.");
            else toast("USB drive removed");
            usbWasPresent = usb;
        }
        if (lib.tagsOnly) { list.invalidateViews(); return; } // only names and lengths changed: redraw, don't rebuild
        updateRailSource();
        String sig = page + "|" + usb + "|" + lib.scanning() + "|" + lib.songs().size() + "|" + lib.videos().size();
        if (!searching && !sig.equals(headerSig)) { headerSig = sig; buildHeader(); }
        if (page != SETTINGS) refreshList(true);
    }

    private int countUsbSongs() { int n = 0; for (Library.Song s : lib.songs()) if (Library.USB.equals(s.src)) n++; return n; }

    private String lastSong;
    private boolean lastPlaying;
    private int lastQueueSig;

    @Override public void onPlayerState() {
        card.refresh();
        PlayerService ps = PlayerService.get();
        Library.Song s = ps == null ? null : ps.current();
        String now = s == null ? null : s.path;
        boolean pl = ps != null && ps.isPlaying();
        if ((now == null ? lastSong != null : !now.equals(lastSong)) || pl != lastPlaying) {
            lastSong = now; lastPlaying = pl;
            updateRailSource();
            list.invalidateViews();
        }
        int qs = ps == null ? 0 : ps.queueVersion() * 31 + ps.index();
        if (queueLayer.getVisibility() == View.VISIBLE && qs != lastQueueSig) openQueue();
        lastQueueSig = qs;
    }

    private int lastUpdState = -1;

    @Override public void onUpdateState() {
        if (page != SETTINGS) return;
        int st = Updater.state();
        if (st == lastUpdState && st == Updater.DOWNLOADING && updStatus != null) { // progress tick: just the labels
            updButton.label = "Downloading " + Updater.progress() + "%";
            updButton.invalidate();
            return;
        }
        lastUpdState = st;
        int y = settingsView.getScrollY();
        buildSettings();
        settingsView.scrollTo(0, y);
    }

    private TextView updStatus;
    private Ui.Btn updButton;
}
