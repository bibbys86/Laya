package com.music.laya.desktop

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The rules of a quality upgrade that is not heard as a break.
 *
 * The playing track used to be replaced the moment its better copy opened: the sink was flushed
 * mid-waveform (a click), the line reopened at the new rate, and the new decoder — which had only
 * just been told to seek to wherever the song had got to while it was opening — was read cold. On
 * a lossless addon that seek and its first read took fifteen seconds as a median, and the
 * read-ahead then ran dry over and over as it tried to catch up.
 *
 * Android avoids all of it by auditioning the new copy on a silent player and cutting only once
 * it is buffered past the listener. This is the desktop's version of the same: the new decoder is
 * seeked to a point ahead of the playhead, left to fill while the old copy keeps playing, and the
 * audio thread hands over when what it writes reaches that point — through a short equal-power
 * crossfade on the same open line, so the seam is neither a gap nor a click.
 */
internal object DesktopSeamlessSwap {

    /** Length of the crossfade at the seam. Long enough to hide a waveform jump, too short to hear as a mix. */
    const val FADE_MS = 60

    /** How much of the new copy must be decoded before the cut is booked. */
    const val PREBUFFER_US = 4_000_000L

    /**
     * Where the new copy is first opened, ahead of the playhead. Opening a lossless addon stream
     * and seeking in it took 17s as a median in one desktop log (1-34s), and the copy then has to
     * fill [PREBUFFER_US] on top of that, so most first attempts land with this much lead.
     */
    const val FIRST_LEAD_MS = 30_000L
    const val MIN_LEAD_MS = 8_000L
    const val MAX_LEAD_MS = 60_000L

    /** Re-aims after a target the playhead overtook before the new copy was ready. */
    const val ATTEMPTS = 3

    /** The cut must still be this far ahead of the playhead when it is booked. */
    const val MARGIN_MS = 1_500L

    /** No upgrade in the last seconds of a track: Android's rule too. */
    const val MIN_REMAINING_MS = 10_000L

    /** Give up on a copy that has not filled in this long, whatever the attempts. */
    const val MAX_WAIT_MS = 120_000L

    const val POLL_MS = 100L

    /** More overshoot than this is not a block boundary but a seek, and is not trimmed. */
    private const val MAX_OVERSHOOT_US = 1_000_000L

    enum class Verdict { READY, WAIT, LATE, TOO_NEAR_END }

    /** What to do about a copy aimed at [targetMs] with the playhead at [liveMs]. */
    fun verdict(liveMs: Long, targetMs: Long, bufferedUs: Long, reachedEnd: Boolean, durationMs: Long): Verdict {
        if (durationMs > 0 && targetMs > durationMs - MIN_REMAINING_MS) return Verdict.TOO_NEAR_END
        // Overtaken, or left far behind by a seek back: either way aimed at the wrong place.
        if (liveMs > targetMs - MARGIN_MS || targetMs - liveMs > MAX_LEAD_MS + MIN_LEAD_MS) return Verdict.LATE
        val ready = bufferedUs >= PREBUFFER_US || (reachedEnd && bufferedUs > 0)
        return if (ready) Verdict.READY else Verdict.WAIT
    }

    /** The lead for the next attempt, from how long the last one ran without filling. */
    fun nextLead(elapsedMs: Long): Long = (elapsedMs * 2 + MIN_LEAD_MS).coerceIn(MIN_LEAD_MS, MAX_LEAD_MS)

    /**
     * Interleaved samples of the new copy to drop when the old one has already been written
     * [overshootUs] past the cut — a block ends where it ends — so the two line up at the seam.
     */
    fun overshootSamples(overshootUs: Long, sampleRate: Int, channels: Int): Int {
        if (overshootUs <= 0 || overshootUs > MAX_OVERSHOOT_US || sampleRate <= 0) return 0
        return (overshootUs * sampleRate / 1_000_000L).toInt() * channels.coerceAtLeast(1)
    }

    /** Frames the crossfade lasts at [sampleRate]. */
    fun fadeFrames(sampleRate: Int): Int = (sampleRate.toLong() * FADE_MS / 1_000).toInt().coerceAtLeast(1)

    /**
     * Mixes [incoming] into [outgoing] in place, as frames `doneFrames until doneFrames + frames`
     * of an equal-power fade [totalFrames] long; past its end the block is the incoming copy alone.
     * An incoming block shorter than the outgoing one (its stream ended) is silence beyond its end.
     */
    fun crossfade(
        outgoing: FloatArray,
        count: Int,
        incoming: FloatArray?,
        incomingCount: Int,
        channels: Int,
        doneFrames: Int,
        totalFrames: Int,
    ) {
        val width = channels.coerceAtLeast(1)
        val frames = count / width
        val total = totalFrames.coerceAtLeast(1)
        for (frame in 0 until frames) {
            val t = ((doneFrames + frame + 0.5) / total).coerceIn(0.0, 1.0)
            // Exactly the incoming copy once the fade is over: cos(pi/2) is not quite zero.
            val outGain = if (t >= 1.0) 0f else cos(t * PI / 2).toFloat()
            val inGain = if (t >= 1.0) 1f else sin(t * PI / 2).toFloat()
            for (channel in 0 until width) {
                val at = frame * width + channel
                val other = if (incoming != null && at < incomingCount) incoming[at] else 0f
                outgoing[at] = outgoing[at] * outGain + other * inGain
            }
        }
    }
}
