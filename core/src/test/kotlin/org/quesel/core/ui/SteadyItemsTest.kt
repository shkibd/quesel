package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SteadyItemsTest {
    private fun steady(before: String, after: String) = SteadyItems.of(before.toList(), after.toList()).joinToString("")

    @Test fun itemsInTheSameOrderAllStay() = assertEquals("ad", steady("abcd", "axyd"))

    @Test fun aRowThatOnlyGrowsKeepsEverything() = assertEquals("abcd", steady("abcd", "abcde"))

    @Test fun twoThatTradePlacesDoNotPassEachOther() = assertEquals("d", steady("abcd", "dxya"))

    @Test fun theLongestRowStays() = assertEquals("bcd", steady("abcd", "bcda"))

    @Test fun nothingInCommonLeavesNothing() {
        assertEquals("", steady("abc", "xyz"))
        assertEquals("", steady("", "xyz"))
        assertEquals("", steady("abc", ""))
    }
}
