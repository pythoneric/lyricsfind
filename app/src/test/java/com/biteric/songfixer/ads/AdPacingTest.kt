package com.biteric.songfixer.ads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdPacingTest {
    private var clock = 1_000_000L
    private val pacing = AdPacing(now = { clock })
    private fun minutes(m: Double) { clock += (m * 60_000).toLong() }

    @Test
    fun noAdInTheFirstTwoMinutes() {
        minutes(1.9)
        assertFalse(pacing.mayShow())
        minutes(0.1)
        assertTrue(pacing.mayShow())
    }

    @Test
    fun atMostOneEveryFourMinutes() {
        minutes(3.0)
        assertTrue(pacing.mayShow())
        pacing.onShown()
        minutes(3.9)
        assertFalse(pacing.mayShow())
        minutes(0.1)
        assertTrue(pacing.mayShow())
    }

    @Test
    fun askingWithoutShowingDoesNotRestartTheWait() {
        minutes(2.0)
        assertTrue(pacing.mayShow())
        assertTrue(pacing.mayShow())
    }
}
