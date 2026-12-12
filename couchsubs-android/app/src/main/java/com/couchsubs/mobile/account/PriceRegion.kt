// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.account

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Which price list the subscribe screen shows. The owner's rule: Egypt pays in EGP (plans from the server,
 * sold by hand), every other country pays in USD on subtv.app (the same plans as the site's PayPal checkout).
 */
enum class PriceRegion { EGYPT, ABROAD }

/** A USD plan as the site sells it (durationDays null = paid once, no renewal). Keep in step with PLAN_CONFIG in the "paypal" edge function. */
data class UsdPlan(val id: String, val nameRes: Int, val priceUsd: Int, val durationDays: Int?)

object PriceRules {
    const val SITE_URL = "https://subtv.app/"

    /**
     * Picks the region from the mobile network's country, then the SIM's, then the phone's region setting.
     * When none of them names a country (a Wi-Fi tablet with no region set) the screen keeps the Egyptian list,
     * which is what every user saw before this change.
     */
    fun region(networkIso: String?, simIso: String?, localeCountry: String?): PriceRegion {
        val country = listOf(networkIso, simIso, localeCountry)
            .map { it?.trim()?.lowercase(Locale.ROOT).orEmpty() }
            .firstOrNull { it.length == 2 }
            ?: return PriceRegion.EGYPT
        return if (country == "eg") PriceRegion.EGYPT else PriceRegion.ABROAD
    }

    fun region(context: Context): PriceRegion {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        return region(
            networkIso = runCatching { tm?.networkCountryIso }.getOrNull(),
            simIso = runCatching { tm?.simCountryIso }.getOrNull(),
            localeCountry = Locale.getDefault().country,
        )
    }
}
