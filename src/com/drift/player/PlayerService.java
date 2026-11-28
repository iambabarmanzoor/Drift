/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.IntentFilter;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.media.MediaBrowserService;
import android.view.KeyEvent;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The music player. It runs as a media browser service with a media session, which is how Android,
 * the head unit and other apps see a music app: steering-wheel and hardware media keys, the
 * notification controls, the unit's own "now playing" widgets and playback resumption all go
 * through it. Audio focus is handled the standard way: pause for calls, lower the volume for
 * navigation prompts, stop when another music app starts.
 *
 * Queue rules follow the design handoff: Previous restarts the song after 3 seconds; shuffle keeps
 * the current song and reorders only what's coming up; repeat cycles off, all, one.
 */
public class PlayerService extends MediaBrowserService implements MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {

    public interface Listener { void onPlayerState(); }

    public static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;
    public static final String ACTION_TOGGLE = "com.drift.player.TOGGLE", ACTION_NEXT = "com.drift.player.NEXT",
            ACTION_PREV = "com.drift.player.PREV", ACTION_PLAY = "com.drift.player.PLAY", ACTION_BOOT = "com.drift.player.BOOT",
            ACTION_SAVE = "com.drift.player.SAVE";

    private static volatile PlayerService instance;
    private static final List<Listener> listeners = new ArrayList<>();

    public static PlayerService get() { return instance; }
    public static void start(Context c) { start(c, null); }
    public static void start(Context c, String action) {
        try { c.startService(new Intent(c, PlayerService.class).setAction(action)); } catch (Throwable ignored) { }
    }
    public static void addListener(Listener l) { synchronized (listeners) { if (!listeners.contains(l)) listeners.add(l); } }
    public static void removeListener(Listener l) { synchronized (listeners) { listeners.remove(l); } }

    private final Handler main = new Handler(Looper.getMainLooper());
    private Library lib;
    private Store store;
    private MediaPlayer mp, nextMp;
    private boolean nextReady;
    private MediaSession session;
    private AudioManager audio;
    private SharedPreferences prefs;

    private final List<String> queue = new ArrayList<>(), orig = new ArrayList<>();
    private int index = -1, repeat = REPEAT_ALL, errors, gen;
    private boolean shuffle, prepared, wantPlay, transientLoss, foreground, ducked, restored, pendingBootPlay;
    private long pendingSeek = -1;
    private boolean fetching, streamRetried, buffering;
    private int loadedIndex = -2;
    private String error;
    private Bitmap art;
    private String artFor;

    // ------------------------------------------------------------ lifecycle

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        lib = Library.get(this);
        store = Store.get(this);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        prefs = getSharedPreferences("player", MODE_PRIVATE);
        session = new MediaSession(this, "Drift Player");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onSeekTo(long pos) { seekTo(pos); }
            @Override public void onPlayFromMediaId(String id, Bundle extras) { // from the head unit's or a launcher's media browser
                List<String> recent = new ArrayList<>();
                for (String p : store.recent) if (lib.available(p)) recent.add(p);
                int at = recent.indexOf(id);
                if (at < 0) { recent.add(0, id); at = 0; }
                startFrom(recent, at);
            }
        }, main);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        session.setSessionActivity(PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT));
        // after a restart the system sends the play key here, so the steering wheel can resume us
        Intent mb = new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(new ComponentName(this, MediaButtonReceiver.class));
        session.setMediaButtonReceiver(PendingIntent.getBroadcast(this, 3, mb, 0));
        setSessionToken(session.getSessionToken());
        updateState();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_MEDIA_MOUNTED);
        f.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        f.addAction(Intent.ACTION_MEDIA_EJECT);
        f.addAction(Intent.ACTION_MEDIA_REMOVED);
        f.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        f.addDataScheme("file");
        registerReceiver(mountRx, f);
        if (!lib.scanned() && !lib.scanning()) lib.rescan();
        new Thread(new Runnable() { @Override public void run() { restore(); } }, "player-restore").start();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if (ACTION_TOGGLE.equals(a)) toggle();
        else if (ACTION_NEXT.equals(a)) next();
        else if (ACTION_PREV.equals(a)) previous();
        else if (ACTION_PLAY.equals(a)) { if (restored) play(); else pendingBootPlay = true; }
        else if (ACTION_BOOT.equals(a)) { if (prefs.getBoolean("resume", true)) { if (restored) play(); else pendingBootPlay = true; } }
        else if (ACTION_SAVE.equals(a)) saveStateNow();
        else if (Intent.ACTION_MEDIA_BUTTON.equals(a)) {
            KeyEvent k = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (k != null && k.getAction() == KeyEvent.ACTION_DOWN) handleKey(k.getKeyCode());
        }
        return START_STICKY;
    }

    private void handleKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY: if (restored) play(); else pendingBootPlay = true; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: case KeyEvent.KEYCODE_MEDIA_STOP: pause(); break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_HEADSETHOOK: if (restored) toggle(); else pendingBootPlay = true; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: next(); break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: previous(); break;
        }
    }

    /** A drive was plugged in or removed: one event per change even though Android sends several. */
    private final BroadcastReceiver mountRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            final boolean in = Intent.ACTION_MEDIA_MOUNTED.equals(i.getAction());
            if (!in) main.postDelayed(new Runnable() { @Override public void run() { storageChanged(); } }, 300);
            main.removeCallbacks(rescan);
            main.postDelayed(rescan, in ? 1500 : 600);
        }
    };
    private final Runnable rescan = new Runnable() { @Override public void run() { Art.forget(); lib.rescan(); } };

    @Override public void onDestroy() {
        try { unregisterReceiver(mountRx); } catch (Throwable ignored) { }
        main.removeCallbacks(rescan);
        saveState();
        main.removeCallbacks(saver);
        releaseNext();
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
        try { audio.abandonAudioFocus(this); } catch (Throwable ignored) { }
        session.setActive(false);
        session.release();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------ media browser (lets the system and launchers resume us)

    @Override public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
        return new BrowserRoot("root", null);
    }

    @Override public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result) {
        List<MediaBrowser.MediaItem> out = new ArrayList<>();
        if ("root".equals(parentId)) {
            for (String p : store.recent) {
                if (out.size() >= 20) break;
                Library.Song s = OneDrive.isOd(p) ? lib.songFor(p) : lib.find(p);
                if (s == null || !lib.available(p)) continue;
                out.add(new MediaBrowser.MediaItem(new MediaDescription.Builder().setMediaId(p).setTitle(s.title)
                        .setSubtitle(s.artist).build(), MediaBrowser.MediaItem.FLAG_PLAYABLE));
            }
        }
        result.sendResult(out);
    }

    // ------------------------------------------------------------ state for the UI

    public Library.Song current() { return hasSong() ? lib.songFor(queue.get(index)) : null; }
    public boolean hasSong() { return index >= 0 && index < queue.size(); }
    public List<String> queue() { return queue; }
    public int index() { return index; }
    public boolean isPlaying() { return mp != null && prepared && mp.isPlaying(); }
    /** Playing or about to (loading); what the play button should show. */
    public boolean playingIntent() { return isPlaying() || (wantPlay && !prepared && hasSong()); }
    public boolean loading() { return (wantPlay && !prepared && hasSong()) || fetching || (buffering && wantPlay); }
    public boolean buffering() { return buffering && wantPlay && prepared; }
    public boolean shuffle() { return shuffle; }
    public int repeat() { return repeat; }
    public boolean ducked() { return ducked; }
    public boolean pausedForOtherApp() { return transientLoss; }
    public String error() { return error; }
    public Bitmap art() { return art; }
    public boolean hasNext() { return hasSong() && (index < queue.size() - 1 || repeat == REPEAT_ALL); }

    private long lastPos;

    public boolean streaming() { Library.Song s = current(); return s != null && OneDrive.isOd(s.path) && lib.localFile(s.path) == null; }

    public long position() {
        if (mp != null && prepared) try { return lastPos = mp.getCurrentPosition(); } catch (Throwable ignored) { }
        return Math.max(0, pendingSeek);
    }

    // ---- cheap reads for screens that redraw many times a second
    // Each MediaPlayer query is a call into the system's media process; the screen asks ~30 times a second,
    // so it gets a snapshot refreshed every 100 ms (any state change refreshes it at once).
    private boolean uiPlaying;
    private long uiPlayingAt, uiPos, uiPosAt;

    /** isPlaying() for drawing: at most 100 ms old. */
    public boolean uiPlaying() {
        long now = SystemClock.uptimeMillis();
        if (now - uiPlayingAt > 100) { uiPlaying = isPlaying(); uiPlayingAt = now; }
        return uiPlaying;
    }

    /** position() for drawing: read from the player twice a second and counted forward in between. */
    public long uiPosition() {
        long now = SystemClock.uptimeMillis();
        boolean pl = uiPlaying();
        if (now - uiPosAt > 500 || !pl) { uiPos = position(); uiPosAt = now; return uiPos; }
        return uiPos + (now - uiPosAt);
    }

    /** playingIntent() for drawing (see uiPlaying). */
    public boolean uiPlayingIntent() { return uiPlaying() || (wantPlay && !prepared && hasSong()); }

    private void freshUi() { uiPlayingAt = 0; uiPosAt = 0; }

    private MediaPlayer durFor;
    private long durMs;

    public long duration() {
        if (mp != null && prepared && mp == durFor) return durMs; // the length doesn't change while a file plays
        if (mp != null && prepared) try { int d = mp.getDuration(); if (d > 0) { durFor = mp; durMs = d; return d; } } catch (Throwable ignored) { }
        Library.Song s = current();
        return s == null ? 0 : s.durationMs;
    }

    // ------------------------------------------------------------ controls

    /** Start playing ids at position start; the queue is the list as shown. */
    public void startFrom(List<String> ids, int start) {
        if (ids == null || ids.isEmpty()) return;
        start = Math.max(0, Math.min(ids.size() - 1, start));
        orig.clear(); orig.addAll(ids);
        queue.clear();
        if (shuffle) {
            String first = ids.get(start);
            List<String> rest = new ArrayList<>(ids);
            rest.remove(start);
            Collections.shuffle(rest);
            queue.add(first); queue.addAll(rest);
            index = 0;
        } else { queue.addAll(ids); index = start; }
        errors = 0;
        error = null;
        queueVersion++;
        saveQueue();
        load(true, 0);
    }

    public void jumpTo(int i) { if (i < 0 || i >= queue.size()) return; index = i; load(true, 0); }

    public void toggle() { if (playingIntent()) pause(); else play(); }

    public void play() {
        if (!hasSong()) return;
        wantPlay = true;
        error = null;
        session.setActive(true);
        if (fetching) { updateState(); return; }
        if (mp == null) { load(true, Math.max(0, pendingSeek)); return; }
        if (!prepared) { updateState(); return; }
        if (!requestFocus()) return;
        transientLoss = false;
        applyVolume();
        if (duration() > 0 && position() >= duration() - 300) try { mp.seekTo(0); } catch (Throwable ignored) { }
        try { mp.start(); } catch (Throwable ignored) { }
        updateState();
        goForeground(true);
        prepareNext();
    }

    public void pause() {
        wantPlay = false;
        transientLoss = false;
        if (mp != null && prepared) try { if (mp.isPlaying()) mp.pause(); } catch (Throwable ignored) { }
        updateState();
        goForeground(false);
        saveState();
    }

    public void next() {
        if (!hasSong()) return;
        if (index < queue.size() - 1) index++;
        else if (repeat == REPEAT_ALL) index = 0;
        else return;
        load(wantPlay || isPlaying(), 0);
    }

    public void previous() {
        if (!hasSong()) return;
        if (position() >= 3000 || index == 0) { seekTo(0); return; }
        index--;
        load(wantPlay || isPlaying(), 0);
    }

    public void seekTo(long ms) {
        long d = duration();
        if (d > 0) ms = Math.min(ms, d);
        if (mp != null && prepared) { try { mp.seekTo((int) Math.max(0, ms)); } catch (Throwable ignored) { } }
        else pendingSeek = Math.max(0, ms);
        updateState();
        uiPos = Math.max(0, ms); uiPosAt = SystemClock.uptimeMillis(); // the seek bar lands where it was dropped, no jump back
    }

    public void setShuffle(boolean on) {
        shuffle = on;
        if (hasSong()) {
            List<String> played = new ArrayList<>(queue.subList(0, index + 1));
            List<String> rest = new ArrayList<>();
            if (on) { rest.addAll(queue.subList(index + 1, queue.size())); Collections.shuffle(rest); }
            else { // back to the original order, continuing after the current song (then wrapping round)
                int at = orig.indexOf(queue.get(index));
                for (int k = 1; k <= orig.size(); k++) {
                    String p = orig.get(((at < 0 ? -1 : at) + k + orig.size()) % orig.size());
                    if (!played.contains(p) && !rest.contains(p)) rest.add(p);
                }
            }
            queue.clear(); queue.addAll(played); queue.addAll(rest);
            queueVersion++;
            saveQueue();
            invalidateNext();
        }
        saveState();
        notifyState();
    }

    public void cycleRepeat() { repeat = (repeat + 1) % 3; invalidateNext(); saveState(); updateState(); }

    public void playNext(String path) {
        if (!hasSong()) { List<String> one = new ArrayList<>(); one.add(path); startFrom(one, 0); return; }
        int at = queue.indexOf(path);
        if (at == index) return;
        if (at >= 0) { queue.remove(at); if (at < index) index--; }
        queue.add(index + 1, path);
        queueVersion++;
        if (!orig.contains(path)) orig.add(path);
        saveQueue();
        saveState();
        invalidateNext();
        notifyState();
    }

    public void addToQueue(String path) {
        if (!hasSong()) { List<String> one = new ArrayList<>(); one.add(path); startFrom(one, 0); return; }
        queue.add(path);
        queueVersion++;
        if (!orig.contains(path)) orig.add(path);
        saveQueue();
        invalidateNext();
        notifyState();
    }

    /** A drive was removed: drop its songs from the queue; stop if the current song was on it. */
    public void storageChanged() {
        if (!hasSong()) return;
        Library.Song cur = current();
        if (cur != null && !cur.exists()) {
            gen++; // cancel any pending error retry
            wantPlay = false;
            releaseNext();
            if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; prepared = false; }
            List<String> keep = new ArrayList<>();
            for (String p : queue) if (lib.available(p)) keep.add(p);
            queue.clear(); queue.addAll(keep);
            List<String> keepO = new ArrayList<>();
            for (String p : orig) if (lib.available(p)) keepO.add(p);
            orig.clear(); orig.addAll(keepO);
            index = -1;
            saveQueue();
            fetching = false;
            error = Library.OD.equals(cur.src) ? "Sign in to OneDrive again" : "USB disconnected";
            pendingSeek = -1;
            queueVersion++;
            updateState();
            goForeground(false);
        } else if (cur != null) { // the current song is fine: just drop the ones that are gone (e.g. USB songs further down)
            String keepCur = queue.get(index);
            List<String> keep = new ArrayList<>();
            for (int i = 0; i < queue.size(); i++) if (i == index || lib.available(queue.get(i))) keep.add(queue.get(i));
            if (keep.size() != queue.size()) {
                int ci = 0;
                for (int i = 0; i < keep.size(); i++) if (keep.get(i).equals(keepCur)) { ci = i; if (i >= 0) break; }
                queue.clear(); queue.addAll(keep);
                index = ci;
                List<String> keepO = new ArrayList<>();
                for (String p : orig) if (lib.available(p)) keepO.add(p);
                orig.clear(); orig.addAll(keepO);
                queueVersion++;
                invalidateNext();
                saveQueue(); saveState();
                updateState();
            }
        }
    }

    /** Goes up on every change to the queue's contents or order (the queue screen compares it). */
    private int queueVersion;
    public int queueVersion() { return queueVersion; }

    /** A setting changed (e.g. gapless): rebuild what's prepared for the next song. */
    public void settingsChanged() { invalidateNext(); }

    // ------------------------------------------------------------ player

    private void load(boolean play, long seek) {
        wantPlay = play;
        gen++;
        fetching = false;
        buffering = false;
        prepared = false;
        pendingSeek = seek;
        lastPos = seek;
        if (index != loadedIndex) { streamRetried = false; loadedIndex = index; }
        releaseNext();
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
        final Library.Song s = current();
        if (s == null) { updateState(); return; }
        if (!s.tagged) new Thread(new Runnable() { @Override public void run() { lib.ensureTags(s); main.post(new Runnable() { @Override public void run() { publishMeta(); notifyState(); } }); } }).start();
        loadArt(s);
        final String local = lib.localFile(s.path);
        if (local != null) {
            try {
                mp = newPlayer();
                mp.setDataSource(local);
                mp.prepareAsync();
            } catch (Throwable t) {
                onError(mp, 0, 0);
                return;
            }
        } else if (play) { // OneDrive, not downloaded: get a fresh streaming address first (off the main thread)
            fetchStream(OneDrive.idOf(s.path), gen, 0);
        } // not playing yet (e.g. restored at start-up): nothing is fetched until Play, so no data is used
        if (play) { session.setActive(true); countPlaySoon(); }
        publishMeta();
        updateState();
        saveState();
    }

    /** Get a streaming address; while the network comes up (e.g. right after the car starts) try again after 3, 6 and 12 s. */
    private void fetchStream(final String id, final int my, final int attempt) {
        fetching = true;
        new Thread(new Runnable() {
            @Override public void run() {
                String url = null;
                boolean signedOut = false;
                try { url = OneDrive.get(PlayerService.this).streamUrl(id); }
                catch (Throwable t) { signedOut = "signed-out".equals(t.getMessage()); }
                final String u = url;
                final boolean so = signedOut;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (my != gen) return;
                        if (u == null) {
                            if (!so && attempt < 3 && wantPlay) {
                                main.postDelayed(new Runnable() { @Override public void run() { if (my == gen && wantPlay) fetchStream(id, my, attempt + 1); } }, 3000L << attempt);
                                updateState();
                                return;
                            }
                            fetching = false;
                            wantPlay = false;
                            error = so || !OneDrive.get(PlayerService.this).signedIn() ? "Sign in to OneDrive again"
                                    : Updater.online(PlayerService.this) ? "Couldn't stream from OneDrive" : "No internet connection";
                            updateState();
                            return;
                        }
                        fetching = false;
                        try {
                            mp = newPlayer();
                            mp.setDataSource(u);
                            mp.prepareAsync();
                        } catch (Throwable t) { onError(mp, 0, 0); }
                        updateState();
                    }
                });
            }
        }, "player-stream").start();
    }

    private MediaPlayer newPlayer() {
        MediaPlayer p = new MediaPlayer();
        p.setAudioStreamType(AudioManager.STREAM_MUSIC);
        try { p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK); } catch (Throwable ignored) { }
        p.setOnPreparedListener(this);
        p.setOnCompletionListener(this);
        p.setOnErrorListener(this);
        p.setOnInfoListener(new MediaPlayer.OnInfoListener() { // a slow connection while streaming
            @Override public boolean onInfo(MediaPlayer mp2, int what, int extra) {
                if (mp2 != mp) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) { buffering = true; updateState(); }
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) { buffering = false; updateState(); }
                return false;
            }
        });
        return p;
    }

    @Override public void onPrepared(MediaPlayer p) {
        if (p == nextMp) { // the following song is ready: hand over without a gap when this one ends
            nextReady = true;
            if (mp != null && prepared) try { mp.setNextMediaPlayer(nextMp); } catch (Throwable t) { releaseNext(); }
            return;
        }
        if (p != mp) return;
        prepared = true;
        errors = 0;
        streamRetried = false;
        if (pendingSeek > 0) try { mp.seekTo((int) pendingSeek); } catch (Throwable ignored) { }
        pendingSeek = -1;
        applyVolume();
        publishMeta();
        if (wantPlay && requestFocus()) { try { mp.start(); } catch (Throwable ignored) { } goForeground(true); prepareNext(); }
        updateState();
    }

    private int nextIndex() {
        if (!hasSong() || repeat == REPEAT_ONE) return -1;
        if (index < queue.size() - 1) return index + 1;
        return repeat == REPEAT_ALL && queue.size() > 1 ? 0 : -1;
    }

    /** Gapless playback: get the next song ready so Android starts it the moment this one ends. */
    private void prepareNext() {
        if (!prefs.getBoolean("gapless", true) || nextMp != null || mp == null || !prepared) return;
        int ni = nextIndex();
        if (ni < 0) return;
        try {
            nextReady = false;
            nextMp = newPlayer();
            float v = ducked ? 0.25f : 1f;
            nextMp.setVolume(v, v);
            String nl = lib.localFile(queue.get(ni));
            if (nl == null) { releaseNext(); return; } // streaming songs start normally
            nextMp.setDataSource(nl);
            nextMp.prepareAsync();
        } catch (Throwable t) { releaseNext(); }
    }

    private void releaseNext() {
        if (mp != null && nextReady) try { mp.setNextMediaPlayer(null); } catch (Throwable ignored) { }
        if (nextMp != null) { try { nextMp.release(); } catch (Throwable ignored) { } }
        nextMp = null;
        nextReady = false;
    }

    private void invalidateNext() { releaseNext(); if (isPlaying()) prepareNext(); }

    @Override public void onCompletion(MediaPlayer p) {
        if (p != mp) return;
        if (repeat == REPEAT_ONE || (repeat == REPEAT_ALL && queue.size() == 1)) { try { mp.seekTo(0); mp.start(); } catch (Throwable ignored) { } updateState(); return; }
        int ni = nextIndex();
        if (ni >= 0 && nextMp != null && nextReady) { // Android has already started the next player
            MediaPlayer old = mp;
            mp = nextMp; nextMp = null; nextReady = false;
            try { old.release(); } catch (Throwable ignored) { }
            index = ni;
            gen++;
            prepared = true;
            Library.Song s = current();
            if (s != null) loadArt(s);
            applyVolume();
            countPlaySoon();
            publishMeta();
            updateState();
            saveState();
            prepareNext();
            return;
        }
        if (ni < 0) { wantPlay = false; updateState(); goForeground(false); return; } // end of the queue
        index = ni;
        load(true, 0);
    }

    @Override public boolean onError(MediaPlayer p, int what, int extra) {
        if (p != null && p == nextMp) { releaseNext(); return true; }
        if (p != null && p == mp && prepared) try { lastPos = mp.getCurrentPosition(); } catch (Throwable ignored) { }
        prepared = false;
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
        if (!wantPlay) { pendingSeek = Math.max(0, lastPos); updateState(); return true; } // paused: Play continues from here
        Library.Song cur = current();
        if (cur != null && OneDrive.isOd(cur.path) && lib.localFile(cur.path) == null && !streamRetried) {
            streamRetried = true; // the streaming address may have expired: get a new one and continue at the same spot
            final long at = Math.max(0, lastPos);
            final int my = gen;
            main.postDelayed(new Runnable() { @Override public void run() { if (my == gen && wantPlay) load(true, at); } }, 300);
            return true;
        }
        if (++errors >= Math.min(5, Math.max(1, queue.size()))) {
            wantPlay = false; error = "Can't play these files"; updateState(); goForeground(false); return true;
        }
        final int my = gen;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (my != gen) return;
                int ni = nextIndex();
                if (ni < 0) { wantPlay = false; error = "Can't play this file"; updateState(); return; }
                index = ni; load(true, 0);
            }
        }, 400);
        return true;
    }

    private boolean requestFocus() {
        try {
            return audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Throwable t) { return true; }
    }

    /** A song counts as played (Recently played, Most played) after 30 seconds of listening, not when skipped past. */
    private void countPlaySoon() {
        final int my = gen;
        main.removeCallbacks(countRunner);
        countGen = my;
        main.postDelayed(countRunner, 30000);
    }
    private int countGen;
    private final Runnable countRunner = new Runnable() {
        @Override public void run() {
            Library.Song s = current();
            if (s == null) return;
            if (countGen != gen || !isPlaying()) { if (countGen == gen && wantPlay) main.postDelayed(this, 5000); return; }
            store.played(s.path);
        }
    };

    private void applyVolume() {
        float v = ducked ? 0.25f : 1f;
        if (mp != null) try { mp.setVolume(v, v); } catch (Throwable ignored) { }
        if (nextMp != null) try { nextMp.setVolume(v, v); } catch (Throwable ignored) { }
    }

    @Override public void onAudioFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS: // another music app started
                ducked = false; pause(); break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT: // a phone call, the reverse camera, a voice assistant
                if (isPlaying() || loading()) {
                    if (mp != null && prepared) try { mp.pause(); } catch (Throwable ignored) { }
                    transientLoss = true;
                    updateState();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: // a navigation prompt: keep playing, quieter
                ducked = true; applyVolume(); notifyState(); break;
            case AudioManager.AUDIOFOCUS_GAIN:
                boolean wasDucked = ducked;
                ducked = false;
                applyVolume();
                if (transientLoss && wantPlay && mp != null && prepared) { try { mp.start(); } catch (Throwable ignored) { } }
                transientLoss = false;
                if (wasDucked) notifyState();
                updateState();
                break;
        }
    }

    // ------------------------------------------------------------ session + notification

    private void loadArt(final Library.Song s) {
        if (s.path.equals(artFor)) return;
        artFor = s.path;
        art = null;
        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap b = Library.cover(s.path, 320);
                main.post(new Runnable() {
                    @Override public void run() { if (s.path.equals(artFor)) { art = b; publishMeta(); notifyState(); } }
                });
            }
        }, "player-art").start();
    }

    private void publishMeta() {
        Library.Song s = current();
        if (s == null) { session.setMetadata(null); return; }
        MediaMetadata.Builder b = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, s.path)
                .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist == null ? "" : s.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, s.album == null ? "" : s.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration());
        if (art != null) b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(b.build());
        if (hasSong()) goForeground(playingIntent());
    }

    private void updateState() {
        boolean playing = isPlaying();
        int st = !hasSong() ? (error != null ? PlaybackState.STATE_ERROR : PlaybackState.STATE_NONE)
                : loading() ? PlaybackState.STATE_BUFFERING : playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_PLAY_FROM_MEDIA_ID;
        if (hasNext()) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
        PlaybackState.Builder b = new PlaybackState.Builder().setActions(actions)
                .setState(st, position(), playing ? 1f : 0f, SystemClock.elapsedRealtime());
        if (error != null) b.setErrorMessage(error);
        session.setPlaybackState(b.build());
        main.removeCallbacks(saver);
        if (playing) main.postDelayed(saver, 10000);
        if (hasSong() || foreground) goForeground(playingIntent());
        notifyState();
    }

    private PendingIntent action(String a, int code) {
        return PendingIntent.getService(this, code, new Intent(this, PlayerService.class).setAction(a), PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @SuppressWarnings("deprecation")
    private Notification buildNote(boolean playing) {
        Library.Song s = current();
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return new Notification.Builder(this)
                .setSmallIcon(playing ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause)
                .setContentTitle(s == null ? "Drift Player" : s.title)
                .setContentText(s == null ? "" : s.byline())
                .setLargeIcon(art)
                .setContentIntent(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(android.R.drawable.ic_media_previous, "Previous", action(ACTION_PREV, 10))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Pause" : "Play", action(ACTION_TOGGLE, 11))
                .addAction(android.R.drawable.ic_media_next, "Next", action(ACTION_NEXT, 12))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setShowWhen(false)
                .build();
    }

    /**
     * The media notification. While playing the service runs in the foreground so Android keeps the
     * music going; when paused the notification stays (with a Play button) but the service may be stopped.
     */
    private String noteSig;

    private void goForeground(boolean playing) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (!hasSong()) {
                if (foreground) stopForeground(true);
                foreground = false;
                noteSig = null;
                nm.cancel(42);
                return;
            }
            // rebuild the notification only when what it shows changes (each update is a round trip to the system)
            Library.Song cs = current();
            String sig = cs.path + "|" + cs.title + "|" + cs.byline() + "|" + playing + "|" + System.identityHashCode(art);
            if (sig.equals(noteSig) && foreground == playing) return;
            noteSig = sig;
            Notification n = buildNote(playing);
            if (playing) { startForeground(42, n); foreground = true; }
            else { if (foreground) stopForeground(false); foreground = false; nm.notify(42, n); }
        } catch (Throwable ignored) { }
    }

    private void notifyState() {
        freshUi();
        List<Listener> copy;
        synchronized (listeners) { copy = new ArrayList<>(listeners); }
        for (Listener l : copy) try { l.onPlayerState(); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ remembering where we were

    private final Runnable saver = new Runnable() {
        @Override public void run() { saveState(); if (isPlaying()) main.postDelayed(this, 10000); }
    };

    private File queueFile() { return new File(getFilesDir(), "queue.json"); }

    private void saveQueue() {
        try {
            JSONArray a = new JSONArray(), o = new JSONArray();
            for (String s : queue) a.put(s);
            for (String s : orig) o.put(s);
            org.json.JSONObject j = new org.json.JSONObject();
            j.put("queue", a); j.put("orig", o); j.put("index", index);
            FileOutputStream out = new FileOutputStream(queueFile());
            out.write(j.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) { }
    }

    /** Save now and wait for the disk (the unit is about to lose power). */
    public void saveStateNow() {
        prefs.edit().putInt("index", index).putLong("pos", position()).putBoolean("shuffle", shuffle).putInt("repeat", repeat).commit();
        saveQueue();
    }

    private void saveState() {
        prefs.edit().putInt("index", index).putLong("pos", position()).putBoolean("shuffle", shuffle).putInt("repeat", repeat).apply();
    }

    /** Back to the last song and position, paused; plays straight away when the car starts and resume is on. */
    private void restore() {
        final List<String> q = new ArrayList<>(), o = new ArrayList<>();
        final int[] savedIndex = { -1 };
        try {
            File f = queueFile();
            if (f.exists()) {
                FileInputStream in = new FileInputStream(f);
                byte[] b = new byte[(int) f.length()];
                int n = 0;
                while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
                in.close();
                org.json.JSONObject j = new org.json.JSONObject(new String(b, 0, n, "UTF-8"));
                JSONArray a = j.optJSONArray("queue"), oo = j.optJSONArray("orig");
                if (a != null) for (int i = 0; i < a.length(); i++) q.add(a.getString(i));
                if (oo != null) for (int i = 0; i < oo.length(); i++) o.add(oo.getString(i));
                savedIndex[0] = j.optInt("index", -1);
            }
        } catch (Throwable ignored) { }
        main.post(new Runnable() { @Override public void run() { applyRestore(q, o, savedIndex[0]); } });
    }

    private void applyRestore(List<String> q, List<String> o, int savedIndex) {
        restored = true;
        if (queue.isEmpty() && !q.isEmpty()) {
            shuffle = prefs.getBoolean("shuffle", false);
            repeat = prefs.getInt("repeat", REPEAT_ALL);
            queue.addAll(q);
            orig.addAll(o.isEmpty() ? q : o);
            index = Math.min(prefs.getInt("index", savedIndex), queue.size() - 1);
            if (hasSong()) {
                pendingSeek = prefs.getLong("pos", 0);
                Library.Song s = current();
                loadArt(s);
                publishMeta();
                updateState();
                if (s.exists()) load(false, pendingSeek);
            }
        }
        if (pendingBootPlay) { pendingBootPlay = false; waitAndPlay(0); }
    }

    /** Right after start-up a USB drive may not be mounted yet: try for up to 20 seconds. */
    private void waitAndPlay(final int tries) {
        Library.Song s = current();
        if (s == null) return;
        if (s.exists()) { play(); return; }
        if (tries < 20) main.postDelayed(new Runnable() { @Override public void run() { waitAndPlay(tries + 1); } }, 1000);
    }
}
