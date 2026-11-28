// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.account

import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportContactTest {
    private val number = "A1B2C3D4"
    private val message = "مرحبًا، أودّ الاشتراك في SubTV. رقم الحساب: $number"

    @Test
    fun whatsappLinkOpensTheOwnersChatWithTheAccountNumberTyped() {
        val url = SupportContact.whatsappUrl(message)
        assertTrue(url, url.startsWith("https://wa.me/201004816547?text="))
        val text = URLDecoder.decode(url.substringAfter("?text="), "UTF-8")
        assertEquals(message, text)
        assertTrue(text.contains(number))
        assertFalse("a space must be %20, not +: " + url, url.contains('+'))
    }

    @Test
    fun theDisplayedNumberIsTheSameAsTheLinkedOne() {
        // 01004816547 (as dialled in Egypt) is 201004816547 for wa.me: the same digits after the leading 0 / country code 20.
        assertEquals("01004816547", SupportContact.WHATSAPP_DISPLAY)
        assertTrue(SupportContact.whatsappUrl("x").contains("/20" + SupportContact.WHATSAPP_DISPLAY.removePrefix("0") + "?"))
    }

    @Test
    fun mailtoGoesToSupportWithTheAccountNumberInTheSubject() {
        val subject = "اشتراك SubTV — رقم الحساب: $number"
        val uri = SupportContact.mailtoUri(subject, message)
        assertTrue(uri, uri.startsWith("mailto:support@subtv.app?subject="))
        val query = uri.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals(subject, query["subject"])
        assertTrue(query.getValue("subject").contains(number))
        assertEquals(message, query["body"])
        assertEquals("support@subtv.app", SupportContact.EMAIL)
    }
}
