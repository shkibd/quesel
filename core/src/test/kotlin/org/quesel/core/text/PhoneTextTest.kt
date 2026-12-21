package org.quesel.core.text

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTextTest {
    @Test fun phoneNumbersInCommonFormats() {
        for (s in listOf("601 234 567", "+48 601 234 567", "(022) 555-01-23", "555-0123", "1-800-555-0199",
            "020 7946 0958", "+979 1 2345 6789", "0049 30 901820"))
            assertTrue(s, PhoneText.plausible(s))
    }

    @Test fun otherDigitRunsAreNotPhoneNumbers() {
        for (s in listOf("2026-12-21", "2026-12-21 14", "21-12-2026", "2019 - 2024", "1998-2003", "10 000 000",
            "978-3-16-148410-0", "9783161484100", "12.5.1998", "123 456", "1234567890123456"))
            assertFalse(s, PhoneText.plausible(s))
    }
}
