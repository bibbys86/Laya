package com.music.laya.desktop

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopSeamlessSwapTest {

    private val verdict = DesktopSeamlessSwap::verdict

    @Test
    fun `books the cut once enough is buffered ahead of the playhead`() {
        assertEquals(
            DesktopSeamlessSwap.Verdict.WAIT,
            verdict(10_000, 40_000, 1_000_000, false, 200_000),
        )
        assertEquals(
            DesktopSeamlessSwap.Verdict.READY,
            verdict(10_000, 40_000, DesktopSeamlessSwap.PREBUFFER_US, false, 200_000),
        )
    }

    @Test
    fun `a target the playhead has reached is re-aimed even when it is buffered`() {
        assertEquals(
            DesktopSeamlessSwap.Verdict.LATE,
            verdict(39_000, 40_000, 20_000_000, false, 200_000),
        )
    }

    @Test
    fun `a seek far back re-aims rather than waiting minutes for the old target`() {
        assertEquals(
            DesktopSeamlessSwap.Verdict.LATE,
            verdict(0, 150_000, 20_000_000, false, 300_000),
        )
    }

    @Test
    fun `no hand-over in the last seconds of a track`() {
        assertEquals(
            DesktopSeamlessSwap.Verdict.TOO_NEAR_END,
            verdict(150_000, 175_000, 20_000_000, false, 180_000),
        )
        // An unknown length never blocks it.
        assertEquals(
            DesktopSeamlessSwap.Verdict.READY,
            verdict(150_000, 175_000, 20_000_000, false, 0),
        )
    }

    @Test
    fun `a copy that ended with audio in hand is ready`() {
        assertEquals(DesktopSeamlessSwap.Verdict.READY, verdict(10_000, 40_000, 500_000, true, 0))
        assertEquals(DesktopSeamlessSwap.Verdict.WAIT, verdict(10_000, 40_000, 0, true, 0))
    }

    @Test
    fun `the lead grows with how long the last attempt took, within bounds`() {
        assertEquals(DesktopSeamlessSwap.MIN_LEAD_MS, DesktopSeamlessSwap.nextLead(0))
        assertEquals(28_000L, DesktopSeamlessSwap.nextLead(10_000))
        assertEquals(DesktopSeamlessSwap.MAX_LEAD_MS, DesktopSeamlessSwap.nextLead(600_000))
    }

    @Test
    fun `overshoot is trimmed per frame, and a seek-sized one is not`() {
        assertEquals(4_410 * 2, DesktopSeamlessSwap.overshootSamples(100_000, 44_100, 2))
        assertEquals(0, DesktopSeamlessSwap.overshootSamples(0, 44_100, 2))
        assertEquals(0, DesktopSeamlessSwap.overshootSamples(5_000_000, 44_100, 2))
    }

    @Test
    fun `the crossfade keeps constant power and ends on the incoming copy alone`() {
        val channels = 2
        val total = DesktopSeamlessSwap.fadeFrames(48_000)
        assertEquals(2_880, total)
        val frames = total + 100
        // Uncorrelated full-scale signals: equal power means out^2 + in^2 stays at 1.
        val outgoing = FloatArray(frames * channels) { 1f }
        val incoming = FloatArray(frames * channels) { 0f }
        val outGains = outgoing.copyOf()
        DesktopSeamlessSwap.crossfade(outGains, outGains.size, incoming, incoming.size, channels, 0, total)
        val inGains = FloatArray(frames * channels) { 0f }
        DesktopSeamlessSwap.crossfade(inGains, inGains.size, FloatArray(frames * channels) { 1f }, inGains.size, channels, 0, total)
        for (frame in 0 until frames) {
            val power = outGains[frame * 2] * outGains[frame * 2] + inGains[frame * 2] * inGains[frame * 2]
            assertTrue(abs(power - 1f) < 1e-4f, "power $power at frame $frame")
        }
        // Starts on the outgoing copy, finishes on the incoming one.
        assertTrue(outGains[0] > 0.999f)
        assertEquals(0f, outGains[(frames - 1) * 2], 1e-6f)
        assertEquals(1f, inGains[(frames - 1) * 2], 1e-6f)
    }

    @Test
    fun `a crossfade split over blocks matches one done in a single pass`() {
        val channels = 2
        val total = 1_000
        val outgoing = FloatArray(1_200 * channels) { (it % 7) / 7f }
        val incoming = FloatArray(1_200 * channels) { -(it % 5) / 5f }
        val whole = outgoing.copyOf()
        DesktopSeamlessSwap.crossfade(whole, whole.size, incoming, incoming.size, channels, 0, total)
        val split = outgoing.copyOf()
        var done = 0
        for (blockFrames in listOf(300, 450, 450)) {
            val part = split.copyOfRange(done * channels, (done + blockFrames) * channels)
            val other = incoming.copyOfRange(done * channels, (done + blockFrames) * channels)
            DesktopSeamlessSwap.crossfade(part, part.size, other, other.size, channels, done, total)
            part.copyInto(split, done * channels)
            done += blockFrames
        }
        for (i in whole.indices) assertEquals(whole[i], split[i], 1e-6f)
    }

    @Test
    fun `an incoming copy shorter than the block is silence past its end`() {
        val block = FloatArray(8) { 1f }
        DesktopSeamlessSwap.crossfade(block, 8, FloatArray(8) { 1f }, 4, 2, 10, 10)
        assertEquals(listOf(1f, 1f, 1f, 1f, 0f, 0f, 0f, 0f), block.toList())
    }

    @Test
    fun `lossless decodes thirty seconds ahead, within its memory cap`() {
        val cd = DesktopPcmFormat(44_100, 2, 4, isFloat = true)
        assertEquals(44_100 * 2 * DesktopDecodeAhead.AHEAD_SECONDS, DesktopDecodeAhead.aheadSamplesFor(cd, lossless = false))
        assertEquals(44_100 * 2 * 30, DesktopDecodeAhead.aheadSamplesFor(cd, lossless = true))
        val hiRes = DesktopPcmFormat(192_000, 2, 4, isFloat = true)
        assertEquals(DesktopDecodeAhead.LOSSLESS_AHEAD_MAX_SAMPLES, DesktopDecodeAhead.aheadSamplesFor(hiRes, lossless = true))
        // Never less than the lossy default, however high the rate.
        val extreme = DesktopPcmFormat(768_000, 2, 4, isFloat = true)
        assertEquals(768_000 * 2 * DesktopDecodeAhead.AHEAD_SECONDS, DesktopDecodeAhead.aheadSamplesFor(extreme, lossless = true))
    }
}
