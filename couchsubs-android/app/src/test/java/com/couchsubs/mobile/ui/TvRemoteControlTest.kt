// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.ui

import com.couchsubs.mobile.core.SubtitlePlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvRemoteControlTest {
    @Test
    fun positionStepsAndClampsMatchTvBounds() {
        assertEquals(10, TvRemoteControl.nudgePosition(7, +1))
        assertEquals(4, TvRemoteControl.nudgePosition(7, -1))
        // Clamps to 3..85 (matches TV BOTTOM_MIN_PERCENT = 3 and max 85).
        assertEquals(3, TvRemoteControl.nudgePosition(4, -1))
        assertEquals(3, TvRemoteControl.nudgePosition(0, -1))
        assertEquals(85, TvRemoteControl.nudgePosition(84, +1))
        assertEquals(85, TvRemoteControl.nudgePosition(85, +1))
        assertEquals(3, TvRemoteControl.clampPosition(0))
        assertEquals(85, TvRemoteControl.clampPosition(100))
    }

    @Test
    fun scaleStepsAndClampsMatchSettingsRange() {
        assertEquals(110, TvRemoteControl.stepScale(100, +1))
        assertEquals(90, TvRemoteControl.stepScale(100, -1))
        assertEquals(40, TvRemoteControl.stepScale(40, -1))
        assertEquals(40, TvRemoteControl.stepScale(45, -1))
        assertEquals(160, TvRemoteControl.stepScale(155, +1))
        assertEquals(160, TvRemoteControl.stepScale(160, +1))
    }

    @Test
    fun repeatRateIsLimitedToAtMostSixPerSecond() {
        val perSecond = 1000.0 / TvRemoteControl.REPEAT_INTERVAL_MS
        assertTrue("Repeat rate should be <= 6/s, was $perSecond", perSecond <= 6.0)
        assertTrue(TvRemoteControl.REPEAT_INITIAL_DELAY_MS >= TvRemoteControl.REPEAT_INTERVAL_MS)
    }

    @Test
    fun positionMovementAllowedOnlyInFixedMode() {
        assertTrue(TvRemoteControl.canMovePosition(SubtitlePlacement.FIXED))
        assertFalse(TvRemoteControl.canMovePosition(SubtitlePlacement.COVER))
        assertFalse(TvRemoteControl.canMovePosition(SubtitlePlacement.ABOVE))
        assertFalse(TvRemoteControl.canMovePosition(SubtitlePlacement.BELOW))
    }

    @Test
    fun autoPositionSampleThrottledAndSkippedWhileRunningOrPreviewing() {
        assertTrue(TvRemoteControl.shouldShowPositionSample(running = false, previewing = false, nowMs = 1000L, lastSampleMs = 0L))
        assertFalse(TvRemoteControl.shouldShowPositionSample(running = false, previewing = false, nowMs = 4000L, lastSampleMs = 1000L))
        assertTrue(TvRemoteControl.shouldShowPositionSample(running = false, previewing = false, nowMs = 7000L, lastSampleMs = 1000L))
        assertFalse(TvRemoteControl.shouldShowPositionSample(running = true, previewing = false, nowMs = 99_000L, lastSampleMs = 0L))
        assertFalse(TvRemoteControl.shouldShowPositionSample(running = false, previewing = true, nowMs = 99_000L, lastSampleMs = 0L))
    }

    @Test
    fun previewStepsCycleCleanly() {
        val count = TvRemoteControl.PREVIEW_STEPS.size
        assertTrue(count >= 4)
        assertEquals(1, TvRemoteControl.nextPreviewIndex(0, count))
        assertEquals(0, TvRemoteControl.nextPreviewIndex(count - 1, count))
        assertEquals(0, TvRemoteControl.nextPreviewIndex(0, 0))
    }

    @Test
    fun backgroundDarknessStepsAndClampsBetweenZeroAndHundred() {
        assertEquals(90, TvRemoteControl.BACKGROUND_DEFAULT)
        assertEquals(100, TvRemoteControl.stepBackground(90, +1))
        assertEquals(100, TvRemoteControl.stepBackground(100, +1))
        assertEquals(80, TvRemoteControl.stepBackground(90, -1))
        assertEquals(0, TvRemoteControl.stepBackground(5, -1))
        assertEquals(0, TvRemoteControl.clampBackground(-10))
        assertEquals(100, TvRemoteControl.clampBackground(150))
    }
}
