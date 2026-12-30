<p align="center">
  <img src="icon.svg" width="120" alt="ComfortDL icon">
</p>

<h1 align="center">ComfortDL</h1>

<p align="center"><b>Free, open-source video, gallery and music downloader for Android</b></p>

<p align="center">
  <a href="https://github.com/d-gibr1l/ComfortDL/releases/latest"><img src="https://img.shields.io/github/v/release/d-gibr1l/ComfortDL?style=flat-square&color=2f6bff&label=release" alt="Latest release"></a>
  <a href="https://github.com/d-gibr1l/ComfortDL/releases"><img src="https://img.shields.io/github/downloads/d-gibr1l/ComfortDL/total.svg?style=flat-square&color=2f6bff" alt="Downloads"></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 7.0+">
  <img src="https://img.shields.io/badge/Material%203-Expressive-6f4ff2?style=flat-square&logo=materialdesign&logoColor=white" alt="Material 3 Expressive">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/d-gibr1l/ComfortDL?style=flat-square&color=2f6bff" alt="License: GPL-3.0"></a>
</p>

<p align="center">
  <a href="https://github.com/d-gibr1l/ComfortDL/releases/latest"><b>Download</b></a> ·
  <a href="https://d-gibr1l.github.io/ComfortDL/"><b>Website</b></a> ·
  <a href="#features"><b>Features</b></a> ·
  <a href="#screenshots"><b>Screenshots</b></a> ·
  <a href="#architecture"><b>Architecture</b></a> ·
  <a href="#building"><b>Build it</b></a>
</p>

<p align="center">
  <img src="docs/screenshots/framed/home.png" width="200" alt="Home">&nbsp;
  <img src="docs/screenshots/framed/preview_video.png" width="200" alt="Video preview sheet">&nbsp;
  <img src="docs/screenshots/framed/preview_song.png" width="200" alt="Song preview sheet">&nbsp;
  <img src="docs/screenshots/framed/queue.png" width="200" alt="Download queue">
</p>

**ComfortDL** (Comfort DL) is a free and open-source video, photo gallery and music downloader for Android 7.0 and
above (the app is called **Comfort** on your phone), built on top of [gallery-dl](https://github.com/mikf/gallery-dl),
[yt-dlp](https://github.com/yt-dlp/yt-dlp) and [Instaloader](https://github.com/instaloader/instaloader),
with added Spotify link support. Paste a link, or share one in from any app, and download the
video, gallery, or song behind it with real quality, format, and trim control.

<table>
  <tr>
    <td width="33%" valign="top">
      <h3>🎬 Videos</h3>
      YouTube and thousands of other sites. Anything from 4K to audio only, with the size shown
      first; trim a part, add subtitles, pick a dubbed track, skip sponsors.
    </td>
    <td width="33%" valign="top">
      <h3>🖼️ Galleries</h3>
      Instagram posts, reels, carousels, profiles and stories, X, Reddit, Pixiv and many more. Pick
      just the pictures you want, and they land in your gallery.
    </td>
    <td width="33%" valign="top">
      <h3>🎵 Music</h3>
      Spotify (no login), YouTube Music and SoundCloud, as MP3, M4A, Opus or FLAC, with the right
      title, artist, cover and synced lyrics.
    </td>
  </tr>
</table>

## Simple to use

1. **Share a link to Comfort** from X, Instagram, Reddit, YouTube, Spotify or your browser, or paste
   it on Home.
2. **Tap Instant** to download it right away, or **Configure** to pick the quality, the format or
   which pictures you want first.
3. **That's it.** Videos and pictures land in your gallery, songs in your music app, with proper
   names, covers and lyrics.

No account, no setup and no command lines: Comfort picks the right engine for each site, keeps the
engines up to date by itself, and carries on with your downloads even after you close it.

## See it work

<table>
  <tr>
    <td align="center"><img src="docs/media/instagram_carousel.gif" width="260" alt="Sharing an Instagram carousel into Comfort"></td>
    <td align="center"><img src="docs/media/spotify_song.gif" width="260" alt="Sharing a Spotify song into Comfort"></td>
  </tr>
  <tr>
    <td align="center">Share an Instagram carousel, pick the items, download</td>
    <td align="center">Share a Spotify song, check the details, download</td>
  </tr>
</table>

## Download

Get the APK from [Releases](https://github.com/d-gibr1l/ComfortDL/releases/latest), or let Obtainium install it and keep it updated:

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/d-gibr1l/ComfortDL"><img src="docs/badge_obtainium.png" alt="Get it on Obtainium" width="161"></a>

| APK | For | Size |
| :--- | :--- | ---: |
| [`arm64-v8a`](https://github.com/d-gibr1l/ComfortDL/releases/download/v1.7.1/Comfort-1.7.1-arm64-v8a.apk) | Almost every phone from the last ten years | 26 MB |
| [`armeabi-v7a`](https://github.com/d-gibr1l/ComfortDL/releases/download/v1.7.1/Comfort-1.7.1-armeabi-v7a.apk) | Older 32-bit phones | 22 MB |
| [`universal`](https://github.com/d-gibr1l/ComfortDL/releases/download/v1.7.1/Comfort-1.7.1-universal.apk) | Any phone, if you're not sure | 52 MB |
| [`x86_64`](https://github.com/d-gibr1l/ComfortDL/releases/download/v1.7.1/Comfort-1.7.1-x86_64.apk) | Emulators and Chromebooks | 23 MB |

> [!TIP]
> Not sure which one? Almost every phone from the last ten years wants **arm64-v8a**. If it won't
> install, try **universal**.

**Everything is in the APK.** Nothing has to be downloaded before the first download: the APK
carries its own Python 3.14 runtime, ffmpeg, yt-dlp, gallery-dl, Instaloader, aria2c and QuickJS.
In the 26 MB arm64-v8a APK that's about 11 MB for Python and its libraries, 4 MB for ffmpeg, 4 MB
for the three engines and Comfort's scripts, and 2 MB for aria2c and QuickJS; the rest is the app.
On first launch Comfort unpacks them into its own storage (offline, no download), and turning off
an engine or browser impersonation automatically offloads its unpacked files from your phone
(restoring them instantly offline if turned back on). The only things it downloads later are newer
versions of the engines when they're released, and aria2's libraries (about 4 MB download, ~9 MB
unpacked, swept after 3 days off) if you turn on multi-connection downloads — if you enable aria2
while offline, it waits for internet and installs before starting queued downloads.

## Features

<details open>
<summary><b>📥 Downloading</b></summary>

- Paste a link on Home, or share one in from any app. **Configure** opens the preview sheet,
  **Instant** starts downloading right away, and the Sharing mode setting picks one for you or
  asks each time
- **Batch link import**: import a `.txt` file or paste a multi-line list of links to review them,
  spot ones already downloaded, apply shared options or a **Start at…** time, and queue them all at
  once
- Search YouTube right from Home's link field, and download from the results
- **Saved links**: keep a link to download later, from the preview (even one that can't load),
  Home's link field or the browser
- Automatic engine routing per URL — gallery-dl for image/gallery sites, yt-dlp for video hosts,
  Instaloader (and an optional passive **background browser** route using your signed-in cookies,
  with remotely updatable rules in Settings › Updates and engines) for Instagram — with a same-item
  fallback/supplement pass between them whenever one comes back empty (an Instagram carousel's
  embedded video that gallery-dl's own listing missed, for example). A live, no-network probe
  against the bundled engines skips that fallback when a link is exclusive to one engine, instead
  of always attempting both
- Content detection: a link that resolves to video (from *any* site, not a fixed host list) or a
  song opens the preview sheet; a real multi-item gallery shows an item picker to choose which
  files to grab
- **Per-site download rules**: save automatic defaults per site — video quality, container, audio or
  image format, Private vault, SponsorBlock and filename format (Settings › Downloads › Per-site
  download rules)
- **Download archive management**: import desktop `yt-dlp` (`archive.txt`) or `gallery-dl`
  (`archive.sqlite3` / `.txt`) archives, browse or search saved IDs by site, remove entries to
  redownload, export back to `.txt`, and automatically skip archived items (Settings › Downloads ›
  Download archive)
- Queue with pause/resume/cancel, up to 10 downloads at once, **Start now** to start a
  download at once (past the window and the line), and a scheduled download window (only download
  overnight, say) that starts everything waiting the moment it opens
- **Start at…**: give any download its own start time — from the preview sheet, a queued or paused
  card, or a running one (which pauses until then)
- Select many downloads at once to retry, resume, pause, cancel or delete them together, or Retry
  All on the Errored tab — a hundred cards move in one go. Change the quality and formats of
  several waiting downloads in one go
- A download that saved some of its items and not others says so, and can fetch just the rest
- Live speed and progress, a stall watchdog, and automatic retries on flaky connections; a dropped
  connection is ridden out for a few minutes, then the download waits for the network and carries
  on where it stopped
- Resumable in-progress downloads survive process death — a killed app picks a download back up
  instead of restarting it
- **Subscriptions**: subscribe to a channel or playlist from the download sheet, and its new uploads
  download on their own (Settings › Subscriptions). Check every hour up to once a week, on the days
  and at the time you pick; catch up on the latest few uploads when you subscribe, and retry the
  ones that failed on the next check
- **Clean links**: share-tracking bits (`?si=`, `utm_…`) are taken off the links you download, copy
  and share
- A download that wouldn't fit in the phone's free space stops with a clear message instead of
  leaving a half-written file
- **Block a site** so nothing is downloaded from it, and see one download's own log lines from its
  menu in the Library
- yt-dlp, gallery-dl and Instaloader update independently of the app itself — automatically by
  default, on a Stable or Bleeding Edge channel per engine (Settings › Updates and engines) — no need
  to wait for a new app release to pick up a site-extractor fix

</details>

<details>
<summary><b>🌐 Browser</b></summary>

- A built-in browser (Browse the web on Home) that finds the videos, audio and pictures on any page
  as it plays, with a Download button you can move out of the way. A stream offered in several
  qualities lists each one with its size
- Long-press a link, picture or video to download, open, copy or share it
- Tabs, a **private tab** (its own sign-ins and history, wiped when it closes), bookmarks, history,
  start-page shortcuts and address suggestions
- **Block ads**, from a block list downloaded on first use (off by default), with a per-site
  exception and a count of what was blocked on the page
- Your search engine (Google, DuckDuckGo, Brave, Bing or Startpage) or a start page, desktop sites
  by default (with adjustable desktop site zoom), popup and third-party-cookie blocking, clearing
  browsing data on exit, dark mode for websites and page text size (Settings › Browser)
- Sign in to a site here once and downloads use that login

</details>

<details>
<summary><b>🎵 Music</b></summary>

- Spotify track/album/playlist links — no API key or login needed. Scrapes Spotify's own public
  embed pages for real title/artist/album/cover art, matches the track on YouTube, and tags the
  downloaded audio with Spotify's metadata instead of whatever the matched video reports
- A song preview for Spotify/YouTube Music/SoundCloud links (and any link where you pick "Audio"
  quality): cover art, duration, and an editable title/artist pre-filled with upload clutter
  ("Official Video", "Lyrics", a channel's own auto-added "- Topic" suffix, ...) already stripped.
  An album/playlist link shows the album and every track with its own checkbox instead of
  downloading blind
- Real artist/album metadata is captured into the app's own library (not just embedded in the
  file) — Library has a dedicated Audio filter, and a track's card shows "Artist — Album" instead
  of just the source domain
- **Custom playlists**: create, reorder, play and shuffle your own playlists from the Library's
  Audio filter or Now Playing (including **Save current queue as playlist**), backed up with your
  Library
- A YouTube Music download's cover art is cropped square from its video thumbnail, not left 16:9
- Synced and word-timed lyrics saved inside each song as soon as it starts downloading, with
  automatic **YouTube music video lyrics alignment** for intro offsets and opt-in **Plain
  line-synced LRC** and **Align lyrics with SponsorBlock** toggles (Settings › Processing)
- YouTube playlists and albums download much faster: the next songs are prepared while one
  downloads (Settings › Downloads › Look ahead in playlists)
- Songs are saved to `Music/Comfort`, where music players find them
- Save songs as MP3, M4A, Opus or FLAC (or the site's original audio), with an option to level
  every song to the same loudness

</details>

<details>
<summary><b>▶️ Viewing and playing</b></summary>

- A built-in viewer for pictures and videos: swipe through the Library, hold an edge and drag down
  to lock playback speed, tap elapsed time for remaining time, see a photo's details, share, or open
  in another app. Animated GIFs play, and a pinch in closes a picture back into its card
- A full music player, with Auxio's playback engine and look: a queue (swipe right on a track to
  **Play Next**, left to remove), shuffle, Now Playing with synced lyrics, and a video with sound
  pauses the music, which plays on after. Controls on the lock screen, from headphones and
  Bluetooth, and a home-screen widget
- **Comics and manga**: chapters from manga sites are saved as one `.cbz`, and a built-in reader
  opens them — right to left, left to right or a vertical webtoon strip, with zoom (50% and up),
  live page scrubbing and its own settings (page scale, tap zones, margins, background, orientation,
  volume keys)
- A multi-item download's items in their own sheet, from the stack button on its card: open, play
  or delete any one of them
- Or open videos and music in your phone's own players instead

</details>

<details>
<summary><b>🎛️ Per-download options (the preview sheet)</b></summary>

- Video quality: Best / 4K / 1440p / 1080p / 720p / 480p / 360p / Lowest / Audio-only, showing the
  size of the quality you pick before you download
- Clip/section trimming — multi-segment, Set Start/Set End against the real video position
- MP4, MKV or **GIF** output (for videos up to 30 s, or trimmed to that); MP4 converts VP9/AV1-only
  videos to H.264 on the phone's hardware encoder. Photo and carousel posts can be saved as
  **Original**, **JPG**, **PNG**, **WebP** or a `.cbz` comic archive
- **Per-item settings**: select an individual item inside a multi-item post or playlist to give it
  its own quality, format or trim while still downloading everything together
- **Post-download automation rules**: automatically compress large videos above a chosen threshold
  (25–500 MB) to 1080p/720p/480p and convert downloaded still images to JPG/PNG/WebP while keeping
  animated GIFs/WebPs intact, with per-site overrides (Settings › Processing › Post-download
  automation)
- Audio language for videos with dubs (the original marked), and subtitles in your language and the
  original by default — per download, or as a default in Settings › Processing
- SponsorBlock (YouTube): mark sponsored segments as chapters, or cut them out
- Split a video with chapters into one file per chapter
- Save thumbnail, embed metadata/subtitles, write description/info.json sidecar files
- Extra command-line arguments — one set for both engines plus separate yt-dlp and gallery-dl sets,
  with a switch to turn them all off — saved command templates, and one filename format for every
  engine

</details>

<details>
<summary><b>🛡️ Sites & reliability</b></summary>

- Cookie import via an in-app login browser — logs in normally, then converts the session to a
  real Netscape `cookies.txt` automatically — with per-site management
- **Impersonate a browser** (`curl_cffi`, on by default on both 64-bit `arm64-v8a` and 32-bit
  `armeabi-v7a` phones): yt-dlp, gallery-dl and Instaloader send their requests with a real
  Chrome's TLS and HTTP/2, so TikTok, Reddit share links, Instagram and other sites that block
  scripts let them through (our standalone 32-bit Android wheels are also published at
  [curl-cffi-android-32bit](https://github.com/d-gibr1l/curl-cffi-android-32bit))
- Proxy support (HTTP or SOCKS) that every engine's requests go through, configurable network
  retries, and extractor arguments for site-specific throttling workarounds
- File names that fit: a long caption in Japanese, Arabic or emoji is shortened to what Android
  allows instead of failing the download
- Readable errors — each engine's own error for a failed download, and a blocked request's raw
  HTML/CSS blob never reaches the UI as-is

</details>

<details>
<summary><b>🎨 App</b></summary>

- Library with search, **custom collections**, **website filter** (grouping short links like
  `youtu.be` → YouTube, with numbered priority order), file-type sorting, favorites, fast scroller,
  and a pinch-to-resize grid / list view toggle — remembering your active filters, search, sort
  order and scroll position when you switch tabs and come back; swipe a card to remove it
- **Private downloads**: keep a download inside Comfort instead of the gallery, locked with your
  fingerprint/face, screen lock, or a separate **custom 4–8 digit PIN** (even on phones without a
  screen lock). Download straight into it, or move a download in and out (Move to private, Unhide)
  with its lyrics and subtitles
- Settings › Library & folders: whether Delete removes a download from your phone or only from the
  Library (it asks first, with Don't ask again), optional Deleted and Duplicates sections (hidden by
  default), clearing Deleted after 7 or 30 days, and where downloads are saved, optionally in a
  folder per site and per playlist or album (Videos/YouTube, say)
- A welcome screen on first launch, daily **app update notifications**, and layouts for landscape
  (the Library in two columns, the music player side by side)
- Swipe sideways between Home, Library and Settings, and between the Queue's tabs
- Optionally date downloads by when they were posted instead of when you downloaded them, so your
  gallery sorts them that way (Settings › Processing)
- **Backup & restore** of your settings, command templates, Library history, collections, playlists,
  subscriptions and logins — manually or on a **scheduled automatic backup** (Daily, Weekly, Every 2
  weeks or Monthly) with automatic cleanup of older backups
- If Comfort ever closes unexpectedly, it shows what went wrong the next time it opens, ready to copy
  or share in a bug report
- Material 3 Expressive design, with light/dark/system theme, several named color themes, dynamic
  color, and pure-black OLED (**Deep black**, on by default in dark mode)
- 16 languages — English, Spanish, Portuguese (Brazil), German, French, Italian, Russian, Turkish,
  Indonesian, Vietnamese, Hindi, Japanese, Chinese (Simplified), and right-to-left Arabic, Hebrew and
  Persian — picked in Settings › Look & feel › Language

</details>

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/framed/share_sheet.png" width="200" alt="Share sheet"><br>Configure or Instant</td>
    <td align="center"><img src="docs/screenshots/framed/picker.png" width="200" alt="Gallery picker"><br>Gallery picker</td>
    <td align="center"><img src="docs/screenshots/framed/preview_playlist.png" width="200" alt="Playlist preview"><br>Playlist</td>
    <td align="center"><img src="docs/screenshots/framed/library.png" width="200" alt="Library"><br>Library</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/framed/items_sheet.png" width="200" alt="A download's items"><br>A download's items</td>
    <td align="center"><img src="docs/screenshots/framed/comic_reader.png" width="200" alt="Comic reader"><br>Comic reader</td>
    <td align="center"><img src="docs/screenshots/framed/photo_viewer.png" width="200" alt="Photo viewer"><br>Photo viewer</td>
    <td align="center"><img src="docs/screenshots/framed/video_viewer.png" width="200" alt="Video viewer"><br>Video viewer</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/framed/now_playing.png" width="200" alt="Now playing with synced lyrics"><br>Now playing</td>
    <td align="center"><img src="docs/screenshots/framed/lyrics.png" width="200" alt="Full-screen word-by-word lyrics"><br>Lyrics</td>
    <td align="center"><img src="docs/screenshots/framed/appearance_light.png" width="200" alt="Look &amp; feel, light"><br>Look &amp; feel</td>
    <td align="center"><img src="docs/screenshots/framed/settings.png" width="200" alt="Settings"><br>Settings</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/framed/settings_downloads.png" width="200" alt="Download settings"><br>Downloads</td>
    <td align="center"><img src="docs/screenshots/framed/settings_processing.png" width="200" alt="Processing settings"><br>Processing</td>
    <td align="center"><img src="docs/screenshots/framed/settings_library.png" width="200" alt="Library and folders settings"><br>Library &amp; folders</td>
    <td align="center"><img src="docs/screenshots/framed/settings_advanced.png" width="200" alt="Advanced settings"><br>Advanced</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/framed/settings_backup.png" width="200" alt="Backup and restore settings"><br>Backup &amp; restore</td>
    <td align="center"><img src="docs/screenshots/framed/settings_subscriptions.png" width="200" alt="Subscriptions settings"><br>Subscriptions</td>
    <td align="center"><img src="docs/screenshots/framed/settings_about.png" width="200" alt="About"><br>About</td>
  </tr>
</table>

## Architecture

```mermaid
flowchart TD
    MainActivity["MainActivity · Material 3 Expressive"] --> MainScreen["MainScreen · Swipeable Tabs & Overlays"]
    ShareActivity["ShareActivity · Floating Share Sheet"] --> LinkRouter["LinkRouterViewModel<br/>Content Detection · Preview · Picker"]

    MainScreen --> Home["Home<br/>Paste · YouTube Search · Batch Import · Browser"]
    MainScreen --> Library["Library<br/>Grid/List · Collections · Private Vault · Storage"]
    MainScreen --> Queue["Download Queue<br/>Pause/Resume · Schedule · Subscriptions"]
    MainScreen --> Settings["Settings<br/>Profiles · Archives · Backups · Updaters"]

    Home --> LinkRouter
    Home --> WebBrowser["In-App Browser<br/>Media Sniffer · MSE Recorder · Cookies"]
    Library --> BuiltInPlayers["Built-in Media Experience<br/>Photo/Video Viewer · Music Player · Comic Reader"]
    MainScreen --> BuiltInPlayers

    LinkRouter --> Dispatcher["DownloadDispatcher + WorkManager<br/>Concurrency · Retries · Stall Watchdog"]
    Queue --> Dispatcher

    subgraph Runtime["Bundled Subprocess Runtime"]
        PyServer["Python 3.14 Fork Server (py_server.py)<br/>Preloaded Engines over Private Unix Socket"]
        Engines["yt-dlp · gallery-dl · Instaloader · Spotify"]
        Native["FFmpeg · aria2c · QuickJS · curl_cffi"]
        PyServer --> Engines
        Engines --> Native
    end

    Dispatcher --> PyServer
    Dispatcher --> BgBrowser["Background Browser Route<br/>Passive Signed-in Instagram Fallback"]

    subgraph Storage["Local Storage & Persistence"]
        Room["Room Database (gallerydl_database)<br/>Downloads · Saved Files · Subscriptions"]
        MediaOut["MediaStore / SAF Folders<br/>Gallery · Music/Comfort · Custom Trees"]
        Vault["Private Vault & App Data<br/>files/private · no_backup Cookies · Archives"]
    end

    Dispatcher --> Storage
    BuiltInPlayers --> Storage
    Library --> Storage
    Settings --> Storage
```

### How it works

gallery-dl, yt-dlp and Instaloader (plus a small Spotify wrapper that scrapes Spotify's public
embed pages, then delegates the actual audio download to yt-dlp) run in a real standalone Python
interpreter — a genuine OS process per download, not an embedded JNI interpreter — which is what
makes `curl_cffi` browser impersonation possible on Android at all. A small fork server keeps the
engines pre-loaded so each download starts without paying Python's import cost again. The wrappers
report back to Kotlin as structured JSON lines on stdout (title, size, progress, each saved file,
errors), next to the engines' own log output. A bundled `ffmpeg` build handles muxing,
exact trims, audio conversion (MP3/M4A/Opus/FLAC), volume levelling and MP4 conversion.

Room + WorkManager persist the download queue across process death; the UI is 100% Jetpack Compose
with Material 3 Expressive components, with split ART Startup & Baseline Profiles for faster cold
start and scrolling.

## Project Structure

```text
app/src/main/
├── assets/python_packages/     # Engine wrappers, py_server.py fork server, curl_cffi TLS patch, bundled .tar.zst engines
├── jniLibs/                    # Per-ABI native binaries (Python 3.14, FFmpeg, aria2c, QuickJS)
├── java/com/comfort/app/
│   ├── data/                   # Room entities/DAO/DB, DownloadDispatcher, PrivateVault/Moves, BackupRestore, CookieStore, SiteProfiles
│   ├── music/                  # Media3 MusicService, ExoPlayer queue, home-screen widget
│   │   └── lyrics/             # Synced & word-timed lyrics providers, LRC parser/writer, YouTube alignment
│   ├── theme/                  # Material 3 Expressive themes (Yin & Yang default), continuous shapes, sheet motion
│   ├── ui/
│   │   ├── comic/              # Built-in .cbz manga/comic reader (RTL, LTR, vertical webtoon)
│   │   ├── icons/              # Custom bundled Material Symbols vector icons
│   │   ├── main/               # Home, Library, Queue, Settings, Preview/Picker sheets, In-App Browser, Storage breakdown
│   │   ├── music/              # Morphing Mini Player <-> Now Playing sheet, CoverCarousel, lyrics UI
│   │   └── viewer/             # Built-in photo & video viewer, filmstrip, zoom, metadata stripping share
│   ├── util/                   # PythonRuntime, EngineUpdater, AppUpdater, MediaStoreHelper, MediaSniffer, BackgroundBrowserExtractor
│   ├── viewmodel/              # DownloadsViewModel, LinkRouterViewModel, UpdatesViewModel
│   └── worker/                 # DownloadWorker, engine runners, finalizer, subscriptions, auto-backup, notifications
└── res/                        # Adaptive icons, 16-locale strings, XML backup/FileProvider/network configs

baselineprofile/                # Macrobenchmark Startup & Baseline Profile generators
tools/                          # Wrapper tests, runtime zstd trimmer, curl_cffi cross-compile scripts
```

## Building

Package: `com.comfort.app` · minSdk 24 · targetSdk 36 · Jetpack Compose (Material 3 Expressive)

```bash
git clone https://github.com/d-gibr1l/ComfortDL.git
cd ComfortDL
./gradlew :app:assembleDebug
```

Requires the Android SDK (targetSdk 36) and a JDK 17 toolchain. Debug builds install straight from
`app/build/outputs/apk/debug/`.

Checks — the same ones CI runs on every push (`.github/workflows/build.yml`):

```bash
./gradlew :app:testDebugUnitTest     # unit tests
./gradlew :app:lintDebug             # Android Lint; any error fails (settings in app/lint.xml)
python tools/test_wrapper_resume.py  # resuming and conversion through yt_dlp_wrapper.py (needs yt-dlp and ffmpeg)
python tools/test_audio_phase.py     # audio-only format detection tests
```

The bundled Python runtime (`app/src/main/jniLibs/*/libpython.zip.so`, from ytdlnis-packages) is
trimmed and packed into one zstd stream by `tools/trim_runtime_zips.py` (needs `pip install
zstandard`), and `tools/build-curl-cffi.sh` cross-compiles and packs `cffi` + `curl_cffi` with
statically linked `libc++` for `arm64-v8a`, `armeabi-v7a` and `x86_64` (prebuilt 32-bit wheels are
also published at [curl-cffi-android-32bit](https://github.com/d-gibr1l/curl-cffi-android-32bit)).
Bump `RUNTIME_ZIP_VERSION` in `PythonRuntime.kt` after updating a runtime archive. The app still
unpacks a plain zip too.

Ships as per-ABI APKs for `arm64-v8a`, `armeabi-v7a` (kept for real 32-bit-only budget devices,
not just emulators) and `x86_64`, plus a universal APK with all three.

## Credits

- [gallery-dl](https://github.com/mikf/gallery-dl) (GPLv2), [yt-dlp](https://github.com/yt-dlp/yt-dlp)
  (Unlicense) and [Instaloader](https://github.com/instaloader/instaloader) (MIT) — the actual
  download engines this app wraps
- [YTDLnis](https://github.com/deniscerri/ytdlnis) / its
  [ytdlnis-packages](https://github.com/deniscerri/ytdlnis-packages) repo (GPLv3) — the
  subprocess-Python-on-Android architecture this app's own Python runtime is built on, and the
  actual prebuilt Python/QuickJS binaries bundled directly into this app
- [FFmpeg](https://ffmpeg.org) (LGPLv2.1+) 7.1, built for this app with
  [LAME](https://lame.sourceforge.io) (LGPLv2) for MP3 and [Opus](https://opus-codec.org) (BSD) —
  merging, converting, trimming and re-encoding (H.264 on the phone's own hardware encoder)
- [aria2](https://github.com/aria2/aria2) (GPLv2+) — multi-connection downloads
- [QuickJS](https://github.com/bellard/quickjs) (MIT) — JS-challenge solving for sites that require it
- [yt-dlp-ejs](https://github.com/yt-dlp/ejs) (Unlicense, with MIT/ISC parts) — the scripts yt-dlp
  runs in QuickJS to solve YouTube's challenges
- [curl_cffi](https://github.com/lexiforest/curl_cffi) (MIT) — browser impersonation for sites that
  block scripted requests
- [zstd-jni](https://github.com/luben/zstd-jni) (BSD-2-Clause) — unpacking the bundled Python
  runtime on first launch
- [KesTrel](https://github.com/littlefisheats/KesTrel) (MIT) — the built-in browser's toolbar, start
  page and download button layout
- [StevenBlack/hosts](https://github.com/StevenBlack/hosts) (MIT) — the browser's ad block list,
  downloaded when you turn Block ads on
- [Material Icons](https://github.com/google/material-design-icons) (Apache-2.0) — the icons the app
  uses, copied in from Compose's icon set
- [TachiyomiJ2K](https://github.com/Jays2Kings/tachiyomiJ2K) (Apache-2.0) — the Appearance
  screen's theme-picker layout (light/dark preview card rows) is ported from its own Settings UI
- [Auxio](https://github.com/OxygenCobalt/Auxio) (GPLv3) — the music player's playback engine
  and look
- [Photon Gallery](https://github.com/Bn5prS/Photon_Gallery) (GPLv3) — the built-in picture and
  video viewer
- [Mixify](https://github.com/MixifyTeam/Mixify) (GPLv3) — the word-by-word lyrics: their sources,
  model and the full lyrics view (its panel, sweep, word lift and glow, and clock) are ported from it
- [LRCLIB](https://lrclib.net), [lrc.red](https://lrc.red), BetterLyrics, LyricsPlus and BiniLyrics
  — synced and word-timed lyrics
- [@Vmratef](https://github.com/Vmratef) — Android 9 fixes, faster previews and saving music to the
  Music folder
- [@AMOXMorad](https://github.com/AMOXMorad) — YouTube music video lyrics alignment, synced lyrics
  cleanup, and faster Share and Configure flows

## License

GPLv3 — see [`LICENSE`](LICENSE). Required by the GPL-licensed components this app bundles
directly (gallery-dl, aria2, the ytdlnis-packages Python/QuickJS binaries, and the code ported
from Auxio and Photon Gallery) — bundling
GPL code into a distributed app means the combined work has to be GPL-compatible too, with source
available to anyone who gets the APK (this repo). The permissively-licensed pieces (yt-dlp,
Instaloader, QuickJS, yt-dlp-ejs, curl_cffi, zstd-jni, Material Icons, the ported TachiyomiJ2K and
KesTrel UI) are all GPL-compatible on their own terms; see
Credits above for each one's actual license.
