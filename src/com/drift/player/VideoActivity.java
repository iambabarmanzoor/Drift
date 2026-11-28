/*
 * Drift Player
 * Copyright (c) 2026 Babar Manzoor. All rights reserved.
 */
package com.drift.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen video. Gestures: tap shows or hides the controls; drag sideways to seek (a full-width
 * drag is about two minutes); double-tap the left or right side to jump 10 seconds; drag up or down
 * on the right for volume and on the left for brightness. Subtitles load from a matching .srt file.
 * Each video remembers where it was left.
 */
public class VideoActivity extends Activity implements TextureView.SurfaceTextureListener, MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root, stage;
    private TextureView surface; // a TextureView is part of the normal view stack, so the controls always draw on top of the picture
    private Surface videoSurface;
    private Controls controls;
    private TextView subsView;
    private MediaPlayer mp;
    private boolean prepared, surfaceReady, playWhenReady = true, fill, subsOn = true, locked;
    private String path;
    private List<String> seq = new ArrayList<>();
    private Subtitles subs;
    private int videoW, videoH, lastW = -1, lastH = -1;
    private boolean resumeAfterFocus;
    private float scale = 1;
    private AudioManager audio;
    private int audioTrackPos = -1;
    private final List<Integer> audioTracks = new ArrayList<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        repeat = getSharedPreferences("player", MODE_PRIVATE).getInt("video_repeat", 0);
        path = getIntent().getStringExtra("path");
        ArrayList<String> s = getIntent().getStringArrayListExtra("seq");
        if (s != null) seq = s;
        root = new FrameLayout(this) {
            @Override protected void onLayout(boolean ch, int l, int t, int r, int bb) {
                super.onLayout(ch, l, t, r, bb);
                float w = r - l, h = bb - t;
                scale = Math.min(w / 1280f, h / 720f);
                stage.setPivotX(0); stage.setPivotY(0);
                stage.setScaleX(scale); stage.setScaleY(scale);
                stage.setTranslationX((w - 1280 * scale) / 2); stage.setTranslationY((h - 720 * scale) / 2);
                post(new Runnable() { @Override public void run() { sizeSurface(); } });
            }
        };
        getWindow().setBackgroundDrawable(null); // the black root is the only full-screen background
        root.setBackgroundColor(0xFF000000);
        surface = new TextureView(this);
        surface.setSurfaceTextureListener(this);
        root.addView(surface, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
        stage = new FrameLayout(this);
        root.addView(stage, new FrameLayout.LayoutParams(1280, 720));
        subsView = Ui.text(this, 26, 600, 0xFFFFFFFF);
        subsView.setSingleLine(false);
        subsView.setGravity(Gravity.CENTER);
        subsView.setShadowLayer(6, 0, 2, 0xFF000000);
        subsView.setPadding(14, 6, 14, 6);
        subsView.setBackground(Ui.box(0x9E000000, 8, 0));
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sl.bottomMargin = 180;
        stage.addView(subsView, sl);
        subsView.setVisibility(View.GONE);
        controls = new Controls(this);
        stage.addView(controls, new FrameLayout.LayoutParams(1280, 720));
        setContentView(root);
        loadSubs();
        showControls();
    }

    private boolean resumed;

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        immersive();
        audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        if (mp != null && prepared && playWhenReady) try { mp.start(); } catch (Throwable ignored) { }
        main.post(ticker);
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        main.removeCallbacks(ticker);
        if (mp != null && prepared) {
            playWhenReady = mp.isPlaying();
            try { mp.pause(); } catch (Throwable ignored) { }
            savePos();
        }
    }

    @Override protected void onDestroy() {
        savePos();
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
        audio.abandonAudioFocus(this);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (locked) { controls.lockHintAt = SystemClock.uptimeMillis(); controls.invalidate(); return; } // locked means locked
        super.onBackPressed();
    }

    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); if (has) immersive(); }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onAudioFocusChange(int c) {
        if (mp == null || !prepared) return;
        if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            resumeAfterFocus = c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && playing(); // e.g. a phone call: continue afterwards
            try { mp.pause(); } catch (Throwable ignored) { }
            showControls();
        }
        else if (c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) { try { mp.setVolume(.25f, .25f); } catch (Throwable ignored) { } }
        else if (c == AudioManager.AUDIOFOCUS_GAIN) {
            try {
                mp.setVolume(1f, 1f);
                if (resumeAfterFocus) { if (resumed) mp.start(); else playWhenReady = true; } // never play while the screen is hidden
            } catch (Throwable ignored) { }
            resumeAfterFocus = false;
            controls.invalidate();
        }
    }

    // ------------------------------------------------------------ player

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        videoSurface = new Surface(st);
        surfaceReady = true;
        if (mp == null) open(); else try { mp.setSurface(videoSurface); } catch (Throwable ignored) { }
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        surfaceReady = false;
        if (mp != null) try { mp.setSurface(null); } catch (Throwable ignored) { }
        if (videoSurface != null) { videoSurface.release(); videoSurface = null; }
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }

    private int openGen;

    private void open() {
        prepared = false;
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
        final int my = ++openGen;
        final String local = Library.get(this).localFile(path);
        if (local != null) { openSource(local); return; }
        // OneDrive, not downloaded: fetch a fresh streaming address first
        final String id = OneDrive.idOf(path);
        new Thread(new Runnable() {
            @Override public void run() {
                String u = null;
                boolean out = false;
                for (int attempt = 0; attempt < 3 && u == null && my == openGen; attempt++) { // a weak signal often recovers in seconds
                    try { u = OneDrive.get(VideoActivity.this).streamUrl(id); }
                    catch (Throwable t) {
                        if ("signed-out".equals(t.getMessage())) { out = true; break; }
                        try { Thread.sleep(2000L * (attempt + 1)); } catch (InterruptedException e) { break; }
                    }
                }
                final String url = u;
                final boolean signedOut = out;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (my != openGen || isFinishing()) return;
                        if (url == null) {
                            controls.error = signedOut ? "Sign in to OneDrive again in Settings"
                                    : Updater.online(VideoActivity.this) ? "Couldn't stream this video from OneDrive" : "No internet connection";
                            showControls();
                            return;
                        }
                        openSource(url);
                    }
                });
            }
        }).start();
        controls.invalidate();
    }

    private void openSource(String src) {
        try {
            mp = new MediaPlayer();
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setOnPreparedListener(this);
            mp.setOnCompletionListener(this);
            mp.setOnErrorListener(this);
            mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override public boolean onInfo(MediaPlayer p, int what, int extra) {
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) { buffering = true; controls.invalidate(); }
                    else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) { buffering = false; controls.invalidate(); }
                    return false;
                }
            });
            mp.setOnSeekCompleteListener(new MediaPlayer.OnSeekCompleteListener() {
                @Override public void onSeekComplete(MediaPlayer p) {
                    if (p != mp) return;
                    if (queuedSeek >= 0) { long q = queuedSeek; queuedSeek = -1; doSeek(q); return; } // only the latest request
                    seeking = false;
                    // resume only now, and show the picture again once the decoder has drawn a clean frame
                    if (resumeAfterSeek) { resumeAfterSeek = false; try { mp.start(); } catch (Throwable ignored) { } }
                    main.removeCallbacks(revealPicture);
                    main.postDelayed(revealPicture, 180);
                }
            });
            mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override public void onVideoSizeChanged(MediaPlayer p, int w, int h) { videoW = w; videoH = h; sizeSurface(); }
            });
            mp.setDataSource(src);
            if (surfaceReady && videoSurface != null) mp.setSurface(videoSurface);
            mp.prepareAsync();
        } catch (Throwable t) {
            if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
            onError(null, 0, 0);
        }
        controls.invalidate();
    }

    @Override public void onPrepared(MediaPlayer p) {
        if (p != mp) return;
        prepared = true;
        long resume = Store.get(this).videoPosition(path);
        seeking = false; queuedSeek = -1;
        if (resume > 0) doSeek(resume);
        audioTracks.clear();
        try {
            MediaPlayer.TrackInfo[] ti = mp.getTrackInfo();
            for (int i = 0; i < ti.length; i++) if (ti[i].getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) audioTracks.add(i);
        } catch (Throwable ignored) { }
        audioTrackPos = audioTracks.isEmpty() ? -1 : 0;
        streamRetried = false;
        if (playWhenReady && resumed) try { mp.start(); } catch (Throwable ignored) { }
        sizeSurface();
        showControls(); // the title and seek bar show briefly when a video starts, then hide on their own
    }

    /** 0 = off (play the next video, stop after the last), 1 = repeat this video, 2 = repeat all (back to the first after the last). */
    private int repeat;
    private static final String[] REPEAT_LABEL = { "Repeat: Off", "Repeat: One", "Repeat: All" };

    @Override public void onCompletion(MediaPlayer p) {
        if (p != mp) return;
        Store.get(this).setVideoPosition(path, 0, 1);
        if (repeat == 1) { doSeek(0); resumeAfterSeek = true; return; } // loop this video
        String n = nextPath();
        if (n != null) playOther(n);
        else if (repeat == 2) { doSeek(0); resumeAfterSeek = true; } // Repeat: All with a single video
        else { showControls(); controls.invalidate(); }
    }

    private boolean streamRetried;

    @Override public boolean onError(MediaPlayer p, int what, int extra) {
        long at = 0;
        if (mp != null && prepared) try { at = mp.getCurrentPosition(); } catch (Throwable ignored) { }
        prepared = false;
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) { } mp = null; }
        boolean streamed = OneDrive.isOd(path) && Library.get(this).localFile(path) == null;
        if (streamed && !streamRetried) { // the streaming address may have expired, or the connection dropped: try once more
            streamRetried = true;
            if (at > 0) Store.get(this).setVideoPosition(path, at, 0);
            open();
            return true;
        }
        controls.error = streamed ? (Updater.online(this) ? "Couldn't stream this video from OneDrive" : "No internet connection")
                : "This video's format isn't supported on this unit";
        showControls();
        controls.invalidate();
        return true;
    }

    /** The video after this one: the next in the list, or the first again with Repeat: All. */
    private String nextPath() {
        int i = seq.indexOf(path);
        if (i >= 0 && i < seq.size() - 1) return seq.get(i + 1);
        return repeat == 2 && seq.size() > 1 ? seq.get(0) : null;
    }

    /** Like music: more than 3 seconds in, start this video again; otherwise go to the one before. */
    private void previous() {
        int i = seq.indexOf(path);
        if (pos() > 3000 || seq.size() < 2 || (i <= 0 && repeat != 2)) { seek(0); showControls(); return; }
        playOther(seq.get(i > 0 ? i - 1 : seq.size() - 1));
    }

    private void playOther(String next) {
        savePos();
        path = next;
        playWhenReady = true;
        controls.error = null;
        loadSubs();
        open();
        showControls();
    }

    private void savePos() {
        if (mp != null && prepared) try { Store.get(this).setVideoPosition(path, mp.getCurrentPosition(), mp.getDuration()); } catch (Throwable ignored) { }
    }

    private void loadSubs() {
        final String p = path;
        subs = null;
        new Thread(new Runnable() {
            @Override public void run() {
                final Subtitles s = Subtitles.load(Subtitles.fileFor(p));
                main.post(new Runnable() { @Override public void run() { if (p.equals(path)) { subs = s; controls.invalidate(); } } });
            }
        }).start();
    }

    private void sizeSurface() {
        if (root == null || root.getWidth() == 0) return;
        int w = root.getWidth(), h = root.getHeight();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (videoW <= 0 || videoH <= 0) { lp.width = w; lp.height = h; }
        else {
            float s = fill ? Math.max(w / (float) videoW, h / (float) videoH) : Math.min(w / (float) videoW, h / (float) videoH);
            lp.width = Math.round(videoW * s); lp.height = Math.round(videoH * s);
        }
        int ow = lp.width, oh = lp.height;
        lp.gravity = Gravity.CENTER;
        if (ow != lastW || oh != lastH) { lastW = ow; lastH = oh; surface.setLayoutParams(lp); } // only when it really changed
    }

    private long pos() { if (mp != null && prepared) try { return mp.getCurrentPosition(); } catch (Throwable ignored) { } return 0; }
    private long dur() { if (mp != null && prepared) try { return Math.max(0, mp.getDuration()); } catch (Throwable ignored) { } return 0; }
    private boolean playing() { if (resumeAfterSeek) return true; try { return mp != null && prepared && mp.isPlaying(); } catch (Throwable t) { return false; } }

    private boolean seeking, buffering;
    private long queuedSeek = -1, seekStarted;

    /**
     * Seek safely: one seek at a time (a new request while one is running waits for it, and only the
     * latest is kept), and to a key frame, so the picture never shows half-decoded blocks.
     */
    private void seek(long ms) {
        if (mp == null || !prepared) return;
        ms = Math.max(0, Math.min(dur(), ms));
        if (seeking && SystemClock.uptimeMillis() - seekStarted < 2500) { queuedSeek = ms; return; } // (a seek that never reports back doesn't block later ones)
        doSeek(ms);
    }

    private boolean resumeAfterSeek;
    private final Runnable revealPicture = new Runnable() { @Override public void run() { surface.setAlpha(1f); } };

    /**
     * Seek the way that's safest for hardware and software decoders alike: pause, hide the picture,
     * seek to the key frame before the target, then resume and show the picture once a clean frame
     * is out. Decoders that are seeked mid-playback can otherwise show broken blocks until the next
     * key frame.
     */
    private void doSeek(long ms) {
        if (mp == null) return;
        if (!seeking) {
            try { if (mp.isPlaying()) { mp.pause(); resumeAfterSeek = true; } } catch (Throwable ignored) { }
        }
        seeking = true;
        seekStarted = SystemClock.uptimeMillis();
        main.removeCallbacks(revealPicture);
        surface.setAlpha(0f); // black (the window behind) instead of half-decoded frames
        main.postDelayed(revealPicture, 3000); // never leave it hidden
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) { // seekTo(long, SEEK_PREVIOUS_SYNC): start decoding at a key frame
                MediaPlayer.class.getMethod("seekTo", long.class, int.class).invoke(mp, ms, 0);
                return;
            }
        } catch (Throwable ignored) { }
        try { mp.seekTo((int) ms); } catch (Throwable t) { seeking = false; surface.setAlpha(1f); if (resumeAfterSeek) { resumeAfterSeek = false; try { mp.start(); } catch (Throwable ignored) { } } }
    }

    private void toggle() {
        if (mp == null || !prepared) return;
        try { if (mp.isPlaying()) mp.pause(); else { audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN); mp.start(); } } catch (Throwable ignored) { }
        showControls();
    }

    private String shownLine;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            // touch the views only when something changed: setText and visibility changes re-measure the screen
            String line = subs != null && subsOn ? subs.at(pos()) : null;
            if (line == null) { if (subsView.getVisibility() != View.GONE) subsView.setVisibility(View.GONE); shownLine = null; }
            else {
                if (!line.equals(shownLine)) { subsView.setText(line); shownLine = line; }
                if (subsView.getVisibility() != View.VISIBLE) subsView.setVisibility(View.VISIBLE);
            }
            FrameLayout.LayoutParams sl = (FrameLayout.LayoutParams) subsView.getLayoutParams();
            int want = controls.shown ? 180 : 60;
            if (sl.bottomMargin != want) { sl.bottomMargin = want; subsView.setLayoutParams(sl); }
            if (controls.shown || controls.drag != null) controls.invalidate(); // the clock and seek bar; nothing to redraw when hidden
            main.postDelayed(this, 250);
        }
    };

    private final Runnable autoHide = new Runnable() { @Override public void run() { if (playing() && controls.drag == null) { controls.shown = false; controls.invalidate(); } } };

    private void showControls() {
        controls.shown = true;
        controls.invalidate();
        main.removeCallbacks(autoHide);
        main.postDelayed(autoHide, 3500);
    }

    // ------------------------------------------------------------ controls + gestures

    class Controls extends View {
        boolean shown = true;
        String error;
        long lockHintAt;
        // made once: this view redraws several times a second while the controls show
        private Shader topShade, bottomShade, barShade, playShade;
        private final Paint ten, errPaint;
        String drag; // "seek", "vol", "bright", "bar"
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), title, sub, times, pill, big, small;
        private float downX, downY, base;
        private long dragTo, lastTapAt;
        private int lastTapSide;
        private float v0;
        private int rippleSide;
        private long rippleAt;
        private String sideKind;
        private float sideVal;
        private long sideAt;
        private final Runnable singleTap = new Runnable() { @Override public void run() { if (shown) { shown = false; invalidate(); } else showControls(); } };

        Controls(Context c) {
            super(c);
            title = Ui.paint(c, 24, 700, 0xFFFFFFFF);
            sub = Ui.paint(c, 15, 400, 0xB3FFFFFF);
            times = Ui.paint(c, 15, 400, 0xC0FFFFFF); times.setFontFeatureSettings("tnum");
            pill = Ui.paint(c, 16, 600, 0xFFFFFFFF);
            big = Ui.paint(c, 30, 700, 0xFFFFFFFF); big.setTextAlign(Paint.Align.CENTER); big.setFontFeatureSettings("tnum");
            small = Ui.paint(c, 16, 400, 0xC0FFFFFF); small.setTextAlign(Paint.Align.CENTER); small.setFontFeatureSettings("tnum");
            ten = Ui.paint(c, 10, 700, 0xFFFFFFFF); ten.setTextAlign(Paint.Align.CENTER);
            errPaint = Ui.paint(c, 22, 600, 0xFFFFFFFF); errPaint.setTextAlign(Paint.Align.CENTER);
        }

        // geometry (design px)
        final RectF back = new RectF(28, 24, 84, 76), lock = new RectF(1196, 24, 1252, 76);
        final float barL = 36, barR = 1244, barY = 594;
        final float rowY = 654;
        RectF subsPill, repeatPill, audioPill, fitPill;
        final float prevX = 470, rwX = 558, playX = 640, ffX = 722, nextX = 810;

        @Override protected void onDraw(Canvas c) {
            Theme t = Theme.t;
            long now = SystemClock.uptimeMillis();
            if (locked) {
                drawIconBtn(c, lock, Ico.LOCK, t.accFg);
                if (now - lockHintAt < 2000) {
                    small.setTextAlign(Paint.Align.RIGHT);
                    c.drawText("Tap the lock to unlock", lock.left - 14, lock.centerY() + 6, small);
                    small.setTextAlign(Paint.Align.CENTER);
                    postInvalidateDelayed(2000 - (now - lockHintAt));
                }
                return;
            }
            // ripple for double-tap jumps
            if (rippleSide != 0 && now - rippleAt < 500) {
                float a = 1 - (now - rippleAt) / 500f;
                p.setShader(new android.graphics.RadialGradient(rippleSide < 0 ? 0 : 1280, 360, 460, ((int) (a * 60) << 24) | 0xFFFFFF, 0, Shader.TileMode.CLAMP));
                c.drawRect(rippleSide < 0 ? 0 : 820, 0, rippleSide < 0 ? 460 : 1280, 720, p);
                p.setShader(null);
                float cx = rippleSide < 0 ? 200 : 1080;
                Ico.draw(c, rippleSide < 0 ? Ico.RW : Ico.FF, cx, 340, 40, 0xFFFFFFFF);
                c.drawText(rippleSide < 0 ? "−10 s" : "+10 s", cx, 392, big);
                postInvalidateOnAnimation();
            }
            // volume / brightness panel
            if (sideKind != null && now - sideAt < 800) {
                float x = "vol".equals(sideKind) ? 1280 - 28 - 64 : 28;
                RectF pnl = new RectF(x, 250, x + 64, 470);
                p.setColor(0x99000000); c.drawRoundRect(pnl, 16, 16, p);
                Ico.draw(c, "vol".equals(sideKind) ? Ico.VOL : Ico.SUN, pnl.centerX(), 278, 24, 0xFFFFFFFF);
                p.setColor(0x40FFFFFF); c.drawRoundRect(new RectF(pnl.centerX() - 4, 302, pnl.centerX() + 4, 442), 4, 4, p);
                p.setColor(t.accFill); c.drawRoundRect(new RectF(pnl.centerX() - 4, 442 - 140 * sideVal, pnl.centerX() + 4, 442), 4, 4, p);
                c.drawText(Math.round(sideVal * 100) + "%", pnl.centerX(), 462, small);
                postInvalidateDelayed(100);
            }
            // seek preview while dragging across the picture
            if ("seek".equals(drag)) {
                long d = (long) (dragTo - base);
                RectF bx = new RectF(560, 260, 720, 350);
                p.setColor(0x9E000000); c.drawRoundRect(bx, 16, 16, p);
                c.drawText((d < 0 ? "−" : "+") + Ui.time(Math.abs(d)), 640, 302, big);
                c.drawText(Ui.time(dragTo) + " / " + Ui.time(dur()), 640, 332, small);
            }
            if ((buffering || (seeking && OneDrive.isOd(path))) && error == null && prepared) { // loading after a seek or a slow connection
                p.setColor(0x8C000000); c.drawCircle(640, 330, 46, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4); p.setStrokeCap(Paint.Cap.ROUND); p.setColor(0xFFFFFFFF);
                c.drawArc(new RectF(616, 306, 664, 354), (now % 900) / 900f * 360, 100, false, p);
                p.setStyle(Paint.Style.FILL);
                postInvalidateOnAnimation();
            }
            if (error != null) {
                c.drawText(error, 640, 360, errPaint);
                c.drawText("Tap to try again", 640, 396, small);
            }
            if (!shown && drag == null) return;

            // top bar
            if (topShade == null) topShade = new LinearGradient(0, 0, 0, 130, 0xB8000000, 0, Shader.TileMode.CLAMP);
            p.setShader(topShade);
            c.drawRect(0, 0, 1280, 130, p);
            p.setShader(null);
            drawIconBtn(c, back, Ico.BACK, 0xFFFFFFFF);
            Library.Video vid = Library.get(getContext()).videoFor(path);
            Ui.drawEllipsized(c, vid.title, 100, 50, 1000, title);
            c.drawText(OneDrive.isOd(path) ? (Library.get(getContext()).localFile(path) != null ? "OneDrive · downloaded" : "Streaming from OneDrive")
                    : subs != null ? "Subtitles available" : Library.USB.equals(vid.src) ? "USB" : "This unit", 100, 72, sub);
            drawIconBtn(c, lock, Ico.LOCK, 0xFFFFFFFF);

            // bottom
            if (bottomShade == null) bottomShade = new LinearGradient(0, 520, 0, 720, 0, 0xD1000000, Shader.TileMode.CLAMP);
            p.setShader(bottomShade);
            c.drawRect(0, 520, 1280, 720, p);
            p.setShader(null);
            long d = dur(), ps = drag != null && (drag.equals("seek") || drag.equals("bar")) ? dragTo : pos();
            float f = d > 0 ? Math.min(1, ps / (float) d) : 0;
            p.setColor(0x40FFFFFF); c.drawRoundRect(new RectF(barL, barY - 3.5f, barR, barY + 3.5f), 4, 4, p);
            if (barShade == null) barShade = new LinearGradient(barL, 0, barR, 0, t.wave1, t.accFill, Shader.TileMode.CLAMP);
            p.setShader(barShade);
            float fx = barL + (barR - barL) * f;
            c.drawRoundRect(new RectF(barL, barY - 3.5f, Math.max(barL + 7, fx), barY + 3.5f), 4, 4, p);
            p.setShader(null);
            p.setColor(0xFFFFFFFF); c.drawCircle(fx, barY, 12, p);
            c.drawText(Ui.time(ps), barL, barY + 30, times);
            String dt = Ui.time(d);
            c.drawText(dt, barR - times.measureText(dt), barY + 30, times);

            float x = 28;
            subsPill = drawPill(c, x, subs == null ? "No subtitles" : "Subtitles: " + (subsOn ? "On" : "Off"), Ico.SUBS, subs != null && subsOn);
            x = subsPill.right + 12;
            repeatPill = drawPill(c, x, REPEAT_LABEL[repeat], Ico.REPEAT, repeat != 0);

            fitPill = drawPillRight(c, 1252, fill ? "Fill" : "Fit", Ico.FIT);
            audioPill = audioTracks.size() > 1 ? drawPillRight(c, fitPill.left - 12, "Audio " + (audioTrackPos + 1) + "/" + audioTracks.size(), Ico.VOL) : null;

            Ico.draw(c, Ico.PREV, prevX, rowY, 32, 0xFFFFFFFF); // previous is always useful: it restarts the current video
            Ico.draw(c, Ico.NEXT, nextX, rowY, 32, nextPath() != null ? 0xFFFFFFFF : 0x59FFFFFF);
            Ico.draw(c, Ico.RW, rwX, rowY, 34, 0xFFFFFFFF);
            c.drawText("10", rwX, rowY + 5, ten);
            Ico.draw(c, Ico.FF, ffX, rowY, 34, 0xFFFFFFFF);
            c.drawText("10", ffX, rowY + 5, ten);
            if (playShade == null) playShade = new LinearGradient(playX - 41, rowY - 41, playX + 41, rowY + 41, t.playA, t.playB, Shader.TileMode.CLAMP);
            p.setShader(playShade);
            c.drawCircle(playX, rowY, 41, p);
            p.setShader(null);
            if (!prepared && error == null) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.5f); p.setStrokeCap(Paint.Cap.ROUND); p.setColor(t.playIcon);
                c.drawArc(new RectF(playX - 16, rowY - 16, playX + 16, rowY + 16), (now % 900) / 900f * 360, 90, false, p);
                p.setStyle(Paint.Style.FILL);
                postInvalidateOnAnimation();
            } else Ico.draw(c, playing() ? Ico.PAUSE : Ico.PLAY, playX, rowY, 38, t.playIcon);
        }

        private void drawIconBtn(Canvas c, RectF r, int icon, int color) {
            p.setColor(0x1FFFFFFF); c.drawRoundRect(r, 12, 12, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(0x33FFFFFF); c.drawRoundRect(r, 12, 12, p); p.setStyle(Paint.Style.FILL);
            Ico.draw(c, icon, r.centerX(), r.centerY(), 24, color);
        }

        private RectF drawPill(Canvas c, float x, String s, int icon, boolean on) {
            float w = pill.measureText(s) + 18 + 20 + 10 + 18;
            RectF r = new RectF(x, rowY - 25, x + w, rowY + 25);
            draw(c, r, s, icon, on);
            return r;
        }

        private RectF drawPillRight(Canvas c, float right, String s, int icon) {
            float w = pill.measureText(s) + 18 + 20 + 10 + 18;
            RectF r = new RectF(right - w, rowY - 25, right, rowY + 25);
            draw(c, r, s, icon, false);
            return r;
        }

        private void draw(Canvas c, RectF r, String s, int icon, boolean on) {
            p.setColor(on ? 0x47A875FF : 0x14FFFFFF); c.drawRoundRect(r, 25, 25, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(on ? Theme.t.accFill : 0x33FFFFFF); c.drawRoundRect(r, 25, 25, p); p.setStyle(Paint.Style.FILL);
            Ico.draw(c, icon, r.left + 28, r.centerY(), 20, 0xFFFFFFFF);
            c.drawText(s, r.left + 48, r.centerY() + 6, pill);
        }

        private boolean in(RectF r, float x, float y) { return r != null && x >= r.left - 6 && x <= r.right + 6 && y >= r.top - 8 && y <= r.bottom + 8; }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = x; downY = y; drag = null; base = pos();
                    if (locked) return true;
                    if (shown && y > barY - 26 && y < barY + 26 && x > barL - 16 && x < barR + 16 && dur() > 0) {
                        drag = "bar"; dragTo = barTo(x); invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (locked) return true;
                    if ("bar".equals(drag)) { dragTo = barTo(x); invalidate(); return true; }
                    float dx = x - downX, dy = y - downY;
                    if (drag == null) {
                        if (Math.abs(dx) > 14 && Math.abs(dx) > Math.abs(dy) && dur() > 0) drag = "seek";
                        else if (Math.abs(dy) > 14 && (!shown || downY < 520)) { // not on the control bar
                            drag = downX > 640 ? "vol" : "bright";
                            v0 = "vol".equals(drag) ? volume() : brightness();
                        } else return true;
                        main.removeCallbacks(autoHide);
                    }
                    if ("seek".equals(drag)) { dragTo = (long) Math.max(0, Math.min(dur(), base + dx / 1280f * 120000)); shown = true; }
                    else if ("vol".equals(drag)) { sideVal = Math.max(0, Math.min(1, v0 - dy / 300f)); setVolume(sideVal); sideKind = "vol"; sideAt = SystemClock.uptimeMillis(); }
                    else { sideVal = Math.max(.05f, Math.min(1, v0 - dy / 300f)); setBrightness(sideVal); sideKind = "bright"; sideAt = SystemClock.uptimeMillis(); }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: drag = null; invalidate(); return true;
                case MotionEvent.ACTION_UP: {
                    if (locked) { if (in(lock, x, y)) { locked = false; showControls(); } return true; }
                    if ("seek".equals(drag) || "bar".equals(drag)) { seek(dragTo); drag = null; showControls(); return true; }
                    if (drag != null) { drag = null; invalidate(); return true; }
                    if (shown && tapControl(x, y)) return true;
                    if (error != null) { error = null; streamRetried = false; playWhenReady = true; open(); showControls(); return true; }
                    int side = x < 1280 * .36f ? -1 : x > 1280 * .64f ? 1 : 0;
                    long now = SystemClock.uptimeMillis();
                    if (side != 0 && now - lastTapAt < 320 && side == lastTapSide) {
                        main.removeCallbacks(singleTap);
                        seek(pos() + side * 10000);
                        rippleSide = side; rippleAt = now; lastTapAt = 0;
                        invalidate();
                        return true;
                    }
                    lastTapAt = now; lastTapSide = side;
                    main.removeCallbacks(singleTap);
                    main.postDelayed(singleTap, side != 0 ? 320 : 0);
                    return true;
                }
            }
            return true;
        }

        private long barTo(float x) { return (long) (Math.max(0, Math.min(1, (x - barL) / (barR - barL))) * dur()); }

        private boolean tapControl(float x, float y) {
            if (in(back, x, y)) { finish(); return true; }
            if (in(lock, x, y)) { locked = true; shown = false; invalidate(); return true; }
            if (Math.abs(y - rowY) < 46) {
                if (Math.abs(x - playX) < 46) { toggle(); return true; }
                if (Math.abs(x - rwX) < 36) { seek(pos() - 10000); showControls(); return true; }
                if (Math.abs(x - ffX) < 36) { seek(pos() + 10000); showControls(); return true; }
                if (in(subsPill, x, y)) { if (subs != null) subsOn = !subsOn; showControls(); return true; }
                if (in(repeatPill, x, y)) {
                    repeat = (repeat + 1) % 3;
                    getSharedPreferences("player", MODE_PRIVATE).edit().putInt("video_repeat", repeat).apply();
                    showControls(); return true;
                }
                if (in(audioPill, x, y)) { nextAudio(); showControls(); return true; }
                if (in(fitPill, x, y)) { fill = !fill; sizeSurface(); showControls(); return true; }
                if (Math.abs(x - prevX) < 36) { previous(); return true; }
                if (Math.abs(x - nextX) < 36) { String n = nextPath(); if (n != null) playOther(n); else showControls(); return true; }
            }
            return false;
        }
    }

    private void nextAudio() {
        if (audioTracks.size() < 2 || mp == null) return;
        audioTrackPos = (audioTrackPos + 1) % audioTracks.size();
        try { mp.selectTrack(audioTracks.get(audioTrackPos)); } catch (Throwable ignored) { }
    }

    private float volume() {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return max <= 0 ? 0 : audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
    }

    private void setVolume(float v) {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0); } catch (Throwable ignored) { }
    }

    private float brightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b < 0) {
            try { b = android.provider.Settings.System.getInt(getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f; }
            catch (Throwable t) { b = .7f; }
        }
        return b;
    }

    private void setBrightness(float v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = v;
        getWindow().setAttributes(lp);
    }

    @SuppressWarnings("unused")
    private static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
