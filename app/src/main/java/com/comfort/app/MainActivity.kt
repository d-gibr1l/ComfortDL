package com.comfort.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.comfort.app.theme.GalleryDLTheme
import com.comfort.app.theme.LocalThemeState
import com.comfort.app.theme.ThemePreferences
import com.comfort.app.theme.ThemeState
import com.comfort.app.data.DownloadDispatcher
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.util.AppImageLoader
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import com.comfort.app.theme.ThemeMode

class MainActivity : ComponentActivity() {
  companion object {
    /** Set on the Intent that opens/refocuses this Activity to jump straight to the Download
     * Queue — used by the download-in-progress notifications (DownloadNotifications.kt) so
     * tapping one while a download is running takes you right to it instead of just to Home. */
    const val EXTRA_OPEN_QUEUE = "open_queue"

    // The launcher icon's long-press shortcuts (res/xml/shortcuts.xml).
    const val SHORTCUT_PASTE_DOWNLOAD = "com.comfort.app.action.PASTE_DOWNLOAD"
    const val SHORTCUT_OPEN_LIBRARY = "com.comfort.app.action.OPEN_LIBRARY"
    const val SHORTCUT_OPEN_QUEUE = "com.comfort.app.action.OPEN_QUEUE"
    const val SHORTCUT_SEARCH_LIBRARY = "com.comfort.app.action.SEARCH_LIBRARY"
    // The music notification's tap (music/MusicService): opens Now Playing.
    const val ACTION_OPEN_NOW_PLAYING = "com.comfort.app.action.OPEN_NOW_PLAYING"
    // The app-update notification's tap (DownloadNotifications): opens the app update sheet.
    const val ACTION_OPEN_APP_UPDATE = "com.comfort.app.action.OPEN_APP_UPDATE"
    // Tapping a completed download notification or its "Open" action: opens inside Comfort.
    const val ACTION_OPEN_DOWNLOAD = "com.comfort.app.action.OPEN_DOWNLOAD"
    const val EXTRA_OPEN_DOWNLOAD_ID = "open_download_id"
  }

  /** The last shortcut used, with a count so using the same one twice still acts. */
  private val shortcut = mutableStateOf<com.comfort.app.ui.main.ShortcutRequest?>(null)

  /** Open download in Comfort request (from completed download notification). */
  private val openDownloadRequest = mutableStateOf<com.comfort.app.ui.main.OpenDownloadRequest?>(null)

  // A plain Compose State field (not `remember`ed — this Activity, not a composable, owns it) so
  // onNewIntent below can bump it from outside composition and still have setContent's read of it
  // trigger recomposition, the standard way to thread an Activity-level Intent into Compose state.
  private val openQueueSignal = mutableIntStateOf(0)

  // Re-applies the status/nav bar icon colors for the current light/dark theme. Removing the
  // Android 12+ splash resets them to the base theme's own (core-splashscreen re-applies the
  // theme's system bar appearance), which left white icons on the light theme's near-white page —
  // reported as "hard to see". Set from the composition below, called again once the splash is gone.
  private var applySystemBarStyle: (() -> Unit)? = null

  // False while the Android 12+ splash exit animation is still playing, so Library/Queue/player
  // pre-warming waits until the fade-out finishes and never stutters it.
  private val splashDone = mutableStateOf(true)

  private fun consumeOpenQueueExtra(intent: Intent) {
    if (intent.getBooleanExtra(EXTRA_OPEN_QUEUE, false)) {
      openQueueSignal.intValue++
    }
    val targetDownloadId = intent.getStringExtra(EXTRA_OPEN_DOWNLOAD_ID)
    if (!targetDownloadId.isNullOrBlank()) {
      openDownloadRequest.value = com.comfort.app.ui.main.OpenDownloadRequest(
        targetDownloadId,
        (openDownloadRequest.value?.seq ?: 0) + 1,
      )
      intent.removeExtra(EXTRA_OPEN_DOWNLOAD_ID)
    }
    val action = intent.action
    // A .cbz opened with Comfort from another app (a file manager): the comic reader.
    // Never accept internal app file:// paths or our own FileProvider URIs from external intents.
    if (action == Intent.ACTION_VIEW && intent.data != null) {
      val data = intent.data!!
      val intentType = intent.type
      intent.action = Intent.ACTION_MAIN
      if (!isInternalAppUri(data)) {
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
          val name = runCatching {
            contentResolver.query(data, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
          }.getOrNull() ?: data.lastPathSegment
          val mime = intentType ?: runCatching { contentResolver.getType(data) }.getOrNull()
          if (com.comfort.app.data.ComicSites.isComicFile(name, mime)) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
              com.comfort.app.ui.comic.ComicReaderRequest.request = com.comfort.app.ui.comic.ComicRequest(data, name?.substringBeforeLast('.') ?: getString(R.string.comic))
            }
          }
        }
      }
    } else if (action == ACTION_OPEN_DOWNLOAD) {
      intent.action = Intent.ACTION_MAIN
    } else if (action in setOf(SHORTCUT_PASTE_DOWNLOAD, SHORTCUT_OPEN_LIBRARY, SHORTCUT_OPEN_QUEUE, SHORTCUT_SEARCH_LIBRARY, ACTION_OPEN_NOW_PLAYING, ACTION_OPEN_APP_UPDATE)) {
      shortcut.value = com.comfort.app.ui.main.ShortcutRequest(action!!, (shortcut.value?.seq ?: 0) + 1)
      // Handled: a later recreation mustn't act on it again.
      intent.action = Intent.ACTION_MAIN
    }
  }

  private fun isInternalAppUri(uri: android.net.Uri): Boolean {
    val rawAuthority = uri.authority
    if (rawAuthority != null) {
      // Android ContentResolver strips `<userId>@` prefixes, so reject any `@` authority
      // as well as any authority matching our FileProvider or owned by our own package.
      if ('@' in rawAuthority) return true
      val stripped = rawAuthority.substringAfterLast('@')
      if (stripped.equals("$packageName.fileprovider", ignoreCase = true)) return true
      val provider = runCatching { packageManager.resolveContentProvider(stripped, 0) }.getOrNull()
      if (provider?.packageName.equals(packageName, ignoreCase = true)) return true
    }
    if (uri.scheme.equals("file", ignoreCase = true)) {
      val path = uri.path ?: return true
      val canonical = runCatching { java.io.File(path).canonicalPath }.getOrNull() ?: return true
      val appRoots = listOfNotNull(
        runCatching { java.io.File(applicationInfo.dataDir).canonicalPath }.getOrNull(),
        runCatching { filesDir.canonicalPath }.getOrNull(),
        runCatching { cacheDir.canonicalPath }.getOrNull(),
        runCatching { noBackupFilesDir.canonicalPath }.getOrNull(),
      )
      if (appRoots.any { root -> canonical == root || canonical.startsWith(root + java.io.File.separator) }) return true
    }
    return false
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    consumeOpenQueueExtra(intent)
  }

  // A theme switch in Appearance changes the app's night mode (ThemePreferences.applyNightMode),
  // which reaches this activity as a uiMode change (handled, see the manifest) — and the window
  // re-applies its theme's bar style with it, after the app's own. Put the app's back once that's
  // done.
  override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
    super.onConfigurationChanged(newConfig)
    window.decorView.post { applySystemBarStyle?.invoke() }
  }

  // The app's own language before Android 13 (see AppLanguage).
  override fun attachBaseContext(newBase: android.content.Context) {
    super.attachBaseContext(com.comfort.app.util.AppLanguage.wrap(newBase))
  }

  override fun onStart() {
    // Back from outside the app (or opened): mark before super.onStart() so ON_START lifecycle
    // observers (GlidingPosition) always see the fresh timestamp and glide smoothly.
    com.comfort.app.ui.music.markAppStarted()
    super.onStart()
    // Private downloads lock if the app was away longer than Settings › Library › Private allows.
    com.comfort.app.data.PrivateVault.onAppStarted()
  }

  override fun onStop() {
    super.onStop()
    // Private downloads lock again once the app is out of sight (right away, or after the time
    // Settings › Library › Private gives) — not for the phone's own lock prompt (on older Android
    // it's an activity over this one) or a rotation.
    if (!isChangingConfigurations && !com.comfort.app.data.PrivateVault.authenticating) {
      com.comfort.app.data.PrivateVault.onAppStopped()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    // Must be called before super.onCreate() — it reads the activity's theme (Theme.App.Starting,
    // set in the manifest) to know which splash to show, and installs the exit-animation hook
    // before the window's normal onCreate machinery runs.
    val splashScreen = installSplashScreen()
    super.onCreate(savedInstanceState)
    // While private downloads are open, a blank card in Recents (Android 13+: no snapshot taken),
    // and no screenshots when Settings › Library › Private blocks them (FLAG_SECURE; on by default
    // except in debug builds, which are checked with screenshots).
    lifecycleScope.launch {
      kotlinx.coroutines.flow.combine(
        com.comfort.app.data.PrivateVault.unlocked,
        com.comfort.app.data.PrivateVault.blockScreenshots,
      ) { open, block -> open to block }.collect { (open, block) ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          setRecentsScreenshotEnabled(!open)
          if (open && block) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
          else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
          // Android 7-12 lacks setRecentsScreenshotEnabled(): keep FLAG_SECURE while open so
          // Recents never captures a task snapshot of unlocked private media.
          if (open) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
          else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
      }
    }

    // Cold start (app wasn't running) carries the extra on this initial Intent instead of
    // reaching onNewIntent, which only fires for an already-running singleTask instance.
    consumeOpenQueueExtra(intent)

    // The splash is released as soon as the first frame is ready. The logo's staggered entrance
    // (COM/FOR/arrow, 680ms — windowSplashScreenAnimationDuration says 700) used to be protected
    // by a fixed 700ms hold counted from here, but Android starts that animation when the app is
    // tapped, before this runs — so the splash then sat still after the animation for however long
    // the process took to start. Now, on Android 12+, it waits only for whatever of the animation
    // is actually left (measured from when the system really started it), then fades out.
    // Android 7-11 can't animate the icon at all (core-splashscreen shows it static there), so
    // there's nothing to wait for: the logo shows only while the app is really starting.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      splashDone.value = savedInstanceState != null
      splashScreen.setOnExitAnimationListener { provider ->
        val animationEnd = provider.iconAnimationStartMillis + provider.iconAnimationDurationMillis
        // On Android 12+ core-splashscreen reports the start as a wall-clock time (the platform
        // SplashScreenView's Instant), not uptime: subtracting uptimeMillis gave a delay of decades
        // and the splash never went away (found live). Pick the clock by magnitude, and never wait
        // longer than the whole animation whatever the numbers say.
        val now = if (animationEnd > 1_000_000_000_000L) System.currentTimeMillis() else android.os.SystemClock.uptimeMillis()
        val remaining = (animationEnd - now).coerceIn(0L, 700L)
        // Eased out, not a quick linear fade: the logo grows a little as it goes, then the splash
        // fades, so the app comes up from behind it (the 200 ms fade read as a cut). The logo is
        // gone before the background starts to fade: fading together, a half-faded grey logo sat
        // over the half-faded app for a moment (seen on the phone).
        val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        runCatching {
          provider.iconView.animate()
            .scaleX(1.12f).scaleY(1.12f)
            .alpha(0f)
            .setStartDelay(remaining)
            .setDuration(180L)
            .setInterpolator(ease)
            .start()
        }
        provider.view.animate()
          .alpha(0f)
          .setStartDelay(remaining + 150L)
          .setDuration(340L)
          .setInterpolator(ease)
          .withEndAction {
            provider.remove()
            splashDone.value = true
            applySystemBarStyle?.invoke()
          }
          .start()
      }
    }


    AppImageLoader.install(applicationContext)
    // Unpack + precompile the Python engines ahead of the first preview/download (no-op once done
    // for this build) — see PythonRuntime.warmUpInBackground.
    com.comfort.app.util.PythonRuntime.warmUpInBackground(applicationContext)

    setContent {
      val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
      ) {}
      // Android 7-9: saving to the Downloads folder needs this (see needsLegacyStoragePermission).
      val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
      ) {}

      val context = LocalContext.current
      var themeMode by remember { mutableStateOf(ThemePreferences.getThemeMode(context)) }
      
      val isSystemDark = isSystemInDarkTheme()
      val isDark = when (themeMode) {
          ThemeMode.LIGHT -> false
          ThemeMode.DARK -> true
          ThemeMode.SYSTEM -> isSystemDark
      }

      DisposableEffect(isDark) {
          val style = if (isDark) {
              SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
          } else {
              SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
          }
          val apply = { enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style) }
          apply()
          applySystemBarStyle = apply
          onDispose {}
      }

      // First run: the welcome (WelcomeScreen) asks for notifications itself, after saying why.
      var showWelcome by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(com.comfort.app.ui.main.Welcome.needed(this@MainActivity)) }
      LaunchedEffect(showWelcome) {
        if (showWelcome) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
          ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
          notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (com.comfort.app.util.MediaStoreHelper.needsLegacyStoragePermission(this@MainActivity)) {
          storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
      }

      // One-shot per cold start — catches a download stuck showing "Downloading..." forever
      // because the process that owned it died before its worker could write a terminal status.
      // See DownloadDispatcher.repairOrphanedRunning()'s own doc comment for the full story.
      LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(3_000)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          runCatching { DownloadDispatcher.repairOrphanedRunning(context) }
          runCatching { DownloadDispatcher.repairOrphanedQueue(context) }
          runCatching { com.comfort.app.util.GalleryDlListing.sweepStaleCookieCopies(context) }
          runCatching { com.comfort.app.data.BrowserCookies.sweep(context) }
          // aria2's downloaded libraries, once it has been off for 3 days — or finish installing
          // them if the user turned aria2 on while offline and is now back online.
          runCatching { com.comfort.app.util.Aria2Runtime.sweepIfUnused(context) }
          if (com.comfort.app.util.hasUsableNetwork(context)) {
            runCatching { com.comfort.app.util.Aria2Runtime.ensureInstalledIfEnabled(context) }
          }
          // Unpacked Python components (curl_cffi / unused engines) that are switched off.
          runCatching { com.comfort.app.util.PythonRuntime.sweepUnusedComponents(context) }
          runCatching { DownloadDispatcher.rescheduleStagingCleanup(context) }
          runCatching { com.comfort.app.data.Subscriptions.reschedule(context) }
          runCatching { DownloadDispatcher.syncScheduleAlarmsAndWatchdog(context) }
        }
      }

      var lightTheme by remember { mutableStateOf(ThemePreferences.getLightTheme(context)) }
      var darkTheme by remember { mutableStateOf(ThemePreferences.getDarkTheme(context)) }
      var pureBlack by remember { mutableStateOf(ThemePreferences.isPureBlack(context)) }
      // The next launch's splash: pure black when the dark theme is (Pure black, or Monochrome),
      // or its near-black showed as grey before the app's black. Android 13+ only.
      LaunchedEffect(darkTheme, pureBlack) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          val black = pureBlack || darkTheme == com.comfort.app.theme.AppTheme.MONOCHROME
          runCatching {
            this@MainActivity.splashScreen.setSplashScreenTheme(if (black) R.style.Theme_App_Starting_Black else R.style.Theme_App_Starting)
          }
        }
      }
      val themeState = remember(themeMode, lightTheme, darkTheme, pureBlack) {
        ThemeState(
          mode = themeMode,
          setMode = { newMode ->
            themeMode = newMode
            ThemePreferences.setThemeMode(context, newMode)
          },
          lightTheme = lightTheme,
          setLightTheme = { newTheme ->
            lightTheme = newTheme
            ThemePreferences.setLightTheme(context, newTheme)
          },
          darkTheme = darkTheme,
          setDarkTheme = { newTheme ->
            darkTheme = newTheme
            ThemePreferences.setDarkTheme(context, newTheme)
          },
          pureBlack = pureBlack,
          setPureBlack = { enabled ->
            pureBlack = enabled
            ThemePreferences.setPureBlack(context, enabled)
          },
        )
      }

      CompositionLocalProvider(LocalThemeState provides themeState) {
        GalleryDLTheme(themeMode = themeMode, lightTheme = lightTheme, darkTheme = darkTheme, pureBlack = pureBlack) {
          Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Around a page shrunk by a back swipe, down to the navigation bar (which the pages
            // don't reach): the window's background, darkened as the page behind is (BackBackdrop),
            // so it's that page's colour.
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().drawBehind {
              val dim = com.comfort.app.ui.main.BackBackdrop.dim
              if (dim > 0f) drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha = dim))
            })
            // The window's own background (the theme's default colour) was painted first on every
            // frame, all of it under this Surface, which covers the whole window. Dropped once the
            // content is up: one full-screen fill less per frame on every screen.
            androidx.compose.runtime.LaunchedEffect(Unit) { window.setBackgroundDrawable(null) }
            // Where the volume keys go for the viewer and the comic reader (KeySink).
            com.comfort.app.ui.main.KeySink.Host()
            // Safety net: if Android skips the splash exit callback (e.g. warm recreate), release pre-warming anyway.
            androidx.compose.runtime.LaunchedEffect(Unit) {
              if (!splashDone.value) {
                kotlinx.coroutines.delay(1_400L)
                splashDone.value = true
              }
            }
            MainNavigation(
              openQueueSignal = openQueueSignal.intValue,
              shortcut = shortcut.value,
              openDownload = openDownloadRequest.value,
              splashDone = splashDone.value,
            )
            if (showWelcome) com.comfort.app.ui.main.WelcomeScreen(onDone = { showWelcome = false })
            // The last crash's report, once (CrashReport).
            com.comfort.app.util.CrashReportDialog()
            // A comic being read, over everything (with enter/exit and predictive back animations).
            com.comfort.app.ui.comic.ComicReaderHost()
          }
        }
      }
    }
  }
}
