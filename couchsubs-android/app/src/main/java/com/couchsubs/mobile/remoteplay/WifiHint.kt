// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.remoteplay

/**
 * Pure Wi-Fi clarity rules for PS5 pairing and streaming status.
 * Separates "phone is not on Wi-Fi (e.g. mobile data)" from "PS5 did not answer on the LAN".
 */
object WifiHint {
    enum class Hint {
        /** Phone has a Wi-Fi/Ethernet private IPv4 and Android's active network is Wi-Fi/Ethernet. */
        NONE,
        /** No Wi-Fi/Ethernet private IPv4 exists (Wi-Fi disconnected, mobile data only, or no local IP yet). */
        NO_WIFI_IP,
        /** A Wi-Fi/Ethernet IPv4 exists, but Android's active network is not Wi-Fi/Ethernet (e.g. mobile data took over). */
        INACTIVE_LOCAL_NETWORK,
    }

    /** Which Wi-Fi hint to show given whether a wlan/ethernet private IPv4 exists and whether the active network is local. */
    fun decide(hasWifiIp: Boolean, onLocalNetwork: Boolean): Hint = when {
        !hasWifiIp -> Hint.NO_WIFI_IP
        !onLocalNetwork -> Hint.INACTIVE_LOCAL_NETWORK
        else -> Hint.NONE
    }

    /** True when the pairing Wi-Fi checklist row should be ticked (either proven by a found PS5, or on Wi-Fi with a local IP). */
    fun isChecklistReady(hasWifiIp: Boolean, onLocalNetwork: Boolean, consoleFound: Boolean): Boolean =
        consoleFound || decide(hasWifiIp, onLocalNetwork) == Hint.NONE

    /** True when a pairing failure should show the plain "not on Wi-Fi" message instead of generic unreachable text. */
    fun useNoWifiPairError(failure: RegistrationFailure, hasWifiIp: Boolean): Boolean =
        !hasWifiIp && (failure == RegistrationFailure.NO_ANSWER ||
            failure == RegistrationFailure.NO_REPLY ||
            failure == RegistrationFailure.CONNECT_FAILED)

    /** True when a NOT_FOUND streaming disconnect should show the plain "not on Wi-Fi" status line. */
    fun useNoWifiStatus(kind: DisconnectKind, hasWifiIp: Boolean): Boolean =
        kind == DisconnectKind.NOT_FOUND && !hasWifiIp
}
