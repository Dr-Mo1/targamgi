// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import java.util.Locale

/**
 * What TV-missing alert (if any) the home or running screen should show while subtitles are set to show on the TV
 * and no TV app is connected.
 */
sealed interface TvMissingAlert {
    /** Do not show a TV alert right now. */
    data object None : TvMissingAlert

    /**
     * Subtitles are set to show on the TV, no TV app is connected, and the TV app is not known to be installed
     * (or no TV has been set up yet). Shows one clear alert with one button opening [brand]'s install screen,
     * or TV selection when [brand] is null.
     */
    data class InstallOrSetup(val brand: TvBrand?) : TvMissingAlert

    /**
     * Subtitles are set to show on the TV, the TV app was installed or connected earlier, and no TV app has
     * connected after the short wait while running. Shows the open-on-TV card (retry auto-open + install button).
     */
    data class OpenInstalled(val tv: InstalledTv) : TvMissingAlert
}

/**
 * Pure decision rules for the missing-TV-app alert on the idle home screen and the running screen (JVM-tested).
 */
object TvMissingPolicy {
    /** Short wait after translation starts before alerting that no TV app connected (gives auto-launch time to connect). */
    const val RUNNING_WAIT_MS = 8_000L

    /** Legacy SharedPreferences key (in "settings"), used as the fallback when a TV has no saved host (manual Android TV). */
    const val PREF_EVER_CONNECTED = "tvApp.everConnected"

    /** SharedPreferences StringSet key (in "settings") remembering normalized hosts of TVs whose app was installed or connected. */
    const val PREF_KNOWN_HOSTS = "tvApp.knownHosts"

    /** SharedPreferences boolean key (in "settings") marking that the one-time upgrade seed from saved [InstalledTv] has run. */
    const val PREF_KNOWN_HOSTS_SEEDED = "tvApp.knownHostsSeeded"

    /** Normalizes a TV host string for stable per-host comparison and storage. */
    fun normalizeHost(host: String?): String? =
        host?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    /**
     * One-time upgrade seed: customers updating from <= 1.0.65 who already had a TV configured in [installedTv]
     * (e.g. an LG TV where [InstalledTv.version] is blank) start with that host marked known so the idle home screen
     * does not ask them to reinstall or re-enter the TV developer code.
     *
     * Fresh installs run this once on startup while [installedTv] is null, so later picking a TV in TargetScreen
     * without installing the TV app is NOT seeded and still triggers [TvMissingAlert.InstallOrSetup].
     */
    fun seedKnownHostsForUpgrade(
        alreadySeeded: Boolean,
        installedTv: InstalledTv?,
        samsungAppSeenHost: String?,
        existingKnownHosts: Set<String> = emptySet(),
    ): Set<String> {
        val normalized = existingKnownHosts.mapNotNull(::normalizeHost).toMutableSet()
        if (alreadySeeded) return normalized
        normalizeHost(installedTv?.host)?.let(normalized::add)
        normalizeHost(samsungAppSeenHost)?.let(normalized::add)
        return normalized
    }

    /** Returns [existingKnownHosts] with [host] added (normalized) when non-blank. */
    fun recordKnownHost(existingKnownHosts: Set<String>, host: String?): Set<String> {
        val normalized = existingKnownHosts.mapNotNull(::normalizeHost).toMutableSet()
        normalizeHost(host)?.let(normalized::add)
        return normalized
    }

    /** Whether we have evidence that the TV app was already installed on the user's currently configured TV. */
    fun isAppKnownInstalled(
        installedTv: InstalledTv?,
        samsungAppSeenHost: String?,
        knownTvHosts: Set<String> = emptySet(),
        unaddressedTvConnected: Boolean = false,
    ): Boolean {
        if (installedTv == null) return unaddressedTvConnected
        val hostKey = normalizeHost(installedTv.host)
        if (hostKey != null && knownTvHosts.any { normalizeHost(it) == hostKey }) return true
        if (!installedTv.version.isNullOrBlank()) return true
        if (installedTv.brand == TvBrand.SAMSUNG &&
            !samsungAppSeenHost.isNullOrBlank() &&
            normalizeHost(samsungAppSeenHost) == hostKey
        ) return true
        return false
    }

    fun decide(
        showsOnTv: Boolean,
        demo: Boolean,
        running: Boolean,
        elapsedMs: Long,
        connectedTvs: Int,
        installedTv: InstalledTv?,
        tvName: String?,
        savedBrand: TvBrand?,
        samsungAppSeenHost: String?,
        knownTvHosts: Set<String> = emptySet(),
        unaddressedTvConnected: Boolean = false,
    ): TvMissingAlert {
        if (!showsOnTv || demo || connectedTvs > 0) return TvMissingAlert.None
        val appKnown = isAppKnownInstalled(installedTv, samsungAppSeenHost, knownTvHosts, unaddressedTvConnected)
        val brand = installedTv?.brand ?: savedBrand
        if (!running) {
            // When no TV is configured at all, SubtitlePlaceTile already shows the setup-needed alert and button;
            // do not show a duplicate card. When a TV was picked but the TV app was never installed or connected,
            // show one clear alert with a button to install it.
            val hasTvConfigured = installedTv != null || !tvName.isNullOrBlank()
            return if (hasTvConfigured && !appKnown) TvMissingAlert.InstallOrSetup(brand) else TvMissingAlert.None
        }
        if (elapsedMs < RUNNING_WAIT_MS) return TvMissingAlert.None
        return if (installedTv != null && appKnown) TvMissingAlert.OpenInstalled(installedTv)
        else TvMissingAlert.InstallOrSetup(brand)
    }
}
