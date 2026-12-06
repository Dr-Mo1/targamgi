// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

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

    /** SharedPreferences key (in "settings") remembering that a TV app has connected to this phone at least once. */
    const val PREF_EVER_CONNECTED = "tvApp.everConnected"

    /** Whether we have evidence that the TV app was already installed on the user's TV. */
    fun isAppKnownInstalled(
        installedTv: InstalledTv?,
        samsungAppSeenHost: String?,
        tvAppEverConnected: Boolean,
    ): Boolean =
        tvAppEverConnected ||
            !installedTv?.version.isNullOrBlank() ||
            (installedTv != null && installedTv.brand == TvBrand.SAMSUNG &&
                !samsungAppSeenHost.isNullOrBlank() && samsungAppSeenHost == installedTv.host)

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
        tvAppEverConnected: Boolean,
    ): TvMissingAlert {
        if (!showsOnTv || demo || connectedTvs > 0) return TvMissingAlert.None
        val appKnown = isAppKnownInstalled(installedTv, samsungAppSeenHost, tvAppEverConnected)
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
