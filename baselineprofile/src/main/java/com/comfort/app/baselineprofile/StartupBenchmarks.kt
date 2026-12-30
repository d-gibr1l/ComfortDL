package com.comfort.app.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Companion macrobenchmark comparing cold startup and tab/scroll frame timing with
 * [CompilationMode.None] (no AOT profile) vs [CompilationMode.Partial] with
 * [BaselineProfileMode.Require] (the committed Baseline Profile).
 *
 * Run with:
 *   ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class StartupBenchmarks {

    @get:Rule
    val rule = MacrobenchmarkRule()

    private val targetPackage: String
        get() = InstrumentationRegistry.getArguments()
            .getString("targetAppId")
            ?: "com.comfort.app.baseline"

    @Test
    fun startupCompilationNone() = benchmark(CompilationMode.None())

    @Test
    fun startupCompilationBaselineProfiles() = benchmark(
        CompilationMode.Partial(BaselineProfileMode.Require),
    )

    private fun benchmark(compilationMode: CompilationMode) {
        var welcomeCleared = false
        rule.measureRepeated(
            packageName = targetPackage,
            metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
            compilationMode = compilationMode,
            startupMode = StartupMode.COLD,
            iterations = 5,
            setupBlock = {
                // Dismiss first-run Welcome once before measuring so every measured iteration
                // captures a true cold start straight to the Home screen.
                if (!welcomeCleared) {
                    grantPostNotifications(device, targetPackage)
                    pressHome()
                    startActivityAndWait()
                    waitForHomeAndDismissWelcome(device)
                    welcomeCleared = true
                    killProcess()
                }
                pressHome()
            },
        ) {
            startActivityAndWait()
            device.wait(Until.hasObject(By.desc("Library")), 5_000)
            device.waitForIdle()

            if (clickTab(device, "Library")) {
                device.waitForIdle()
                runCatching {
                    device.findObject(By.scrollable(true))?.apply {
                        setGestureMargin(device.displayWidth / 5)
                        fling(Direction.DOWN)
                        device.waitForIdle()
                    }
                }
            }
            if (clickTab(device, "Settings")) {
                device.waitForIdle()
                runCatching {
                    device.findObject(By.scrollable(true))?.apply {
                        setGestureMargin(device.displayWidth / 5)
                        fling(Direction.DOWN)
                        device.waitForIdle()
                    }
                }
            }
        }
    }
}
