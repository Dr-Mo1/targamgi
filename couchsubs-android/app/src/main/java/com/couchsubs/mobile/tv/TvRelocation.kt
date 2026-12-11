// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import com.couchsubs.mobile.remoteplay.ConsoleDiscovery
import com.couchsubs.mobile.remoteplay.LocalIpv4

/**
 * Pure, JVM-testable rules for self-healing a stale saved TV host (DHCP lease change or TV moved to another router/band).
 */
object TvRelocation {
    /**
     * True when we should run SSDP discovery to check if the saved TV now lives at a new address on the current Wi-Fi:
     * either the saved host is on a different subnet than the phone's real LAN interface, or launch failed as unreachable.
     */
    fun shouldRediscover(current: InstalledTv?, phone: LocalIpv4?, openProblem: TvOpenProblem?): Boolean {
        if (current == null) return false
        if (TvOpenProblem.isOtherNetwork(current.host, phone)) return true
        return openProblem == TvOpenProblem.UNREACHABLE || openProblem == TvOpenProblem.DEBUG_OFF
    }

    /**
     * Picks the replacement [FoundTv] on the current network when the saved TV moved to a new IP.
     *
     * Rules:
     * - Same brand, valid private IPv4 host.
     * - When [phone] is known, only considers TVs on the same subnet as [phone] (never relocates to another subnet).
     * - If the saved host itself still answered discovery, returns null (no relocation needed).
     * - A non-blank saved name must have one exact case-insensitive match.
     * - Without a saved name, accepts a single same-brand TV only when the move stays on the saved host's subnet.
     */
    fun pickReplacement(
        current: InstalledTv,
        savedName: String?,
        found: List<FoundTv>,
        phone: LocalIpv4?,
    ): FoundTv? {
        val sameBrand = found.filter { tv ->
            tv.brand == current.brand &&
                tv.host.isNotBlank() &&
                ConsoleDiscovery.isPrivate(tv.host) &&
                (phone == null || TvOpenProblem.networkDecision(tv.host, phone) == TvNetworkDecision.SAME)
        }
        if (sameBrand.isEmpty()) return null
        if (sameBrand.any { it.host.equals(current.host.trim(), ignoreCase = true) }) return null

        val targetName = savedName?.trim().orEmpty()
        if (targetName.isNotEmpty()) {
            val byName = sameBrand.filter { it.name.trim().equals(targetName, ignoreCase = true) }
            if (byName.size == 1) return byName.first()
            // A unicast probe cannot read the TV's name (an LG answers only as the generic "LG TV"), so a named TV that
            // moved Wi-Fi -> Ethernet would never match. Accept it only when it is the one same-brand TV seen and it stays on
            // the saved host's subnet. ponytail: no name check for unnamed probes; read the UPnP friendlyName if two TVs collide.
            val unnamed = sameBrand.singleOrNull()?.takeIf { it.name == TvDiscovery.defaultName(it.brand) } ?: return null
            if (phone != null && TvOpenProblem.networkDecision(current.host, phone) != TvNetworkDecision.SAME) return null
            return unnamed
        }
        if (phone != null && TvOpenProblem.networkDecision(current.host, phone) == TvNetworkDecision.OTHER) return null
        return sameBrand.singleOrNull()
    }

    /**
     * True when an inbound TV SSE client connecting from [peerHost] should heal a stale saved [current] TV host.
     */
    fun shouldAcceptPeerHost(
        current: InstalledTv?,
        peerHost: String?,
        phone: LocalIpv4?,
        savedHostReachable: Boolean,
        peerProbe: FoundTv?,
    ): Boolean {
        if (current == null || peerHost.isNullOrBlank()) return false
        val peer = peerHost.trim()
        if (!ConsoleDiscovery.isPrivate(peer)) return false
        if (peer.equals(current.host.trim(), ignoreCase = true)) return false
        val probe = peerProbe ?: return false
        if (savedHostReachable || probe.brand != current.brand || !probe.host.equals(peer, ignoreCase = true)) return false
        return phone == null || TvOpenProblem.networkDecision(peer, phone) == TvNetworkDecision.SAME
    }

    /**
     * True when no TV host is saved yet ([current] == null) and an inbound TV SSE client connects from a private
     * LAN peer on the same subnet as [phone] so we can adopt its host for future auto-launch.
     */
    fun shouldAdoptInboundPeer(current: InstalledTv?, peerHost: String?, phone: LocalIpv4?): Boolean {
        if (current != null || peerHost.isNullOrBlank()) return false
        val peer = peerHost.trim()
        if (!ConsoleDiscovery.isPrivate(peer)) return false
        return phone == null || TvOpenProblem.networkDecision(peer, phone) == TvNetworkDecision.SAME
    }

    /**
     * Picks a single TV to adopt when [installedTv] is null (never saved or cleared) and the user presses Translate.
     * Matches [savedBrand] when known, prefers [savedName] if unique, and never guesses among multiple TVs.
     */
    fun pickAdoptableTv(
        savedBrand: TvBrand?,
        savedName: String?,
        found: List<FoundTv>,
        phone: LocalIpv4?,
    ): FoundTv? {
        val candidates = found.filter { tv ->
            tv.host.isNotBlank() &&
                ConsoleDiscovery.isPrivate(tv.host) &&
                tv.brand != TvBrand.ANDROID_TV &&
                (savedBrand == null || tv.brand == savedBrand) &&
                (phone == null || TvOpenProblem.networkDecision(tv.host, phone) == TvNetworkDecision.SAME)
        }
        if (candidates.isEmpty()) return null
        val targetName = savedName?.trim().orEmpty()
        if (targetName.isNotEmpty()) {
            val byName = candidates.filter { it.name.trim().equals(targetName, ignoreCase = true) }
            if (byName.size == 1) return byName.first()
        }
        return candidates.singleOrNull()
    }
}
