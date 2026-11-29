// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Mac ve Windows'la ortak deneme dosyaları (core/Tests/CouchSubsCoreTests/Fixtures'tan kopya). */
internal object Fixtures {
    fun bytes(name: String): ByteArray = Fixtures::class.java.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes() }
    fun text(name: String) = String(bytes(name), Charsets.UTF_8)
}

class PackKeyTest {
    /** Mac, Windows ve paket hazırlayan Python betiği (canon.py) ile aynı sonuç. */
    @Test
    fun goldenVectors() {
        val vectors = JSONArray(Fixtures.text("golden-vectors.json"))
        assertEquals(15, vectors.length())
        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val input = vector.getString("input")
            assertEquals(input, vector.getString("canon"), PackKey.canon(input))
            assertEquals(input, vector.getString("key"), PackKey.key(input) ?: "")
            assertEquals(input, PackKey.key(input)?.let(PackKey::number), PackKey.keyNumber(input))
        }
    }

    @Test
    fun tagsLongerThanFortyCharactersStay() {
        assertEquals("a   c", PackKey.stripTags("a <b> c"))
        val tooLong = "<" + "x".repeat(41) + ">"
        assertEquals(tooLong, PackKey.stripTags(tooLong))
        assertEquals(" ", PackKey.stripTags("<" + "x".repeat(40) + ">"))
        assertEquals("a < b   c", PackKey.stripTags("a < b <i> c"))
        assertEquals("< >", PackKey.stripTags("<<b>>"))
    }

    @Test
    fun numberRoundTripsUnsignedKeys() {
        assertEquals(-1L, PackKey.number("ffffffffffffffff"))
        assertNull(PackKey.number("xyz"))
        assertNull(PackKey.number("0123"))
    }
}

class GamePackTest {
    private fun load(name: String) = GamePack.decode(Fixtures.bytes(name), name.removeSuffix(".json.gz"))

    @Test
    fun wrappedAndBareFormatsLoad() {
        val wrapped = load("pack-wrapped.json.gz")
        assertEquals("test-game", wrapped.id)
        assertEquals("Test Game", wrapped.title)
        assertEquals(5, wrapped.size)
        val bare = load("pack-bare.json.gz")
        assertEquals("pack-bare", bare.id)
        assertEquals("pack-bare", bare.title)
        assertEquals(2, bare.size)
    }

    @Test
    fun plainJsonIsAccepted() {
        val key = PackKey.key("Get back!")!!
        val pack = GamePack.decode("{\"$key\": \"Geri çekil!\"}".toByteArray(), "plain")
        assertEquals("Geri çekil!", pack[PackKey.number(key)!!])
    }

    @Test
    fun brokenFilesAreRejected() {
        assertThrows(InvalidPackException::class.java) { GamePack.decode("not json".toByteArray(), "x") }
        assertThrows(InvalidPackException::class.java) { GamePack.decode(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0) + ByteArray(30) { 7 }, "x") }
        assertThrows(InvalidPackException::class.java) { GamePack.decode("{\"format\":3,\"entries\":{\"0123456789abcdef\":\"x\"}}".toByteArray(), "x") }
        assertThrows(InvalidPackException::class.java) { GamePack.decode("{\"bad\":\"x\"}".toByteArray(), "x") }
    }

    /** Biçim 2: tam satırlar önce, "segments" (parçalar) yalnız tam satır bulunmazsa (masaüstüyle aynı öncelik). */
    @Test
    fun formatTwoSegmentsAreFoundAfterWholeLines() {
        val down = PackKey.key("Get Down!")!!
        val back = PackKey.key("Get back!")!!
        val json = "{\"format\":2,\"id\":\"g\",\"entries\":{\"$down\":\"Yere yat!\"}," +
            "\"segments\":{\"$back\":\"Geri çekil!\",\"$down\":\"Eğil!\"},\"fuzzy\":{\"x\":[1,2]}}"
        assertEquals(1, GamePack.decode(json.toByteArray(), "g").size)
        val library = GamePackLibrary({ listOf("g.json" to { json.toByteArray() }) }, null)
        assertEquals("Yere yat!", library.find("Get Down!"))
        assertEquals("Geri çekil!", library.find("Get back!"))
    }

    @Test
    fun tagsAreRemovedFromTurkish() {
        val pack = load("pack-wrapped.json.gz")
        val key = PackKey.number(PackKey.key("<b><h>SCANNATURI SPECIALE</></> KNIFE")!!)!!
        assertEquals("SCANNATURI SPECIALE BIÇAĞI", pack[key])
    }

    /**
     * Elle seçilen oyunda satırlar yalnız o oyunun paketinde aranır; paketi yoksa hiç aranmaz. Başka oyunların ortak
     * satırları ("Let's go.") yanlış çeviri getirmez, oyunu da o pakete kaydırmaz (#218). Mac ve Windows'la aynı örnek.
     */
    @Test
    fun chosenGameLimitsTheSearchToItsPack() {
        val common = PackKey.key("Let's go.")
        val tarnished = PackKey.key("Rise, Tarnished.")
        val horse = PackKey.key("Easy, girl.")
        val elden = """{"format":1,"id":"elden-ring","title":"Elden Ring","entries":{"$common":"Gidelim.","$tarnished":"Kalk, Lekeli."}}"""
        val rdr = """{"format":1,"id":"rdr-2","title":"Red Dead Redemption 2","entries":{"$common":"Hadi gidelim.","$horse":"Sakin ol kızım."}}"""
        val library = GamePackLibrary({ listOf("a.json" to { elden.toByteArray() }, "b.json" to { rdr.toByteArray() }) }, null)
        // Seçim yokken bütün paketlerde aranır, aynı satırda sonraki paket kazanır.
        assertEquals("Hadi gidelim.", PackLookup.match(library, "Let's go.")?.text)

        // Paketi olmayan oyun: hiçbir pakette aranmaz.
        library.limitToGame("Marvel's Wolverine")
        assertNull(PackLookup.match(library, "Let's go."))
        assertNull(PackLookup.match(library, "Rise, Tarnished."))
        assertNull(library.searchScope)
        assertNull(library.takeDistinctiveHit())

        // Paketi olan oyun: yalnız o paket, Türkçe de o paketin kendisinden.
        library.limitToGame("ELDEN RING")
        assertEquals("Gidelim.", PackLookup.match(library, "Let's go.")?.text)
        assertEquals("elden-ring", PackLookup.match(library, "Rise, Tarnished.")?.packId)
        assertNull(PackLookup.match(library, "Easy, girl."))
        assertEquals("elden-ring", library.searchScope)
        assertEquals("elden-ring", library.takeDistinctiveHit()?.id)

        // Seçim kalkınca yine bütün paketler.
        library.limitToGame(null)
        assertEquals("Sakin ol kızım.", PackLookup.match(library, "Easy, girl.")?.text)
    }

    @Test
    fun libraryMergesBundledAndUserPacks() {
        val user = Files.createTempDirectory("packs").toFile()
        val library = GamePackLibrary({
            listOf(
                "a.json.gz" to { Fixtures.bytes("pack-bare.json.gz") },
                "b.json.gz" to { Fixtures.bytes("pack-wrapped.json.gz") },
                "c.json.gz" to { "bozuk".toByteArray() },
            )
        }, user)
        assertEquals(listOf("a", "Test Game"), library.infos.map { it.title })
        assertEquals(listOf(2, 5), library.infos.map { it.entries })
        // Aynı anahtarda sonraki paket kazanır.
        assertEquals("Yere yat!", library.find("Get Down!"))
        assertEquals("test-game", library.findWithPack("Get Down!")?.packId)
        assertEquals("Geri çekil!", library.find("Get back!"))

        // Kullanıcının klasöründeki aynı kimlikli paket uygulamanınkinin yerine geçer.
        val key = PackKey.key("Get Down!")
        File(user, "test.json").writeText("{\"format\":1,\"id\":\"test-game\",\"title\":\"Test Game 2\",\"entries\":{\"$key\":\"Yat yere!\"}}")
        library.reload()
        assertEquals(listOf("a", "Test Game 2"), library.infos.map { it.title })
        assertEquals(listOf(true, false), library.infos.map { it.builtIn })
        assertEquals("Yat yere!", library.find("Get Down!"))
        assertNull(library.find("Who is that?"))

        // Kapatılan paket aranmaz; önceki paketin çevirisi görünür.
        library.setDisabled(setOf("test-game"))
        assertEquals("a", library.findWithPack("Get Down!")?.packId)
    }

    /** Paketteki aynı anahtarın sonraki satırı kazanır, boş satır alınmaz; çok satırlı pakette her satır bulunur. */
    @Test
    fun duplicateKeysKeepLastAndAllLinesAreFound() {
        val down = PackKey.key("Get Down!")
        val lines = (0 until 5000).map { "Line number $it" }
        val body = lines.joinToString(",") { "\"${PackKey.key(it)}\":\"Satır ${it.substringAfterLast(' ')}\"" }
        val json = "{\"format\":1,\"id\":\"g\",\"entries\":{\"$down\":\"Eğil!\",$body,\"$down\":\"Yere yat!\",\"${PackKey.key("Empty")}\":\" \"}}"
        val pack = GamePack.decode(json.toByteArray(), "g")
        assertEquals(5001, pack.size)
        assertEquals("Yere yat!", pack[PackKey.number(down!!)!!])
        assertNull(pack[PackKey.number(PackKey.key("Empty")!!)!!])
        for (index in listOf(0, 1, 2499, 4999)) assertEquals("Satır $index", pack[PackKey.number(PackKey.key(lines[index])!!)!!])
        assertNull(pack.segment(PackKey.number(down)!!))
    }

    /**
     * Uygulamayla gelen paketler ilk aramada ve teker teker okunur: bir paket çözülmeden sonrakinin baytları belleğe
     * alınmaz (dokuz paketin hepsi birden okununca zayıf telefonda bellek yetmiyor, çeviri başlarken uygulama kapanıyordu).
     * Okunamayan dosya atlanır.
     */
    @Test
    fun bundledPacksAreReadOneAtATime() {
        val events = mutableListOf<String>()
        val wrapped = Fixtures.bytes("pack-wrapped.json.gz")
        val bare = Fixtures.bytes("pack-bare.json.gz")
        val library = GamePackLibrary({
            events.add("liste")
            listOf(
                "b.json.gz" to { events.add("oku b"); wrapped },
                "a.json.gz" to { events.add("oku a"); bare },
                "c.json.gz" to { events.add("oku c"); throw java.io.IOException("okunamadı") },
            )
        }, null)
        assertEquals(emptyList<String>(), events)
        assertEquals(listOf("a", "Test Game"), library.infos.map { it.title })
        assertEquals(listOf("liste", "oku a", "oku b", "oku c"), events)
        assertEquals("Yere yat!", library.find("Get Down!"))
    }

    /** Uygulamayla gelen paketler (core/Sources/CouchSubsCore/Resources/packs) yüklenir ve hızlı aranır. */
    @Test
    fun embeddedPacksLoad() {
        val directory = File(System.getProperty("couchsubs.packs") ?: return)
        val started = System.nanoTime()
        val library = GamePackLibrary({ directory.listFiles()!!.map { file -> file.name to { file.readBytes() } } }, null)
        val ids = library.infos.map { it.id }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(ids.contains("gta-v"))
        assertTrue(ids.contains("mafia-the-old-country"))
        assertTrue("paketler $elapsedMs ms'de yüklendi", elapsedMs < 10_000)
        val mafia = GamePackLibrary({ listOf("mafia-the-old-country.json.gz" to { File(directory, "mafia-the-old-country.json.gz").readBytes() }) }, null)
        assertEquals("MARIA: Yere yat!", PackLookup.match(mafia, "MARIA: Get Down!")?.text)
        assertEquals("Yere yat!\nMinchia! Sana at sürmeyi yasaklamak lazım!",
            PackLookup.match(mafia, "Get Down!\nMinchia! You shouldn't be allowed to ride!")?.text)
    }
}

/** Dokuz gömülü paketin bellekte kalan boyu (bulanık imzalar dahil); zayıf telefonda çeviri başlarken bellek yetmeli. */
class PackMemoryTest {
    private fun used(): Long {
        val runtime = Runtime.getRuntime()
        repeat(3) {
            System.gc()
            Thread.sleep(100)
        }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    @Test
    fun embeddedPacksStaySmall() {
        val directory = File(System.getProperty("couchsubs.packs") ?: return)
        val before = used()
        val library = GamePackLibrary({ directory.listFiles()!!.sortedBy { it.name }.map { file -> file.name to { file.readBytes() } } }, null)
        val started = System.nanoTime()
        assertEquals(9, library.infos.size)
        println("PAKET YÜKLEME: ${(System.nanoTime() - started) / 1_000_000} ms")
        val retainedMb = (used() - before) / (1 shl 20)
        println("PAKET BELLEK: $retainedMb MB (${library.infos.sumOf { it.entries }} satır)")
        assertTrue("paketler bellekte $retainedMb MB", retainedMb < 80)
        assertEquals(9, library.infos.size)
    }
}

class PackLookupTest {
    private val pack = mapOf(
        PackKey.key("Get Down!")!! to "Yere yat!",
        PackKey.key("Who is that?")!! to "O da kim?",
        PackKey.key("Don Torrisi wants you.")!! to "Don Torrisi seni istiyor.",
        PackKey.key("Get back!")!! to "Geri çekil!",
    )

    private fun match(text: String) = PackLookup.match(text) { line -> PackKey.key(line)?.let { pack[it] } }

    @Test
    fun wholeLineIgnoresCaseSpacingAndPunctuation() {
        assertEquals("Yere yat!", match("GET DOWN!!")?.text)
        assertEquals("O da kim?", match("  Who   is\nthat?  ")?.text)
        assertNull(match("Get out!"))
        assertNull(match(""))
    }

    @Test
    fun speakerLabelIsKept() {
        assertEquals("ENZO: Don Torrisi seni istiyor.", match("ENZO: Don Torrisi wants you.")?.text)
        assertEquals("Cesare: Yere yat!", match("Cesare: Get down!")?.text)
        assertNull(match("ENZO: Get out!"))
    }

    @Test
    fun eachLineIsLookedUpWhenTheWholeIsMissing() {
        assertEquals("ENZO: Yere yat!\nMARIA: O da kim?", match("ENZO: Get down!\nMARIA: Who is that?")?.text)
        assertEquals("- Yere yat!\n- O da kim?", match("- Get down!\n- Who is that?")?.text)
        assertNull(match("Get down!\nWho are you?"))
    }

    @Test
    fun eachSentenceIsLookedUpWhenTheLineIsMissing() {
        assertEquals("ENZO: Yere yat! O da kim?", match("ENZO: Get down! Who is that?")?.text)
        assertEquals("Yere yat! Geri çekil!", match("Get down! Get back!")?.text)
        assertNull(match("Get down! Who are you?"))
    }

    @Test
    fun wholeLineWinsOverParts() {
        val custom = mapOf(PackKey.key("Get down! Get back!")!! to "Eğil ve geri çekil!", PackKey.key("Get Down!")!! to "Yere yat!")
        assertEquals("Eğil ve geri çekil!", PackLookup.match("Get down! Get back!") { line -> PackKey.key(line)?.let { custom[it] } }?.text)
    }
}

/**
 * OCR read the speaker label wrong ("Cal:" came out as "Cak"): the colon is lost and the name is one letter off, so the
 * line missed the pack and the AI translated it word for word. The label is repaired only when "Name: rest" is found
 * exactly in a pack.
 */
class PackSpeakerLabelMisreadTest {
    private fun library(vararg lines: Pair<String, String>): GamePackLibrary {
        val entries = lines.joinToString(",") { "\"${PackKey.key(it.first)}\":\"${it.second}\"" }
        val json = """{"format":1,"id":"gta-6","title":"GTA VI","entries":{$entries}}"""
        return GamePackLibrary({ listOf("gta-6.json" to { json.toByteArray() }) }, null)
    }

    private val poor = "Poor fucker, man." to "مسكين يا صاحبي."
    private val poorLabelled = "Cal: Poor fucker, man." to "كال: مسكين يا صاحبي."

    /** Pack keys that carry the name ("Cal: Poor fucker, man."), the case in the task brief. */
    @Test
    fun misreadLabelIsFoundWhenThePackKeepsTheName() {
        val library = library(poorLabelled)
        assertEquals("كال: مسكين يا صاحبي.", PackLookup.match(library, "Cal: Poor fucker, man.")?.text)
        assertEquals("كال: مسكين يا صاحبي.", PackLookup.match(library, "Cak Poor fucker, man.")?.text)
        assertEquals("كال: مسكين يا صاحبي.", PackLookup.match(library, "Cak: Poor fucker, man.")?.text)
        assertEquals("gta-6", PackLookup.match(library, "Cak Poor fucker, man.")?.packId)
    }

    /** Pack keys without the name (most keys): the label is a separate word that no single OCR correction can remove. */
    @Test
    fun misreadLabelIsFoundWhenThePackKeyHasNoName() {
        val library = library(poor)
        assertEquals("Cal: مسكين يا صاحبي.", PackLookup.match(library, "Cal: Poor fucker, man.")?.text)
        assertEquals("Cal: مسكين يا صاحبي.", PackLookup.match(library, "Cak Poor fucker, man.")?.text)
        assertEquals("Cal: مسكين يا صاحبي.", PackLookup.match(library, "Cal Poor fucker, man.")?.text)
        // A label alone on its own line is already skipped as a corner text (not changed here): the sentence is found, without the name.
        assertEquals("مسكين يا صاحبي.", PackLookup.match(library, "Cak\nPoor fucker, man.")?.text)
    }

    /** Why the one-correction layer misses: "k" never stands for "l" there, and the label word is 4 letters, not 1. */
    @Test
    fun theOneCorrectionLayerCannotFixIt() {
        val labelled = library(poorLabelled)
        assertNotNull(labelled.findWithPack("Cal: Poor fucker, man."))
        // The game is known (scope set), so the fuzzy layers do run, and still miss.
        assertNull(labelled.nearestWithPack("Cak Poor fucker, man."))
        val corrections = PackFuzzy.variants("Cak Poor fucker, man.").mapNotNull { PackKey.canonNumber(it) }.toSet() +
            PackFuzzy.editKeys("Cak Poor fucker, man.")
        assertTrue(PackKey.keyNumber("Cal: Poor fucker, man.") !in corrections)
        assertTrue(PackKey.keyNumber("Poor fucker, man.") !in corrections)
        assertFalse('l' in PackFuzzy.lookalikes['k']!!)
    }

    /** The same path as the live pipeline: the line reaches the screen from the pack, the engine is never asked. */
    @Test
    fun pipelineShowsThePackTranslationNotAWordForWordOne() {
        val library = library(poor)
        val script = PipelineScript()
        script.pipeline.packLookup = { PackLookup.match(library, it) }
        script.show("Cak Poor fucker, man.", 0, 3000)
        assertEquals(emptyList<String>(), script.requested)
        assertEquals(listOf("Cal: مسكين يا صاحبي."), script.displays.map { it.text })
    }

    /** Other first names one letter off, a two-word name, and a name without its apostrophe. */
    @Test
    fun otherSpeakersAreRepairedToo() {
        val library = library("Where are you going?" to "رايح فين؟")
        assertEquals("Lucia: رايح فين؟", PackLookup.match(library, "Lucya Where are you going?")?.text)
        assertEquals("Jason: رايح فين؟", PackLookup.match(library, "Jasan Where are you going?")?.text)
        assertEquals("Jason: رايح فين؟", PackLookup.match(library, "Jason Where are you going?")?.text)
        assertEquals("Real Dimez: رايح فين؟", PackLookup.match(library, "Real Dimes Where are you going?")?.text)
        assertEquals("Dre'Quan: رايح فين؟", PackLookup.match(library, "DreQuan Where are you going?")?.text)
    }

    /** Lines that must stay as they were, even when the rest of the line is in the pack. */
    @Test
    fun otherLinesAreNotRewritten() {
        val library = library(poor, "you hear me?" to "تسمعني؟", "is here." to "هنا.", "Brian" to "برايان", "Jason!" to "جيسون!",
            "Where are you going?" to "رايح فين؟")
        // Exact lines and lines with a correct label are untouched.
        assertEquals("Cal: مسكين يا صاحبي.", PackLookup.match(library, "Cal: Poor fucker, man.")?.text)
        assertEquals("جيسون!", PackLookup.match(library, "Jason!")?.text)
        val exact = library("Can you hear me?" to "هل تسمعني؟", "you hear me?" to "تسمعني؟")
        assertEquals("هل تسمعني؟", PackLookup.match(exact, "Can you hear me?")?.text)
        // Real words and names one letter off a speaker are not labels: the rest is lowercase, one word, or another name.
        assertNull(PackLookup.match(library, "Can you hear me?"))
        assertNull(PackLookup.match(library, "Car is here."))
        assertNull(PackLookup.match(library, "Call Brian"))
        assertNull(PackLookup.match(library, "Carl Where are you going?"))
        assertNull(PackLookup.match(library, "Cal, Poor fucker, man."))
        // No pack entry for the rest, so nothing to repair to.
        assertNull(PackLookup.match(library, "Cak Hello there, friend."))
        assertNull(PackLookup.match(library(poor), "Jason!"))
        assertNull(PackLookup.match(library(poor), "Can you hear me?"))
    }
}
