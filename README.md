# Drift Player

A music and video player for Android car head units, built for 1280×720 screens.

Designed and built by **Babar Manzoor**. © 2026 Babar Manzoor. All rights reserved.

## What it does

- **Music:** everything on the unit and on a plugged-in USB drive, by song, album, artist or folder. Search, a queue, shuffle, repeat (off, all, one) and gapless playback.
- **Videos:** play from the unit or USB. Drag sideways to seek, double-tap the sides to jump 10 seconds, drag up or down for volume (right) and brightness (left). Subtitles load from a matching `.srt` file, and every video remembers where you stopped.
- **OneDrive:** sign in with a short code on your phone (read-only access), browse your folders, stream songs and videos, or download them to play offline.
- **Playlists:** your own song or video playlists, plus Liked songs, Recently played and Most played.
- **In the car:** steering-wheel buttons, the notification controls and the unit's own "now playing" widgets all work. Music pauses for phone calls, gets quieter for navigation prompts, and continues where it left off when the car starts.
- **Themes:** Midnight Purple, Monochrome and Calm Sunset.
- **Updates:** installs over the internet after the first install. Hold the version number in Settings to switch beta updates on or off.

## Install

1. Download `DriftPlayer.apk` from the latest [release](../../releases/latest) (or the beta from `beta/`).
2. Copy it to a USB stick and open it on the head unit.
3. Open Drift Player and allow access to storage.

Requires Android 6.0 or newer and a landscape screen.

## Safety of updates

- **Signed builds only.** Every release is signed with the author's private key, which is never published. Android refuses an update that isn't signed with the same key.
- **Fingerprint check.** The download is checked against its published SHA-256 fingerprint before installing.
- **Never automatic.** Updates install only when you tap Install, with a reminder to park and keep the unit on.

## Building

No Gradle needed: `KS_PASS=... bash tools/build.sh` (Java, ECJ, dx, apksigner and Python with Pillow). The launcher this repo used to hold is kept at the `launcher-final` tag.
