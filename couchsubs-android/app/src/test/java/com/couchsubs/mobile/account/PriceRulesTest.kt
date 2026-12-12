// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.account

import org.junit.Assert.assertEquals
import org.junit.Test

class PriceRulesTest {
    @Test
    fun egyptianNetworkShowsPounds() {
        assertEquals(PriceRegion.EGYPT, PriceRules.region("eg", "eg", "EG"))
    }

    @Test
    fun anyOtherCountryShowsDollars() {
        for (iso in listOf("sa", "ae", "kw", "ma", "iq", "us")) {
            assertEquals(iso, PriceRegion.ABROAD, PriceRules.region(iso, null, null))
        }
    }

    @Test
    fun networkWinsOverSimAndLocale() {
        assertEquals(PriceRegion.ABROAD, PriceRules.region("SA", "eg", "EG"))
        assertEquals(PriceRegion.EGYPT, PriceRules.region("eg", "sa", "SA"))
    }

    @Test
    fun emptyNetworkFallsBackToSimThenLocale() {
        assertEquals(PriceRegion.ABROAD, PriceRules.region("", "ae", "EG"))
        assertEquals(PriceRegion.ABROAD, PriceRules.region(null, "", "KW"))
    }

    @Test
    fun unknownCountryKeepsTheEgyptianList() {
        assertEquals(PriceRegion.EGYPT, PriceRules.region(null, null, null))
        assertEquals(PriceRegion.EGYPT, PriceRules.region("", " ", ""))
    }
}
