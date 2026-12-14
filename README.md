# Video Wallpaper (Android)

Live wallpaper app: your own videos as the wallpaper, with scale modes, positioning, volume and multiple playlists.

## Features

- **Three tabs**: **Videos** (your library), **Playlist** (all your playlists), **Settings**. A now-playing bar with **Previous** / **Next** and a **gear** (settings of the playing playlist) sits above the tabs; tapping it opens the playing playlist (or the video, when no playlist plays).
- **Tap a video** → full-screen preview that plays it, with that video's own settings:
  - scale mode **Fill** (stretch), **Fit** (whole video), **Cover** (crop to fill; drag to choose the visible part, pinch to zoom), **Free** (drag anywhere, pinch to resize);
  - its own **volume** (default **muted**); default mode is **Cover**;
  - Apply as wallpaper, add to playlists, remove from app. Tap the video to hide the controls. Changes save when you leave.
- **Home screen widget** (resizable): playlist name, video name and thumbnail, mute/unmute, previous, next; at 4×2 also volume −/+ and the volume level. Its layout adapts as you resize it (buttons only → one row → stacked → large). Tap the text to open the playlist.
  - **Widget appearance** (Settings tab, or long-press the widget → pencil): colour background with any colour and opacity, or a **blurred copy of the playing video** with tint colour/strength and blur amount; text and icons Auto/Light/Dark. Live preview.
- **Hold a video** → select mode: select more, **Select all**, **Add to playlists** (pick existing ones or make a new one), **Remove from app** (files on the device are never deleted).
- **Playlist** tab: list of playlists with a **New playlist** button and a play/stop button per row. Tap one to open it: cover, name, length, **Play**, **Shuffle**, add videos, rename/delete, and its videos top to bottom (tap one to play from there, double-tap to edit it, drag or ↑/↓ to reorder, time ranges in time-of-day mode). The **gear** opens that playlist's settings:
  - on/off, order **Sorted** / **Random** (shuffle, no repeats until all played) / **Time of day**;
  - change interval as **minutes** or **exact h : m : s**;
  - **Play the full video before switching**, optionally **only if not longer than N minutes** — longer videos are **skipped** or **cut at the interval**.
- Skip also via launcher-icon long-press shortcuts, two Quick Settings tiles, and optional **double-tap on the home screen** (Settings tab).

Videos are drawn with OpenGL, so the preview shows exactly what the wallpaper shows. The app keeps read access to the files you pick; it never copies, modifies or deletes them.

## Build

Needs JDK 17 and the Android SDK (platform 35, build-tools 35.0.0).

```bash
export JAVA_HOME=~/.local/jdk-17.0.21.1+2
export ANDROID_HOME=~/Android/Sdk
SDKM=$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager

$SDKM --sdk_root=$ANDROID_HOME --licenses            # read & accept the SDK licenses
$SDKM --sdk_root=$ANDROID_HOME "platforms;android-35" "build-tools;35.0.0" "platform-tools"

echo "sdk.dir=$ANDROID_HOME" > local.properties
~/.local/gradle-8.11.1/bin/gradle wrapper --gradle-version 8.11.1   # once; afterwards use ./gradlew
./gradlew assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk` (signed with the local debug key, so it installs by sideloading). Install with `adb install -r app/build/outputs/apk/release/app-release.apk` or copy it to the phone.

## Using it

1. **Videos** tab → **Add videos**.
2. Tap a video → choose the mode, position and volume → **Apply**.
3. Optional: hold videos → **Add to playlists** → **New playlist…**; open it in the **Playlist** tab and press **Play**.

## Code map

- `wallpaper/VideoWallpaperService.kt` — the live wallpaper engine (MediaPlayer + timing rules)
- `render/VideoRenderer.kt`, `render/Layout.kt` — OpenGL drawing and Fill/Fit/Cover/Free geometry
- `playback/Scheduler.kt` — playlist order, time-of-day, full-play/skip rules
- `playback/Controller.kt` — next/random actions shared by app, shortcuts, tiles
- `ui/` — tabs (`MainActivity`, `PlaylistPage`), playlist screen (`PlaylistDetailActivity`), per-video preview (`EditorActivity`), `PlaylistSettingsActivity`, shortcut activity
- `data/Store.kt`, `model/Models.kt` — saved state (JSON)
