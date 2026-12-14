package it.caldo

import org.junit.Assert.assertEquals
import org.junit.Test

class EnergyTest {
    private fun r(ts: Long, on: Boolean, mode: String = "Auto") = Reading(ts, 20f, on, mode, 21)

    @Test fun countsOnlyHeatingTime() {
        val points = listOf(r(0, true), r(600, true), r(1800, false), r(3600, true, "Fan"), r(4200, false))
        assertEquals((600 + Energy.MAX_GAP) / 3600.0 * 1.6, Energy.kwh(points, 0, 10_000, 1.6), 1e-9)
    }

    @Test fun longGapsAreNotGuessed() {
        val points = listOf(r(0, true), r(7200, false))
        assertEquals(Energy.MAX_GAP / 3600.0 * 2.0, Energy.kwh(points, 0, 7200, 2.0), 1e-9)
    }

    @Test fun clipsToWindow() {
        val points = listOf(r(0, true), r(600, false))
        assertEquals(300 / 3600.0, Energy.kwh(points, 300, 10_000, 1.0), 1e-9)
    }

    @Test fun csvRoundTrip() {
        val x = Reading(1_700_000_000, 19.5f, true, "Auto", 21)
        assertEquals(x, Reading.parse(x.line()))
        assertEquals(null, Reading.parse("broken"))
    }
}
