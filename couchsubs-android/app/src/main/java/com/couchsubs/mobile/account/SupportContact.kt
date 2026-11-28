// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.account

import java.net.URLEncoder

/**
 * How a user reaches the owner (1.0.53): a WhatsApp number and a support e-mail, both opened from the subscribe screen and
 * from the account settings. The links carry the user's "account number" (see [AccountRules.accountNumber]) so the owner finds
 * the account at once. Plain Kotlin, JVM-tested.
 */
object SupportContact {
    /** The number as the person sees and dials it. */
    const val WHATSAPP_DISPLAY = "01004816547"

    /** The same number in the international form wa.me wants (Egypt, 20, without the leading zero). */
    private const val WHATSAPP_INTERNATIONAL = "201004816547"

    const val EMAIL = "support@subtv.app"

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** `https://wa.me/<number>?text=<message>`; WhatsApp opens the chat with the message already typed. */
    fun whatsappUrl(message: String): String = "https://wa.me/$WHATSAPP_INTERNATIONAL?text=${encode(message)}"

    /** `mailto:` to the support address with the subject (which holds the account number) and the body filled in. */
    fun mailtoUri(subject: String, body: String): String = "mailto:$EMAIL?subject=${encode(subject)}&body=${encode(body)}"
}
