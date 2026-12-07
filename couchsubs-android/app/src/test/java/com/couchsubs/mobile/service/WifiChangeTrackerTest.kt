// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiChangeTrackerTest {
    @Test
    fun ignoresInitialWifiAndDuplicateCallbacks() {
        val tracker = WifiChangeTracker(hadWifiAtStart = true)
        assertFalse(tracker.onAvailable(100L))
        assertFalse(tracker.onAvailable(100L))
    }

    @Test
    fun reconnectsWhenSwitchingToAnotherWifiAfterLoss() {
        val tracker = WifiChangeTracker(hadWifiAtStart = true)
        assertFalse(tracker.onAvailable(100L))
        tracker.onLost(100L)
        assertTrue(tracker.onAvailable(200L))
        assertFalse(tracker.onAvailable(200L))
    }

    @Test
    fun reconnectsOnMakeBeforeBreakWifiSwitchAndIgnoresOldNetworkLoss() {
        val tracker = WifiChangeTracker(hadWifiAtStart = true)
        assertFalse(tracker.onAvailable(100L))
        // New Wi-Fi comes up before old Wi-Fi reports lost.
        assertTrue(tracker.onAvailable(200L))
        // Losing the old Wi-Fi must not mark the new Wi-Fi as lost.
        tracker.onLost(100L)
        assertFalse(tracker.onAvailable(200L))
    }

    @Test
    fun reconnectsWhenSameWifiDropsAndComesBack() {
        val tracker = WifiChangeTracker(hadWifiAtStart = true)
        assertFalse(tracker.onAvailable(100L))
        tracker.onLost(100L)
        assertTrue(tracker.onAvailable(100L))
    }

    @Test
    fun reconnectsWhenWifiAppearsAfterStartingWithoutWifi() {
        val tracker = WifiChangeTracker(hadWifiAtStart = false)
        assertTrue(tracker.onAvailable(300L))
        assertFalse(tracker.onAvailable(300L))
    }

    @Test
    fun reconnectsIfWifiLostBeforeInitialAvailableArrived() {
        val tracker = WifiChangeTracker(hadWifiAtStart = true)
        tracker.onLost(100L)
        assertTrue(tracker.onAvailable(200L))
    }
}
