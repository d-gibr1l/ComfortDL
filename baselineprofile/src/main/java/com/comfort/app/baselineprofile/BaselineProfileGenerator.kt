package com.comfort.app.baselineprofile

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the release ART Baseline Profile (`baseline-prof.txt`) and Startup Profile
 * (`startup-prof.txt`) for Comfort.
 *
 * Run with:
 *   ./gradlew :app:generateReleaseBaselineProfile
 *
 * The generator runs against the isolated `com.comfort.app.baseline` package ID so it never
 * overwrites or clears a developer's everyday `com.comfort.app` or `com.comfort.app.release` data.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
@RequiresApi(Build.VERSION_CODES.P)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generateStartupProfile() {
        val targetPackage = InstrumentationRegistry.getArguments()
            .getString("targetAppId")
            ?: "com.comfort.app.baseline"

        rule.collect(
            packageName = targetPackage,
            includeInStartupProfile = true,
            maxIterations = 3,
        ) {
            grantPostNotifications(device, targetPackage)
            pressHome()
            startActivityAndWait()

            // Wait just until Home appears (dismissing first-run Welcome if shown),
            // without extra idle time so delayed 3s background workers stay out of startup-prof.
            waitForHomeAndDismissWelcome(device)
        }
    }

    @Test
    fun generateBaselineProfile() {
        val targetPackage = InstrumentationRegistry.getArguments()
            .getString("targetAppId")
            ?: "com.comfort.app.baseline"

        rule.collect(
            packageName = targetPackage,
            includeInStartupProfile = false,
            maxIterations = 3,
        ) {
            grantPostNotifications(device, targetPackage)
            pressHome()
            startActivityAndWait()

            // First-run Welcome screen on a fresh isolated install: dismiss to reach Home.
            waitForHomeAndDismissWelcome(device)
            device.waitForIdle()

            // 1. Switch to Library tab and exercise Grid + List scrolling and flinging.
            if (clickTab(device, "Library")) {
                device.waitForIdle()
                scrollMainContent(device)

                // Toggle between Grid and List view so both layouts are compiled in the profile.
                runCatching {
                    val toggleButton = device.findObject(By.desc("Switch to list view"))
                        ?: device.findObject(By.desc("Switch to grid view"))
                    if (toggleButton != null) {
                        toggleButton.click()
                        device.waitForIdle()
                        scrollMainContent(device)
                    }
                }

                // Open and dismiss the Storage breakdown sheet so its classes are compiled.
                runCatching {
                    val storageButton = device.findObject(By.desc("Storage"))
                    if (storageButton != null) {
                        storageButton.click()
                        device.waitForIdle()
                        device.pressBack()
                        device.waitForIdle()
                    }
                }

                // 2. Open Music Player / Now Playing if local audio exists; skip gracefully if empty.
                tryOpenMusicPlayerIfAudioPresent(device)
            }

            // 3. Switch to Queue (either its own nav tab or via second tap on Library).
            val openedQueue = clickTab(device, "Queue") || clickTab(device, "Library")
            if (openedQueue) {
                device.waitForIdle()
                scrollMainContent(device)
                // If Queue opened as an overlay, back out before moving to Settings.
                if (device.findObject(By.desc("Settings")) == null) {
                    device.pressBack()
                    device.waitForIdle()
                }
            }

            // 4. Switch to Settings tab and scroll through Settings.
            if (clickTab(device, "Settings")) {
                device.waitForIdle()
                scrollMainContent(device)
            }

            // Return to Home to finish the journey cleanly.
            clickTab(device, "Home")
            device.waitForIdle()
        }
    }
}

internal fun grantPostNotifications(device: UiDevice, packageName: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching {
            device.executeShellCommand("pm grant $packageName android.permission.POST_NOTIFICATIONS")
        }
    }
}

internal fun waitForHomeAndDismissWelcome(device: UiDevice) {
    val deadline = System.currentTimeMillis() + 5_000L
    while (System.currentTimeMillis() < deadline) {
        if (device.hasObject(By.desc("Library"))) return
        val skip = device.findObject(By.text("Skip"))
        if (skip != null) {
            skip.click()
            device.wait(Until.hasObject(By.desc("Library")), 3_000)
            return
        }
        Thread.sleep(100)
    }
}

internal fun clickTab(device: UiDevice, label: String): Boolean = runCatching {
    val target = device.findObject(By.desc(label))
        ?: device.findObject(By.text(label))
        ?: return false
    target.click()
    true
}.getOrDefault(false)

internal fun scrollMainContent(device: UiDevice) {
    val cx = device.displayWidth / 2
    val topY = (device.displayHeight * 0.25f).toInt()
    val bottomY = (device.displayHeight * 0.75f).toInt()
    // Re-query before each fling so Compose/RecyclerView recompositions never hit StaleObjectException.
    val flungDown = runCatching {
        val scrollable = device.findObject(By.scrollable(true)) ?: return@runCatching false
        scrollable.setGestureMargin(device.displayWidth / 5)
        scrollable.fling(Direction.DOWN)
        true
    }.getOrDefault(false)
    if (!flungDown) {
        device.swipe(cx, bottomY, cx, topY, 12)
    }
    device.waitForIdle()

    val flungUp = runCatching {
        val scrollable = device.findObject(By.scrollable(true)) ?: return@runCatching false
        scrollable.setGestureMargin(device.displayWidth / 5)
        scrollable.fling(Direction.UP)
        true
    }.getOrDefault(false)
    if (!flungUp) {
        device.swipe(cx, topY, cx, bottomY, 12)
    }
    device.waitForIdle()
}

private fun tryOpenMusicPlayerIfAudioPresent(device: UiDevice) {
    runCatching {
        val musicChip = device.findObject(By.text("Music")) ?: return
        musicChip.click()
        device.waitForIdle()
        val scrollable = device.findObject(By.scrollable(true))
        val firstChild = scrollable?.children?.firstOrNull {
            runCatching { it.isClickable }.getOrDefault(false)
        }
        if (firstChild != null) {
            firstChild.click()
            device.waitForIdle()
            Thread.sleep(600)
            device.pressBack()
            device.waitForIdle()
        }
        // Reset back to All filter if available.
        device.findObject(By.text("All"))?.click()
        device.waitForIdle()
    }
}
