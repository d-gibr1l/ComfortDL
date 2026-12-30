# Changelog

What's changed in each version of Comfort, newest first. **Unreleased** is what's done since the last release and will be in the next one; at a release it becomes that version's notes (the GitHub release and the app's "What's new").

## Unreleased

### Added
- **Live progress indicator when moving items to/from Private:** moving downloads between the Library and Private now shows a non-blocking floating progress banner with live byte-accurate percentage and item count (`Moving to private (3/12)…` / `Unhiding (3/12)…`) translated across all 16 languages.
- **Visual storage breakdown in Library:** tap the **Database** icon at the top-left of the Library header to open a bottom sheet showing total space used with phone free space, an animated segmented bar across **Downloads**, **Private vault** (locked until you enter your password/PIN/biometrics so private size and count stay hidden), **Engines & runtime** (expandable per component showing active sizes and **Offloaded** badges for Python, `yt-dlp`, `gallery-dl`, `Instaloader`, browser impersonation, and `aria2`), and **Cache & temp** (tap the card to clear cache with a confirmation dialog), plus a per-website download breakdown (translated across all 16 languages).
- **Automatic on-phone storage offloading for disabled components:** turning off **Impersonate a browser** (`curl_cffi` + `cffi`, ~7 MB unpacked) or any download engine (`yt-dlp`, `gallery-dl`, `Instaloader`, up to ~20 MB unpacked) immediately frees its unpacked files on your phone (deferring if a download is running), and turning it back on restores it instantly offline from the app (plus fetches the latest engine update if auto-update is on). `aria2c`'s downloaded libraries are now swept after **3 days** off instead of 30 days, and turning `aria2c` on while offline keeps it enabled with a snackbar—then waits and installs `aria2c` (showing a snackbar) once internet connects before starting queued downloads.
- **Browser impersonation on 32-bit Android phones (`armeabi-v7a`):** cross-compiled `cffi 2.0.0` and `curl_cffi 0.17.1` (`libcurl-impersonate 2.4.2`) for 32-bit ARM so older/budget 32-bit devices now get real browser TLS & HTTP/2 impersonation across `yt-dlp`, `gallery-dl`, and `Instaloader`.

### Changed
- **Smooth continuous pill buttons across the app:** updated standard buttons, tonal buttons, outlined buttons, text buttons, and floating action buttons across 49 files to use Comfort's smooth continuous capsule shape (preserving segmented split buttons and round icon buttons).
- **Unified Clear cache popup style across all dialog boxes:** every dialog box in the app (**Delete from your phone?**, **Rename**, **Backup & restore**, **Compress video**, **Language picker**, **Browser login & shortcuts**, **Collections guide**, **Clear logs**, **Private warning**, and **Crash report**) now shares the same compact circular icon header, bold title, smooth open/close motion, grouped option cards, and full-width pill action buttons as the **Clear cache** confirmation dialog.
- **YouTube Music–style continuous morphing song sheet:** opening and closing the Music Player now morphs the Mini Player pill smoothly into the full Now Playing sheet (and back) on one continuous gesture—tapping, dragging up from the Mini Player, dragging down from Now Playing, pressing Back, or tapping the chevron all track linearly with the album cover, fade the Mini Player text/controls cleanly, reveal Now Playing controls in the final third, and glide the bottom navigation bar out and back.
- **Faster cold start on first install and launch:** switched WorkManager to on-demand initialization so it only starts when needed, deferred Coil's disk-cache size check until after launch, reported first-frame readiness once Home draws, enabled DEX layout optimization and R8 profile rule rewriting, split the Startup Profile from the full Baseline Profile, and added log-only debug `StrictMode` checks for accidental main-thread disk I/O.
- **Yin & Yang default theme colors:** switched the default light and dark color schemes from Expressive Purple to **Yang** (light) and **Yin** (dark monochrome) for new installs and anyone using the default theme.
- **Updated browser impersonation on 64-bit phones (`arm64-v8a`):** upgraded bundled `curl_cffi` from `0.15.1b2` to `0.17.1` (`libcurl-impersonate 2.4.2`) with statically linked C++, giving newer browser fingerprints while trimming ~2 MB unpacked (~0.2 MB APK) by dropping the separate `libc++_shared.so`.
- **Library remembers your place across tabs:** swiping or switching away from Library and back now keeps your active filters (Favorites, Deleted, Duplicates, Audio, Collections, website filters), search query, sort order, and scroll position in both Grid and List views—even while downloads are running (Private still auto-locks for privacy).
- **Unified, smoother sheet & popup motion across the app:** all bottom sheets and popups now share the same balanced drag-down and flick-down dismiss feel with 1:1 finger tracking, open with a subtle spring bounce across every theme, and glide down softly when pressing Back or tapping outside (including the Photo & Video info sheets, Music sheets, Share sheets, and Configure overlays).
- **Continuous squircle corners on all dialogs & Library Sort popup:** updated `Delete from your phone?`, every popup dialog, and the Library **Sort** menu to smooth continuous corners matching the app's bottom sheets.
- **Redesigned Music popups:** refreshed **Add songs** to playlist (header count, Select/Deselect all, search for longer lists, song cover thumbnails, circular check badges), **Default lyrics provider** (selectable cards with Word-by-word / By-line badges, descriptions, soft bottom fade, and a tonal **Cancel** button), and made the playlist **New / Rename** popup narrower.
- **Smoother fast swiping across Home, Library, Queue, and Settings:** fast consecutive swipes now ride on one continuous track instead of snapping mid-slide, so flicking quickly across multiple pages glides seamlessly with no jump, flash, or intermediate page hiccups (including Queue filter swipes).
- **Clearer "Open this link in the browser" button on Home:** when a link is pasted into the Home box, the browser button now lights up in the theme accent color with a border, an open-in-new icon, the site's domain underneath, and a filled **Open** badge on the right.

### Fixed
- **App-wide security & privacy hardening:**
  - **Private Vault protection:** require unlocking before setting a custom PIN or changing vault security toggles, hide locked vault item count/size on Private settings, keep PIN brute-force cooldowns immune to clock changes, block external `.cbz` intents from reading internal/private files, exclude private audio from MusicService resume and the home-screen widget, hide locked private items from duplicate checks and the Duplicates tab, keep private comic covers/caches/archives isolated and clear memory/share caches on lock, keep `FLAG_SECURE` on the PIN pad and Android 7–12 Recents, and hide raw error text on private failure notifications.
  - **Backup & Auto Backup safety:** disable Android Auto Backup / device transfer of private vault metadata and logs, skip restoring dangerous settings (extra commands, proxy, custom headers, SSL-bypass) or internal `file://`/`FileProvider` URIs from untrusted backups, and avoid exporting proxy credentials or custom headers unless logins are included.
  - **Download engines & local file safety:** harden `yt-dlp` and `gallery-dl` extra-command validation against `--alias`, unsafe postprocessors, filter `eval()` code execution, formatter escapes, and missing `--` URL terminators; restrict Python HTTP helpers strictly to `http://`/`https://` (no `file://`), sanitize `VideoCompressor` temp filenames, and block localhost/LAN/non-HTTP(S) links on external Share intents.
  - **In-app browser, logs & updaters:** attach `ComfortSniffer` only when enabled, block cross-origin cookies and local-network SSRF on sniffed URLs, strip cross-host redirect cookies in Coil and the Instagram background downloader, lock down `ComfortHit` and disable cache on private-tab previews, cap `MseRecorder` tracks/size, disable WebView file/content access and cleartext HTTP on Android 7–8, fix private-tab third-party cookie scope and `__Host-` cookie scoping, redact `downloads.log` and crash reports on write, narrow `FileProvider` cache paths, and verify updater hosts, PyPI wheel hashes/scope, and APK signing certificates.
- **Song sheet flick-down sensitivity:** flicking down on Now Playing (and flicking up on the Mini Player) now responds smoothly and reliably even on quick, short flicks.
- **Song sheet tap-to-open, Back-to-close, and shadow snap:** tapping the Mini Player to open Now Playing no longer drops the album cover off the bottom of the screen or hides the Mini Player for a frame, pressing Back to close no longer shifts the shrinking sheet too low over the bottom navigation bar, and the Mini Player shadow now fades smoothly into place as the bar settles.
- **Paused cover drag-down & Mini Player flicker:** dragging down Now Playing while music is paused now keeps the album cover smoothly at its paused size instead of growing back, and closing the song sheet no longer flickers the Mini Player on the final frame.
- **Storage sheet opening height jump:** preloading storage usage while Library is visible (and before opening the sheet) eliminates the brief loading flash and height jump right as the **Storage** bottom sheet slides up.
- **Pressing Back while swiping away from Home:** pressing the phone's Back button while dragging or settling a swipe from **Home** to **Library** (or another page) now glides cleanly back instead of quitting the app.
- **Music `⋮` sub-sheet interaction & flicker:** opening a sub-sheet (like **Song properties**) over the Music `⋮` sheet no longer allows options on the sheet underneath to be tapped, and dragging a sub-sheet down no longer flashes the sheet or Music viewer backdrop behind it.
- **Smooth Batch link import close with keyboard open:** tapping outside the Batch link import sheet while the keyboard is up now slides down smoothly alongside the keyboard instead of stuttering.
- **Configure sub-sheet backdrop drags:** dragging on the dimmed area behind **Extra commands** or **Filename templates** no longer pulls the outer Configure sheet underneath.
- **Instagram background browser downloader reliability:** fixed Audio-only downloads for Instagram videos, prevented cover thumbnails from saving instead of reels or carousels, fixed carousel slide trimming, mixed-carousel cache checks, multi-line captions and manual title renames, `/share/` and `/reels/audio/` link parsing, duplicate listing skips, temporary cookie file cleanup, background Service Worker cleanup, and config refresh ETags.

## 1.7.1 (2026-12-27)

### Added
- **How to use Collections guide:** opening **Collections** for the first time now shows a quick 4-step guide popup, with a **?** button in the header to reopen it anytime.
- **Filter Library by website:** tap the **Travel Explore** icon in the Library's top-right actions (and compact sticky bar) to filter downloads by one or more websites (grouping short links like `youtu.be` → **YouTube**, `twitter.com` / `fxtwitter.com` → **X**, and `instagr.am` → **Instagram**) with numbered priority order (**1**, **2**, **3**…, first selected stays `#1`), item counts, and quick search for large site lists.
- **Interactive 1:1 keyboard dragging & smooth keyboard gliding:** screens and bottom sheets now glide frame-by-frame with the keyboard, and dragging slowly down on a bottom sheet moves the keyboard and sheet together pixel-for-pixel (and slides them back up if you reverse direction before letting go).
- **Mute button on Trim video preview:** the Trim sheet's preview player now includes a mute/unmute toggle, follows your video sound setting, and uses temporary audio focus so it doesn't disrupt music from other apps.
- **Quick-scroll buttons & button polish in Batch link import:** added smooth-fading scroll-to-top and scroll-to-bottom buttons and styled **Paste or type more links**, **Select/Deselect all**, **Clear all**, and **Add links** as full buttons in the Batch link import sheet.
- **Custom Library collections & Music Player playlists:** organize videos, photos, comics, and audio into custom collections from the Library's **Collections** filter chip, any item's `⋮` menu, or multi-select mode; create, reorder, play, and shuffle custom playlists from Library's **Audio** filter or inside Now Playing's `⋮` menu (including **Save current queue as playlist**), with automatic inclusion in Backup & Restore.
- **Post-download automation rules:** configure automatic post-download actions in **Settings › Processing › Post-download automation** to auto-compress large videos above a chosen size threshold (25–500 MB) to 1080p/720p/480p (replacing the original or saving a copy), auto-convert downloaded still images to JPG/PNG/WebP while preserving animated GIFs/WebPs, and add per-site overrides.
- **Scheduled automatic backups:** turn on automatic backups in **Settings › Backup & restore** to export your settings, Library history, subscriptions, and optional logins on a schedule (Daily, Weekly, Every 2 weeks, or Monthly) to a chosen folder, keep the last 3/5/10 or all backups with automatic cleanup of older auto-backups, and trigger an immediate **Back up now** export anytime.
- **Download archive management:** import an existing desktop `yt-dlp` (`archive.txt`) or `gallery-dl` (`archive.sqlite3` / `.txt`) archive in **Settings › Downloads › Download archive**, inspect saved IDs grouped by site with search, remove individual entries or clear a site to redownload, export back to `.txt`, and automatically skip archived items on future downloads.
- **Per-site download rules:** save automatic defaults per site (video quality, video container, audio format, image format, Private vault, SponsorBlock, and filename format) in **Settings › Downloads › Per-site download rules**, with edge-to-edge option chips and a Save bar pinned above the keyboard.
- **Batch link import from `.txt` files & multi-line lists:** tap the file icon in the Home link box—or paste multiple links—to open a review sheet where you can select links, spot ones already downloaded, choose shared quality/format/Private options, pick an optional **Start at…** schedule on the Download split button, and queue them all at once (translated across all 15 languages).
- **YouTube music video lyrics alignment & plain LRC options:** synced lyrics downloaded for YouTube music videos now automatically align to match intro offsets using original-language YouTube captions, with opt-in **Plain line-synced LRC** (strips inline word timestamps and duet markers for external music players while keeping word-by-word sync in Comfort by default) and **Align lyrics with SponsorBlock** toggles in **Settings › Processing**.
- **Date and time on errored downloads:** errored Queue cards and their **Error details** sheet now show when a download failed (time only for today, **Yesterday** with the time for yesterday, and date + time for older errors).
- **Toggle remaining time in the video player:** tap the elapsed timestamp on the left side of the video seekbar to switch between elapsed time and remaining time.
- **Exact alarms & automatic schedule recovery:** scheduled downloads now use Doze-exempt exact alarms (with a Settings prompt if permission isn't granted), hold a brief wake lock while triggering, honor an early-wake grace window, and run an active-only 15-minute watchdog to recover any missed schedules.
- **Richer haptic feedback across the app:** added crisp, tactile feedback to the CBZ viewer (page scrubber, reader settings, and distinct snap/break-free/boundary ticks on the 100% zoom detent), photo & video viewer (2× speed hold/unlock, double-tap skip, pinch/swipe-down dismiss, swipe-up info, zoom bounds, seekbar, play/pause, mute, and favorite toggle), Home (download, save, and paste), Library (grid pinch-to-resize, filters, sort, scroll-to-top, and selection bar), Queue (tabs, card actions, and bulk actions), in-app browser (movable FAB pickup/edge snap, media detected, and tab close), Music Player (play/pause, repeat-off, seekbar, and stop), and Settings / Private PIN unlock.

### Changed
- **Compress video hidden in Library by default:** the **Compress video** option is now hidden from Library card `⋮` menus for everyone by default, with a new **Compress video in Library** switch in **Settings › Library › Players** to turn it back on anytime.
- **Unified near-black dark bottom sheets:** all dark-mode bottom sheets across the app now share the same `#0A0A0A` surface color as the photo and video viewer info sheets.
- **Cleaner Library toolbar defaults:** the **Deleted** and **Duplicates** chips are now hidden by default and can be turned back on anytime in **Settings › Library › Deleted and duplicates** (with **Duplicates** placed at the far right when enabled).
- **Auto-closing empty search bars:** dismissing the keyboard without typing anything now automatically closes the expandable search bars in **Library** and **Settings**.
- **Instant nav bar highlight on Back:** returning to a previous tab with the phone's Back button now moves the navigation bar highlight immediately with no delay.
- **Home Recently downloaded matches Library order:** Home's **Recently downloaded** strip (and swiping through it in the viewer) now sorts by finish time instead of queue-added time, matching the Library's newest-first order.
- **Unified continuous 50 dp top corners & drag resilience on all bottom sheets:** every bottom sheet across the app now uses smooth 50 dp continuous top corners and the same drag-to-dismiss resilience as the Music Player `⋮` popup (short drags and fast flicks spring back instead of dismissing accidentally, including after a sheet grows taller).
- **Subtle nudge cover switching on all phones:** enabled the Now Playing subtle horizontal nudge and crossfade cover transition on all devices instead of limiting it to phones with amplitude haptics.
- **Fast consecutive main-page swiping & instant Queue chip highlight:** you can now flick quickly across Home, Library, Queue, and Settings without waiting for each slide to settle, and Queue filter chip highlights and chip-row scrolling move the instant you release a swipe.
- **Library-style two-phase exit animation on Queue pages:** single and batch Queue card removals (Delete, Pause, Cancel, Resume, Retry, Schedule, Pause All, Resume All, and Retry All) now start on frame 0—fading out cleanly in place first, then smoothly gliding remaining cards up into the gap.
- **Faster cold startup & smoother scrolling via ART Baseline Profile:** release APKs now bundle a precompiled ART Baseline Profile and Startup Profile covering cold start to Home, Library Grid/List scrolling, Queue, Settings, and Music Player playback (cutting cold-start median by 18.2% and P95/P99 frame overruns by ~50% on Android 17).
- **Smoother page & media viewer swiping:** softened the settling spring when swiping between main pages and between photos/videos, deferred video player handoff until the swipe settles so swiping across videos stays smooth, and kept the video progress bar in place across video swipes instead of sliding up on each video.
- **Word-by-word lyrics wave on long and hyphenated words:** extended the left-to-right held-note letter rise and glow to longer words (up to 24 characters) and hyphenated words, with balanced stagger and less fade-out across the word.
- **Smooth catch-up animations when returning to the app:** active download progress bars and percentages (on Home, Queue, and live batch sheets), app update progress bars and rings, video compression progress, and Music Player cover thumbnails, titles, blurred backdrop, and play/pause cover scale now hold briefly and smoothly glide or transition into their live state on return instead of snapping off-screen; remaining background UI timers, playing-bar animations, and shifted-subtitle sync also pause cleanly while the app is stopped.
- **App-wide smoothness & lower battery usage:** cut per-frame recompositions and background polling across the Music Player, Mini Player, synced lyrics, Queue, Library, Home, Video Trim, and Fast Scroller; stopped off-screen videos from creating background players; pooled `.cbz` comic archive handles; and skipped home-screen widget cover decoding when no widget is placed.
- **Faster downloads, startup, database & backups:** indexed duplicate URL checks in the database, batched MediaStore and playlist lookups, streamed Backup & Restore archives instead of loading whole backups into memory, moved startup/settings/updater disk checks off the main thread, and sped up the Python download wrappers and background worker.
- **Lighter in-app browser, volume levelling & lyrics:** throttled in-app browser media sniffing and history/bookmark saves, cut volume-levelling audio DSP overhead while keeping sample-accurate peak limiting, staggered lyrics mirror requests after the last working host, and bounded in-memory song and lyrics caches.
- **Faster Share and Configure flows:** YouTube and Spotify links now open straight into the Configure preview sheet (with full error fallback and timeout handling), cold-start jobs finish before booting the background Python server to avoid CPU contention, Spotify track metadata loads in parallel with a 2-minute cache and background YouTube match prefetch, and `yt-dlp` preview caches save compact JSON.
- **Round Library scroll-to-top button:** changed the Library page's scroll-to-top floating action button to a circular black button with a white icon.
- **Smooth pinch-to-zoom in Library grid:** pinching in or out on the Library grid now continuously cross-morphs tiles from the top-left with a stationary pinned header, spaced zoom steps that visibly change tile density on every step, and deferred thumbnail reloads so zooming stays fluid.
- **External links open directly in their app or browser:** tapping a link inside Comfort now opens straight in its installed app or default browser without routing back into Comfort or showing a chooser popup.
- **Background music resumes after closing videos:** playing a video in Comfort's viewer now requests temporary audio focus so any music playing from another app automatically resumes when you close the viewer.
- **Extended Queue fast scroller reach:** the Queue fast scroller now reaches further down whenever the bottom navigation bar or floating action button isn't shown.
- **Smoother app launch transition:** Comfort now waits for the splash fade-out to finish before pre-warming Library and other screens in the background.
- **Deep black dark mode on by default:** **Deep black** in **Settings › Appearance** is now enabled by default (and turns on automatically once for existing installs, while still letting you turn it off anytime).
- **CBZ viewer zoom resistance at normal size:** pinching back to 100% from zoomed-in or zoomed-out now snaps to normal size with a subtle vibration and brief resistance before continuing past it, so it's easy to land cleanly on 100% without overshooting.
- **Movable Extract cookies button:** the **Extract cookies** button in the in-app browser can now be dragged and snapped to the left or right edge just like the regular browser floating button.

### Fixed
- **Save creates a typed collection directly:** in **Add to collection**, typing a new collection name and tapping **Save** without tapping **+** first now creates that collection and saves the selected item(s) instead of dismissing without saving.
- **Move restored downloads to Private & immediate Private chip:** moving downloads from backups or earlier installs into Private now shows Android's delete-confirmation dialog (copying safely into Private first and cleaning up if denied) instead of failing, and fixed a deleted-files scan race so the **Private** chip appears immediately after moving your first item.
- **Muted & paused videos no longer affect other apps' music:** muted videos (and the shifted-subtitles helper) now disable their audio track before playback starts so they never open an audio stream or hiccup music from other apps, and pausing or finishing an unmuted video releases audio focus right away so your music resumes.
- **Opening items from Home no longer scrolls Library:** viewing and closing an item from Home's **Recently downloaded** strip no longer scrolls the Library behind it.
- **Restored comics banner dismisses right away:** granting Comics folder access in Library now hides the **Show your restored comics** banner immediately instead of staying visible until the app restarts.
- **Music `⋮` sheet close jump & playlist cover flash:** fixed the Music Player `⋮` sheet jumping back up for a split second before sliding down when dragged to close, and stopped playlist tracks from briefly flashing the playlist's Library thumbnail before each song's own cover decodes.
- **Restored `.cbz` comics & duplicate `.cbz` naming:** added a one-tap **Show your restored comics** folder prompt in Library after restoring a backup into a fresh install to relink locked-out `.cbz` files and regenerate their cover thumbnails; also pre-deduplicated `.cbz` filenames (`name (1).cbz` instead of Android's `name.cbz (2)`) and recognized existing `*.cbz (N)` files and comic covers so tapping a `.cbz` always opens the comic reader.
- **Music player seekbar glide & media viewer info sheet swipe:** restored the smooth seekbar catch-up glide when returning to the app, and fixed swiping left/right to the next photo or video while the info sheet is open so the next item's sheet stays already opened instead of jumping up.
- **Clipped buttons in Preview unavailable sheet:** fixed action buttons getting clipped in the Share screen's preview-unavailable error sheet.
- **Synced lyrics `[offset:]` headers & metadata cleanup:** LRC `[offset:]` headers are now applied to both line and word timestamps before saving, and known LRC metadata headers are stripped cleanly without removing plain-lyrics section labels like `[Chorus: Artist]`.
- **Library header & background during predictive back:** kept the Library page and header solidly backed across all predictive-back transitions (from Queue, In-App Browser, Settings, cancelled swipes, and overlapping tab swipes) so the header never becomes see-through or flashes against the dimmed backdrop.
- **Accurate scheduled start times & schedule settings:** fixed scheduled items displaying one minute early (e.g., 1:00 AM showing as 12:59 AM) on Queue cards and in the **Starts at…** toast, fixed DST spring-forward phantom wakes, respected 24-hour and locale formatting on the Start/End buttons in **Settings › Downloads › Schedule**, kept **Use alarm for scheduling** accessible when the time window is off (for per-download **Start at…** times), and refreshed scheduled cards right away when window settings change.
- **Scheduled download reliability & foreground-service crash:** fixed a crash when scheduled download windows opened at the top of the hour (`ForegroundServiceDidNotStartInTimeException`) by updating WorkManager to `2.11.2`, re-checking running jobs under the download lock before rescheduling, skipping foreground promotion for already-stopped downloads, and protecting foreground notification cleanup; also stopped empty-queue wake alarms and duplicate early-wake re-arms, limited alarm and watchdog wakes to due scheduled items only, honored the early-wake grace window in `PacingGate`, fixed random start times wrapping outside the window or waking after the window closed, released the foreground service if Wi-Fi stays down past window close, hardened clock/timezone changes and backup restore alarm syncing, and locked bulk **Start at…** updates.
- **Library fast scroller & scroll-to-top button:** grabbing the list to scroll back down right after tapping the scroll-to-top button now brings the fast scroller back immediately and keeps the button responsive while cards are still moving.
- **Queue & Error details copy confirmation:** copying a link from a scheduled or queue card (or copying error text from **Error details**) now always shows a confirmation snackbar and safely handles clipboard errors.
- **Zooming & panning in the photo and video viewer:** double-tapping empty black bars no longer zooms in, and panning while zoomed is now clamped to the media bounds so black bars can't fill the screen.
- **Tighter, cleaner tap highlights across the app:** clipped ripple highlights to match their actual shapes on scheduled card time blocks, Library list rows, Home tips bar, About credit chips, Subscriptions schedule chips, EXIF details rows/buttons, and LogViewer error rows.
- **Background reliability & edge-case fixes:** repeat shares now reset the Share screen cleanly, Instagram background-browser carousels honor cancellation and video headers (and record proper extractor metadata), comic downloads flush already-held pages on unexpected errors, cancelled downloads no longer delete buffered files or miscount saved items, `ffmpeg` remuxes reliably honor their 60-second timeout, and engine updates clean up temporary files safely.
- **Engine updates on 32-bit builds running on 64-bit phones:** fixed `yt-dlp`, `gallery-dl`, and `Instaloader` updates failing the pre-install syntax check on 32-bit (`armeabi-v7a`) installs running on 64-bit devices by launching Python directly instead of through `/system/bin/nice`, and included the actual error detail if a syntax check ever fails.
- **Rapid swipes on full-slide music player covers:** fixed fast consecutive swipes on phones without proper haptics briefly looking like a small nudge instead of sliding smoothly all the way to the next or previous cover.

Thanks to **@AMOXMorad** for the YouTube music video lyrics alignment, synced lyrics cleanup, and faster Share and Configure flows.

## 1.7.0 (2026-12-21)

### Added
- **Instagram background browser downloader:** Instagram posts, reels, and carousels can now load passively through a background browser session using your signed-in cookies, with remote extractor config updates in **Settings › Updates & engines**.
- **Custom Private PIN lock:** set a separate 4–8 digit PIN (with a built-in circular number pad) in **Settings › Library & folders › Private** to lock Private downloads independently from your phone's screen lock — also works on phones with no screen lock set.
- **Lock video playback speed by dragging down:** press and hold the left or right edge of the video player and drag downward to lock the hold playback speed (with haptic feedback and a tappable locked speed pill to unlock).
- **App update notifications:** Comfort now checks for new app releases once a day in the background and posts a high-priority notification on its own **App update** channel when an update is available (tapping it opens the update dialog directly), up to 6 weekly reminders per version.
- **Zoom out in the CBZ viewer:** pinch out down to 50% in all reading modes (narrowing only the left and right sides in Vertical mode so the strip stays full-height, and staying zoomed out across page turns in paged modes), with subtle vibration when crossing into zoom-out or double-tapping back to normal size.
- **Vertical comic viewer Start & End cards:** vertical (webtoon) reading mode now includes compact **Starting** and **Ending** cards with rubber-band bounce overscroll (excluded from the page count, tappable to toggle controls, and included in pinch-to-zoom).
- **Upgraded multiple-photo configure sheet:** added quick **Copy link** and **Save for later** buttons, **Photos** / **Videos** quick-select chips (tap again to undo), a collapsible **Options** drawer with **Private**, **Incognito**, **Save as** (**Original**, **JPG**, **PNG**, **WebP**, or **CBZ** comic archive), **Filename Templates**, and **Add extra commands** over a soft translucent fade, plus a one-tap button on mixed photo+video posts to flip between the photo grid and video configure sheets without reloading.
- **File type sorting & Select all in Library:** added **File type** to the Library sort menu with tap-to-order **Photos**, **Videos**, and **Audio** priority chips (1 → 2 → 3), a **Select all / Deselect all** toggle in multi-select mode (clearing all stays in multi-select), and a **CBZ** badge on comic archive cards in both grid and list views.
- **Swipe right in the music queue to Play Next:** swiping right on a queue card moves the track to play right after the current song (swiping left still removes it), with animated card removal and faster, more responsive swipe gestures.
- **Fast scroller on Library and Queue:** scrolling a long list in Library (Grid, List, or Duplicates) or any Queue tab now slides in a draggable right-edge handle below the header. Dragging shows a floating label bubble matching the active sort on Library (smart dates, first letter, or file size) or item position on Queue, with subtle haptics and right-edge back-gesture exclusion while visible.
- **Desktop site size:** a slider in Settings › Browser › Display sets how big pages show in the browser's Desktop site mode, from 70% to 150%. 100% is the size it had. It applies to the open page straight away.
- **Save a short video as a GIF:** in Configure, the format button offers GIF for a video up to 30 seconds long, or trimmed to that. You get a silent, looping GIF, 480 pixels wide, in Pictures, instead of the video. A post with several short videos gives a GIF of each.
- **Settings for one item of a post or playlist:** in Configure, select just that item and change its format, quality, trim or anything else. It keeps them when you select the others again, and a label on its row shows what's different (tap × to undo). It all still downloads as one. Changes made with several items selected leave it alone.

### Changed
- **Library FAB on bottom-left & auto-scroll to active item:** moved the Library scroll-to-top button to the bottom-left so the right-edge fast scroller extends further down, and Library now auto-scrolls behind the viewer so swiping to an off-screen item lands it at the bottom of the viewport.
- **Adaptive Now Playing cover transition:** phones with proper haptics use the subtle nudge + crossfade when switching songs, while phones without proper haptics (or with touch feedback turned off) use the classic full-slide cover transition.
- **Weekly app update reminder:** if you tap **Later** on the **App update available** popup, Comfort now reminds you again once a week (up to 6 reminders per version) until you update, or right away when a newer version is released.
- **Comic viewer back pill highlight:** pressing the top back pill in the comic viewer now lights up with a brighter fill, border, and white ripple.
- **Subtle nudge & crossfade on Now Playing cover:** both normal drags and fast flicks (as well as Next/Previous taps) now gently nudge the album cover sideways and blend smoothly into the next cover instead of sliding all the way across the screen, with zero flicker or black flash even on songs with lyrics.
- **Play through your whole library from Home:** tapping any song, photo, or video in Home's **Recently downloaded** strip now plays or pages through all of your downloads instead of stopping after those 10 items.
- **Faster first move to the Library:** Library now pre-warms right after Home opens (ahead of Queue and Settings), starts measuring grid tile sizes in the background on startup, pauses background tab/player pre-warms while you're scrolling or switching tabs, and delays its deleted-file scan until after the opening transition.
- **Direct Queue tab transitions:** resuming paused downloads, retrying failed ones, tapping **Resume All**, or tapping **Start now** now sends cards straight to **Running** when a slot is free instead of briefly hopping through **In Queue** first; using **Start at…** on a running download moves it straight to **Scheduled** without flashing in **Paused**.
- **Comic viewer polish & zoomed momentum:** redesigned the comic viewer top bar into a single full-clickable capsule back pill, made vertical **Starting** and **Ending** cards pure black with taller centered labels and matching pure-black overscroll, and added smooth horizontal and vertical fling momentum when panning while zoomed in.
- **Sharper comic viewer & enter/exit animations:** comic pages now render at crisp full screen width (without squashing tall vertical strips) and upgrade seamlessly to full original resolution when you zoom in; opening and closing `.cbz` comics now plays smooth fade/scale and predictive back animations.
- **Instagram background browser moved to Updates & engines:** the Instagram background browser routing toggle and config updater now live alongside yt-dlp, gallery-dl, and Instaloader on the Updates & engines page.
- **Live scrubbing in the comic viewer:** dragging the bottom progress slider now moves the comic pages live in both vertical and paged reading modes instead of waiting until you lift your finger.
- **Smoother music playback, cover transitions, and queue dragging:** switching tracks from the Library while music is already playing starts right away instead of waiting for the full playlist to rebuild; swiping between songs transitions covers smoothly without clipping shadows; and dragging tracks in the music queue now auto-scrolls smoothly near the top/bottom edges with subtle shading feedback instead of cards jumping when dropping the active track.
- **Library sort menu stays open & compact video sheets:** tapping an option in the Library sort menu keeps it open while you adjust your sort (and closing it no longer triggers accidental press highlights on cards), and short multiple-video configure sheets now wrap snugly instead of opening full height.
- **Animated mini thumbnails in the photo viewer:** swiping into a multi-photo post or opening one from the Library now lifts the mini thumbnail strip smoothly up from behind the toolbar with a subtle bounce. When you swipe past the first or last photo of a post, the strip slides away smoothly with your finger (and glides back if you cancel). Swiping past videos in the viewer is also smoother because old video decoders now finish shutting down in the background instead of pausing the screen.
- **More responsive navigation bar touch area:** only the lower half of the bottom fade (from the middle of the floating nav pill down to the bottom edge) blocks stray touches now, so cards and scrolling work cleanly beside the upper half of the pill, above it, and beside the mini player. Tapping empty white space inside the nav pill itself also opens the closest tab instead of dropping the tap.
- **Smoother music player open on the first song:** tapping your first song from Library or Home now lifts and grows its cover straight out of its card/tile into Now Playing while the blurred backdrop fades in and the controls gently rise into place (cutting cleanly around the floating nav pill when tucked behind it). Multi-song album and playlist downloads also open immediately at the tap instead of waiting for every track's tags to scan, and lyrics load after the opening transition settles so the cover stays steady.
- **Faster, smoother scroll-to-top in the Library:** Grid view now uses the justified grid's real row heights to glide smoothly to the top at the same pace as List view (pre-warming thumbnails and resolving cached tiles on frame 0 so tiles no longer flash black while scrolling up), and List view keeps its fast speed with a softer deceleration into the top.
- **Smaller app download and phone storage:** bundled download engines are now packed more tightly (~1.7 MB smaller APK), unused site modules are no longer precompiled on the phone (~16 MB saved on disk), and old cached YouTube challenge scripts are cleaned up automatically instead of piling up over time.
- **Faster Twitter/X and direct-video downloads:** when a site offers a video as one direct file at the quality you picked, Comfort now downloads that single file instead of fetching separate split video and audio streams and joining them afterwards (in a test, an X video went from 22 s to 11.5 s). Sites like YouTube that split their higher qualities into separate streams still fetch and join them as before.
- **Settings search finds more:** each setting is also found by the other words people use for it (for example "mp3", "amoled", "vpn", "wifi", "captions" or "aria2"). Words of a search can be in any order ("black dark"). Those other words are in every language the app speaks, such as "untertitel" in German, "sous-titres" in French or "字幕" in Japanese. English words find settings in every language. Settings that search couldn't find before are found now, among them Quality, Output format (MKV or MP4), Audio language, Subtitle languages, Random start times, Auto-update and Swipe between pages.
- **Settings search scrolls smoothly:** tapping a result glides once to the setting and eases to a stop with it in the middle of the screen. Before, it jumped a screen at a time, stopping after each jump.
- **Redownload from Home:** a link in Home's box that was downloaded before turns the Download button red, saying "Redownload?". Tapping it downloads the link again, where before it only said it was already downloaded.
- **Faster Spotify downloads:** about 8 seconds quicker a song (32 s to 23 s in a test). Lyrics are looked up while the song downloads instead of after it is saved, Spotify's cover is fetched alongside the download instead of after it, and the matched YouTube video's thumbnail is no longer downloaded only to be replaced by Spotify's cover.
- **Every sheet opens with the same bounce:** the viewer's details (ⓘ) sheets, the share screen's sheets, the download sheet's Commands, Trim and Templates panels and the music player's sheets now come up with the small bounce the app's other sheets have, instead of a plain slide.
- **Back closes popups faster:** the share screen's sheets ("Download this how?" and the others) and the download sheet's Commands, Trim and Templates panels now close in 200 ms instead of 280–300 ms, speeding up as they go instead of slowing down at the end. On Android 13 and later, a share sheet follows your back gesture down before it closes. The music player's sheets no longer slow down at the end when closed with Back. In the viewer, the video and picture details sheets now slide away on Back as the other sheets do, following the gesture, instead of vanishing at once.
- **Running downloads keep their order:** when one finishes, the ones below it move up and the next download to start joins at the bottom, instead of taking the finished one's place.
- **Start at… for a selection:** select downloads in the Queue (running, waiting, scheduled or paused) and give them all one start time with the clock button, or take their times off.
- **Downloads selected in In Queue wait** until you're done with them: none of them starts while selected, and the next unselected one starts instead. Leaving the app lets them start again.
- **A list's size in the Queue:** a YouTube playlist or channel's videos now show "10 MB of 30 MB" while they download, as Instagram posts do. Configure looks up the size of each ticked video (up to 20) at the quality you picked. When the total can't be known, the card shows how much has come so far, such as "1 of 2 · 12.4 MB".
- **Swiping back in the viewer** looks like pinching to close: the background and controls fade, and the photo or video shrinks in the middle of the screen, then goes into its thumbnail when you let go.
- **A Queue card's link** is only as wide as the link, not the whole card, when you press it.
- **Desktop site in the browser** shows pages bigger and easier to read: laid out narrower (still the desktop layout), with small text enlarged, and at full size with the phone sideways.
- **Shorter waits between a playlist's videos:** Shorts skip the SponsorBlock check, since they never have sponsor segments, and once YouTube refuses subtitles with "too many requests", the rest of the download stops asking. Meanwhile the card says "Preparing next video…" instead of sitting on the last video's full bar. In a test, the gap went from about 5.5 seconds to 2.
- **A download's size in the Queue** shows "1.9 MB of N/A" while its total isn't known yet, and the total is never smaller than what has come: a song converted after downloading said "2.9 MB of 1.9 MB".
- **Songs save sooner:** their details and lyrics are looked up while they download instead of after, also for a link shared straight in, and a song the catalogues don't know isn't searched for twice. A shared SoundCloud song was saved 3 seconds after its download, not 18.

### Fixed
- **Stronger Private downloads privacy & lock protection:** opening a completed private download from its notification now requires unlocking Private first, auto-locking immediately closes any open private viewer/comic or private song playback, Backup & Restore and Android Auto Backup exclude private history and PIN preferences, private download logs stay off disk, and repeated wrong custom PIN guesses trigger an escalating cooldown.
- **CBZ comics skipped in photo/video viewer:** swiping past a photo or video in the viewer no longer opens `.cbz` comic archives inline.
- **Smoother back swipes & video info sheet gestures:** dragging on the video while the info sheet is open no longer dismisses the player, a rapid second back swipe after closing the video info sheet no longer races with sheet teardown, and double back-swiping in Settings subpages now goes back two screens cleanly.
- **Full social video captions saved when Trim filenames is off:** Instagram, X/Twitter, TikTok, and background-browser video downloads now prefer the full post caption instead of truncated or placeholder titles, keep full captions in Comfort's Library without cutting off at 200 characters, and decode HTML entities like `&amp;` cleanly.
- **Animated GIFs play again in the viewer:** GIFs and animated WebP images now animate right away at normal viewing size instead of staying frozen on frame 1 until zoomed in.
- **CBZ vertical reading position stays put on reopen:** the comic viewer now reads page dimensions upfront and saves your exact vertical scroll offset, so reopening a comic returns right where you left off instead of jumping back to the start.
- **Reddit share confirmation popup shows reliably:** sharing an unseen Reddit link no longer pauses on a network lookup before queueing, so the confirmation popup appears immediately while duplicate checks still run in the background.
- **Comic viewer status & navigation bar contrast:** status bar and navigation bar icons now automatically switch to white on Black/Gray backgrounds and dark on White, and restore cleanly when leaving the viewer.
- **Home Paste button always uses your latest copied link:** tapping the Paste button on Home now reads your live clipboard instead of pasting an older cached link, and the button label refreshes whenever Home comes back into focus.
- **More accurate, steady download progress bars:** multi-video lists with a known total no longer reset to 0% after every video, Instagram carousels no longer jump backward when slide sizes finish loading or when parallel slides complete, separate video + audio streams keep finished stream progress while merging, and moving saved files into the gallery no longer spikes or dips the bar.
- **Accurate item counts on multi-item downloads:** paused/cancelled Instagram carousels roll back unsaved out-of-order counts and skip already-downloaded slides on resume, failed saves and duplicate or fake-page files update the saved count in the database, higher engine totals replace smaller initial guesses, 200+ item photo picker galleries no longer cap the total at 200, and leftover video thumbnails aren't swept in as extra items.
- **Smoother, more accurate download progress & speed:** progress bars glide continuously with 250 ms updates and zero `aria2c` RAM-cache stalls, speed uses a smooth 2-second rolling window synced with progress ticks (without flashing to 0 on brief micro-pauses, while still dropping straight to `0` when network traffic stops), concurrent downloads split speed fairly, unrelated in-app browsing no longer inflates idle or slow downloads, resumed downloads no longer borrow speed before new bytes arrive, and the Home active download card displays `KB/s` below `1 MB/s`.
- **Comic viewer single-swipe back & Library fast scroller fade:** swiping back in the comic viewer now returns directly to the Library in one swipe instead of requiring two swipes, and tapping Library's scroll-to-top button now fades the fast scroller out smoothly in place.
- **Library fast scroller touch area:** the hidden fast-scroller edge no longer blocks tapping card ⋮ buttons or scrolling near the right edge of the Library.
- **Music player switch glitches:** fixed a brief cover flicker when switching between songs with lyrics and fixed the progress bar jumping to the end right before a newly swiped track starts.
- **Library header disappearing after scrolling back up:** scrolling down and flinging or pulling back up in the Library (in Grid or List view, or using the scroll-to-top button) could hide the main "Library" header while the compact bar was still off-screen, or recreate the List header mid-scroll. The main header now stays visible unless the compact bar has fully slid into place, Grid flings finish revealing the compact bar, the List scroll-to-top button holds its guard until the scroll finishes, and the List header reuses its single view from the pool instead of recreating it.
- **Desktop site mode describes itself consistently:** sites were told desktop Chrome on Windows, but the browser's other details (the headers and what a page's scripts can ask) still said an Android phone. They now say Windows desktop Chrome too. Instagram's background browser also does this.
- **Settings search in Browser:** opening Search engine, Start page, Floating button or Text size from search scrolled to the end of the page and flashed nothing. It now scrolls to the setting and flashes it.
- **Reddit share links caught as duplicates:** a share link the app hadn't opened before is looked up when it's downloaded, so a post you already have is caught however it was shared. Home's "Redownload?" button looks it up too, turning red a moment later.
- Instagram downloads done in the background browser can no longer save the wrong video: a "/reels/" link now loads the reel's own page instead of the Reels feed (which loads the next reels too), only the post's own video and its own sound are taken from what the page plays, a carousel whose details couldn't be read is left to the other engines instead of saving one of its videos, and a browser tab left playing another post is ignored.
- Closing a carousel's picture of a different shape from its Library tile's (a wide one in a carousel that starts with a tall one) no longer squeezes it into a strip with the tile's picture stretched over it: it shrinks into the tile cropped to fit, crossfading into the tile's picture.
- A carousel of pictures no longer says "Preparing next video…" from its first picture until it finishes; that note now shows only between the videos of a list.
- **Every video follows your video format:** with MKV chosen, a video a site offers as one ready-made file (a Twitch clip, an Archive.org film) is now moved into an MKV too, without re-encoding. Before, only videos joined from separate video and audio were. With MP4 chosen, an OGV is now converted as well.
- **Archive.org videos play:** a video offered as both MP4 and OGV now saves the MP4. Android can't play OGV, and the OGV was picked because it was slightly bigger.
- **No email addresses in file names:** when a site gives an email address as the uploader (Archive.org), the file is named after the creator or channel instead.
- **Podcasts aren't treated as songs:** an episode from Apple Podcasts, Spotify, Pocket Casts, Overcast and other podcast apps no longer gets song details or lyrics looked up.
- **Daily limits say until when:** when a site's limit is used up for the day (Tumblr), the message gives the time it resets instead of "try again in a few minutes".
- **The real reason when a site limits requests:** a download that fails after the site said "too many requests" (Odysee) now says so, instead of "There's nothing to download at this link".
- **Giphy GIFs play:** a Giphy link saves the GIF's MP4 instead of the web page as an .mp4 that wouldn't play. Any download that turns out to be a web page under a media file's name is no longer saved.
- **No endless wait when a site limits requests:** a download that a site keeps refusing with "too many requests" (DeviantArt) now stops after four tries and says so, instead of sitting on "Fetching info…" for minutes.
- **Clearer refusals:** Newgrounds' guard page, Pinterest's "not permitted" and Unsplash's 403 now show "The site refused the download" instead of the engine's raw text.
- **A playlist's video getting its sound** says "Extracting audio" on its Queue card, as a single video does, instead of looking like the video was downloading over again.
- **Private downloads** stay hidden while locked: one in the Queue shows only as "Private download", without the song or video it's fetching, and none show under Deleted. A paused one's notification no longer shows its title.
- **Private downloads' lyrics and subtitles** are kept. They were deleted the next time the app started. **Move to private** and **Unhide** now take a download's lyrics, subtitles and info files with it, instead of leaving them in the gallery or deleting a song's lyrics. Only its own: not those of another download with a longer name ("clip.v2.en.vtt" stays with "clip.v2.mp4"), and a subtitle file deleted outside the app no longer stops the move.
- **Two private files with the same name** saved at once no longer overwrite each other.
- **Unhide** skips a private download whose files are missing, instead of moving it to the Library with nothing to open. A move that fails partway no longer closes the app.
- **A download's info, description and subtitle files** keep its name when it's downloaded again ("clip (1).info.json" beside "clip (1).mp4", not "clip.info (1).json"), so they stay with it.
- **Lyrics under the cover** no longer hide a line that's being sung when the line before it is long and still running: they move on with the long line row by row, and the next line comes into view under it. Lines with backing vocals scroll smoothly too.
- **A playlist's progress bar** fills for each song again, instead of staying full from the second song on.
- **Download speed** no longer jumps while a download saves its files at the end, giving it the whole speed and another download none.
- **Saved links** no longer come back after being downloaded or removed.
- **Private browser tabs** use their own sign-ins when downloading and when checking the videos a page plays, not the normal tabs'.
- **Instagram `/share/` links** resolve more often, and no longer turn into the login page when signed out.
- **A link with two or three videos** opens the download preview again (quality, trim and format), not the picture picker.
- **SoundCloud links** download again. With the user agent set to "Comfort's browser", yt-dlp and gallery-dl now send it only to sites you have cookies for, and their own to the rest; SoundCloud gave the phone's browser a page the download couldn't use.
- **A site refusing the download** says so (Bilibili, Bandcamp), instead of "Check your connection" or the engine's own message.
- **A Wikimedia Commons or Wikipedia file page** saves the file as it is now, not each of its older versions too.
- **The same picture is saved once** when two engines both fetch it, as both did for a Wikimedia file.

## 1.6.0.2 (2026-12-14)

### New
- **Pinch to close** in the photo and video viewer, as in Samsung's Gallery: pinch in and the picture comes off as a card that follows your fingers (moved, sized and turned with them). Let go small and it goes back into its card; let go near full size and it springs back.
- **Private downloads**, kept inside Comfort instead of the gallery and shown only behind your phone's lock (fingerprint, face or PIN), in the Library's Private filter. Move downloads in or out from a download's ⋮ menu, the viewer or a selection. Settings › Library › Private downloads.
- **Saved links:** keep a link to download later, from the preview (even when it can't load), Home's link field or the browser. Home shows a Saved links card to download them from, one or all at once.
- **Browser tabs**, a private tab, bookmarks, history, start-page shortcuts and address suggestions. Extract cookies is in the browser's ⋮ menu.
- **Animated GIFs** play in the viewer.
- **A folder per site, and per playlist or album** (two switches under Download location, both off by default), such as Videos/YouTube.
- **Edit several downloads at once** in the Queue: their quality and formats.
- **Downloads with several items** (playlists, albums, galleries) get a card like an Instagram carousel's: how many are done, the whole size and a cover.
- **Instagram:** `/share/` links work.
- **Music:** each song's album details and lyrics as soon as its file arrives, not at the end of the album.
- The Library's list shows a video's quality beside its date and size.
- A download's file sheet: pick several files to share or delete, and it asks before deleting one.

### Photo and video viewer
- Opens out of a thumbnail in Home's **Recently downloaded** too, and shrinks back into it in its own shape.
- The picture and its thumbnail fade into each other exactly, without a double image.
- No pause or black flash as it closes, by any way of closing it.
- Swipe to another page as it shrinks back and the page turns.
- Smoother swiping between items; a video starts as it comes into view.
- Delete removes only the file on screen (of a post with several), sliding it away the way you last swiped.
- The toolbar's buttons act on the item on screen.
- Fixed: closing a picture into a card half behind the navigation bar: the picture in the card no longer jumps as it lands, and the Library no longer scrolls up a moment later (the comic reader did the same).

### Downloads and Queue
- Downloads start straight away instead of waiting for the cover picture, and the card shows a spinner until it has one.
- The download you cancelled most recently is at the top of Cancelled.
- Fixed: a gallery's progress no longer drops back near the end ("12.4 MB, 91%" to "2.5 MB, 18%") while its pictures are saved to the gallery.

### Music player
- In landscape: smaller controls, and the cover and controls keep clear of the camera.
- Fixed: lyrics no longer show around the cover in landscape, and the lyrics view no longer crashes when squeezed very short.

### Smaller things
- Search bars bring up the keyboard each time they open.
- A back swipe always settles, and the page behind dims only during one.
- Bottom sheets stand out from the page in dark mode.
- YouTube: the JavaScript helper yt-dlp needs is bundled, matched to its version.

## 1.6.0.1 (2026-12-12)

A small fix-up release for 1.6.0.

**Fixes**
- Library: swiping a card to delete works again after swiping between pages. Before, the first card swipe after a page swipe turned the page instead.
- Library: pressing Cancel on "Delete from your phone?" puts the swiped card back. It used to stay swiped off, leaving only the red delete background.
- Spotify: a private or deleted playlist now says "This Spotify playlist is private or no longer exists" instead of failing with `'state'`.

**Changes**
- Swipe to remove is now off by default on new installs. If you already set it, your setting stays. Turn it on in Settings › Look & feel › Gestures.

## 1.6.0 (2026-12-11)

### New
- **A built-in browser** (Browse the web on Home). It finds the videos, audio and pictures on any page as it plays, with a Download button you can move out of the way. A stream offered in several qualities lists each one with its size. Long-press a link, picture or video to download, open, copy or share it.
- **Block ads in the browser**, from a block list downloaded when you turn it on (off by default), with an exception per site and a count of what was blocked on the page. Settings › Browser also has your search engine or a start page, desktop sites, popup and third-party-cookie blocking, clearing browsing data on exit, dark mode for websites and text size.
- **Subscriptions** check from every hour to once a week, on the days and at the time you pick. They can catch up on the latest few uploads when you subscribe, and retry the ones that failed.
- **Instagram profiles, stories and highlights.**
- **360p and Lowest** qualities.
- **Clean links:** share-tracking bits (`?si=`, `utm_…`) are taken off the links you download, copy and share.
- **Up to 10 downloads at once.**
- **Random start times** in the Schedule window, for every site or the ones you choose, against sites' rate limits.
- **Engine pages:** each engine (yt-dlp, gallery-dl, Instaloader) has its own page with its version, updates, user agent and extra arguments, and can install a fork from GitHub or Codeberg.
- **Impersonate a browser** is on by default on arm64 phones, for all three engines: TikTok, Reddit share links, Instagram and other sites that block scripts let them through.
- **Date downloads by when they were posted** instead of when you downloaded them (Settings › Processing).
- **Settings › Look & feel › Size** scales the whole app, text too, from 80% to 110%.
- **The Queue as a tab** in the navigation bar, if you like (Look & feel › Navigation bar).
- If Comfort ever closes unexpectedly, it shows what went wrong the next time it opens, ready to copy or share.

### Music
- **Word-by-word lyrics** from the web (lrc.red, BiniLyrics, BetterLyrics, LyricsPlus, LRCLIB), filling as each word is sung, with breathing dots in the breaks. Pick the source per song, set a default, and lyrics found online are kept on the phone.
- **Full-screen lyrics**, and the lines under the cover move the same way.
- **Lyrics timing:** shift a song's lyrics earlier or later from the song menu; it's remembered.
- **Downloaded songs** get their lyrics from the same sources, and their details and cover from MusicBrainz (Apple Music when it has nothing), looked up while the song downloads.
- **Smoother crossfades** with two players taking turns, and volume levelling.
- Shuffle on the left and repeat on the right; Now Playing closes into the mini player as you drag it down.
- An album or playlist in the queue comes back whole when the app reopens.

### Photo and video viewer
- **Opens out of the tapped thumbnail** and shrinks back into its card when you pull it down, as in Samsung's Gallery. Predictive back closes it too.
- **The filmstrip** keeps the current picture in the middle and slides along as you swipe. Drag it to scrub, or tap a picture to jump there.
- **Videos:** double-tap the left or right side to skip back or forward (5 s by default). Scrubbing follows your finger frame by frame, and the seek bar moves smoothly.
- **Subtitle timing** from the ⋮ menu, remembered per video.
- The picture's info sheet is laid out like the video's, and closes as soon as you tap outside it.

### Library
- **Delete from phone asks first**, with Don't delete from phone and Don't ask again. A file another app saved gets Android's own OK before its card goes, and deleted cards fade out of the Library and the viewer.
- A smoother, faster list, a redesigned Sort card, and a download whose file was deleted outside the app fades out.
- Fixed: a saved file whose name started with a dot was hidden from the gallery and other apps. It's renamed on the first launch.

### Smaller things
- The running download's card slides in and out on Home.
- Engine updates wait for running downloads and install once they end.
- A download that wouldn't fit in the free space stops with a clear message instead of a half-written file.
- Sizes and counters in your language's own digits and units, and Arabic and Hebrew text read the right way round.
- A smaller APK: about 3 MB less, with the Python runtime packed more tightly.
- Security fixes: a filename format that would save outside the download folder or run code is refused, and a backup can't install an engine fork.

### Android 9 and older
- .mkv and .webm videos are saved as videos, not songs; songs' lyrics are saved beside them; Delete from phone removes songs' files too.
- YouTube works again on Android 9, and VP9 or H.264 is picked over AV1 on phones that can't play AV1.

Thanks to **@Vmratef** for the Android 7–9 media scanning fixes.

## 1.5.0 (2026-11-26)

### New
- **A welcome screen** on first launch: what Comfort does, your default quality and sharing mode, and the permissions it needs.
- **Comics and manga.** Chapters from manga sites are saved as one `.cbz`, and a **built-in reader** opens them: right to left, left to right or a vertical webtoon strip, with zoom and a settings sheet (page scale, tap zones, margins, background, orientation, volume keys and more). Cancelling a chapter keeps the pages so far as a `.cbz`.
- **A multi-item download's items** in their own sheet, from the stack button on a card: open, play or delete any one of them, in a grid or a list.
- **Settings › Library & folders:** choose whether Delete removes a download from your phone or only from the Library, show or hide the Deleted and Duplicates sections, clear Deleted after 7 or 30 days, plus swipe to remove, the players and your folders.
- **Open videos and music in your phone's own player**, if you prefer.
- **View log** for a single download, from its menu in the Library.
- **Block a site** so nothing is downloaded from it.
- **A new time wheel** for scheduling, and an info sheet in the Queue explaining its controls and common errors.

### Music
- **Playlists download much faster:** the next songs are prepared while one downloads (about half the time on a test phone). Settings › Downloads › Look ahead in playlists turns it off.
- New songs are saved to **Music/Comfort**, where music players find them.
- Lyrics are looked up as soon as a song starts downloading.
- Lyrics rise in on the line being sung when you open the player, and the progress bar glides into place.
- The player lays out side by side in landscape, with the queue beside the cover.
- Fixed: with battery saver on, the next song could stay silent after a crossfade.
- Fixed: a short flash when dragging songs in the queue.

### Library
- Two cards a row in landscape; Settings in two columns.
- Delete now keeps a download under **Deleted** (its files gone), like files deleted outside the app.
- A download with files left isn't marked deleted; restored backups find moved files again by name.
- Favorites are shown with a heart.

### Trimming
- The trim screen opens in a sheet of its own, sized to the video: tall videos get nearly the whole screen, and the video keeps its own shape.
- A loading indicator while the video loads, and videos from X and other gallery sites now play there.
- Back from the trim screen (and the other option screens) returns to the download sheet cleanly, with the predictive back animation.

### Smaller things
- A smoother splash screen, Google Sans on the navigation bar, and many small animation touches.
- Engine updates wait for running downloads instead of failing, and check all engines at once.
- Faster previews for galleries that mix photos and videos.

### Android 9 and older
- Fixed: downloads stuck on "Starting…" (#2).
- Faster Library thumbnails, and each song shows its own cover in playlists and the widget.

Thanks to **@Vmratef** for the Android 9 fixes, faster previews and saving music to the Music folder.

## 1.4.0 (2026-11-19)

### Music player
- **A song menu.** The ⋮ next to the song opens a sheet with the song at its top: Settings, Sleep timer, Speed and pitch, Song properties and Share.
- **Music settings:** skip silence, crossfade between songs, resume after a video or call, pause when headphones disconnect, the equalizer, volume levelling, lyric lines and their text size, what Previous does, playing only the song you tap, and keeping the queue for next time.
- **Crossfade.** The next song fades in while the one ending fades out, over up to 12 seconds.
- **Sleep timer** (15 to 90 minutes, or at the end of the song) and **speed and pitch** (0.5× to 2×).
- The lyrics button turns the two lyric lines under the cover on and off, and the lines roll up as the song goes on.
- The queue has a darker look. Swipe the song at its top to change it, pull the list down to close it, and Clear is easier to find.
- Swiping to change song keeps up with very fast flicks and quick swipes in a row.
- Smoother on slower phones: opening the player and its sheets, and sitting paused, cost much less.

### Navigation
- A redesigned bar with new icons. Its highlight slides between tabs, and you can hold and drag it to switch.

### Library
- Cards rise in as you scroll and thumbnails slide gently inside their arch shape.
- Thumbnails no longer blink out when you scroll up and down fast.
- Songs are marked on their thumbnails, and an item's count is shown on its thumbnail.
- Long-press and drag to select several items, in the Library and the Queue.
- Coming back from the Queue keeps your place in the list.

### Downloads and more
- **Subscriptions:** add a channel or playlist by pasting its link.
- **Queue:** Pause all / Resume all, and quick swipes between its tabs.
- **A smaller app:** aria2's libraries download only when you turn it on.
- Spotify songs keep Spotify's cover in the Library.
- The media viewer: videos zoom like photos, and you can drag along the filmstrip to move through a carousel.
- A Master update channel for yt-dlp.
- Settings open faster.

## 1.3.1.1 (2026-11-16)

### Fixed
- **Downloads stuck on "Waiting to start…".** A download you started with Start now while Pause all was on could stay in the Queue forever if your phone stopped Comfort's background work. It now starts again by itself (#1).
- Engine updates cope with network drops, rate limits and half-finished installs.
- Notifications open the download inside Comfort.

### Faster and smoother
- Comfort opens faster, with a new splash animation and no layout jump on the first frame.
- Scrolling the Library is smoother, and tapping to go back to the top glides there.

## 1.3.1 (2026-11-03)

### New
- **Queue selection, reworked.** The actions for the selected downloads are a split button at the bottom right, in the navigation bar's colours, with Delete as its red end. On the Scheduled tab, Start now sits apart on the left and works on every selected download.
- **Smoother selecting.** Starting, ending and changing a selection in a long Queue no longer rebuilds every card.

### Fixed
- Opening Library or Settings from the navigation bar no longer flashes a blank screen.
- With Pause all on, resuming one download starts only that one: Pause all stays on, and links you share afterwards wait.
- Start now on a card at the bottom of a long Scheduled list no longer slides it to the top before it leaves.
- A delete's Undo is no longer lost when you close the Queue or switch pages while it shows.
- A failed download's card shows the real error again, not a line of yt-dlp's internals.
- In the viewer, controls you tap back into view stay until you tap them away.

## 1.3.0 (2026-11-02)

### New
- **16 languages.** Spanish, Portuguese (Brazil), German, French, Italian, Russian, Turkish, Indonesian, Hindi, Vietnamese, Japanese, Chinese (Simplified), Arabic, Hebrew and Persian join English, with right-to-left layouts. Pick one in Settings › Appearance › Language. Dates, sizes and speeds follow it, and common download errors are explained in it.
- **Subscriptions.** Subscribe to a YouTube channel or playlist from the download sheet, and its new uploads download on their own (Settings › Subscriptions). A channel link now opens on its newest 50 videos, with more on request.
- **Subtitles and dubs.** Download subtitles in your language and the original, auto-generated captions included, and pick the audio language of a dubbed video. The viewer lets you choose the subtitles and the audio track while watching.
- **Start at…** Give any download its own start time, from the preview sheet or any card in the Queue. "Start now" starts a waiting download right away.
- **Delete from phone.** Remove a download's files from the phone, not just from the Library, with Undo.
- **Current command.** See everything a download runs with, and extra commands are checked, sent to the right engine, and reported.
- **Exact trims.** Trimmed clips cut exactly where you set them, subtitles included.
- **Lyrics.** Synced .lrc lyrics show on Now Playing.
- **Music widget.** Play, pause and skip from the home screen.
- **The download log.** View and export every download's log from Settings › Advanced.
- A video shared from inside a YouTube playlist downloads just that video ("Single video only" is now on by default).
- Sharing a link tells you when its download will actually start: "Scheduled · starts at 1:00 AM", or that downloads are paused.
- Finished and failed downloads notify on their own channel, and notifications show the download's real title.
- A snackbar tells you when an engine update has finished.
- A cleaner, more consistent look: cards, chips and buttons share one set of colours, and every theme is checked for readable text.
- The newest engines: yt-dlp 2026.10.26, gallery-dl 1.32.19 and Instaloader 4.16.
- A smaller app, faster to open and to scroll.

### Fixed
- Android 7, 8 and 9 now ask for the storage permission; without it, downloads saved nothing there.
- Signing in through the built-in browser saves the login for the whole site, so YouTube age-restricted videos work after signing in on m.youtube.com.
- Spotify songs match the YouTube Music version of the same length, not a live or extended cut.
- Sharing a Reddit link no longer dims the screen for seconds while duplicates are checked.
- Restoring a backup on another phone no longer links to that phone's unrelated files; settings that don't fit are skipped, and logins are merged instead of replaced.
- App updates check the downloaded APK, and never offer one built for another processor.
- A brief network drop no longer stops running downloads; running cards say "No internet connection" while it's gone.
- A download stopped while converting isn't downloaded again, and files cut off by a pause are still saved.
- A delete's Undo is no longer cut short by another message or by closing the viewer.
- No dark tint over a video while its controls show.
- Many smaller fixes from two full code reviews.

## 1.2.0 (2026-10-24)

### New
- **A music player.** Play your downloaded songs inside Comfort, with a queue, shuffle and a Now Playing page, built on Auxio's playback engine. Synced lyrics scroll along on Now Playing, and a video with sound pauses the music, which picks up again after.
- **A viewer for everything.** Tap a picture or video in the Library to open it full screen, swipe through the rest, see a photo's details, share it, or open it in another app.
- **Search YouTube from Home.** No link? Type what you're after into Home's field, pick a result and download it.
- **SponsorBlock.** For YouTube, mark sponsored segments as chapters you can skip, or cut them out of the file.
- **Split by chapters.** Save a video that has chapters as one file per chapter.
- **Backup & restore.** Save your settings, command templates, Library history and logins to one file, and bring them back on your next phone.
- **Select many downloads at once.** Long-press a card in the Queue to select it, then retry, resume, pause, cancel or delete them all together. Retry All and other bulk actions now move every card at once, even a hundred of them.
- **SOCKS proxies.** HTTP and SOCKS proxies now work for every engine, and every request a download makes goes through them.
- **Swipe between pages.** Swipe sideways between Home, Library and Settings, and between the Queue's tabs.
- **Partly saved downloads say so.** A download that saved some items but not others is marked, and "Download the missing items" fetches just the rest.
- The Queue's tab counts show the full number instead of stopping at 99+.
- New-look snackbars: one at a time, swipe to dismiss, and finished and failed downloads look different.

### Fixed
- Scrolling fast through the Library or the Queue no longer stutters or goes blank.
- A post with a long caption in Japanese, Arabic or emoji no longer fails with "File name too long"; its name is shortened to what Android allows.
- Scheduled downloads start right when the schedule window opens, all together, and never get stuck in "In Queue".
- SponsorBlock and split chapters work on the phone (they needed a tool the app doesn't ship; they now use ffmpeg).
- Instaloader and gallery-dl follow the download settings the other engines do: speed limit, retries, sleep interval, IPv4 and certificate options, restricted filenames.
- Reddit share links and any share link that redirects get the right engine.
- A plain file link is named after the file, not "directlink".
- A light flick no longer deletes a Library card, and the swipe's red background only shows while you swipe.
- YouTube's JS challenges are solved again, for more formats and faster extraction.
- A playlist download plays every one of its songs.
- Many smaller fixes to sheets, the share sheet's buttons, tablets and accessibility.

## 1.1.9 (2026-10-12)

### New
- **Choose the audio format.** Save songs and audio as MP3, M4A, Opus or FLAC, or keep the site's original audio untouched. Set a default in Settings > Processing, or pick it for one download from the chip in the download sheet. Spotify songs follow it too.
- **Even out volume.** An option to level every song to the same loudness, so a quiet track isn't followed by a blaring one.
- **Exact trims.** Trimmed videos and songs now cut exactly where you set them, instead of at the nearest keyframe a few seconds off.
- **MP4 that plays everywhere.** With MP4 chosen, videos that only come as VP9 or AV1 (most Instagram Reels, YouTube above 1080p) are converted to H.264 on your phone's video encoder instead of being saved as MKV.
- **Compress video.** Library ⋮ > Compress video makes a smaller 1080p, 720p or 480p copy next to the original.
- **Save WebP pictures as JPG.** An option for pictures that some apps can't open or share; animated ones stay as they are.

These come from a new, much more capable FFmpeg build inside the app (it used to only be able to repackage files). The arm64 download is about 2.5 MB bigger; the 32-bit (armeabi-v7a) one is much smaller, as it no longer carries a separate 30 MB FFmpeg library bundle.

### Fixed
- Undo after deleting several downloads in the Queue no longer leaves running ones cancelled.
- A slow first preview no longer leaves a single video in a "1 of 1 selected" picker without Trim; Retry opens the normal sheet.
- Downloads Android stops in the background are put back in the queue instead of looking stuck on "Downloading".
- Choosing a new download folder keeps access to the files already saved in the old one.
- Pasting cookies whose tabs became spaces works again.
- Cookies are kept out of cloud backups and device transfers.
- Tapping anywhere on a Settings toggle row flips it, and the options a toggle reveals slide open instead of popping in.
- Many smaller reliability and accessibility fixes across the app.

## 1.1.8 (2026-10-10)

### New
- **Download from any website.** "Browse the web" on Home opens Comfort's own browser. Go to a page with a video or pictures, and the media button in the bottom bar counts what the page loads; tap it to see the list, best match first, and download any of it. It works on sites the download engines don't support, including streamed (HLS) video.
- **A better built-in browser** (also used to sign in to sites): back, forward, find in page, desktop site, share, copy link, full-screen video, pinch zoom, and a proper page when something can't load.
- **Launcher shortcuts:** long-press Comfort's icon for Paste & download, Library, Download queue and Search Library.
- **Queue cards say more:** when a scheduled download starts ("Starts at 1:00 AM · in 3 h 20 min"), how far a paused one got, the link on every card (tap to open, long-press to copy), and a clear notice on Home and in the Queue when downloads are waiting for a network connection.

### Faster and smaller
- **The app is about 10 MB smaller**, by leaving out parts of the bundled Python the downloaders never use.
- **Spotify downloads start in about half the time.** A song's details and its YouTube match are remembered, and looked up while the preview is open.
- **yt-dlp runs first by default**, so videos start sooner. Sites that only gallery-dl knows skip it entirely.

### Fixed
- Reddit galleries saved only 2 of their pictures: every item now gets its own name.
- Direct image links (like i.redd.it) no longer fail with a "filename format" error.
- Redgifs videos shared on Reddit are named after the Reddit post instead of just "redgifs".
- The app icon is the current one everywhere, including the launcher icon in this APK.
- Grid tiles in the Library have the ⋮ menu, deleted downloads get "Download again" and "Remove from Library", and Share sends the real file.
- Undoing a swipe-delete in the Library or Queue no longer leaves a broken row.
- Only one notification while downloading.
- Error messages: a real error from one engine is no longer hidden by another's "no video here".

## 1.1.7 (2026-10-08)

### Fixed
- **Status bar icons are readable on every theme.** If Comfort's theme didn't match your phone's (a light theme with the phone in dark mode, or the other way round), the clock and battery icons could turn white on a white page, or dark on a dark one. They now always follow Comfort's own theme, including the startup screen, the share sheet and when you switch themes in Appearance.

## 1.1.6 (2026-10-07)

### Smaller storage footprint
- **The app's cache stays small.** It could grow past 250 MB; it now stays at a few MB.
  - Downloaded preview pictures are capped at 50 MB.
  - Saved preview data is deleted after an hour.
  - Updates you've already installed are deleted.
  - The sign-in browser's saved pages are cleared each time the app starts. **You stay signed in**: logins are kept separately.

## 1.1.5 (2026-10-07)

### New
- **Choose your engines.** Settings › Updates and engines lets you turn yt-dlp, gallery-dl and Instaloader on or off, and set the order they try a link.
- **Pick the engine for one download** from the Configure sheet.
- **Sites editor.** See every site each engine supports (gallery-dl only, yt-dlp only, or both), search the lists, and move a site to another list or add your own.
- **Lyrics for songs.** Downloaded songs get their lyrics from LRCLIB, saved inside the file. Synced (time-stamped) lyrics are the default; choose plain or off in Settings › Processing. Synced lyrics can also be saved as a .lrc file next to the song.
- **Carousels save all at once.** A multi-picture post lands in your gallery together when it finishes, with the first picture first, instead of one picture at a time.

### Where your downloads go
- **Everything now saves to Download/Comfort**, sorted into **Pictures**, **Videos**, **Music** and **Other** (info files). Subtitles sit beside their videos and .lrc lyrics beside their songs.
- **Your existing downloads are moved there automatically** the first time you open the app. The Library keeps working with them.

### Better file names
- **X (Twitter) posts** are named after the poster and their text, not "twitter - twitter", and no longer repeat the poster's name or include t.co links. A post that's only a link is named after the poster.
- **Reddit and other gallery-dl sites** use the poster's name instead of the site's.
- **Shorter IDs.** Long post IDs at the end of names become a 6-character code: `Shitpost_2048 [1eglnp].mkv` instead of a 19-digit number. YouTube IDs are unchanged.
- **Existing files and Library titles are tidied** to the new style once, automatically.
- **"Restrict filenames" is now off by default**, so names keep their spaces.

### Library
- **Back turns off an active filter chip** (Deleted, Favourites, Duplicates, Audio) before leaving the page.
- **Deleted view: "Clear all".**
- Songs deleted outside the app now move to Deleted, and a download whose file comes back returns to the Library.
- The list view's duration badge is back in the thumbnail's corner.

## 1.1.4 (2026-10-07)

### New
- **Gallery-style Library grid.** Edge-to-edge rows where every thumbnail keeps its real shape, like your phone's gallery. Pinch to switch between three tile sizes.
- **Badges on the grid:** ▶ on videos, ♪ on audio, the video's quality (720p, 1080p, 4K…), the file size, your ★ favourites, and the item count on multi-item downloads. The list view shows each video's length on its thumbnail.
- **Tablet and landscape support:** a side navigation rail and centred content on wide screens.
- **File sizes before you download**, for gallery-dl and Instagram items, and per quality in the preview.
- **Preview shows the uploader**, and share links get a real listing.

### Faster and more reliable
- **Reddit videos download faster.** No more wasted gallery-dl pass on video posts, single-file formats preferred over segmented ones, and 4 parallel fragments by default.
- **No more 6-minute hangs when Reddit rate-limits.** Listings give up after 20–30 s; the preview falls back to yt-dlp, the download goes straight to yt-dlp, and the queue card says "Rate-limited by Reddit — waiting until 21:19" if a wait does happen.
- **Spotify downloads work again.**
- **Engines auto-update reliably.** They stay updated across app updates and install one at a time, safely.
- **Subtitles never fail a download** any more.
- Fixed queue hangs when pausing or scheduling, aria2 breaking TLS impersonation, and network errors that were being hidden.
- **Instagram downloads show progress** instead of jumping straight to done.

### Smaller fixes
- Videos are saved with the download date, not the upload date.
- Titles no longer repeat the uploader ("Rick Astley - Rick Astley - …").
- Picking items: posts whose items share a number now select correctly.
- Closing the keyboard ends editing in a text field, and the Library and Settings search icons open the keyboard straight away.
- Status bar icons are readable on the light theme.
- The App Version card in About opens the GitHub page.

### Known limits
- Reddit videos don't show a size before downloading (Reddit serves them in segments).

## 1.1.3 (2026-09-24)

Fix App Updater background downloads and add progress indicator

## 1.1.2 (2026-09-24)

* **Fixed YouTube Music Instant Downloads**: Using the "Instant" share action on a music link (like `music.youtube.com` or Spotify) now correctly defaults to audio-only mode, bypassing the video downloader. Previously, Instant mode would download these as full MKV video files.
* **Fixed Pillarboxed Thumbnails on MP3s**: The high-res square iTunes cover-art override (which removes YouTube's 16:9 black bars) now fully supports MP3 downloads. Previously, this only applied when your output format was set to M4A/MP4.

## 1.1.1 (2026-09-24)

Welcome to the first public release! This app is a native, beautifully animated Android frontend powered by `gallery-dl`, `yt-dlp`, and `Instaloader` under the hood. 

Here is everything included in the initial launch:

### 🚀 Core Features
* **Multi-Engine Support:** Seamlessly downloads media using `gallery-dl` and `yt-dlp`. Uses `Instaloader` natively for lightning-fast Instagram posts and reels.
* **Smart Previews:** Features an interactive multi-item preview sheet that distinguishes between pictures and videos, complete with a dedicated audio previewer and custom song cards.
* **Native Share Integration:** Download directly from other apps using the native Android share sheet, which passes through your item selections and custom title/artist edits.
* **In-App Updater:** Built-in update checker that automatically detects new GitHub releases, matches your specific device architecture (ABI), and seamlessly installs updates.

### 🎨 Beautiful Material UI
* **Fluid Animations:** Built with J2K-style swipe-back transitions. Page transitions smoothly ease back on abandoned swipes, and enter animations slide perfectly into place.
* **Dynamic Theming:** Fully supports wallpaper-based theming. Queue pills, buttons, and text colors dynamically adapt to your system colors.
* **Polished Details:** Features a wavy progress bar for active downloads, an Arch-shaped scroll-to-top FAB with a smooth glide in the Library, and a dynamic splash screen that perfectly times its exit to the logo animation.
* **Compact Headers:** Scroll-linked headers collapse gracefully into the status bar as you scroll, with a subtle scrim that fades in to keep text readable.

### ⚙️ Advanced Capabilities
* **Full Download Control:** Supports fetching high-resolution 1440p/4K media and allows passing per-engine custom arguments directly from the app.
* **In-App Cookie Browser:** Built-in browser to safely extract and use cookies for downloading private or age-restricted media.
* **Robust Queue System:** Powered by Android's `WorkManager` for guaranteed execution. You can pause, resume, cancel, or hit "Start Now" to instantly jump the line. 
* **Live Speeds & Smart Retries:** Tracks live download speeds across all engines. Downloads automatically pause on stalls and retry on fresh connections (including YouTube gracefully retrying without cookies if a stream is refused).

### 🛠 Under the Hood
* **Lightning Fast Startup:** Ships with Baseline Profiles and background Python engine unpacking, ensuring the app cold-starts instantly.
* **Battery & Resource Friendly:** Strictly uses one unified background job per download, ensuring safe queue repairs and zero zombie processes. Stale cookies and temporary files are automatically swept up in the background.


---

**Full Changelog**: https://github.com/d-gibr1l/comfort/commits/v1.1.1
