package com.comfort.app.music

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * The crossfade's second player (the end of the song going out, see MusicService) is silent
 * before the crossfade point by writing silence over its audio, not by its volume: Media3 1.2
 * rebuilds the audio track on a seek and the new one came up at full volume, whatever the player's
 * volume said, so lining it up with the main player (a seek) made it heard over the main player
 * for the second before the crossfade, the song doubled — the hiccup heard.
 *
 * Everything before [openAtUs] (media time) is silent; from it, it comes in over [FADE_IN_US] and
 * then plays as it is. Not at once: the main player only goes quiet a few ms after the crossfade
 * point, so for a moment both play the old song, ~2 ms apart; opened at full at once, that was a
 * click on a held chord, worst with volume levelling (louder, and clipping) — heard on the phone
 * 2026-12-01, a spike in the recording at the switch.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class TailGate(sink: AudioSink) : ForwardingAudioSink(sink) {
    private companion object {
        const val RENDERER_OFFSET_US = 1_000_000_000_000L
        const val FADE_IN_US = 25_000L
    }

    @Volatile var openAtUs: Long = Long.MAX_VALUE

    private var sampleRate = 0
    private var frameSize = 0
    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var lastBuffer: ByteBuffer? = null
    private var lastTimeUs = C.TIME_UNSET

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val pcm = inputFormat.pcmEncoding
        val linear = pcm == C.ENCODING_PCM_16BIT || pcm == C.ENCODING_PCM_FLOAT ||
            pcm == C.ENCODING_PCM_24BIT || pcm == C.ENCODING_PCM_32BIT
        sampleRate = if (linear) inputFormat.sampleRate else 0
        frameSize = if (linear) Util.getPcmFrameSize(pcm, inputFormat.channelCount) else 0
        encoding = pcm
        channels = inputFormat.channelCount
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    // The decoder's buffers are read-only: what's silenced is a copy of one, handed on instead
    // (kept while the sink takes it in parts).
    private var scratch: ByteBuffer? = null
    private var gated: ByteBuffer? = null

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // Once per buffer: handed again (partly written), it's already been seen to.
        if (buffer !== lastBuffer || presentationTimeUs != lastTimeUs) {
            lastBuffer = buffer
            lastTimeUs = presentationTimeUs
            // In the song's time: the renderers' timestamps carry ExoPlayer's offset for its first
            // item (1e12 µs, MediaPeriodQueue.INITIAL_RENDERER_POSITION_OFFSET_US), and the tail
            // only ever plays one.
            val mediaUs = if (presentationTimeUs >= RENDERER_OFFSET_US / 2) presentationTimeUs - RENDERER_OFFSET_US else presentationTimeUs
            gated = silencedCopy(buffer, mediaUs)
        }
        val copy = gated ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val done = super.handleBuffer(copy, presentationTimeUs, encodedAccessUnitCount)
        if (done) {
            buffer.position(buffer.limit())
            gated = null
        }
        return done
    }

    /** [buffer]'s audio with what's before [openAtUs] silent and the next [FADE_IN_US] coming in,
     * or null if none of it is either. */
    private fun silencedCopy(buffer: ByteBuffer, timeUs: Long): ByteBuffer? {
        val open = openAtUs
        if (timeUs >= open + FADE_IN_US || frameSize == 0 || sampleRate == 0) return null
        val size = buffer.remaining()
        val copy = scratch?.takeIf { it.capacity() >= size }
            ?: ByteBuffer.allocateDirect(maxOf(size, 16_384)).order(java.nio.ByteOrder.nativeOrder()).also { scratch = it }
        copy.clear()
        copy.put(buffer.duplicate())
        copy.flip()
        val frames = size / frameSize
        val quiet = minOf(frames.toLong(), maxOf(0L, (open - timeUs) * sampleRate / 1_000_000L)).toInt()
        for (i in 0 until quiet * frameSize) copy.put(i, 0)
        // The fade in (16-bit and float; other formats open at once, as before).
        val fadeFrames = (FADE_IN_US * sampleRate / 1_000_000L).toInt().coerceAtLeast(1)
        if (encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT) {
            for (f in quiet until frames) {
                // Frames since the gate opened.
                val since = ((timeUs - open) * sampleRate / 1_000_000L + f).toInt()
                if (since >= fadeFrames) break
                val g = kotlin.math.sin((since.coerceAtLeast(0).toFloat() / fadeFrames) * (Math.PI.toFloat() / 2f))
                for (c in 0 until channels) {
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        val at = f * frameSize + c * 4
                        copy.putFloat(at, copy.getFloat(at) * g)
                    } else {
                        val at = f * frameSize + c * 2
                        copy.putShort(at, (copy.getShort(at) * g).toInt().toShort())
                    }
                }
            }
        }
        return copy
    }

    override fun flush() {
        lastBuffer = null
        lastTimeUs = C.TIME_UNSET
        gated = null
        super.flush()
    }
}

/** Renderers whose audio is levelled (LevellingSink, before the gate, so it hears the song through
 * the silent lead-in) and then goes through [gate]. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class TailRenderersFactory(context: Context, private val onGate: (TailGate) -> Unit) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        return LevellingSink(TailGate(sink).also(onGate)) { MusicSettings.volumeLevelling.current }
    }
}
