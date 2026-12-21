package com.comfort.app.data

import android.net.TrafficStats
import android.os.Process

/** The real download speed: what the app is receiving from the network, as Android counts it
 * for the app (TrafficStats, the engines' processes included: they run as the app).
 *
 * The engines' own numbers were the speed before: yt-dlp's estimate, which jumps around from one
 * line to the next (0.17 MB/s on a second when 1.1 MB/s came in, measured on the emulator), and
 * for gallery-dl and Instaloader the bytes landing in their staging folder, which miss what's
 * still in memory. The network count is what actually arrived.
 *
 * It's the whole app's, so it's shared among the downloads receiving at the time, each taking
 * the part its own bytes (the engine's count, or its staging folder) make up of theirs. A
 * download that isn't receiving (still looking the link up, stalled, merging) gets none of it.
 *
 * Each running download's worker calls [report] about once a second; the counter is read at most
 * once per [MIN_SAMPLE_MS], whoever asks. */
object NetSpeed {
    private data class Sample(val atMs: Long, val durationMs: Long, val bytes: Long)

    private class Share(
        var lastBytes: Long = -1L,
        var lastReportAt: Long = 0L,
        val samples: ArrayDeque<Sample> = ArrayDeque(),
        var firstSampleAt: Long = 0L,
        var lastDeltaAt: Long = 0L,
        var ownRateMbs: Float = 0f,
        var receiving: Boolean = false,
    )

    private val shares = HashMap<String, Share>()
    private val rxSamples = ArrayDeque<Sample>()
    private var lastRx = -1L
    private var lastAt = 0L
    private var lastRxMoveAt = 0L
    private var rateMbs = 0f
    private const val MIN_SAMPLE_MS = 400L
    private const val RX_WINDOW_MS = 2_000L
    private const val RX_ZERO_CUTOFF_MS = 1_000L
    private const val WINDOW_MS = 3_000L
    private const val IDLE_CUTOFF_MS = 2_000L
    private const val MIN_CAP_MS = 2_500L

    /** For tests. */
    internal var clock: () -> Long = System::currentTimeMillis
    internal var rxBytes: () -> Long = { TrafficStats.getUidRxBytes(Process.myUid()) }

    /** Whether Android counts the app's traffic here (TrafficStats.UNSUPPORTED otherwise). */
    val supported: Boolean get() = runCatching { rxBytes() >= 0L }.getOrDefault(false)

    /** Captures a baseline network byte count when a download starts so the very first progress
     * update (~0.5 s later) can compute a real speed right away instead of showing 0 for 1–2 s. */
    @Synchronized
    fun prime() {
        if (lastRx >= 0L) return
        val rx = runCatching { rxBytes() }.getOrDefault(-1L)
        if (rx >= 0L) {
            lastRx = rx
            lastAt = clock()
            lastRxMoveAt = lastAt
            rxSamples.clear()
        }
    }

    /** Download [id]'s speed in MB/s now: [ownBytes] is how far it has got by its own count (only
     * the change matters, and a drop, a file moving on, counts as none), [receiving] whether
     * it's taking data at all. Null when the network count isn't available. */
    @Synchronized
    fun report(id: String, ownBytes: Long, receiving: Boolean): Float? {
        val now = clock()
        val rx = runCatching { rxBytes() }.getOrDefault(-1L)
        if (rx < 0L) return null
        if (lastRx < 0L || rx < lastRx) {
            lastRx = rx; lastAt = now; lastRxMoveAt = now; rxSamples.clear()
        } else if (now - lastAt >= MIN_SAMPLE_MS) {
            val durationMs = (now - lastAt).coerceAtLeast(1L)
            val rxDelta = (rx - lastRx).coerceAtLeast(0L)
            lastRx = rx; lastAt = now
            if (rxDelta > 0L) {
                lastRxMoveAt = now
                rxSamples.addLast(Sample(now, durationMs, rxDelta))
                while (rxSamples.size > 1 && now - rxSamples.first().atMs >= RX_WINDOW_MS) {
                    rxSamples.removeFirst()
                }
                val windowBytes = rxSamples.sumOf { it.bytes }
                val windowMs = rxSamples.sumOf { it.durationMs }.coerceAtLeast(1L)
                val windowRate = (windowBytes / (1024f * 1024f)) / (windowMs / 1000f)
                rateMbs = if (rateMbs == 0f) windowRate else rateMbs * 0.65f + windowRate * 0.35f
            } else if (now - lastRxMoveAt >= RX_ZERO_CUTOFF_MS) {
                // Drop straight to 0 once network traffic has genuinely stopped for >= 1s,
                // without flashing to 0 on brief 400ms TCP micro-pauses.
                rxSamples.clear()
                rateMbs = 0f
            } else {
                rxSamples.addLast(Sample(now, durationMs, 0L))
                while (rxSamples.size > 1 && now - rxSamples.first().atMs >= RX_WINDOW_MS) {
                    rxSamples.removeFirst()
                }
            }
        }
        val share = shares.getOrPut(id) { Share() }
        if (share.lastBytes < 0L) {
            share.lastBytes = ownBytes
            share.lastReportAt = now
            share.lastDeltaAt = now
            if (receiving && ownBytes > 0L) {
                share.firstSampleAt = now
            }
        } else {
            val durationMs = (now - share.lastReportAt).coerceAtLeast(1L)
            val delta = (ownBytes - share.lastBytes).coerceAtLeast(0L)
            share.lastBytes = ownBytes
            share.lastReportAt = now
            if (!receiving) {
                share.lastDeltaAt = 0L
                share.samples.clear()
                share.ownRateMbs = 0f
            } else {
                if (delta > 0L) {
                    share.lastDeltaAt = now
                    if (share.firstSampleAt == 0L) share.firstSampleAt = now
                }
                share.samples.addLast(Sample(now, durationMs, delta))
                while (share.samples.size > 1 && now - share.samples.first().atMs >= WINDOW_MS) {
                    share.samples.removeFirst()
                }
                val windowBytes = share.samples.sumOf { it.bytes }
                val windowMs = share.samples.sumOf { it.durationMs }.coerceAtLeast(1L)
                share.ownRateMbs = (windowBytes / (1024f * 1024f)) / (windowMs / 1000f)
            }
        }
        // Stop claiming unrelated app traffic (browsing, previews, thumbnails) once this
        // download's own bytes have stayed flat for 2+ seconds.
        val activeReceiving = receiving && share.lastDeltaAt > 0L && (now - share.lastDeltaAt < IDLE_CUTOFF_MS)
        share.receiving = activeReceiving
        if (!activeReceiving) return 0f
        val others = shares.values.filter { it.receiving }
        val totalOwnRate = others.sumOf { it.ownRateMbs.toDouble() }.toFloat()
        // Once active downloads have been streaming steadily for 2.5+ seconds, cap the shared
        // network pool near their combined file-write rate (+25% + 150 KB/s headroom for
        // TLS/HTTP/buffering) so heavy unrelated in-app browsing can't spike a slow download's card.
        val allSteady = others.all { it.firstSampleAt > 0L && now - it.firstSampleAt >= MIN_CAP_MS }
        val poolMbs = if (allSteady && totalOwnRate > 0f) {
            minOf(rateMbs, totalOwnRate * 1.25f + 0.15f)
        } else {
            rateMbs
        }
        val part = if (totalOwnRate > 0f) share.ownRateMbs / totalOwnRate else 1f / others.size
        return poolMbs * part
    }

    /** Download [id]'s run is over: it no longer takes a share. */
    @Synchronized
    fun leave(id: String) {
        shares.remove(id)
        if (shares.isEmpty()) {
            lastRx = -1L
            lastRxMoveAt = 0L
            rxSamples.clear()
            rateMbs = 0f
        }
    }
}
