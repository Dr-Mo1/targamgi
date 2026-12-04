// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidTvNextTest {
    private fun next(tv: Boolean = true, wireless: Boolean = false, debug: Boolean = false, port: Boolean = false, pair: Boolean = false) =
        AndroidTvNext.of(tv, wireless, debug, port, pair)

    @Test
    fun networkModeAsksForTheTvThenDebuggingThenInstall() {
        assertEquals(AndroidTvNext.FIND, next(tv = false))
        assertEquals(AndroidTvNext.DEBUG, next())
        assertEquals(AndroidTvNext.INSTALL, next(debug = true))
    }

    @Test
    fun wirelessModeAsksForTheAddressThenTheCodeThenInstall() {
        assertEquals(AndroidTvNext.FIND, next(tv = false, wireless = true))
        assertEquals(AndroidTvNext.WIRELESS_ADDRESS, next(wireless = true))
        assertEquals(AndroidTvNext.WIRELESS_PAIR, next(wireless = true, port = true))
        assertEquals(AndroidTvNext.INSTALL, next(wireless = true, port = true, pair = true))
    }
}
