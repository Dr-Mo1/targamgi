// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.service

/**
 * Pure state machine deciding whether a ConnectivityManager Wi-Fi callback should trigger a session reconnect.
 *
 * Reconnects only when:
 * - Wi-Fi became available after being lost (or after translation started with no Wi-Fi), OR
 * - A different Wi-Fi network replaced the previously active one.
 *
 * Never triggers on the initial onAvailable callback for the Wi-Fi already active at start,
 * on duplicate callbacks for the same connected network, or on capability changes.
 */
class WifiChangeTracker(hadWifiAtStart: Boolean, initialIpv4: String? = null) {
    private var activeHandle: Long? = null
    private var lost: Boolean = !hadWifiAtStart
    private var lastIpv4: String? = initialIpv4?.trim()?.takeIf { it.isNotEmpty() }

    @Synchronized
    fun onAvailable(networkHandle: Long): Boolean {
        val previous = activeHandle
        val wasLost = lost
        activeHandle = networkHandle
        lost = false
        return when {
            wasLost -> true
            previous == null -> false
            previous != networkHandle -> true
            else -> false
        }
    }

    /**
     * Called when Wi-Fi LinkProperties change (e.g. DHCP lease or band/router handoff keeping the same handle).
     * Returns true only when a previously known IPv4 changed to a different non-blank IPv4.
     */
    @Synchronized
    fun onLinkAddressChanged(ipv4: String?): Boolean {
        val next = ipv4?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val previous = lastIpv4
        lastIpv4 = next
        return previous != null && previous != next
    }

    @Synchronized
    fun onLost(networkHandle: Long) {
        if (activeHandle == null || activeHandle == networkHandle) {
            lost = true
        }
    }
}
