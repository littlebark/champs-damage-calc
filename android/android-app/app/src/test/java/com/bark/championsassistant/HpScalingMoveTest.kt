package com.bark.championsassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HpScalingMoveTest {
    @Test
    fun eruptionScalesWithRemainingHp() {
        assertEquals(150, hpDependentPower("Eruption", 100))
        assertEquals(75, hpDependentPower("Eruption", 50))
        assertEquals(30, hpDependentPower("Water Spout", 20))
    }

    @Test
    fun hardPressUsesTargetHp() {
        assertEquals(100, hpDependentPower("Hard Press", 100))
        assertEquals(40, hpDependentPower("Hard Press", 40))
    }

    @Test
    fun flailFollowsHpBands() {
        assertEquals(20, hpDependentPower("Flail", 100))
        assertEquals(40, hpDependentPower("Flail", 50))
        assertEquals(100, hpDependentPower("Flail", 15))
        assertEquals(200, hpDependentPower("Reversal", 2))
    }

    @Test
    fun otherMovesHaveNoHpPower() {
        assertNull(hpDependentPower("Earthquake", 50))
    }
}
