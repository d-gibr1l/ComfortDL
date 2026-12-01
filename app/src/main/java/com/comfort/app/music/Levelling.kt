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
 * through it (one player's volume for both songs while they shared a session), and the crossfade's
 * second player (see TailGate, which this sits in front of) only fed it silence until the crossfade
 * point, so at the handoff its compressor started from nothing (a hiccup, heard on the phone
 * 2026-12-01). In here it hears the song through that silent lead-in, settled by the handoff, and
 * the player's volume (the crossfade's) applies after it.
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
    }

    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var sampleRate = 0

    // The compressor's level (dB) and the limiter's gain, carried from buffer to buffer.
    private var envDb = -120f
    private var limitGain = 1f
    private var attack = 0f
    private var release = 0f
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
            fun coeff(ms: Float) = exp(-1f / (ms / 1000f * sampleRate))
            attack = coeff(ATTACK_MS)
            release = coeff(RELEASE_MS)
            limitAttack = coeff(LIMIT_ATTACK_MS)
            limitRelease = coeff(LIMIT_RELEASE_MS)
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
        val float = encoding == C.ENCODING_PCM_FLOAT
        if ((!float && encoding != C.ENCODING_PCM_16BIT) || channels <= 0 || sampleRate <= 0) return null
        val bytes = if (float) 4 else 2
        val size = buffer.remaining()
        val frames = size / (bytes * channels)
        if (frames == 0) return null
        val copy = scratch?.takeIf { it.capacity() >= size }
            ?: ByteBuffer.allocateDirect(maxOf(size, 16_384)).order(ByteOrder.nativeOrder()).also { scratch = it }
        copy.clear()
        val src = buffer.duplicate().order(ByteOrder.nativeOrder())
        val base = src.position()
        val makeup = 10f.pow(MAKEUP_DB / 20f)
        for (f in 0 until frames) {
            val at = base + f * bytes * channels
            // The frame's loudest channel, for the compressor.
            var peak = 0f
            for (c in 0 until channels) {
                val s = if (float) src.getFloat(at + c * 4) else src.getShort(at + c * 2) / 32768f
                peak = maxOf(peak, abs(s))
            }
            val levelDb = if (peak > 1e-6f) 20f * log10(peak) else -120f
            envDb = if (levelDb > envDb) levelDb + (envDb - levelDb) * attack else levelDb + (envDb - levelDb) * release
            val gain = 10f.pow(-reduction(envDb) / 20f) * makeup
            // The limiter: whatever the gain would push past the ceiling, held down.
            val out = peak * gain * limitGain
            val wanted = if (out > CEILING) CEILING / (peak * gain) else 1f
            limitGain = if (wanted < limitGain) wanted + (limitGain - wanted) * limitAttack else wanted + (limitGain - wanted) * limitRelease
            val g = gain * limitGain
            for (c in 0 until channels) {
                if (float) {
                    val s = (src.getFloat(at + c * 4) * g).coerceIn(-CEILING, CEILING)
                    copy.putFloat(f * 4 * channels + c * 4, s)
                } else {
                    val s = (src.getShort(at + c * 2) * g).coerceIn(-32768f * CEILING, 32767f * CEILING)
                    copy.putShort(f * 2 * channels + c * 2, s.toInt().toShort())
                }
            }
        }
        copy.position(0)
        copy.limit(frames * bytes * channels)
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
