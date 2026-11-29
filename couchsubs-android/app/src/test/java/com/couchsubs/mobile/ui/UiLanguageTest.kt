// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

/** Check actual Android resources, not a second list of translated copy. */
class UiLanguageTest {
    private val root = File(System.getProperty("targamgi.repoRoot", ".."))
    private val main = File(root, "couchsubs-android/app/src/main")
    private val placeholder = Regex("%([0-9]+\\$)?[ds]")
    private val address = Regex("(?:https?://[^\\s]+|(?:[a-zA-Z0-9-]+\\.)+(?:com|net|org|dev)(?:/[^\\s]*)?)")

    private fun strings(locale: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val nodes = factory.newDocumentBuilder().parse(File(main, "res/$locale/strings.xml")).getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            val name = node.attributes.getNamedItem("name").nodeValue
            assertFalse("Duplicate resource: $locale/$name", result.containsKey(name))
            result[name] = node.textContent
        }
        return result
    }

    /** `<plurals>`: name to quantity to text (1.0.53: every day count is a plural). */
    private fun plurals(locale: String): Map<String, Map<String, String>> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val nodes = factory.newDocumentBuilder().parse(File(main, "res/$locale/strings.xml")).getElementsByTagName("plurals")
        val result = linkedMapOf<String, Map<String, String>>()
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            val items = node.childNodes
            val forms = linkedMapOf<String, String>()
            for (i in 0 until items.length) {
                val item = items.item(i)
                if (item.nodeName == "item") forms[item.attributes.getNamedItem("quantity").nodeValue] = item.textContent
            }
            result[node.attributes.getNamedItem("name").nodeValue] = forms
        }
        return result
    }

    /** CLDR plural categories of Arabic (the rule Android's getQuantityString applies for the "ar" locale). */
    private fun arabicCategory(n: Int): String = when {
        n == 0 -> "zero"
        n == 1 -> "one"
        n == 2 -> "two"
        n % 100 in 3..10 -> "few"
        n % 100 in 11..99 -> "many"
        else -> "other"
    }

    private fun arabicDays(n: Int): String = plurals("values").getValue("days_count").getValue(arabicCategory(n)).replace("%d", n.toString())

    @Test fun arabicUiHasNoLatinLabels() {
        // "SubTV" is the product name (1.0.48). The WhatsApp number and the support address are constants in SupportContact, not text.
        // "Host PC IP" is the field's name as the Samsung TV itself prints it (1.0.56 live checklist).
        val offenders = strings("values").filterValues { value ->
            val copy = address.replace(placeholder.replace(value, ""), "").replace("DrMo", "").replace("SubTV", "").replace("Host PC IP", "")
            copy.any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
        }.keys + plurals("values").filterValues { forms ->
            forms.values.any { value -> placeholder.replace(value.replace("%d", ""), "").any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN } }
        }.keys
        assertTrue("Latin letters in Arabic resources: ${offenders.joinToString()}", offenders.isEmpty())
    }

    @Test fun noPlaceholderContactIsLeftInTheApp() {
        val sources = listOf("res/values/strings.xml", "res/values-en/strings.xml", "java/com/couchsubs/mobile/ui/AccountScreens.kt")
        for (path in sources) assertFalse("TODO_CONTACT left in $path", File(main, path).readText().contains("TODO_CONTACT"))
        assertFalse(strings("values").containsKey("subscribe_contact"))
        assertFalse(strings("values").containsKey("subscribe_contact_pending"))
        assertFalse(strings("values-en").containsKey("subscribe_contact"))
    }

    @Test fun contactMessagesCarryTheAccountNumber() {
        for (locale in listOf("values", "values-en")) {
            val s = strings(locale)
            assertTrue(s.getValue("contact_message").contains("%1\$s"))
            assertTrue(s.getValue("contact_email_subject").contains("%1\$s"))
            assertFalse(s.getValue("contact_message_no_number").contains("%"))
        }
        // The Arabic message is Modern Standard and names the "account number" the way the app shows it.
        assertTrue(strings("values").getValue("contact_message").contains("رقم الحساب"))
        assertTrue(strings("values").getValue("contact_email_subject").contains("رقم الحساب"))
    }

    @Test fun arabicDaysAgreeWithTheNumber() {
        val expected = mapOf(
            0 to "لا أيام", 1 to "يوم واحد", 2 to "يومان", 3 to "3 أيام", 7 to "7 أيام", 10 to "10 أيام",
            11 to "11 يومًا", 15 to "15 يومًا", 30 to "30 يومًا", 99 to "99 يومًا",
            100 to "100 يوم", 101 to "101 يوم", 102 to "102 يوم", 103 to "103 أيام", 111 to "111 يومًا", 200 to "200 يوم",
            540 to "540 يومًا", 1000 to "1000 يوم", 1003 to "1003 أيام",
        )
        for ((n, text) in expected) assertEquals("days=$n", text, arabicDays(n))
    }

    @Test fun arabicPluralsHaveEveryForm() {
        val all = setOf("zero", "one", "two", "few", "many", "other")
        for ((name, forms) in plurals("values")) assertEquals("Arabic plural $name", all, forms.keys)
        // English needs one and other only; both carry the number.
        val english = plurals("values-en").getValue("days_count")
        assertEquals(setOf("one", "other"), english.keys)
        assertTrue(english.values.all { it.contains("%d") })
    }

    @Test fun arabicUiNeverPrintsADayCountWithAFixedNoun() {
        val fixedNoun = Regex("%(?:[0-9]+\\$)?d\\s*(?:يوم|يومًا|أيام|يومان)")
        val offenders = strings("values").filterValues { fixedNoun.containsMatchIn(it) }.keys
        assertTrue("Day counts must come from plurals/days_count: ${offenders.joinToString()}", offenders.isEmpty())
        val english = strings("values-en").filterValues { Regex("%(?:[0-9]+\\$)?d\\s*days?\\b").containsMatchIn(it) }.keys
        assertTrue("Day counts must come from plurals/days_count: ${english.joinToString()}", english.isEmpty())
    }

    @Test fun priceLineUsesTheEgyptianPoundAbbreviationAndPluralDays() {
        val line = strings("values").getValue("subscribe_plan_line")
        assertTrue(line.contains("ج.م"))
        assertFalse(line.contains("جنيه"))
        assertTrue(line.contains("%3\$s"))
        assertTrue(strings("values-en").getValue("subscribe_plan_line").contains("%3\$s"))
    }

    @Test fun englishUiHasNoArabicLabels() {
        val english = strings("values-en")
        val fallbacks = strings("values").filterKeys { it !in english && it != "launcher_label" }
        val offenders = (fallbacks + english).filterValues { value ->
            value.any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.ARABIC }
        }.keys + plurals("values-en").filterValues { forms ->
            forms.values.any { value -> value.any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.ARABIC } }
        }.keys
        assertTrue("Arabic letters in English resources: ${offenders.joinToString()}", offenders.isEmpty())
    }

    @Test fun translatedResourcesKeepTheSamePlaceholders() {
        val arabic = strings("values")
        val english = strings("values-en")
        val offenders = english.keys.filter { name ->
            name !in arabic || placeholder.findAll(arabic.getValue(name)).map { it.value }.toList().sorted() !=
                placeholder.findAll(english.getValue(name)).map { it.value }.toList().sorted()
        }
        assertTrue("Missing resource or changed placeholders: ${offenders.joinToString()}", offenders.isEmpty())
    }

    @Test fun launcherKeepsItsOwnLabel() {
        // 1.0.48: the visible name is SubTV in both languages; the launcher label stays a single resource in the default locale.
        assertEquals("SubTV", strings("values")["launcher_label"])
        assertFalse(strings("values-en").containsKey("launcher_label"))
        assertEquals("SubTV", strings("values")["app_name"])
        assertEquals("SubTV", strings("values-en")["app_name"])
        assertTrue(File(main, "AndroidManifest.xml").readText().contains("android:label=\"@string/launcher_label\""))
    }
}
