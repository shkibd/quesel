package org.quesel.core.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadyHintTest {
    private fun trigger(
        edge: TriggerEdge = TriggerEdge.BOTTOM,
        gesture: TriggerGesture = TriggerGesture.HOLD,
        enabled: Boolean = true,
    ) = ReadyTrigger(enabled, edge, gesture)

    @Test
    fun disabledStripsDoNotDescribeAnInstructionThatCannotWork() {
        assertEquals(ReadyHint.None, ReadyHint.of(listOf(trigger(enabled = false)), bubble = false, assistant = false))
        assertEquals(ReadyHint.Bubble, ReadyHint.of(listOf(trigger(enabled = false)), bubble = true, assistant = false))
        assertEquals(ReadyHint.Assistant, ReadyHint.of(listOf(trigger(enabled = false)), bubble = true, assistant = true))
    }

    @Test
    fun oneGestureNamesItsEdgesWithoutDuplicates() {
        val hint = ReadyHint.of(
            listOf(trigger(TriggerEdge.TOP, TriggerGesture.DOUBLE), trigger(TriggerEdge.TOP, TriggerGesture.DOUBLE)),
            bubble = false, assistant = false,
        )
        assertEquals(ReadyHint.Gesture(TriggerGesture.DOUBLE, listOf(TriggerEdge.TOP)), hint)
    }

    @Test
    fun severalEdgesKeepTheirOrder() {
        val hint = ReadyHint.of(
            listOf(trigger(TriggerEdge.BOTTOM), trigger(TriggerEdge.TOP), trigger(TriggerEdge.BOTTOM)),
            bubble = false, assistant = false,
        )
        assertEquals(ReadyHint.Gesture(TriggerGesture.HOLD, listOf(TriggerEdge.BOTTOM, TriggerEdge.TOP)), hint)
    }

    @Test
    fun differentGesturesBecomeAMixedHint() {
        val hint = ReadyHint.of(
            listOf(trigger(TriggerEdge.BOTTOM, TriggerGesture.HOLD), trigger(TriggerEdge.TOP, TriggerGesture.DOUBLE)),
            bubble = false, assistant = false,
        )
        assertEquals(ReadyHint.Mixed(listOf(TriggerEdge.BOTTOM, TriggerEdge.TOP)), hint)
    }

    @Test
    fun withoutStripsTheWaysThatRemainAreChosen() {
        assertEquals(ReadyHint.Assistant, ReadyHint.of(emptyList(), bubble = true, assistant = true))
        assertEquals(ReadyHint.Bubble, ReadyHint.of(emptyList(), bubble = true, assistant = false))
        assertEquals(ReadyHint.None, ReadyHint.of(emptyList(), bubble = false, assistant = false))
    }

    @Test
    fun anEnabledStripWinsOverTheOtherWays() {
        val hint = ReadyHint.of(listOf(trigger(TriggerEdge.LEFT, TriggerGesture.SWIPE)), bubble = true, assistant = true)
        assertEquals(ReadyHint.Gesture(TriggerGesture.SWIPE, listOf(TriggerEdge.LEFT)), hint)
    }
}
