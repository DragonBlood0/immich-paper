<p align="center"><img src="docs/icon.png" width="128" alt="Immich Paper icon"></p>

# Immich Paper

**Your Immich library as your Android wallpaper.** Browse and search the photos and videos on your own [Immich](https://immich.app) server, and set any of them as a live wallpaper, or mix them into playlists that change the wallpaper on a schedule. Your own videos and pictures from the phone work too.

- **Immich**: smart search ("snowy forest at dawn"), albums, favorites, colour / resolution / aspect-ratio filters, random wallpaper.
- **Live wallpaper**: videos play as the wallpaper with sound control; photos and videos can be cropped, zoomed and moved.
- **Playlists**: change the wallpaper every N minutes, at exact times, or by time of day; in order or shuffled.
- **Delete playlists from the Playlist tab**: hold a playlist (or tap **Select** in the top bar) to enter select mode, tick playlists with their checkboxes, then tap the bin. Only the playlists are deleted, not their videos/images.
- **Home screen widget** with previous / next and volume.

Immich Paper is an independent app. It is not made by or affiliated with the Immich project.

## Install

1. Open the [Releases](https://github.com/DragonBlood0/immich-paper/releases) page and download the newest `ImmichPaper-vX.Y.apk` on your phone.
2. Open it. Android asks once to allow installing apps from your browser or file manager: allow it, then tap **Install**.
3. Open **Immich Paper**. New versions install over the old one and keep your library, playlists and settings.

Needs Android 8.0 or newer.

## Connect to your Immich server

### 1. Create an Immich API key

1. Open your Immich server in a browser and sign in.
2. Click your profile picture (top right) → **Account Settings**.
3. Open **API Keys** and click **New API Key**.
4. Give it a name (e.g. `Immich Paper`) and tick these permissions:

   | Permission | Needed for |
   |---|---|
   | `asset.read` | searching (smart, file name, recent, random) and photo details |
   | `asset.view` | thumbnails, previews and streaming videos |
   | `asset.download` | downloading a photo or video to the phone to use as wallpaper |
   | `album.read` | the album list, searching inside an album, hiding albums |
   | `user.read` | showing your name after **Test connection** (optional) |
   | `asset.update` | the heart button that favorites photos in Immich (optional) |

   Nothing else is needed; the app never deletes or uploads anything on the server.
5. Click **Create** and **copy the key now**: Immich shows it only once. (Lost it? Delete it and make a new one.)

   Tip: create the key on the phone's browser, or send it to yourself in a way you trust, so you can paste it instead of typing it.

### 2. Enter the server and key in the app

1. In Immich Paper, open **Settings → Immich settings** (or tap **Connect to Immich** in the Immich tab).
2. **Server URL**: the address you open Immich at, for example `https://photos.example.com` or `http://192.168.1.20:2283` (with or without a trailing `/api`). A home-network address only works while the phone is on that network.
3. **API key**: paste the key from step 1.
4. Only if your server uses a self-signed HTTPS certificate: switch on **Allow self-signed certificates**.
5. Tap **Test connection**: ✓ with your name and Immich version means you're done; otherwise it says what went wrong (wrong address, key not accepted, missing permission).

The key is stored only on the phone, in the app's private storage, and is left out of Android backups.

## Using it

1. **Immich** tab: type a search and press Enter, or use the chips (Recent, Favorites, Images / Videos, Colour, Resolution, Aspect, Sort).
2. **Tap** a photo or video: it opens full screen. Pick **Fill**, **Fit**, **Cover** or **Free**, drag and pinch to frame it, set the volume for videos.
3. **Apply** sets it as the wallpaper (it is downloaded first). The first time, Android asks you to confirm the live wallpaper: choose **Home screen** or **Home and lock screens**.
4. Optional: **+ Playlist** adds it to a playlist. In the **Playlist** tab, open the playlist, set how often it changes (gear), and press **Play**.

Your own files: **Videos** or **Images** tab → **Add videos / Add images** → choose **Gallery** or **Files** (you can set a default in Settings).

## Features

- **Tabs**: **Videos**, **Images** (your library), **Immich** (your server), **Playlist**, **Settings**. A now-playing bar with **Previous** / **Next** and a **gear** (settings of the playing playlist) sits above the tabs; tapping it opens the playing playlist (or the item, when no playlist plays).
- **Preview and editor** (tap any video or image, in any tab), with that item's own settings:
  - scale mode **Fill** (stretch), **Fit** (whole picture), **Cover** (crop to fill; drag to choose the visible part, pinch to zoom), **Free** (drag anywhere, pinch to resize);
  - **Rotate 90°** (each tap turns it a quarter clockwise), any angle by **twisting with two fingers** (snaps near level), and **Mirror** (left-right). Rotation works in every mode: Cover and Fill zoom in so a tilted picture still covers the screen, Fit shrinks it so all of it stays visible;
  - its own **volume** for videos (default **muted**); default mode is **Cover**;
  - **Play only a section** (videos): a frame strip like a video editor. Drag the yellow handles to choose where it starts and ends (the rest is dimmed), drag elsewhere to scrub. It shows the start, end, section length and playhead to a tenth of a second; **Whole video** undoes it. The preview, the wallpaper and playlists play only that section (looping it), and the playlist rules below use the section's length;
  - **tap the name** at the top to rename the item;
  - **Apply** as wallpaper, add to playlists, remove from app. Tap the picture to hide the controls. Changes save when you leave.
- **Immich** tab:
  - **Search modes**: Smart search (Immich's AI search), File name, Album, Recent, Random. Typing a query switches to Smart search.
  - **Filters**: Favorites (Immich favorites), type (All / Images / Videos), colour (12 families from each photo's thumbhash), resolution (HD … 5K or *my screen*; at least / exactly / at most, compared regardless of orientation), aspect ratio (9:16, 16:9, 16:10, 21:9, 32:9, 3:2, 4:3, 1:1 or *same as my screen*). Filters scan up to 8 server pages per batch; **Load more** scans further.
  - **Sort**: Default, Colour (rainbow, greys last), Aspect ratio, Resolution, plus reverse.
  - **Tiles**: heart (favorite in Immich; unfavoriting asks first), download button with live progress (tap again to cancel), ✓ **On phone** once downloaded, video length / GIF mark.
  - **Preview**: items not on the phone yet are shown straight from Immich (videos stream, muted, through a local relay that adds the API key). The top bar has a **download** button (✓ once it's on the phone; tap while downloading to cancel) and the Immich **heart**; the subtitle says *not downloaded* / *downloading* / *downloaded*. **Apply** or **+ Playlist** downloads it first and keeps the settings you chose.
  - **Hold** to select: Download, Add to playlists, Select all.
  - Downloads become normal items in the Images / Videos tabs (marked *Immich*), so they work with the editor, playlists and the widget. Removing one deletes the phone copy only, never the photo in Immich. Several downloads run at once and keep going when you leave the screen.
  - **Dice** button: a random photo (current filters) as the wallpaper.
  - **Settings → Immich settings**: connection and Test connection, download quality (original / full-size JPEG / preview), orientation, minimum width, results per page, albums to hide everywhere, About.
- **Videos / Images** tabs: your own files. **Add** asks **Gallery** (Android's photo picker, including Google Photos where available) or **Files** (folders, SD card, cloud storage); a default can be set in **Settings → Adding videos and images**. In a playlist an image stays for the playlist's interval, then the next item plays. Phone photos are shown upright (EXIF rotation).
- **Hold a video or image** (or tap **Select** in the top bar) → select mode: select more, **Select all**, **Add to playlists** (pick existing ones or make a new one), **Remove from app** (files on the device are never deleted).
- **Sort and filter** the Videos and Images tabs with the chips at the top (like the Immich tab, without search): sort by **date added** (newest first, the default), **name, length** (videos), **colour, aspect ratio** or **resolution**, reverse the order, and filter by **colour**, **resolution** (at least / exactly / at most) and **aspect ratio**. Each tab remembers its sort.
- **Albums**: tap the **Albums** chip for your albums, (cover = the album's first item), shown as big cover tiles with the title beneath (like Spotify / YouTube Music / Symfonium) or as a list, sorted by Recents, Recently added, Alphabetical or Most items. Add items by holding them and tapping the album button (pick albums or make a new one); inside an album, the same button with a minus removes the selected items from it. Hold an album (or use ⋮ inside it) to rename or delete it. Albums can hold both videos and images.
- **Thumbnails**: videos use a frame from 10% into the part that plays (so fade-ins don't give black thumbnails). Settings → **Full-resolution thumbnails** loads them at full resolution (up to 4096 px; Immich's large preview in the Immich tab); off, they're sized to stay sharp in the tiles.
- **Check for updates** (Settings → Updates): looks at this repo's GitHub releases and tells you if a newer version exists, with what's new. By default **Open download page** opens the release in your browser and you install the APK yourself. Optional **Install updates inside the app** (off by default; turning it on shows a warning about the risks, and turning it off takes you to Android's screen to remove the install permission again; a red note under the switch shows while it's on or the permission is still allowed, with a **Remove permission** button): downloads the APK from this repo's releases, refuses it unless it is Immich Paper signed with the same key as your installed version, and opens Android's installer (the first time, Android asks you to allow Immich Paper to install apps; you can revoke that in Android's settings).
- **Playlist** tab: list of playlists with a **New playlist** button and a play/stop button per row. Tap one to open it: cover, name, length, **Play**, **Shuffle**, add items, rename, and its items top to bottom (tap one to play from there, double-tap to edit it, drag or ↑/↓ to reorder, time ranges in time-of-day mode). The **gear** opens that playlist's settings:
  - on/off, order **Sorted** / **Random** (shuffle, no repeats until all played) / **Time of day**;
  - change interval as **minutes** or **exact h : m : s**;
  - **Play the full video before switching** (for a video with a chosen section: the full section), optionally **only if not longer than N minutes**: a longer video plays for those N minutes (never less than the interval), then the next item starts;
  - **Keep playing in the background**: the playlist keeps running (muted) while you're in an app, so it changes on time; sound comes back on the home screen. With the screen off the video pauses but the time keeps counting;
  - **Delete playlist** (at the bottom; the videos and images stay).
- **Home screen widget** (resizable, styled like a music-player widget): the cover on the left, the item name (long names scroll sideways) with *Playlist: name • Volume/Muted/Image* under it, and below them previous, a big round **mute/unmute** button (always shown; muted for images) and next. Sizes: one row = compact; two rows and up also volume −/+; narrow = text and buttons; tiny = buttons only. A **progress bar** shows how far the video is; tap anywhere on it to jump there (widgets can't be dragged, so it jumps in tenths). Tap the text to open the playlist; **double-tap** it to open the editor of the item that's playing (with no playlist playing, a tap opens the item).
  - **Widget appearance** — each widget has its own look (long-press a widget → pencil edits that one; Settings tab → pick a widget or the default for new widgets; *Use this look for all widgets* copies it): colour background with any colour and opacity, a **blurred background** or **liquid glass** (clear glass that bends the wallpaper at its edges, with light catching the rim) — both show the wallpaper behind the widget, image or video, and move with a playing video (*Follow the wallpaper*: *Smooth* ≈15, *Balanced* ≈5 or *Saver* 1 update a second), with tint colour/strength and blur amount — it lines up with the widget's place on the screen by itself (Android doesn't tell apps where a widget is, so it's worked out from the first tap on any of its buttons, and again after you move it); it then follows the widget while you swipe between home screen pages. The round button and seek bar take their colour from the widget's colour. Privacy: the app only copies its **own** wallpaper picture (it can't see icons, other apps or the screen), learns the widget's position only from a tap on its own widget, and keeps both on the phone; text and icons Auto/Light/Dark; **show or hide** the seek bar, the video name and the image name. Live preview.
- Skip also via launcher-icon long-press shortcuts (Next / Random wallpaper), two Quick Settings tiles, and optional **double-tap on the home screen** (Settings tab).

Videos and images are drawn with OpenGL, so the preview shows exactly what the wallpaper shows.

## Privacy

- The app talks only to the Immich server you enter. No analytics, no other servers.
- Files you add from the phone are read in place; the app never copies, modifies or deletes them.
- Immich downloads are kept in the app's private storage (`Settings → Immich settings` shows how much space they use) and are deleted when you remove them from the app.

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

## Code map

- `wallpaper/VideoWallpaperService.kt` — the live wallpaper engine (MediaPlayer + timing rules)
- `render/VideoRenderer.kt`, `render/Layout.kt` — OpenGL drawing and Fill/Fit/Cover/Free geometry
- `playback/Scheduler.kt` — playlist order, time-of-day, full-play/skip rules
- `playback/Controller.kt` — next/random actions shared by app, shortcuts, tiles
- `ui/` — tabs (`MainActivity`, `PlaylistPage`), playlist screen (`PlaylistDetailActivity`), per-video preview (`EditorActivity`), `PlaylistSettingsActivity`, shortcut activity
- `immich/` — Immich API client, thumbnails, downloads, streaming relay; `ui/ImmichPage.kt`, `ui/ImmichSettingsActivity.kt`
- `data/Store.kt`, `model/Models.kt` — saved state (JSON)
