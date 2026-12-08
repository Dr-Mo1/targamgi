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

    @Test
    fun installHintExplainsPhoneIpEmptyAddressClosedPortAndMissingWirelessPort() {
        assertEquals(
            AndroidTvInstallHint.PHONE_ADDRESS,
            AndroidTvInstallHint.of("192.168.1.5", "192.168.1.5", wireless = false, tvFoundOnNetwork = true, debugOn = false, portGiven = false),
        )
        assertEquals(
            AndroidTvInstallHint.EMPTY_ADDRESS,
            AndroidTvInstallHint.of("", "192.168.1.5", wireless = false, tvFoundOnNetwork = false, debugOn = false, portGiven = false),
        )
        assertEquals(
            AndroidTvInstallHint.DEBUG_OFF_SUGGEST_WIRELESS,
            AndroidTvInstallHint.of("192.168.1.10", "192.168.1.5", wireless = false, tvFoundOnNetwork = true, debugOn = false, portGiven = false),
        )
        assertEquals(
            AndroidTvInstallHint.WIRELESS_PORT_MISSING,
            AndroidTvInstallHint.of("192.168.1.10", "192.168.1.5", wireless = true, tvFoundOnNetwork = true, debugOn = false, portGiven = false),
        )
        assertEquals(
            AndroidTvInstallHint.NONE,
            AndroidTvInstallHint.of("192.168.1.10", "192.168.1.5", wireless = false, tvFoundOnNetwork = true, debugOn = true, portGiven = false),
        )
        assertEquals(
            AndroidTvInstallHint.NONE,
            AndroidTvInstallHint.of("192.168.1.10:41235", "192.168.1.5", wireless = true, tvFoundOnNetwork = true, debugOn = false, portGiven = true),
        )
    }
}
