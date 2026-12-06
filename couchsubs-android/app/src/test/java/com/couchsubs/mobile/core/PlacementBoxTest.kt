// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementBoxTest {
    @Test
    fun testSubtitleSuppliesBoxOnlyForAnchoredModes() {
        val sample = TestSubtitle.SAMPLE_BOX
        assertEquals(sample, TestSubtitle.boxFor(SubtitlePlacement.COVER))
        assertEquals(sample, TestSubtitle.boxFor(SubtitlePlacement.ABOVE))
        assertEquals(sample, TestSubtitle.boxFor(SubtitlePlacement.BELOW))
        assertNull(TestSubtitle.boxFor(SubtitlePlacement.FIXED))
        // Must sit above the TV's 0.88 flip threshold so Below does not silently flip to Above during testing.
        assertTrue(sample.bottom <= PlacementBox.TV_FLIP_BOTTOM)
        assertTrue(sample.top >= PlacementBox.TV_FLIP_TOP)
    }

    @Test
    fun versionParsingAndWideGapGating() {
        assertEquals(listOf(0, 9, 134), PlacementBox.parseVersion("0.9.134"))
        assertNull(PlacementBox.parseVersion(null))
        assertNull(PlacementBox.parseVersion(""))
        assertNull(PlacementBox.parseVersion("0.9..1"))
        assertNull(PlacementBox.parseVersion("0.9.134-beta"))

        assertTrue(PlacementBox.compareVersions("0.9.134", "0.9.90") > 0)
        assertTrue(PlacementBox.compareVersions("0.9.89", "0.9.90") < 0)
        assertEquals(0, PlacementBox.compareVersions("1.0", "1.0.0"))

        assertFalse(PlacementBox.hasWideGap(null))
        assertFalse(PlacementBox.hasWideGap("0.9.64"))
        assertFalse(PlacementBox.hasWideGap("0.9.69"))
        assertFalse(PlacementBox.hasWideGap("0.9.89"))
        assertTrue(PlacementBox.hasWideGap("0.9.90"))
        assertTrue(PlacementBox.hasWideGap("0.9.134"))
        assertTrue(PlacementBox.hasWideGap("1.0.0"))
    }

    @Test
    fun invalidAndNullBoxesReturnNull() {
        assertNull(PlacementBox.forTv(null, SubtitlePlacement.COVER, "0.9.134"))
        assertNull(PlacementBox.forTv(TextBox(0.5, 0.5, 0.5, 0.6), SubtitlePlacement.COVER, "0.9.134"))
        assertNull(PlacementBox.forTv(TextBox(0.6, 0.5, 0.4, 0.6), SubtitlePlacement.COVER, "0.9.134"))
        assertNull(PlacementBox.forTv(TextBox(Double.NaN, 0.5, 0.7, 0.6), SubtitlePlacement.COVER, "0.9.134"))
    }

    @Test
    fun killSwitchDisablesShapingButKeepsClamping() {
        val box = TextBox(0.30, 0.86, 0.70, 0.92)
        assertEquals(box, PlacementBox.forTv(box, SubtitlePlacement.COVER, "0.9.134", enabled = false))
        assertEquals(box, PlacementBox.forTv(box, SubtitlePlacement.ABOVE, "0.9.134", enabled = false))
        assertEquals(
            TextBox(0.0, 0.80, 1.0, 1.0),
            PlacementBox.forTv(TextBox(-0.2, 0.80, 1.3, 1.1), SubtitlePlacement.COVER, "0.9.134", enabled = false),
        )
    }

    @Test
    fun coverInflatesClampsAndCapsArea() {
        val raw = TextBox(0.30, 0.86, 0.70, 0.92)
        val shaped = PlacementBox.forTv(raw, SubtitlePlacement.COVER, "0.9.134")!!
        // padY = 0.010 + 0.15 * 0.06 = 0.019; padX = 0.008
        assertEquals(0.292, shaped.left, 1e-6)
        assertEquals(0.841, shaped.top, 1e-6)
        assertEquals(0.708, shaped.right, 1e-6)
        assertEquals(0.939, shaped.bottom, 1e-6)

        // Clamps strictly to [0, 1] at screen boundaries.
        val edge = PlacementBox.forTv(TextBox(0.002, 0.95, 0.998, 0.995), SubtitlePlacement.COVER, "0.9.134")!!
        assertEquals(0.0, edge.left, 1e-6)
        assertEquals(1.0, edge.right, 1e-6)
        assertEquals(1.0, edge.bottom, 1e-6)
        assertTrue(edge.top >= 0.0 && edge.top < edge.bottom)

        // Caps total area at MAX_BOX_AREA (0.4).
        val nearCap = TextBox(0.10, 0.30, 0.90, 0.79) // area = 0.392
        val capped = PlacementBox.forTv(nearCap, SubtitlePlacement.COVER, "0.9.134")!!
        assertTrue("Area should stay <= 0.4, was ${SubtitleServer.area(capped)}", SubtitleServer.area(capped) <= SubtitleServer.MAX_BOX_AREA + 1e-9)
        assertTrue(capped.left <= nearCap.left && capped.right >= nearCap.right)
        assertTrue(capped.top <= nearCap.top && capped.bottom >= nearCap.bottom)

        // Already over MAX_BOX_AREA: never grows further.
        val huge = TextBox(0.05, 0.20, 0.95, 0.75) // area = 0.495
        assertEquals(huge, PlacementBox.forTv(huge, SubtitlePlacement.COVER, "0.9.134"))
    }

    @Test
    fun abovePullsTopEdgeOnlyOnWideGapTvAndOutsideFlipZone() {
        val raw = TextBox(0.30, 0.86, 0.70, 0.92)
        // Old/unknown TV: skipped.
        assertEquals(raw, PlacementBox.forTv(raw, SubtitlePlacement.ABOVE, tvVersion = null))
        assertEquals(raw, PlacementBox.forTv(raw, SubtitlePlacement.ABOVE, tvVersion = "0.9.64"))
        // Modern TV (0.9.134): top pulled down by 0.016 -> 0.876.
        val shaped = PlacementBox.forTv(raw, SubtitlePlacement.ABOVE, tvVersion = "0.9.134")!!
        assertEquals(0.30, shaped.left, 1e-6)
        assertEquals(0.876, shaped.top, 1e-6)
        assertEquals(0.70, shaped.right, 1e-6)
        assertEquals(0.92, shaped.bottom, 1e-6)

        // In TV flip zone (top < 0.12): untouched.
        val high = TextBox(0.30, 0.08, 0.70, 0.14)
        assertEquals(high, PlacementBox.forTv(high, SubtitlePlacement.ABOVE, tvVersion = "0.9.134"))

        // Very thin box: never collapses or inverts (bottom > top).
        val thin = TextBox(0.30, 0.86, 0.70, 0.865)
        val thinShaped = PlacementBox.forTv(thin, SubtitlePlacement.ABOVE, tvVersion = "0.9.134")!!
        assertTrue(thinShaped.bottom > thinShaped.top)
        assertEquals(thin.bottom - PlacementBox.MIN_SPAN, thinShaped.top, 1e-6)
    }

    @Test
    fun belowPullsBottomEdgeOnlyOnWideGapTvAndOutsideFlipZone() {
        val raw = TextBox(0.30, 0.78, 0.70, 0.84)
        // Old/unknown TV: skipped.
        assertEquals(raw, PlacementBox.forTv(raw, SubtitlePlacement.BELOW, tvVersion = null))
        assertEquals(raw, PlacementBox.forTv(raw, SubtitlePlacement.BELOW, tvVersion = "0.9.64"))
        // Modern TV (0.9.134): bottom pulled up by 0.016 -> 0.824.
        val shaped = PlacementBox.forTv(raw, SubtitlePlacement.BELOW, tvVersion = "0.9.134")!!
        assertEquals(0.30, shaped.left, 1e-6)
        assertEquals(0.78, shaped.top, 1e-6)
        assertEquals(0.70, shaped.right, 1e-6)
        assertEquals(0.824, shaped.bottom, 1e-6)

        // In TV flip zone (bottom > 0.88): untouched.
        val low = TextBox(0.30, 0.86, 0.70, 0.92)
        assertEquals(low, PlacementBox.forTv(low, SubtitlePlacement.BELOW, tvVersion = "0.9.134"))

        // Very thin box: never collapses or inverts (bottom > top).
        val thin = TextBox(0.30, 0.78, 0.70, 0.785)
        val thinShaped = PlacementBox.forTv(thin, SubtitlePlacement.BELOW, tvVersion = "0.9.134")!!
        assertTrue(thinShaped.bottom > thinShaped.top)
        assertEquals(thin.top + PlacementBox.MIN_SPAN, thinShaped.bottom, 1e-6)
    }

    @Test
    fun fixedLeavesBoxUnchanged() {
        val raw = TextBox(0.30, 0.86, 0.70, 0.92)
        assertEquals(raw, PlacementBox.forTv(raw, SubtitlePlacement.FIXED, tvVersion = "0.9.134"))
    }
}
