package dev.zapstore.app.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class ActiveDaysTest {
    private fun at(date: String, hour: Int = 12) =
        LocalDate.parse(date).atStartOfDay().plusHours(hour.toLong()).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `a phone never reported is in all three periods`() {
        assertEquals("dwm", ActiveDays().label(1, at("2026-11-18")))
    }

    @Test
    fun `a second open on the same UTC day sends nothing`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-18", 1))

        assertEquals("", days.label(1, at("2026-11-18", 23)))
    }

    @Test
    fun `the next day in the same week and month is d`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-17"))

        assertEquals("d", days.label(1, at("2026-11-18")))
    }

    @Test
    fun `the first open after Sunday is dw`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-15")) // Sunday

        assertEquals("dw", days.label(1, at("2026-11-16"))) // Monday
    }

    @Test
    fun `a new month in the same week is dm`() {
        val days = ActiveDays()
        days.sent(1, at("2026-09-29")) // Tuesday

        assertEquals("dm", days.label(1, at("2026-10-01"))) // Thursday, same week
    }

    @Test
    fun `a new week and month is dwm`() {
        val days = ActiveDays()
        days.sent(1, at("2026-10-28"))

        assertEquals("dwm", days.label(1, at("2026-11-03")))
    }

    @Test
    fun `the day changes at UTC midnight`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-18", 23) + 59 * 60_000)

        assertEquals("d", days.label(1, at("2026-11-19", 0)))
    }

    @Test
    fun `a year change is a new month`() {
        val days = ActiveDays()
        days.sent(1, at("2026-12-31"))

        assertTrue("m" in days.label(1, at("2027-01-01")))
    }

    @Test
    fun `each catalog is told on its own`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-18"))

        assertEquals("", days.label(1, at("2026-11-18")))
        assertEquals("dwm", days.label(2, at("2026-11-18")))
    }

    @Test
    fun `an open is due until the catalog knows today`() {
        val days = ActiveDays()
        assertTrue(days.due(1, at("2026-11-18")))

        days.sent(1, at("2026-11-18"))
        assertFalse(days.due(1, at("2026-11-18")))
        assertTrue(days.due(1, at("2026-11-19")))
    }

    @Test
    fun `an open is due for no other catalog than the one asked`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-18"))

        assertFalse(days.due(1, at("2026-11-18")))
        assertTrue(days.due(2, at("2026-11-18")))
    }

    @Test
    fun `a try that was never answered is not due again the same day but still sends the label`() {
        val days = ActiveDays()
        days.attempt(1, at("2026-11-18", 1))

        assertFalse(days.due(1, at("2026-11-18", 2)))
        assertEquals("dwm", days.label(1, at("2026-11-18", 2)))
        assertTrue(days.due(1, at("2026-11-19", 2)))
    }

    @Test
    fun `a clock set back is already reported`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-18"))

        assertEquals("", days.label(1, at("2026-11-17")))
        assertFalse(days.due(1, at("2026-11-17")))
    }

    @Test
    fun `a forgotten catalog starts over`() {
        val days = ActiveDays()
        days.sent(1, at("2026-11-18"))
        days.attempt(1, at("2026-11-18"))

        days.forget(1)

        assertEquals("dwm", days.label(1, at("2026-11-18")))
        assertTrue(days.due(1, at("2026-11-18")))
    }

    @Test
    fun `periods are the same for every moment of a day`() {
        assertEquals(Periods.at(at("2026-11-18", 0)), Periods.at(at("2026-11-18", 23)))
    }
}
