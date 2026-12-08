package org.quesel.core.text

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DatesTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()

    private fun millis(s: String) = Instant.parse(s).toEpochMilli()

    @Test
    fun isoDateIsAnAllDayEvent() {
        val found = Dates.find("Found on 2026-12-12.", now, zone)
        assertEquals(1, found.size)
        assertEquals(millis("2026-12-12T00:00:00Z"), found[0].startMillis)
        assertTrue(found[0].allDay)
        assertEquals("2026-12-12", found[0].text)
    }

    @Test
    fun monthNameAndTimeOnOneLine() {
        val found = Dates.find("Dinner on Sat, Dec 12 at 7:30 PM", now, zone)
        assertEquals(1, found.size)
        assertEquals(millis("2026-12-12T19:30:00Z"), found[0].startMillis)
        assertTrue(!found[0].allDay)
        assertEquals("Dec 12 at 7:30 PM", found[0].text)
    }

    @Test
    fun dayFirstOrderForNumericDatesWithFourDigitYear() {
        val found = Dates.find("do 08.12.2026", now, zone)
        assertEquals(millis("2026-12-08T00:00:00Z"), found[0].startMillis)
        assertTrue(found[0].allDay)
    }

    @Test
    fun versionNumbersAreNotDates() {
        for (text in listOf("Version 1.2.10", "v2.3.14.1 released", "build 10.12.26.4", "1.08.12.26"))
            assertEquals(text, 0, Dates.find(text, now, dayFirst = true).size)
    }

    @Test
    fun twoDigitYearNumericDateUsesThisCentury() {
        val found = Dates.find("do 08.12.26", now, zone)
        assertEquals(1, found.size)
        assertEquals(millis("2026-12-08T00:00:00Z"), found[0].startMillis)
        assertTrue(found[0].allDay)
    }

    @Test
    fun monthNameDateFollowedBy24HourTimeKeepsTheTime() {
        val found = Dates.find("Deadline Dec 12 09:00", now, zone)
        assertEquals(1, found.size)
        assertEquals(millis("2026-12-12T09:00:00Z"), found[0].startMillis)
        assertTrue(!found[0].allDay)
        assertEquals("Dec 12 09:00", found[0].text)
        assertTrue(found[0].hasDate)
    }

    @Test
    fun dayMonthDateFollowedBy24HourTimeKeepsTheTime() {
        val found = Dates.find("Meeting 8 December 19:30", now, zone)
        assertEquals(1, found.size)
        assertEquals(millis("2026-12-08T19:30:00Z"), found[0].startMillis)
        assertTrue(!found[0].allDay)
    }

    @Test
    fun timeOnlyEntriesHaveNoDate() {
        val relative = Dates.find("Dinner tomorrow at 7:30 PM", now, zone)
        assertEquals(1, relative.size)
        assertTrue(!relative[0].hasDate)
        val clock = Dates.find("12:34", now, zone)
        assertEquals(1, clock.size)
        assertTrue(!clock[0].hasDate)
    }

    @Test
    fun dayFirstIsTheDefaultButMonthFirstCanBeAsked() {
        val europe = Dates.find("12/08/2026", now, zone)
        assertEquals(millis("2026-08-12T00:00:00Z"), europe[0].startMillis)
        val us = Dates.find("12/08/2026", now, zone, dayFirst = false)
        assertEquals(millis("2026-12-08T00:00:00Z"), us[0].startMillis)
    }

    @Test
    fun aTimeWithoutADateIsTodayUnlessItHasPassed() {
        val morning = Dates.find("Call at 8:15", now, zone)
        assertEquals(1, morning.size)
        assertEquals(millis("2026-12-09T08:15:00Z"), morning[0].startMillis)
        val later = Dates.find("Call at 11:15", now, zone)
        assertEquals(millis("2026-12-08T11:15:00Z"), later[0].startMillis)
    }

    @Test
    fun impossibleDatesAreIgnored() {
        assertTrue(Dates.find("Version 1.2.3, 32.13.2026", now, zone).isEmpty())
    }

    @Test
    fun dayMonthOrderAndTwoDigitYear() {
        val found = Dates.find("8 December 26", now, zone)
        assertEquals(millis("2026-12-08T00:00:00Z"), found[0].startMillis)
    }
}
