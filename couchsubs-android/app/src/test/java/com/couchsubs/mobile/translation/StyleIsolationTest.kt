// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.translation

import com.couchsubs.mobile.account.SecureDataRules
import com.couchsubs.mobile.core.GamePackLibrary
import com.couchsubs.mobile.core.PackKey
import com.couchsubs.mobile.core.PackLookup
import com.couchsubs.mobile.core.PackMatch
import com.couchsubs.mobile.core.ShownPair
import com.couchsubs.mobile.core.TextTranslator
import com.couchsubs.mobile.service.LiveStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * "Street" (Egyptian street Arabic, swearing allowed) and "clean" (clean Modern Standard Arabic, zero swearing) must NEVER mix.
 * One test per path where the style matters; each proves that a line translated in one style is never served in the other.
 * The chain built here is the one TranslationService builds (same classes, same order); the service only supplies the settings.
 */
class StyleIsolationTest {
    private lateinit var root: File
    private lateinit var secure: File
    private lateinit var cacheDir: File

    private val streetPack = "انزل يا ابن المتناكة!"
    private val cleanPack = "انزل من هنا الآن."

    @Before
    fun start() {
        root = Files.createTempDirectory("style-isolation").toFile()
        secure = File(root, "secure-data").apply { mkdirs() }
        cacheDir = File(root, "Translations").apply { mkdirs() }
        writeStyleFiles()
    }

    @After
    fun stop() {
        root.deleteRecursively()
    }

    /** The eight files pack-gate delivers, each with its own style marker inside (named exactly as SecureData stores them). */
    private fun writeStyleFiles(street: Boolean = true, clean: Boolean = true) {
        fun write(name: String, text: String) = File(secure, name).writeText(text, Charsets.UTF_8)
        fun pack(text: String) = "{\"format\":1,\"title\":\"GTA 6\",\"entries\":{\"${PackKey.key("Get out!")}\":\"$text\"}}"
        if (street) {
            write(SecureDataRules.PROMPT_LIVE, "STREETPROMPT: Egyptian street Arabic, keep the swearing.")
            write(SecureDataRules.GLOSSARY_LIVE, "come on = يلا يا سطى\n")
            write(SecureDataRules.CORRECTIONS_LIVE, "Run! = اجري يا سطى!\n")
            write(SecureDataRules.PACK_LIVE, pack(streetPack))
        }
        if (clean) {
            write(SecureDataRules.PROMPT_CLEAN, "CLEANPROMPT: clean Modern Standard Arabic, never swear.")
            write(SecureDataRules.GLOSSARY_CLEAN, "come on = هيا\n")
            write(SecureDataRules.CORRECTIONS_CLEAN, "Run! = اهرب الآن!\n")
            write(SecureDataRules.PACK_CLEAN, pack(cleanPack))
        }
    }

    // ---- fakes -----------------------------------------------------------------------------------------------------------------

    /** A model that obeys its system prompt: "CLEAN:<line>" under the clean prompt, "STREET:<line>" otherwise. */
    private class FakeModel {
        val systems = mutableListOf<String>()
        val users = mutableListOf<String>()
        val http = Http { _, _, _, body, _ ->
            val json = JSONObject(body!!)
            val system = json.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
            val user = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
            systems.add(system)
            users.add(user)
            val lines = JSONArray(user.substringAfterLast('\n'))
            val marker = if (system.contains("CLEANPROMPT") || system == ArabicPrompt.CLEAN_FALLBACK) "CLEAN" else "STREET"
            val out = JSONArray((0 until lines.length()).map { "$marker:${lines.getString(it)}" })
            200 to JSONObject().put("candidates", JSONArray().put(JSONObject().put("content",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", out.toString())))))).toString()
        }
        val calls get() = systems.size
    }

    private class Session(var chosen: TranslationStyle, var game: String? = null) {
        fun inForce() = TranslationStyle.effective(chosen, game)
        fun mustBeClean() = TranslationStyle.mustBeClean(chosen, game)
    }

    /** Mirrors CouchSubsApp.packLibrary: the pack file of the style in force, read again when that style changes. */
    private fun library(session: Session) = GamePackLibrary({
        val file = File(secure, SecureDataRules.packFileFor(session.inForce()))
        if (file.isFile) listOf(file.name to { file.readBytes() }) else emptyList()
    }, null, contentKey = session::inForce)

    /** Mirrors TranslationService.engineTranslator + styledTranslator. */
    private fun chain(session: Session, model: FakeModel, library: GamePackLibrary): TextTranslator =
        CleanArabicTranslator(StyleSwitchingTranslator(session::inForce) { style ->
            val data = ArabicStyleAssets.load(secure, style)
            val ai = AiTranslator(AiProvider.GEMINI, "tok", TargamgiProxy.MODEL, null, http = model.http,
                cache = TranslationStyle.cache(cacheDir, AiTranslator.proxyEngineId(TargamgiProxy.MODEL), "ar", style),
                playedGame = { session.game }, target = "ar", slang = data.glossary, proxyUrl = TargamgiProxy.BASE_URL,
                arabicPrompt = data.prompt, corrections = data.corrections)
            PackFirstTranslator(ai) { text ->
                val allowStreet = TranslationStyle.allowsStreet(session.game)
                val fromCorrections = if (allowStreet || style == TranslationStyle.CLEAN)
                    data.corrections[PackKey.canon(text)]?.let { PackMatch(it) } else null
                val raw = fromCorrections ?: PackLookup.match(library, text)
                raw?.let { if (!allowStreet) it.copy(text = ArabicProfanityFilter.clean(it.text)) else it }
            }
        }) { session.mustBeClean() }

    private fun cacheFile(engine: String, style: TranslationStyle) =
        TranslationCache.file(cacheDir, TranslationStyle.cacheEngineId(engine, "ar", style), "en", "ar")

    // ---- path 1: translation cache ids ----------------------------------------------------------------------------------------

    @Test
    fun cachesOfTheTwoStylesAreDifferentFilesAndNeverReadEachOther() {
        for (engine in listOf(AiTranslator.proxyEngineId(TargamgiProxy.MODEL), "gemini:gemini-3.5-flash", "claude:model", "ollama:llama")) {
            assertNotEquals(engine, cacheFile(engine, TranslationStyle.STREET), cacheFile(engine, TranslationStyle.CLEAN))
            assertNotEquals(TranslationStyle.cacheEngineId(engine, "ar", TranslationStyle.STREET), TranslationStyle.cacheEngineId(engine, "ar", TranslationStyle.CLEAN))
            val street = TranslationStyle.cache(cacheDir, engine, "ar", TranslationStyle.STREET)
            val clean = TranslationStyle.cache(cacheDir, engine, "ar", TranslationStyle.CLEAN)
            street.store("Get out!", streetPack)
            assertNull("clean cache served a street line ($engine)", clean.get("Get out!"))
            clean.store("Hello", "مرحبًا")
            assertNull("street cache served a clean line ($engine)", street.get("Hello"))
            // After a restart nothing is in memory: the files alone must keep them apart.
            assertNull(TranslationCache(cacheFile(engine, TranslationStyle.CLEAN)).get("Get out!"))
            assertNull(TranslationCache(cacheFile(engine, TranslationStyle.STREET)).get("Hello"))
            assertEquals(streetPack, TranslationCache(cacheFile(engine, TranslationStyle.STREET)).get("Get out!"))
        }
        // Every other language keeps its old id: nobody loses the cache they have.
        assertEquals("gemini:m", TranslationStyle.cacheEngineId("gemini:m", "tr", TranslationStyle.CLEAN))
        assertEquals("gemini:m", TranslationStyle.cacheEngineId("gemini:m", "ar", TranslationStyle.STREET))
    }

    @Test
    fun evenOnOneSharedCacheTheCacheKeyChangesWithThePrompt() {
        // Second layer: the key itself carries a fingerprint of the prompt and glossary, so two styles can not collide.
        val shared = TranslationCache()
        val model = FakeModel()
        fun translator(style: TranslationStyle): AiTranslator {
            val data = ArabicStyleAssets.load(secure, style)
            return AiTranslator(AiProvider.GEMINI, "tok", TargamgiProxy.MODEL, null, http = model.http, cache = shared, target = "ar",
                slang = data.glossary, proxyUrl = TargamgiProxy.BASE_URL, arabicPrompt = data.prompt)
        }
        assertEquals("STREET:Wait here.", translator(TranslationStyle.STREET).translate("Wait here."))
        assertEquals("CLEAN:Wait here.", translator(TranslationStyle.CLEAN).translate("Wait here."))
        assertEquals(2, model.calls)
    }

    // ---- path 2: pack selection ------------------------------------------------------------------------------------------------

    @Test
    fun packFilesAndDirectoriesFollowTheStyle() {
        assertEquals("gta-6-ar.json.gz", SecureDataRules.packFileFor(TranslationStyle.STREET))
        assertEquals("gta-6-ar-clean.json.gz", SecureDataRules.packFileFor(TranslationStyle.CLEAN))
        assertEquals("packs-ar", TranslationLanguage.packDirectory("ar", TranslationStyle.STREET))
        assertEquals("packs-ar-clean", TranslationLanguage.packDirectory("ar", TranslationStyle.CLEAN))
        val street = SecureDataRules.filesFor(TranslationStyle.STREET)
        val clean = SecureDataRules.filesFor(TranslationStyle.CLEAN)
        assertTrue(street.none { "clean" in it })
        assertTrue(clean.all { "clean" in it })
        assertTrue(street.intersect(clean.toSet()).isEmpty())
        assertEquals(SecureDataRules.ALL_FILES.toSet(), (street + clean).toSet())
    }

    @Test
    fun packLibraryServesOnlyThePackOfTheStyleInForceAndSwitchesWithIt() {
        val session = Session(TranslationStyle.STREET)
        val library = library(session)
        assertEquals(streetPack, library.find("Get out!"))
        session.chosen = TranslationStyle.CLEAN
        assertEquals(cleanPack, library.find("Get out!"))
        session.chosen = TranslationStyle.STREET
        assertEquals(streetPack, library.find("Get out!"))
        // A game that is not a GTA turns the street choice into clean: the clean pack answers.
        session.game = "God of War Ragnarök"
        assertEquals(cleanPack, library.find("Get out!"))
        session.game = "Grand Theft Auto VI"
        assertEquals(streetPack, library.find("Get out!"))
    }

    @Test
    fun aMissingCleanPackNeverFallsBackToTheStreetPack() {
        File(secure, SecureDataRules.PACK_CLEAN).delete()
        val session = Session(TranslationStyle.CLEAN)
        val library = library(session)
        assertNull(library.find("Get out!"))
        assertTrue(library.infos.isEmpty())
        session.chosen = TranslationStyle.STREET
        assertEquals(streetPack, library.find("Get out!"))
        File(secure, SecureDataRules.PACK_LIVE).delete()
        session.chosen = TranslationStyle.STREET
        // ... and the other way round: a missing street pack does not bring the clean one in.
        library.reload()
        assertNull(library.find("Get out!"))
    }

    // ---- paths 3 and 4: corrections, glossary, system prompt --------------------------------------------------------------------

    @Test
    fun promptGlossaryAndCorrectionsOfEachStyleComeOnlyFromItsOwnFiles() {
        val street = ArabicStyleAssets.load(secure, TranslationStyle.STREET)
        val clean = ArabicStyleAssets.load(secure, TranslationStyle.CLEAN)
        assertTrue(street.prompt.contains("STREETPROMPT") && !street.prompt.contains("CLEANPROMPT"))
        assertTrue(clean.prompt.contains("CLEANPROMPT") && !clean.prompt.contains("STREETPROMPT"))
        assertEquals(listOf("come on" to "يلا يا سطى"), street.glossary)
        assertEquals(listOf("come on" to "هيا"), clean.glossary)
        assertEquals(mapOf("run" to "اجري يا سطى!"), street.corrections)
        assertEquals(mapOf("run" to "اهرب الآن!"), clean.corrections)
        assertEquals(ArabicStyleAssets.PACK_DIR_LIVE, street.packDirectory)
        assertEquals(ArabicStyleAssets.PACK_DIR_CLEAN, clean.packDirectory)
    }

    @Test
    fun missingFilesOfOneStyleFallBackToThatStylesOwnSafeDefaultNeverToTheOtherStyle() {
        secure.listFiles()?.filter { "clean" in it.name }?.forEach { it.delete() }
        val clean = ArabicStyleAssets.load(secure, TranslationStyle.CLEAN)
        assertEquals(ArabicPrompt.CLEAN_FALLBACK, clean.prompt)
        assertTrue(clean.glossary.isEmpty() && clean.corrections.isEmpty())
        writeStyleFiles()
        secure.listFiles()?.filter { "clean" !in it.name }?.forEach { it.delete() }
        val street = ArabicStyleAssets.load(secure, TranslationStyle.STREET)
        assertEquals(ArabicPrompt.TEXT, street.prompt)
        assertTrue(street.glossary.isEmpty() && street.corrections.isEmpty())
        assertFalse(street.prompt.contains("CLEANPROMPT"))
    }

    @Test
    fun assetNamesMatchTheFilesTheGateDownloads() {
        assertEquals(SecureDataRules.PROMPT_LIVE, ArabicStyleAssets.PROMPT_LIVE_ASSET.substringAfterLast('/'))
        assertEquals(SecureDataRules.PROMPT_CLEAN, ArabicStyleAssets.PROMPT_CLEAN_ASSET.substringAfterLast('/'))
        assertEquals(SecureDataRules.GLOSSARY_LIVE, ArabicStyleAssets.GLOSSARY_LIVE_ASSET.substringAfterLast('/'))
        assertEquals(SecureDataRules.GLOSSARY_CLEAN, ArabicStyleAssets.GLOSSARY_CLEAN_ASSET.substringAfterLast('/'))
        assertEquals(SecureDataRules.CORRECTIONS_LIVE, ArabicStyleAssets.CORRECTIONS_LIVE_ASSET.substringAfterLast('/'))
        assertEquals(SecureDataRules.CORRECTIONS_CLEAN, ArabicStyleAssets.CORRECTIONS_CLEAN_ASSET.substringAfterLast('/'))
    }

    @Test
    fun theRequestCarriesOnlyThePromptOfItsOwnStyle() {
        for (style in TranslationStyle.entries) {
            val data = ArabicStyleAssets.load(secure, style)
            val body = AiRequest.build(AiProvider.GEMINI, "tok", TargamgiProxy.MODEL, listOf("Get out!"), emptyList(), target = "ar",
                slang = data.glossary, proxyUrl = TargamgiProxy.BASE_URL, arabicPrompt = data.prompt).body
            val system = JSONObject(body).getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
            if (style == TranslationStyle.CLEAN) {
                assertTrue(system.contains("CLEANPROMPT") && !system.contains("STREETPROMPT"))
                assertTrue(body.contains("هيا") && !body.contains("يلا يا سطى"))
            } else {
                assertTrue(system.contains("STREETPROMPT") && !system.contains("CLEANPROMPT"))
                assertTrue(body.contains("يلا يا سطى") && !body.contains("هيا"))
            }
        }
        // The built-in street prompt (swearing) is never what a clean request carries, whatever files exist.
        val fallback = AiRequest.build(AiProvider.GEMINI, "tok", TargamgiProxy.MODEL, listOf("x"), emptyList(), target = "ar",
            proxyUrl = TargamgiProxy.BASE_URL, arabicPrompt = ArabicStyleAssets.load(File(root, "empty"), TranslationStyle.CLEAN).prompt).body
        assertFalse(fallback.contains("Egyptian street"))
    }

    // ---- path 5: the free-engine profanity filter -------------------------------------------------------------------------------

    @Test
    fun theFilterFollowsTheStyleOnEveryCallAndCoversEveryEngine() {
        var clean = false
        val raw = object : TextTranslator {
            override val translationLanguage = "ar"
            override fun translate(text: String) = streetPack
            override fun translateAll(texts: List<String>) = texts.map { streetPack }
        }
        val guarded = CleanArabicTranslator(raw) { clean }
        assertEquals(streetPack, guarded.translate("x"))
        clean = true
        assertFalse(guarded.translate("x").contains("المتناكة"))
        assertTrue(guarded.translateAll(listOf("x", "y")).none { it.contains("المتناكة") })
        clean = false
        assertEquals(listOf(streetPack), guarded.translateAll(listOf("x")))
        // The rule: clean when clean was chosen, or when the game is not a GTA.
        assertTrue(TranslationStyle.mustBeClean(TranslationStyle.CLEAN, null))
        assertTrue(TranslationStyle.mustBeClean(TranslationStyle.CLEAN, "Grand Theft Auto VI"))
        assertTrue(TranslationStyle.mustBeClean(TranslationStyle.STREET, "Tomb Raider"))
        assertFalse(TranslationStyle.mustBeClean(TranslationStyle.STREET, "GTA 6"))
        assertFalse(TranslationStyle.mustBeClean(TranslationStyle.STREET, null))
    }

    // ---- paths 6 and 8: in-memory state and switching style in the middle of a session ---------------------------------------------

    @Test
    fun switchingStyleInTheMiddleOfASessionNeverMixesAnyLayer() {
        val session = Session(TranslationStyle.STREET)
        val model = FakeModel()
        val translator = chain(session, model, library(session))

        // Street: pack, corrections and the model all speak street.
        assertEquals(streetPack, translator.translate("Get out!"))
        assertEquals("اجري يا سطى!", translator.translate("Run!"))
        assertEquals("STREET:Wait here.", translator.translate("Wait here."))
        assertEquals(1, model.calls)

        // The user switches to clean in Settings: the very next line is clean in every layer.
        session.chosen = TranslationStyle.CLEAN
        assertEquals(cleanPack, translator.translate("Get out!"))
        assertEquals("اهرب الآن!", translator.translate("Run!"))
        assertEquals("CLEAN:Wait here.", translator.translate("Wait here."))
        assertEquals("a street line was served from the street cache in clean style", 2, model.calls)
        assertTrue(model.systems.last().contains("CLEANPROMPT") && !model.systems.last().contains("STREETPROMPT"))
        assertFalse("the street translation leaked into the clean prompt as context", model.users.last().contains("STREET:"))

        // Back to street: the street cache answers (no new request) and nothing clean shows.
        session.chosen = TranslationStyle.STREET
        assertEquals("STREET:Wait here.", translator.translate("Wait here."))
        assertEquals(streetPack, translator.translate("Get out!"))
        assertEquals(2, model.calls)

        // On disk each style's cache holds its own lines only.
        val engine = AiTranslator.proxyEngineId(TargamgiProxy.MODEL)
        val streetFile = cacheFile(engine, TranslationStyle.STREET).readText()
        val cleanFile = cacheFile(engine, TranslationStyle.CLEAN).readText()
        assertTrue(streetFile.contains("STREET:Wait here.") && !streetFile.contains("CLEAN:"))
        assertTrue(cleanFile.contains("CLEAN:Wait here.") && !cleanFile.contains("STREET:"))
    }

    @Test
    fun aGameThatIsNotAGtaTurnsTheStreetChoiceIntoCleanEverywhere() {
        val session = Session(TranslationStyle.STREET)
        val model = FakeModel()
        val translator = chain(session, model, library(session))
        assertEquals("STREET:Wait here.", translator.translate("Wait here."))

        session.game = "God of War Ragnarök"
        assertEquals(cleanPack, translator.translate("Get out!"))
        // The model is asked with the clean prompt and the answer is stored in the CLEAN cache, never the street one.
        assertEquals("CLEAN:Wait here.", translator.translate("Wait here."))
        assertEquals(ArabicPrompt.CLEAN_FALLBACK, model.systems.last())
        val engine = AiTranslator.proxyEngineId(TargamgiProxy.MODEL)
        assertFalse(cacheFile(engine, TranslationStyle.STREET).readText().contains("CLEAN:"))
        assertTrue(cacheFile(engine, TranslationStyle.CLEAN).readText().contains("CLEAN:Wait here."))

        // The game is unknown again: street again, from the street cache (no request, nothing clean).
        session.game = null
        val calls = model.calls
        assertEquals("STREET:Wait here.", translator.translate("Wait here."))
        assertEquals(calls, model.calls)
        // The game turns out to be a GTA: a street request with the street prompt.
        session.game = "Grand Theft Auto VI"
        assertEquals("STREET:Wait here.", translator.translate("Wait here."))
        assertTrue(model.systems.last().contains("STREETPROMPT"))
    }

    @Test
    fun cleanStyleCleansEvenAPoisonedCleanPack() {
        File(secure, SecureDataRules.PACK_CLEAN).writeText(
            "{\"format\":1,\"title\":\"GTA 6\",\"entries\":{\"${PackKey.key("Get out!")}\":\"$streetPack\"}}", Charsets.UTF_8)
        val session = Session(TranslationStyle.CLEAN)
        val out = chain(session, FakeModel(), library(session)).translate("Get out!")
        assertFalse(out, out.contains("المتناكة"))
    }

    @Test
    fun theChainIsBuiltAgainOnlyWhenTheStyleChanges() {
        var style = TranslationStyle.STREET
        var built = 0
        val translator = StyleSwitchingTranslator({ style }) { s ->
            built++
            TextTranslator { text -> "${s.id}:$text" }
        }
        assertEquals("street:a", translator.translate("a"))
        assertEquals("street:b", translator.translate("b"))
        assertEquals(1, built)
        style = TranslationStyle.CLEAN
        assertEquals("clean:a", translator.translate("a"))
        assertEquals(listOf("clean:a", "clean:b"), translator.translateAll(listOf("a", "b")))
        assertEquals(2, built)
    }

    @Test
    fun phoneChatMemoryAndPhoneScreenListsDoNotSurviveAStyleSwitch() {
        assertNotEquals(
            ScreenMemoryKey.of("tv", "server", TranslationStyle.STREET, null),
            ScreenMemoryKey.of("tv", "server", TranslationStyle.CLEAN, null))
        val shown = LiveStatus(
            recent = listOf(ShownPair("Get out!", streetPack, "paket", "gta-6-ar")), current = streetPack, previous = streetPack,
            packInUse = "GTA 6", shownLines = 5, packLines = 3)
        val dropped = shown.withoutShownLines()
        assertTrue(dropped.recent.isEmpty() && dropped.current.isEmpty() && dropped.previous.isEmpty())
        assertTrue(dropped.regions.isEmpty() && dropped.screen.isEmpty())
        assertNull(dropped.packInUse)
        assertEquals(5, dropped.shownLines)
    }

    // ---- path 7: history, and the wiring that cannot run on the JVM ------------------------------------------------------------

    private val sources = File(System.getProperty("targamgi.repoRoot", ".."), "couchsubs-android/app/src/main/java/com/couchsubs/mobile")

    @Test
    fun theHistoryIsOnlyADisplayRecordNothingTranslatesFromIt() {
        val readers = sources.walkTopDown().filter { it.isFile && it.extension == "kt" }.filter {
            val text = it.readText()
            "Services.history" in text || "history.entries" in text || "SubtitleHistory.load" in text
        }.map { it.name }.toSet()
        // The app holder keeps it and the History screen shows it; no translator, pack or pipeline file reads it.
        assertEquals(setOf("CouchSubsApp.kt", "HistoryScreen.kt"), readers)
    }

    @Test
    fun theServiceKeepsNoSingleStyleStateThatCouldOutliveASwitch() {
        val service = File(sources, "service/TranslationService.kt").readText()
        for (stale in listOf("wrapFree", "arabicSlang", "arabicCorrections", "var arabicPrompt", "load(this, settings.translationStyle)")) {
            assertFalse("TranslationService must not hold style data outside a per-style chain: $stale", service.contains(stale))
        }
        // Every chain is asked from the style in force and rebuilt by StyleSwitchingTranslator.
        assertTrue(service.contains("StyleSwitchingTranslator(::styleInForce)"))
        assertTrue(service.contains("Services.packLibrary(this) { playedGame }"))
        assertTrue(service.contains("settings.onTranslationStyleChanged"))
    }
}
