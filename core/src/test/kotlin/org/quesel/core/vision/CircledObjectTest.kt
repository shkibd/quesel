package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box

class CircledObjectTest {
    private val circle = Box(100f, 100f, 500f, 500f)

    @Test
    fun aLooseCircleAroundOneThingMeansIt() {
        assertEquals(0, CircledObject.pick(circle, listOf(Box(180f, 180f, 420f, 420f))).index)
        assertEquals("a corner outside", 0, CircledObject.pick(circle, listOf(Box(60f, 150f, 460f, 480f))).index)
    }

    @Test
    fun whatIsMostlyOutsideOrSmallIsNotMeant() {
        assertEquals("part of something big", -1, CircledObject.pick(circle, listOf(Box(0f, 0f, 900f, 900f))).index)
        assertEquals("something small in a scene", -1, CircledObject.pick(circle, listOf(Box(200f, 200f, 300f, 300f))).index)
        assertFalse(CircledObject.pick(circle, emptyList()).several)
    }

    @Test
    fun severalThingsKeepTheCircle() {
        val pick = CircledObject.pick(circle, listOf(Box(110f, 120f, 290f, 480f), Box(310f, 120f, 490f, 480f)))
        assertEquals(-1, pick.index); assertTrue(pick.several)
    }

    @Test
    fun partsOfTheThingDoNotCount() {
        assertEquals(1, CircledObject.pick(circle, listOf(Box(200f, 130f, 400f, 340f), Box(130f, 120f, 470f, 490f))).index)
    }
}
