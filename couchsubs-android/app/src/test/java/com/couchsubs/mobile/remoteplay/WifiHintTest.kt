// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.remoteplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiHintTest {
    @Test
    fun decidesHintFromWifiIpAndActiveNetwork() {
        assertEquals(WifiHint.Hint.NONE, WifiHint.decide(hasWifiIp = true, onLocalNetwork = true))
        assertEquals(WifiHint.Hint.NO_WIFI_IP, WifiHint.decide(hasWifiIp = false, onLocalNetwork = false))
        assertEquals(WifiHint.Hint.NO_WIFI_IP, WifiHint.decide(hasWifiIp = false, onLocalNetwork = true))
        assertEquals(WifiHint.Hint.INACTIVE_LOCAL_NETWORK, WifiHint.decide(hasWifiIp = true, onLocalNetwork = false))
    }

    @Test
    fun checklistTicksWhenOnWifiWithIpOrConsoleFound() {
        assertTrue(WifiHint.isChecklistReady(hasWifiIp = true, onLocalNetwork = true, consoleFound = false))
        assertFalse(WifiHint.isChecklistReady(hasWifiIp = false, onLocalNetwork = false, consoleFound = false))
        assertFalse(WifiHint.isChecklistReady(hasWifiIp = false, onLocalNetwork = true, consoleFound = false))
        assertFalse(WifiHint.isChecklistReady(hasWifiIp = true, onLocalNetwork = false, consoleFound = false))
        assertTrue(WifiHint.isChecklistReady(hasWifiIp = false, onLocalNetwork = false, consoleFound = true))
    }

    @Test
    fun overridesUnreachablePairErrorsOnlyWithoutWifiIp() {
        assertTrue(WifiHint.useNoWifiPairError(RegistrationFailure.NO_ANSWER, hasWifiIp = false))
        assertTrue(WifiHint.useNoWifiPairError(RegistrationFailure.NO_REPLY, hasWifiIp = false))
        assertTrue(WifiHint.useNoWifiPairError(RegistrationFailure.CONNECT_FAILED, hasWifiIp = false))

        assertFalse(WifiHint.useNoWifiPairError(RegistrationFailure.NO_ANSWER, hasWifiIp = true))
        assertFalse(WifiHint.useNoWifiPairError(RegistrationFailure.NO_REPLY, hasWifiIp = true))
        assertFalse(WifiHint.useNoWifiPairError(RegistrationFailure.CONNECT_FAILED, hasWifiIp = true))

        assertFalse(WifiHint.useNoWifiPairError(RegistrationFailure.WRONG_CODE, hasWifiIp = false))
        assertFalse(WifiHint.useNoWifiPairError(RegistrationFailure.WRONG_ACCOUNT, hasWifiIp = false))
        assertFalse(WifiHint.useNoWifiPairError(RegistrationFailure.PAIRING_CLOSED, hasWifiIp = false))
    }

    @Test
    fun overridesNotFoundStreamingStatusOnlyWithoutWifiIp() {
        assertTrue(WifiHint.useNoWifiStatus(DisconnectKind.NOT_FOUND, hasWifiIp = false))
        assertFalse(WifiHint.useNoWifiStatus(DisconnectKind.NOT_FOUND, hasWifiIp = true))
        assertFalse(WifiHint.useNoWifiStatus(DisconnectKind.NETWORK, hasWifiIp = false))
        assertFalse(WifiHint.useNoWifiStatus(DisconnectKind.IN_USE, hasWifiIp = false))
    }
}
