package com.bark.championsassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 招式改吃别项能力值的口径：扑击吃攻击方防御、精神冲击一类吃对手防御。 */
class MoveStatOverrideTest {
    @Test
    fun bodyPressUsesAttackerDefense() {
        assertTrue(moveUsesAttackerDefense("Body Press"))
        assertTrue(moveUsesAttackerDefense("bodypress"))
        assertFalse(moveUsesAttackerDefense("Close Combat"))
    }

    @Test
    fun psyshockFamilyUsesDefenderDefense() {
        listOf("Psyshock", "Psystrike", "Secret Sword").forEach {
            assertTrue(it, moveUsesDefenderDefense(it))
        }
        assertFalse(moveUsesDefenderDefense("Shadow Ball"))
    }

    @Test
    fun foulPlayUsesDefenderAttack() {
        assertTrue(moveUsesDefenderAttack("Foul Play"))
        assertTrue(moveUsesDefenderAttack("foulplay"))
        assertFalse(moveUsesDefenderAttack("Body Press"))
    }

    @Test
    fun speedMovesNeedBothSpeeds() {
        assertTrue(moveNeedsBothSpeeds("Gyro Ball"))
        assertTrue(moveNeedsBothSpeeds("Electro Ball"))
        assertFalse(moveNeedsBothSpeeds("Thunderbolt"))
    }

    @Test
    fun storedPowerScalesWithBoostCount() {
        assertTrue(moveUsesBoostCount("Stored Power"))
        assertTrue(moveUsesBoostCount("Power Trip"))
        assertEquals(20, storedPowerBasePower(0))
        assertEquals(120, storedPowerBasePower(5))
        assertEquals(20, storedPowerBasePower(-3))
    }

    @Test
    fun tierProfileFollowsRealDefensiveStat() {
        assertEquals(TIER_PROFILE_PHYSICAL, damageTierProfileId("Body Press", "Physical"))
        assertEquals(TIER_PROFILE_PHYSICAL, damageTierProfileId("Psyshock", "Special"))
        assertEquals(TIER_PROFILE_SPECIAL, damageTierProfileId("Shadow Ball", "Special"))
        assertEquals(TIER_PROFILE_PHYSICAL, damageTierProfileId("Close Combat", "Physical"))
    }
}
