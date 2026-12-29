# SJR Music — native Android

A local music player, written in plain Android Java (no WebView, no AndroidX,
no third-party libraries). Same look and the same jobs as the single-file HTML
player: black-green screen, Comfortaa, #1DB954 green, the pivot sort tabs, the
floating mini player, the bottom navigation, the folder picker, tag reading,
cover art, queue, shuffle/repeat and a media notification.

## Files

- `MainActivity.java` — the five screens (Library, Playing, Queue, Settings,
  About), the mini player, the bottom nav, search, sort (a–z / artist / album /
  recent — the album pivot groups the list under album headings), the queue,
  the metadata panel on the Playing tab (title, artist, album, file, format,
  size, duration, date), state persistence and the `SeekView` used for the
  seek bar and the volume slider.
- `PlaylistActivity.java` — "new playlist": the library with a tick box on
  every track; ticked tracks are saved as an XSPF file in the order they were
  ticked, and the saved playlist opens in the player.
- `PlaybackService.java` — one `MediaPlayer`, a `MediaSession` (lock screen and
  other apps can control it) and the media notification in a foreground service.
- `Library.java` — walks the picked folder (SAF tree) up to 4 folders deep and
  reads tags, covers and durations.
- `TagReader.java` — ID3v1 / ID3v2 (MP3), Vorbis comments + picture (FLAC),
  Ogg Vorbis / Opus tags, and the MP4 atom tree for M4A (©nam, ©ART, ©alb,
  covr) — title, artist, album and cover art for all of them.
- `Thumbs.java` — cover art cache: a 128 px JPEG per track in
  `getCacheDir()/thumbs`, keyed by a SHA-1 of uri + size + date, pruned to 500.
- `Xspf.java` — reads and writes XSPF playlists (title, location, title,
  creator, album, duration).
- `Accent.java` — the Windows Phone accent colour: the Metro palette (lime,
  green, emerald, teal, cyan, cobalt, indigo, violet, pink, magenta, crimson,
  red, orange, amber, yellow, brown, olive, taupe, mauve, sienna, plus the
  app's own green) and a small cover-art colour picker for the "auto" mode.
- `Track.java`, `Tags.java` — small models.
- `res/drawable/ic_*.xml` — the same icon paths the HTML used, as vector
  drawables. `assets/fonts/comfortaa_*.ttf` — Comfortaa (SIL OFL), light /
  regular / semibold instances.

## How it works

- **Folder**: `ACTION_OPEN_DOCUMENT_TREE`, the grant is persisted, the tree URI
  is remembered in SharedPreferences, and the folder is rescanned on launch.
- **Playback**: `MediaPlayer` on the content URI, `setVolume` for the in-app
  volume, `MediaSession` + MediaStyle notification (previous / play-pause /
  next), foreground service of type `mediaPlayback`. The notification buttons
  come back through `PlaybackService.ACTION_CMD`.
- **State**: volume, shuffle, repeat, sort, folder and the last track are kept
  in SharedPreferences; the last track comes back paused on the next launch.
- **Layout**: built in code (no XML layouts), padded for the status bar, the
  notch and the gesture bar with `WindowInsets` on Android 11+.

## Build

```
gradle --no-daemon assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk` — package `com.sjr.music`,
minSdk 24, targetSdk 35.

## Playlists (XSPF)

Settings → **Playlist**:

- **open playlist (.xspf)…** picks any file. Each `<track>` is matched to a
  track in the folder above by the file name in its `<location>` (URL-decoded),
  and the matched tracks replace the library list in the playlist's own order.
  The header shows the playlist title, the sort pivot is left alone and the
  queue follows the playlist. Entries that are not in the folder are counted in
  the toast and skipped. The playlist is not saved anywhere: it lasts until
  you close it, pick another folder or pick another playlist.
- **save playlist (.xspf)…** writes the tracks on screen, in their order, as
  an XSPF 1 file with `file:///storage/emulated/0/...` locations (built from
  the document ids of the picked folder), title, creator, album and duration.
- **close playlist** goes back to the whole folder.

## Media controls

The MediaSession publishes the track's duration (`METADATA_KEY_DURATION`) with
`ACTION_SEEK_TO`, so the system media player in quick settings has a seek bar,
and the notification is rebuilt on every play/pause so its button icon and the
quick-settings one always match the player's state.

## Motion (from the portfolio page)

The page transitions come from goldenration77.github.io/portfolio: the Metro
ease `cubic-bezier(0.1, 0.9, 0.2, 1)` (a `PathInterpolator` here), the outgoing
page rising 20 dp and fading out in 220 ms, the incoming page coming up from
28 dp and fading in over 450 ms, and list rows arriving the way the tiles do —
24 dp down at 97% size, fading in, 60 ms apart (first nine rows).

## Accent colour

Settings → **Accent**: 21 Metro swatches and an **auto — from cover art** pill.
Picking a swatch repaints the whole app at once (logo, search box, pivot,
titles, play buttons, seek fills, volume, nav, pills, toast) — the views are
registered when they are built and re-tinted in place, no rebuild. In auto mode
the accent is taken from the cover of the track that is playing: the busiest
colourful hue of a 24 px copy of the art, lifted to stay bright on black, and
it follows every track change. Both modes are remembered in SharedPreferences.

## Two panes on a tablet in landscape

When the smallest screen width is 600 dp or more and the screen is wider than
it is tall, the screen is built as two panes: the player pinned on the left
(42% of the width, clamped to 300-460 dp) and the rest on the right — Library,
Queue, Settings, About under a four-item nav tray. No Playing tab and no mini
player there: the player is always on screen. Phones, and tablets held upright,
keep the single-column layout with the five-item tray and the mini player.
Rotating rebuilds the screen in place (`onConfigurationChanged`), keeping the
open tab, the folder and playback.
