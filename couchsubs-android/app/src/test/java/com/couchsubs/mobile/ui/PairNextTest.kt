// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PairNextTest {
    @Test
    fun asksForTheFirstMissingThing() {
        assertEquals(PairNext.WIFI, PairNext.of(onNetwork = false, consoleKnown = false, codeComplete = false))
        assertEquals(PairNext.FIND, PairNext.of(onNetwork = true, consoleKnown = false, codeComplete = false))
        assertEquals(PairNext.CODE, PairNext.of(onNetwork = true, consoleKnown = true, codeComplete = false))
        assertEquals(PairNext.PAIR, PairNext.of(onNetwork = true, consoleKnown = true, codeComplete = true))
    }

    @Test
    fun aKnownConsoleNeverAsksForWifi() {
        // A typed address on a phone whose Wi-Fi check failed: the code is what is missing, not Wi-Fi.
        assertEquals(PairNext.CODE, PairNext.of(onNetwork = false, consoleKnown = true, codeComplete = false))
        assertEquals(PairNext.PAIR, PairNext.of(onNetwork = false, consoleKnown = true, codeComplete = true))
    }

    @Test
    fun aCodeWithoutAConsoleStillAsksForTheConsole() {
        assertEquals(PairNext.FIND, PairNext.of(onNetwork = true, consoleKnown = false, codeComplete = true))
        assertEquals(PairNext.WIFI, PairNext.of(onNetwork = false, consoleKnown = false, codeComplete = true))
    }
}
