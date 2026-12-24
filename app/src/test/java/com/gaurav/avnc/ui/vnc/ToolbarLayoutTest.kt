/*
 * Copyright (c) 2026  AVNC Contributors.
 *
 * SPDX-License-Identifier:  GPL-3.0-or-later
 *
 * See COPYING.txt for more details.
 */

package com.gaurav.avnc.ui.vnc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarLayoutTest {

    @Test
    fun openerButtonYClampsSafelyAcrossEdgeCases() {
        // Normal centered position
        assertEquals(1200f, Toolbar.calculateOpenerBtnY(2400, 96, 13, 13, 0.5f), 0.01f)

        // Clamped to top and bottom margins
        assertEquals(13f, Toolbar.calculateOpenerBtnY(2400, 96, 13, 13, -0.5f), 0.01f)
        assertEquals(2291f, Toolbar.calculateOpenerBtnY(2400, 96, 13, 13, 1.5f), 0.01f)

        // Non-finite bias falls back to center instead of moving off-screen
        assertEquals(1200f, Toolbar.calculateOpenerBtnY(2400, 96, 13, 13, Float.NaN), 0.01f)
        assertEquals(1200f, Toolbar.calculateOpenerBtnY(2400, 96, 13, 13, Float.POSITIVE_INFINITY), 0.01f)

        // Zero or cramped parent height never throws or goes negative
        assertEquals(13f, Toolbar.calculateOpenerBtnY(0, 96, 13, 13, 0.5f), 0.01f)
        assertEquals(13f, Toolbar.calculateOpenerBtnY(80, 96, 13, 13, 0.8f), 0.01f)
    }

    @Test
    fun swipeExclusionPadsInImmersiveMode() {
        val range = Toolbar.calculateSwipeExclusionRange(
                toolbarTop = 900,
                toolbarBottom = 1500,
                containerHeight = 2400,
                maxNonImmersiveHeight = 525,
                isImmersive = true
        )
        // padding = (2400 - 600) / 6 = 300
        assertEquals(600, range.first)
        assertEquals(1800, range.last)
    }

    @Test
    fun swipeExclusionCentersWithin200dpCapOutsideImmersiveMode() {
        val range = Toolbar.calculateSwipeExclusionRange(
                toolbarTop = 300,
                toolbarBottom = 1100,
                containerHeight = 1400,
                maxNonImmersiveHeight = 525,
                isImmersive = false,
                anchorCenterY = 700
        )
        assertEquals(525, range.last - range.first)
        assertEquals(438, range.first)
        assertEquals(963, range.last)
        assertTrue(700 in range)
    }

    @Test
    fun swipeExclusionHandlesEmptyInputs() {
        assertTrue(Toolbar.calculateSwipeExclusionRange(100, 100, 1000, 525, false).isEmpty())
        assertTrue(Toolbar.calculateSwipeExclusionRange(100, 300, 0, 525, true).isEmpty())
    }
}
