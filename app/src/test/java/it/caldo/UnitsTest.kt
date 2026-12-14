package it.caldo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnitsTest {
    @Test fun celsiusKeepsHalves() {
        assertEquals("21°", degrees(21f, false))
        assertEquals("21.5°", degrees(21.5f, false))
    }

    @Test fun fahrenheitRoundsToWhole() {
        assertEquals("70°", degrees(21f, true))
        assertEquals("71°", degrees(21.5f, true))
        assertEquals("32°", degrees(0f, true))
    }

    @Test fun targetsInBothUnits() {
        assertEquals("22°C", targetText(22, false))
        assertEquals("72°F", targetText(22, true))
        assertEquals("99°F", targetText(37, true))
    }

    @Test fun pricesFromBills() {
        assertEquals(0.36, parsePrice("0,36")!!, 1e-9)
        assertEquals(0.364, parsePrice("€ 0.364")!!, 1e-9)
        assertEquals(0.18, parsePrice("$0.18")!!, 1e-9)
    }

    @Test fun nonsensePricesRejected() {
        assertNull(parsePrice(""))
        assertNull(parsePrice("0"))
        assertNull(parsePrice("abc"))
        assertNull(parsePrice("250"))
    }

    @Test fun usUsesFahrenheit() {
        assertEquals(true, "US" in Choices.FAHRENHEIT)
        assertEquals(false, "IT" in Choices.FAHRENHEIT)
    }
}
