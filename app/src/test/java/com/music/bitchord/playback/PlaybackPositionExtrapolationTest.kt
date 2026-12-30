package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests for [extrapolatePosition], which estimates a frozen playback position
 * forward by elapsed time at the actual playback speed.
 *
 * When Media3 reports a stale position over Bluetooth (unchanged from the last
 * 500 ms poll), the song has still been playing. The extrapolation advances the
 * last known position at the observed playback speed. If the speed changed during
 * the stale interval, the elapsed time is split at the last speed observation
 * point so each segment uses the correct speed.
 */
class PlaybackPositionExtrapolationTest {

    private val sec = 1_000_000_000L // nanoseconds in one second

    @Test
    fun `constant 1x speed extrapolates at normal rate`() {
        // Position anchored at 10000 ms at t=0, speed 1.0x, now t=500 ms
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 1.0f,
            lastSpeedAtNanos = 0L,
            currentSpeed = 1.0f,
            now = 500_000_000L,
        )
        assertEquals(10_500, result)
    }

    @Test
    fun `constant half speed extrapolates at half rate`() {
        // Position anchored at 10000 ms at t=0, speed 0.5x, now t=500 ms
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 0.5f,
            lastSpeedAtNanos = 0L,
            currentSpeed = 0.5f,
            now = 500_000_000L,
        )
        assertEquals(10_250, result)
    }

    @Test
    fun `constant one and a half speed extrapolates faster`() {
        // Position anchored at 10000 ms at t=0, speed 1.5x, now t=500 ms
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 1.5f,
            lastSpeedAtNanos = 0L,
            currentSpeed = 1.5f,
            now = 500_000_000L,
        )
        assertEquals(10_750, result)
    }

    @Test
    fun `constant 2x speed extrapolates at double rate`() {
        // Position anchored at 10000 ms at t=0, speed 2.0x, now t=500 ms
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 2.0f,
            lastSpeedAtNanos = 0L,
            currentSpeed = 2.0f,
            now = 500_000_000L,
        )
        assertEquals(11_000, result)
    }

    @Test
    fun `zero elapsed time returns the anchored position unchanged`() {
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 1.0f,
            lastSpeedAtNanos = 0L,
            currentSpeed = 1.0f,
            now = 0L,
        )
        assertEquals(10_000, result)
    }

    @Test
    fun `speed change mid-interval splits elapsed time at last speed observation`() {
        // Position anchored at 10000 ms at t=0 with speed 1.0x.
        // Speed observed again at t=500 ms (still 1.0x), then changed to 2.0x by t=1000 ms.
        // First 500 ms at 1.0x = 500 ms of song, next 500 ms at 2.0x = 1000 ms of song.
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 1.0f,
            lastSpeedAtNanos = 500_000_000L,
            currentSpeed = 2.0f,
            now = 1_000_000_000L,
        )
        assertEquals(11_500, result)
    }

    @Test
    fun `speed change right at anchor uses new speed for entire interval`() {
        // Position anchored at 10000 ms at t=0 with speed 1.0x.
        // Speed changed to 2.0x at the same moment (t=0), now t=500 ms.
        // Entire 500 ms at 2.0x = 1000 ms of song.
        val result = extrapolatePosition(
            lastPosition = 10_000,
            lastPositionAtNanos = 0L,
            lastSpeed = 1.0f,
            lastSpeedAtNanos = 0L,
            currentSpeed = 2.0f,
            now = 500_000_000L,
        )
        assertEquals(11_000, result)
    }

    @Test
    fun `multiple speed observations accumulate correctly`() {
        // Position anchored at 0 ms at t=0 with speed 1.5x.
        // Speed observed at t=2s (1.5x), now t=3s with speed 2.0x.
        // 0-2s at 1.5x = 3000 ms, 2-3s at 2.0x = 2000 ms.
        val result = extrapolatePosition(
            lastPosition = 0,
            lastPositionAtNanos = 0L,
            lastSpeed = 1.5f,
            lastSpeedAtNanos = 2_000_000_000L,
            currentSpeed = 2.0f,
            now = 3_000_000_000L,
        )
        assertEquals(5_000, result)
    }
}
