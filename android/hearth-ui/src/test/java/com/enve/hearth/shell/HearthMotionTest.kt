package com.enve.hearth.shell

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HearthMotionTest {
    @Test
    fun einkWinsOverEveryOtherMotionSetting() {
        assertEquals(HearthMotion.Instant, HearthMotion.of(suppressAnimations = true, reduceMotion = false))
        assertEquals(HearthMotion.Instant, HearthMotion.of(suppressAnimations = true, reduceMotion = true))
    }

    @Test
    fun reducedMotionKeepsFadesOnly() {
        assertEquals(HearthMotion.Fades, HearthMotion.of(suppressAnimations = false, reduceMotion = true))
        assertEquals(HearthMotion.Full, HearthMotion.of(suppressAnimations = false, reduceMotion = false))
    }

    @Test
    fun onlyFullMotionCarriesCovers() {
        assertTrue(HearthMotion.Full.carriesCovers)
        assertFalse(HearthMotion.Fades.carriesCovers)
        assertFalse(HearthMotion.Instant.carriesCovers)
    }

    @Test
    fun instantProfileChangesWithoutAnimation() {
        val motion = HearthMotion.Instant
        assertEquals(EnterTransition.None, motion.fadeEnter())
        assertEquals(ExitTransition.None, motion.fadeExit())
        assertEquals(EnterTransition.None, motion.deeperEnter(rtl = false))
        assertEquals(ExitTransition.None, motion.deeperExit(rtl = true))
        assertEquals(EnterTransition.None, motion.playerEnter())
        assertEquals(ExitTransition.None, motion.playerExit())
        assertEquals(EnterTransition.None, motion.calmEnter(raisePx = 24))
        assertEquals(ExitTransition.None, motion.calmExit(raisePx = 24))
    }

    @Test
    fun reducedMotionNeverSlides() {
        val motion = HearthMotion.Fades
        assertNotEquals(EnterTransition.None, motion.deeperEnter(rtl = false))
        assertEquals(motion.fadeEnter(), motion.deeperEnter(rtl = false))
        assertEquals(motion.fadeEnter(), motion.playerEnter())
    }

    @Test
    fun deeperListsEnterFromTheTrailingEdge() {
        assertEquals(300, deeperShift(900, rtl = false))
        assertEquals(-300, deeperShift(900, rtl = true))
    }
}
