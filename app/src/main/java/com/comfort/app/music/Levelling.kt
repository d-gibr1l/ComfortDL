package com.comfort.app.music

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Volume levelling (Music settings), done in the player itself rather than by Android's
 * DynamicsProcessing on the audio session: a gentle compressor (above -28 dB squeezed 3:1, slow
 * enough not to pump), the level it took given back, then a limiter so that never clips.
 *
 * Why not the session effect: it takes over its session's volume, so the crossfade's volumes went
 * through it (one player's volume for both songs while they shared a session: the crossfade
 * dipped, heard on the phone 2026-12-01). In here, the player's volume (the crossfade's) applies
 * after it, and each of the crossfade's two players levels its own song.
 *
 * Takes 16-bit and float PCM; anything else goes through as it is.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class LevellingSink(sink: AudioSink, private val enabled: () -> Boolean) : ForwardingAudioSink(sink) {
    private companion object {
        const val THRESHOLD_DB = -28f
        const val RATIO = 3f
        const val KNEE_DB = 8f
        const val MAKEUP_DB = 9f
        const val ATTACK_MS = 20f
        const val RELEASE_MS = 400f
        const val CEILING = 0.8414f // -1.5 dBFS
        const val LIMIT_ATTACK_MS = 1f
        const val LIMIT_RELEASE_MS = 80f
        const val CONTROL_BLOCK = 16
        const val INV_32768 = 1f / 32768f
        const val PCM16_MIN = -32768f * CEILING
        const val PCM16_MAX = 32767f * CEILING
        val MAKEUP_LINEAR = 10f.pow(MAKEUP_DB / 20f)
    }

    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var sampleRate = 0

    // The compressor's level (dB), gain, and the limiter's gain, carried from buffer to buffer.
    private var envDb = -120f
    private var compGain = MAKEUP_LINEAR
    private var limitGain = 1f
    private var blockAttack = 0f
    private var blockRelease = 0f
    private var limitAttack = 0f
    private var limitRelease = 0f

    private var lastBuffer: ByteBuffer? = null
    private var lastTimeUs = C.TIME_UNSET
    private var scratch: ByteBuffer? = null
    private var processed: ByteBuffer? = null

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        encoding = inputFormat.pcmEncoding
        channels = inputFormat.channelCount
        sampleRate = inputFormat.sampleRate
        if (sampleRate > 0) {
            fun coeff(ms: Float, step: Int) = exp(-step / (ms / 1000f * sampleRate))
            blockAttack = coeff(ATTACK_MS, CONTROL_BLOCK)
            blockRelease = coeff(RELEASE_MS, CONTROL_BLOCK)
            limitAttack = coeff(LIMIT_ATTACK_MS, 1)
            limitRelease = coeff(LIMIT_RELEASE_MS, 1)
        }
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // Once per buffer: handed again (partly taken), it's already been seen to.
        if (buffer !== lastBuffer || presentationTimeUs != lastTimeUs) {
            lastBuffer = buffer
            lastTimeUs = presentationTimeUs
            processed = if (enabled()) levelled(buffer) else null
        }
        val copy = processed ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val done = super.handleBuffer(copy, presentationTimeUs, encodedAccessUnitCount)
        if (done) {
            buffer.position(buffer.limit())
            processed = null
        }
        return done
    }

    /** [buffer]'s audio levelled, in a copy (the decoder's buffers are read-only); null if its
     * format isn't one this takes. */
    private fun levelled(buffer: ByteBuffer): ByteBuffer? {
        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        if ((!isFloat && encoding != C.ENCODING_PCM_16BIT) || channels <= 0 || sampleRate <= 0) return null
        val bytes = if (isFloat) 4 else 2
        val frameBytes = bytes * channels
        val size = buffer.remaining()
        val frames = size / frameBytes
        if (frames == 0) return null
        val copy = scratch?.takeIf { it.capacity() >= size }
            ?: ByteBuffer.allocateDirect(maxOf(size, 16_384)).order(ByteOrder.nativeOrder()).also { scratch = it }
        copy.clear()
        val src = buffer.duplicate().order(ByteOrder.nativeOrder())
        val base = src.position()

        var f = 0
        while (f < frames) {
            val blockEnd = minOf(f + CONTROL_BLOCK, frames)
            val blockLen = blockEnd - f

            // Peak across this short control block (~0.33 ms at 48 kHz) drives the slow compressor
            // envelope once per block instead of calling log10/pow on every audio sample.
            var blockPeak = 0f
            for (bf in f until blockEnd) {
                val at = base + bf * frameBytes
                for (c in 0 until channels) {
                    val s = if (isFloat) src.getFloat(at + c * 4) else src.getShort(at + c * 2) * INV_32768
                    val a = abs(s)
                    if (a > blockPeak) blockPeak = a
                }
            }
            val levelDb = if (blockPeak > 1e-6f) 20f * log10(blockPeak) else -120f
            val aCoeff = if (blockLen == CONTROL_BLOCK) blockAttack else exp(-blockLen / (ATTACK_MS / 1000f * sampleRate))
            val rCoeff = if (blockLen == CONTROL_BLOCK) blockRelease else exp(-blockLen / (RELEASE_MS / 1000f * sampleRate))
            envDb = if (levelDb > envDb) levelDb + (envDb - levelDb) * aCoeff else levelDb + (envDb - levelDb) * rCoeff
            val targetCompGain = 10f.pow(-reduction(envDb) / 20f) * MAKEUP_LINEAR
            val startCompGain = compGain
            val compStep = (targetCompGain - startCompGain) / blockLen

            var curComp = startCompGain
            for (bf in f until blockEnd) {
                curComp += compStep
                val at = base + bf * frameBytes
                var framePeak = 0f
                for (c in 0 until channels) {
                    val s = if (isFloat) src.getFloat(at + c * 4) else src.getShort(at + c * 2) * INV_32768
                    val a = abs(s)
                    if (a > framePeak) framePeak = a
                }
                // Sample-accurate limiter: whatever the gain would push past the ceiling, held down.
                val driven = framePeak * curComp
                val wanted = if (driven * limitGain > CEILING) CEILING / driven else 1f
                limitGain = if (wanted < limitGain) {
                    wanted + (limitGain - wanted) * limitAttack
                } else {
                    wanted + (limitGain - wanted) * limitRelease
                }
                val g = curComp * limitGain
                val dstBase = bf * frameBytes
                if (isFloat) {
                    for (c in 0 until channels) {
                        val s = (src.getFloat(at + c * 4) * g).coerceIn(-CEILING, CEILING)
                        copy.putFloat(dstBase + c * 4, s)
                    }
                } else {
                    for (c in 0 until channels) {
                        val s = (src.getShort(at + c * 2) * g).coerceIn(PCM16_MIN, PCM16_MAX)
                        copy.putShort(dstBase + c * 2, s.toInt().toShort())
                    }
                }
            }
            compGain = targetCompGain
            f = blockEnd
        }
        copy.position(0)
        copy.limit(frames * frameBytes)
        return copy
    }

    /** How much (dB) the compressor takes off a level of [db]: 3:1 above the threshold, eased in
     * over the knee. */
    private fun reduction(db: Float): Float {
        val over = db - THRESHOLD_DB
        return when {
            over <= -KNEE_DB / 2f -> 0f
            over >= KNEE_DB / 2f -> over * (1f - 1f / RATIO)
            else -> (1f - 1f / RATIO) * (over + KNEE_DB / 2f).let { it * it } / (2f * KNEE_DB)
        }
    }

    override fun flush() {
        lastBuffer = null
        lastTimeUs = C.TIME_UNSET
        processed = null
        super.flush()
    }
}

/** The main player's renderers: its audio levelled (LevellingSink) when Music settings say so. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class LevellingRenderersFactory(context: android.content.Context) : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        return LevellingSink(sink) { MusicSettings.volumeLevelling.current }
    }
}
