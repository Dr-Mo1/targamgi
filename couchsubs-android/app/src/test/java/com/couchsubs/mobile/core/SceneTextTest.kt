// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Altyazı alanına düşen tabela ve tişört yazısı çevrilmez (X bildirimleri, beta.73, GTA 6). Örnekler ortak deneme
 * dosyasından (fixtures/scene-text.json, core/Tests/CouchSubsCoreTests/Fixtures kopyası; Mac SceneTextTests.swift ve
 * Windows SceneTextTests.cs aynı dosyayı okur).
 */
class SceneTextTest {
    private fun box(array: JSONArray) = TextBox(array.getDouble(0), array.getDouble(1), array.getDouble(2), array.getDouble(3))

    private fun reading(array: JSONArray) = Reading((0 until array.length()).map { j ->
        val line = array.getJSONObject(j)
        val words = line.optJSONArray("words")?.let { list ->
            (0 until list.length()).map { k ->
                val word = list.getJSONObject(k)
                TextWord(word.getString("text"), box(word.getJSONArray("box")))
            }
        }
        TextLine(line.getString("text"), box(line.getJSONArray("box")), words = words,
            confidence = if (line.has("confidence")) line.getDouble("confidence").toFloat() else null)
    })

    @Test
    fun sharedVectors() {
        val root = JSONObject(Fixtures.text("scene-text.json"))
        val area = box(root.getJSONArray("area"))
        val cases = root.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            // "before": aynı oturumda önceden okunan altyazı; okunduğu yükseklik öğrenilir ([SubtitleBand], GitHub #822).
            val band = SubtitleBand()
            case.optJSONArray("before")?.let { band.record(reading(it).subtitleBlock(area), area) }
            assertEquals(case.getString("name"), case.getString("subtitle"),
                reading(case.getJSONArray("lines")).subtitleBlock(area, band).text)
        }
    }

    @Test
    fun droppedBlocksReportTheirReason() {
        val root = JSONObject(Fixtures.text("scene-text.json"))
        val area = box(root.getJSONArray("area"))
        val dropped = mutableListOf<String>()
        reading(root.getJSONArray("cases").getJSONObject(1).getJSONArray("lines"))
            .subtitleBlock(area) { block, reason -> dropped.add("${block.text}: $reason") }
        assertEquals(listOf("Vice City Beach: karenin ortasında kısa satır", "Florida: karenin ortasında kısa satır"), dropped)
    }

    // ---- Text rules: the self-check of tools/scene_text_filter.py, assertion by assertion ----

    private val realDialogue = listOf(
        "RUN!", "Jason!", "NO!", "STOP!", "WAIT!", "HELP!", "HEY!", "WHAT?", "WHAT?!", "OKAY.", "YES!", "LOOK OUT!", "GET DOWN!",
        "HOLD ON!", "Lucia: Hello?", "Jason: Happens?", "Cop: Move.", "Fine.", "Ahem.", "Dario?", "Okay", "Uh-huh", "Got It",
        "Go to Cals", "Take Lucia home", "Protect Jason", "Collect the Finbuster", "We barely fucking know each other.",
    )

    private val sceneExamples = listOf(
        "ECOLA SODA\nRAINÉ WATER",
        "NOTICE\nNO ALCOHOL\nTO BE SERVED TO\nPATRONS UNDER",
        "THE PROPRIETOR RESERVES\nTHE RIGHT TO KILL YOU.",
        "WHEN REASON FAILS\nFORCE PREVAILS.",
        "YUS T SUE SY HISRORS\nICANT SEE YOU!",
        "555-0174 Serving Port Crellhorn\nJor over 20 Years",
        "FOR SALE\nYOSEMITE DECLASSE",
        "WE DELIVER!",
        "SPECIAL\nOFFER!",
        "SLEONIDA\nJ26 487",
        "Burger Shot",
        "MWatkins Auto Parts",
        "T.H. Power Station",
        "Vice City Real Estate",
        "STOW LONGARMS O TAKE AMMO PACK (0/3) TAKE EXP",
        "Off 1 / 4 <>",
        "$1,000 / $5,000 b",
        "♡ 496 D5\nVice City",
    )

    @Test
    fun textRulesKeepRealDialogue() {
        val subtitleBox = TextBox(0.25, 0.80, 0.75, 0.86)
        for (line in realDialogue) {
            assertFalse("false positive on real dialogue: $line", SceneText.looksLikeSceneText(line))
            assertFalse("false positive with subtitle box: $line", SceneText.looksLikeSceneText(line, subtitleBox, 1080))
        }
    }

    @Test
    fun textRulesCatchSceneText() {
        for (line in sceneExamples) assertTrue("missed scene text: $line", SceneText.looksLikeSceneText(line))
    }

    @Test
    fun textRulesGeometry() {
        assertTrue(SceneText.looksLikeSceneText("Main Street", TextBox(0.05, 0.45, 0.25, 0.49), 1080))
        // About 10.8 px tall.
        assertTrue(SceneText.looksLikeSceneText("Open Now", TextBox(0.45, 0.80, 0.55, 0.81), 1080))
    }

    /** The hand-labelled benchmark (171 rows, copy of reports/scene-text/labels.jsonl): the Kotlin verdict is the label. */
    @Test
    fun textRulesMatchEveryLabel() {
        val rows = SceneTextTest::class.java.getResourceAsStream("/scene-text-labels.jsonl")!!.use { String(it.readBytes(), Charsets.UTF_8) }
            .lines().filter { it.isNotBlank() }.map { JSONObject(it) }
        assertEquals(171, rows.size)
        assertEquals(87, rows.count { it.getString("label") == "scene_text" })
        for (row in rows) {
            assertEquals(row.getString("en"), row.getString("label") == "scene_text", SceneText.looksLikeSceneText(row.getString("en")))
        }
    }

    /**
     * Lines that sit in the subtitle band (centred, low) reached translation on 1.0.52: the text rules still drop them.
     * They are opt-in (the Arabic fork's pipeline sets them), so the shared geometry vectors above stay as they were.
     */
    @Test
    fun signsInTheSubtitleBandAreDroppedButDialogueIsNot() {
        val area = TextBox(0.14, 0.62, 0.86, 0.97)
        fun one(text: String) = Reading(listOf(TextLine(text, TextBox(0.25, 0.4, 0.75, 0.6))))
        assertNull(SceneText.reason(one("WE DELIVER!"), area))
        assertNotNull(SceneText.reason(one("WE DELIVER!"), area, textRules = true))
        assertNotNull(SceneText.reason(one("THE PROPRIETOR RESERVES THE RIGHT TO KILL YOU."), area, textRules = true))
        assertNotNull(SceneText.reason(one("MWatkins Auto Parts"), area, textRules = true))
        for (line in listOf("RUN!", "Jason!", "Lucia: Hello?", "We barely fucking know each other.")) {
            assertNull(line, SceneText.reason(one(line), area, textRules = true))
        }
        // Not Latin script (Japanese "yes"): the English text rules do not apply.
        assertNull(SceneText.reason(one("はい"), area, textRules = true))
        // The band learned from real subtitles does not save a sign.
        val band = SubtitleBand()
        band.record(one("We barely fucking know each other."), area)
        assertNotNull(SceneText.reason(one("WE DELIVER!"), area, band, textRules = true))
        assertEquals("", one("WE DELIVER!").subtitleBlock(area, band, textRules = true).text)
    }

    /** Through the live pipeline: a sign in the subtitle band is not translated (Arabic), dialogue is. */
    @Test
    fun pipelineDropsSignsOnlyForArabic() {
        fun run(language: String): List<String> {
            val script = PipelineScript()
            script.pipeline.translationLanguage = language
            val area = CropRegion().box
            for (text in listOf("WE DELIVER!", "Hey, we should go now.")) {
                repeat(8) {
                    script.pipeline.process(Reading(listOf(TextLine(text, TextBox(0.25, 0.4, 0.75, 0.6)))), area)
                    script.now += 100
                }
            }
            return script.requested
        }
        assertEquals(listOf("Hey, we should go now."), run("ar"))
        assertEquals(listOf("WE DELIVER!", "Hey, we should go now."), run("tr"))
    }
}
