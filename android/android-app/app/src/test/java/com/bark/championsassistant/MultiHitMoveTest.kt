package com.bark.championsassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MultiHitMoveTest {
    @Test
    fun variableHitMovesDefaultToTwoToFive() {
        assertEquals(2..5, multiHitRange("Scale Shot", "Rough Skin"))
        assertEquals(2..5, multiHitRange("scale-shot", null))
    }

    @Test
    fun skillLinkPinsVariableHitsToFive() {
        assertEquals(5..5, multiHitRange("Scale Shot", "Skill Link"))
        assertEquals(5..5, multiHitRange("Water Shuriken", "skilllink"))
    }

    @Test
    fun fixedHitMovesKeepTheirCount() {
        assertEquals(2..2, multiHitRange("Double Kick", null))
        assertEquals(3..3, multiHitRange("Surging Strikes", null))
        assertEquals(10..10, multiHitRange("Population Bomb", null))
    }

    @Test
    fun singleHitMoveHasNoRange() {
        assertNull(multiHitRange("Earthquake", null))
        assertNull(multiHitRange("", null))
    }
}
