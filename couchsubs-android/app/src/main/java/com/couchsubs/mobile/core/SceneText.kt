// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

import java.util.Locale
import kotlin.math.abs

/**
 * Oyun dünyasındaki yazı (tabela, tişört, plaka, afiş) altyazı alanına düşse de altyazı değildir. Alt bölge karenin
 * üçte birinden büyüktür (yükseklikte %35, genişlikte %72); GTA 6'da yürüyen karakterin tişörtü ya da sokaktaki tabela
 * o alana girince altyazı bloğu seçiliyor, ekranda altyazı yokken tek başına çevriliyordu (X bildirimleri, beta.73).
 * Altyazı bloğu seçilirken ([Reading.subtitleBlock]) şu bloklar atılır; konuşan adı taşıyan blok hep altyazıdır:
 * - eğik satır (en az üç sözcük; perspektifli tabela: sözcüklerin dikey ortası satır boyunca tek yöne kayıyor ya da
 *   satır kutusu sözcük boyunun [TILTED_LINE_HEIGHT] katından yüksek),
 * - düşük güvenli kısa blok (en çok [LOW_CONFIDENCE_WORDS] sözcük, ortalama güven [LOW_CONFIDENCE]'tan az),
 * - karenin ortasındaki kısa, noktalamasız tek satır (en çok üç sözcük; altyazı ve görev satırı karenin alt ya da üst
 *   kenarına yakındır, [EDGE_BAND]).
 *
 * Gerçek altyazı asla atılmaz (GitHub #822): altyazısı alttaki %22'lik şeridin biraz üstünde duran oyunlarda kısa
 * altyazıların hepsi "ortadaki kısa satır" sayılıp atılıyordu. Altyazı biçimindeki blok (ortalanmış, alt şeritte, en az
 * iki sözcük) düşük güvenle de atılmaz; bu oturumda kesin altyazı okunan yükseklikteki blok ([SubtitleBand]) yalnız
 * eğikse atılır. Atılan bloğun nedeni altyazı günlüğüne yazılır ([reason]).
 * Mac/iPhone (SceneText.swift) ve Windows (SceneText.cs) aynı kuralları ve eşikleri uygular; ortak deneme dosyası
 * fixtures/scene-text.json (core/Tests/CouchSubsCoreTests/Fixtures kopyası).
 *
 * Text rules ([looksLikeSceneText], Android only so far): signs, ads, prices, plates and HUD strings are dropped by their
 * words alone, before the geometry rules (those lines sat in the subtitle band and reached translation on 1.0.52).
 */
object SceneText {
    /** Sözcüklerin dikey ortası ilk sözcükten sonuncuya bu kadar sözcük boyu kayarsa satır eğiktir. */
    const val TILT_SHIFT = 0.6
    /** Satır kutusu sözcüklerin ortanca boyunun bu katından yüksekse satır eğiktir. */
    const val TILTED_LINE_HEIGHT = 1.8
    const val LOW_CONFIDENCE = 0.4
    const val LOW_CONFIDENCE_WORDS = 5
    /** Kısa ve noktalamasız tek satır en çok bu kadar sözcüktür. */
    const val SHORT_WORDS = 3
    /** Karenin alt ve üst kenarından bu kadarı (karenin yüksekliğine oranla) altyazı şerididir. */
    const val EDGE_BAND = 0.22
    /** Ortalanmış sayılmak için bloğun yatay ortasının karenin ortasından en çok uzaklığı. */
    const val CENTER_TOLERANCE = 0.12

    /** [block] bir sahne yazısı mı. Satır kutuları [area]'ya oranlıdır; [area] okunan alanın karedeki yeridir. */
    fun isSceneText(block: Reading, area: TextBox, band: SubtitleBand? = null, textRules: Boolean = false): Boolean =
        reason(block, area, band, textRules) != null

    /**
     * Blok sahne yazısıysa atılma nedeni (altyazı günlüğü için), değilse null. [textRules]: the English text rules
     * ([looksLikeSceneText]) run too; off by default because they read ALL-CAPS and uncased text as signs, so only the
     * Arabic fork's pipeline (GTA VI, mixed-case Latin subtitles) turns them on.
     */
    fun reason(block: Reading, area: TextBox, band: SubtitleBand? = null, textRules: Boolean = false): String? {
        val first = block.lines.firstOrNull() ?: return null
        if (SpeakerPrefix.split(first.text) != null) return null
        // Text rules ignore the box: a sign in the subtitle band or a learned band height is still a sign.
        if (textRules && isLatin(block.text) && looksLikeSceneText(block.text)) return "tabela ya da ilan metni"
        if (block.lines.any { it.box == null }) return null
        val box = block.box?.placedIn(area) ?: return null
        val words = wordCount(block.text)
        val middle = (box.top + box.bottom) / 2
        // Bu oturumda altyazının okunduğu yükseklik: yalnız eğik tabela atılır.
        val learned = band?.contains(box) == true
        // Altyazı biçimi: ortalanmış, karenin alt şeridinde, en az iki sözcük.
        val subtitleLike = isCentered(box) && middle >= 1 - EDGE_BAND && words >= 2
        if (block.lines.any { isTilted(it) } && !subtitleLike) return "eğik satır (tabela)"
        if (learned || subtitleLike) return null
        val confidences = block.lines.mapNotNull { it.confidence?.toDouble() }
        if (confidences.isNotEmpty() && confidences.average() < LOW_CONFIDENCE && words <= LOW_CONFIDENCE_WORDS) {
            return "düşük tanıma güveni (${String.format(Locale.ROOT, "%.2f", confidences.average())})"
        }
        if (block.lines.size == 1 && words <= SHORT_WORDS && !looksSpoken(first.text) && middle > EDGE_BAND && middle < 1 - EDGE_BAND) {
            return "karenin ortasında kısa satır"
        }
        return null
    }

    /** Sözcük yerleri biliniyorsa satır eğik mi (perspektifli tabela, yan duran tişört). Altyazı yatay yazılır. */
    internal fun isTilted(line: TextLine): Boolean {
        val words = line.words ?: return false
        val box = line.box ?: return false
        if (words.size < 3) return false
        val heights = words.map { it.box.bottom - it.box.top }.sorted()
        val median = heights[heights.size / 2]
        if (median <= 0) return false
        if (box.bottom - box.top > TILTED_LINE_HEIGHT * median) return true
        val middles = words.sortedBy { it.box.left }.map { (it.box.top + it.box.bottom) / 2 }
        val shift = middles.last() - middles.first()
        if (abs(shift) <= TILT_SHIFT * median) return false
        // Tek yöne kayma: aradaki sözcükler geri dönmez (yazı tanımanın kutu oynaması sözcük boyunun %15'i kadar).
        val direction = if (shift > 0) 1.0 else -1.0
        return middles.zipWithNext().all { (a, b) -> (b - a) * direction >= -0.15 * median }
    }

    internal fun isCentered(box: TextBox) = abs((box.left + box.right) / 2 - 0.5) <= CENTER_TOLERANCE

    /** Konuşma izi: cümle sonu noktalaması, virgül, noktalı virgül ya da tırnak. */
    internal fun looksSpoken(text: String) = SubtitleStabilizer.endsSentence(text) || text.any { it in ",;\"“”" }

    internal fun wordCount(text: String) = text.split(Regex("\\s+")).count { word -> word.any { it.isLetter() } }

    // ---- Text rules: port of tools/scene_text_filter.py (is_scene_text); same verdicts, checked in SceneTextTest. ----
    // Python `re` and `str` differ from Java in a few places, handled below: \s \S \d \b are Unicode in Python (the
    // sets are spelled out), IGNORECASE is Unicode, str.strip/split/splitlines use Python's whitespace and line breaks,
    // isalpha/isupper/islower/isdigit work on code points (isdigit also accepts "²" and "①", like [PackFuzzy.isDigit]).

    /** Every letter is Latin script: the text rules were made for English OCR and read Japanese, Arabic etc. as signs. */
    private fun isLatin(text: String) = text.codePoints().filter { Character.isLetter(it) }
        .allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.LATIN }

    /** Python's str.isspace set (29 chars), as the inside of a character class. */
    private const val WS = "\\t-\\r\\u001C-\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"
    /** Python's \w (letters and numbers plus "_"), and \b built from it. */
    private const val WORD = "[\\p{L}\\p{N}_]"
    private const val BOUNDARY = "(?:(?<=$WORD)(?!$WORD)|(?<!$WORD)(?=$WORD))"

    /** A Python pattern written as in the script, translated to Java (\s \S \d \b only). */
    private fun py(pattern: String, ignoreCase: Boolean = false) = Regex(
        pattern.replace("\\s", "[$WS]").replace("\\S", "[^$WS]").replace("\\d", "\\p{Nd}").replace("\\b", BOUNDARY),
        if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet(),
    )

    private val SPEAKER = py("""^[A-Z][A-Za-z0-9 .&'-]{1,24}:\s+\S""")
    private val SLIDER = py("""\b\d+\s*/\s*\d+\s*<""")
    private val HEART_CARD = py("♡\\s*[0-9A-Za-z]")
    private val PRICE = py("""(?:[+\-*]\s*\$\s*\d|\$\s*\d[\d,.]*(?:\s*/\s*\$\s*\d[\d,.]*)?|\b\d[\d,.]*\s*(?:AED|USD|EUR|GBP)\b)""")
    private val PHONE_555 = py("""\b555[-\s]\d{4}\b""")
    private val URL = py("""(?:https?://|\b[a-z0-9-]+\.(?:com|net|org)/)""", ignoreCase = true)
    private val PLATE_CODE = py("""^[a-zA-Z]?\d{2,3}\s+\d{3,4}$""")
    private val SIGN_MARK = py("""(?:\*\*\*+|\s-\s|\s&\s*$)""")
    private val SPACES = py("""\s+""")
    private val LINE_BREAKS = Regex("\r\n|[\n\r\u000B\u000C\u001C-\u001E\u0085\u2028\u2029]")
    private val TITLE_WORD = Regex("^[A-Z][a-z]{2,}")
    private val LEADING_NON_LETTERS = Regex("^[^A-Za-z]+")
    private val NOT_LOWER = Regex("[^a-z]")
    private val NOT_LOWER_APOSTROPHE = Regex("[^a-z']")
    private val NOT_LOWER_DIGIT = Regex("[^a-z0-9]")
    private val NOT_UPPER_DIGIT_APOSTROPHE = Regex("[^A-Z0-9']")
    private val NOT_ASCII_LETTER = Regex("[^A-Za-z]")
    private val QUOTE_ENDS = charArrayOf('"', '\'', '”', '’', '»', ')', ']')

    private val SHORT_WORD_1 = setOf(
        "NO", "YES", "OK", "OKAY", "RUN", "STOP", "WAIT", "HELP", "HEY", "HI", "GO", "MOVE", "DUCK", "FIRE", "SHOOT", "DIVE",
        "JUMP", "HIDE", "STAY", "BACK", "OUT", "DOWN", "UP", "WHAT", "WHY", "WHO", "WHERE", "WHEN", "HOW", "REALLY", "PLEASE",
        "SORRY", "THANKS", "BYE", "HELLO", "FINE", "SURE", "DONE", "DAMN", "SHIT", "FUCK", "HELL", "MAN", "BRO", "DUDE", "JASON",
        "LUCIA", "CAL", "FREEZE", "CAREFUL", "HURRY", "LOOK", "WATCH", "LISTEN", "EASY", "RELAX", "BREATHE", "CHECK", "NICE",
        "COOL", "DEAL", "GREAT", "TRUE", "RIGHT", "WRONG", "MINE", "YOURS", "OURS", "THEIRS", "WHOA", "WOW", "OOF", "OW", "OUCH",
        "UGH", "HMM", "SHH", "PSST",
    )
    private val SHORT_WORD_2 = setOf(
        "LOOK OUT", "WATCH OUT", "GET DOWN", "STAY DOWN", "HOLD ON", "COME ON", "SHUT UP", "LET'S GO", "LETS GO", "WATCH IT",
        "HEADS UP", "OH NO", "OH SHIT", "OH FUCK", "MY GOD", "DROP IT", "RUN AWAY", "NO WAY", "GET OUT", "GET IN", "GET UP",
        "BACK OFF", "BACK UP", "HANG ON", "GOOD GOD", "THANK GOD", "HELL NO", "HELL YEAH", "FUCK NO", "FUCK YEAH", "OF COURSE",
        "NOT NOW", "RIGHT NOW", "DON'T MOVE", "DONT MOVE",
    )
    private val SIGN_EXCLAMATIONS = setOf(
        "SPECIAL OFFER", "WE DELIVER", "NOW OPEN", "FOR SALE", "TO BOOK", "CALL NOW", "HALF OFF", "BUY ONE", "SOLD OUT",
        "NO PARKING", "KEEP OUT", "EXIT ONLY", "ONE WAY", "PRIVATE PROPERTY",
    )
    private val SPOKEN_LOWER_HINTS = setOf(
        "i", "you", "he", "she", "we", "they", "me", "him", "her", "us", "them", "is", "are", "was", "were", "am", "have", "has",
        "had", "do", "does", "did", "cost", "costs", "owe", "owes", "pay", "paid", "give", "gave", "want", "need", "got", "get",
        "bet", "worth", "took", "take", "make", "made",
    )
    private val MISSION_VERBS = setOf(
        "go", "follow", "steal", "get", "take", "call", "find", "wait", "return", "protect", "defend", "destroy", "collect",
        "search", "deliver", "talk", "speak", "buy", "open", "leave", "check", "look", "watch", "help", "save", "move", "park",
        "meet", "pick", "drop", "put", "grab", "hold", "press", "use", "read", "start", "stop", "run", "drive", "fly", "swim",
        "climb", "jump", "shoot", "kill", "hide", "escape", "rescue", "support", "approach", "deal", "untie", "inspect",
        "meditate", "enter", "exit", "lose", "reach", "locate", "investigate", "photograph", "secure", "clear", "survive",
        "avoid", "evade", "catch", "chase", "escort", "tail", "track", "got", "keep", "stay", "come", "bring", "send", "answer",
        "hang", "grill",
    )
    private val STOREFRONT_WORDS = setOf(
        "station", "parts", "estate", "realty", "charters", "outfitters", "mart", "supermarket", "pharmacy", "liquor", "hardware",
        "towing", "garage", "motel", "hotel", "diner", "grill", "cafe", "bakery", "plaza", "mall", "rentals", "storage",
        "services", "supplies", "department", "company", "corp", "inc", "llc", "ltd", "rating", "burger", "pizza", "tacos",
        "beer", "soda", "water", "rum", "cigars", "pawn", "loans", "insurance", "drinks", "lure", "swatch", "swatches",
        "collection",
    )
    private val NON_SIGN_STOPWORDS = setOf("of", "the", "and", "for", "at", "in", "on", "to", "a", "an", "&", "-")
    private val ACRONYMS = setOf("TV", "VIP", "USA", "FBI", "FIB", "IAA", "PSS", "PS5")

    private fun pyStrip(text: String) = text.trim { it.isWhitespace() || it == '\u0085' }
    private fun hasLetter(word: String) = word.codePoints().anyMatch { Character.isLetter(it) }
    private fun firstIsUpper(word: String) = Character.isUpperCase(word.codePointAt(0))

    /** Sentence end: ".", "!", "?" or "…" after trailing quotes and brackets. */
    private fun endsSentence(text: String) = pyStrip(text).trimEnd(*QUOTE_ENDS).lastOrNull()?.let { it in ".!?…" } ?: false

    /** A speaker label with lowercase letters ("Lucia: ..."); ALL-CAPS "POSITION: PG" is not one. */
    private fun hasSpeakerPrefix(text: String) = LINE_BREAKS.split(text).any { line ->
        val s = pyStrip(line)
        SPEAKER.containsMatchIn(s) && s.substringBefore(':').any { it.isLowerCase() }
    }

    /** Three equal words in a row, or "a b a b" (banner and garment prints). */
    private fun hasRepeatedNgram(tokens: List<String>): Boolean {
        val clean = tokens.map { NOT_LOWER_DIGIT.replace(it.lowercase(Locale.ROOT), "") }.filter { it.length >= 2 }
        if (clean.size >= 3 && (0..clean.size - 3).any { clean[it] == clean[it + 1] && clean[it + 1] == clean[it + 2] }) return true
        return clean.size >= 4 && (0..clean.size - 4).any { clean[it] == clean[it + 2] && clean[it + 1] == clean[it + 3] }
    }

    /**
     * [text] (OCR, any number of lines) is a sign, ad, price, plate or HUD string, not dialogue. [box] (0..1 in the frame)
     * and [frameHeight] (px) add the optional geometry rules; the pipeline passes neither (its geometry is in [reason]).
     */
    fun looksLikeSceneText(text: String, box: TextBox? = null, frameHeight: Int? = null): Boolean {
        val t = pyStrip(text)
        if (t.isEmpty()) return false
        val letters = t.codePoints().filter { Character.isLetter(it) }.toArray()
        val hasDigit = t.codePoints().anyMatch { PackFuzzy.isDigit(it) }
        if (letters.size < 2) return (hasDigit && !endsSentence(t) && '$' !in t) || ('$' in t && hasDigit)
        if (hasSpeakerPrefix(t)) return false

        val words = t.split(SPACES).filter { hasLetter(it) }
        val endsSent = endsSentence(t)
        val lowerWords = words.map { NOT_LOWER_APOSTROPHE.replace(it.lowercase(Locale.ROOT), "") }.toSet()
        val spoken = lowerWords.any { it in SPOKEN_LOWER_HINTS }

        // 1. Overlays that are never dialogue: social cards, menu sliders, URLs, prices, 555 phones, plate codes.
        if (HEART_CARD.containsMatchIn(t) || SLIDER.containsMatchIn(t) || URL.containsMatchIn(t)) return true
        if (PLATE_CODE.containsMatchIn(t)) return true
        if (PRICE.containsMatchIn(t) && !(endsSent && spoken)) return true
        if (PHONE_555.containsMatchIn(t) && !endsSent) return true

        // 2. ALL-CAPS or mostly caps (only OCR lowercase noise, no title-case sentence words).
        val upper = letters.count { Character.isUpperCase(it) }
        val lower = letters.count { Character.isLowerCase(it) }
        val hasTitleWord = words.any { TITLE_WORD.containsMatchIn(LEADING_NON_LETTERS.replace(it, "")) }
        if (lower == 0 || (!hasTitleWord && upper.toDouble() / letters.size >= 0.80 && !spoken)) {
            if (!endsSent || hasRepeatedNgram(words)) return true
            val plainCaps = pyStrip(words.joinToString(" ") { NOT_UPPER_DIGIT_APOSTROPHE.replace(it.uppercase(Locale.ROOT), "") })
            if (plainCaps in SIGN_EXCLAMATIONS) return true
            if (words.size >= 3) return !("?!" in t || "!?" in t)
            // 1-2 words ending in . ! ?: keep only the short shouted lines of the guard lists (RUN!, LOOK OUT!).
            if (t.trimEnd(*QUOTE_ENDS).lastOrNull() == '.') return !(words.size == 1 && plainCaps in SHORT_WORD_1)
            return if (words.size == 1) plainCaps !in SHORT_WORD_1 else plainCaps !in SHORT_WORD_2
        }

        // 3. Repeated capitalised words in mixed case (bus and garment prints).
        if (!endsSent && t.none { it == ',' || it == ';' } && words.filter { Character.isLetter(it.codePointAt(0)) }.all { firstIsUpper(it) } &&
            hasRepeatedNgram(words)) return true

        // 4. Brand + ALL-CAPS product word ("Patriot BEER 12").
        if (!endsSent && words.size <= 4 && words.any { word ->
                val letterOnly = NOT_ASCII_LETTER.replace(word, "")
                letterOnly.length >= 3 && letterOnly.all { it in 'A'..'Z' } && letterOnly !in ACRONYMS
            }) return true

        // 5. Storefront and rating signs: title-case noun phrase, no sentence end, no mission verb at the start.
        if (!endsSent && t.none { it == ',' || it == ';' } && words.size in 1..6) {
            val firstWord = NOT_LOWER.replace(words[0].lowercase(Locale.ROOT), "")
            val significant = words.filter { it.lowercase(Locale.ROOT) !in NON_SIGN_STOPWORDS && hasLetter(it) }
            val required = if (significant.size <= 2) significant.size else significant.size - 1
            val titleLike = significant.isNotEmpty() &&
                significant.count { firstIsUpper(it) || NOT_ASCII_LETTER.replace(it, "").length <= 2 } >= required
            if (titleLike && firstWord !in MISSION_VERBS) {
                if (words.any { NOT_LOWER.replace(it.lowercase(Locale.ROOT), "") in STOREFRONT_WORDS }) return true
                if (SIGN_MARK.containsMatchIn(t)) return true
            }
        }

        // 6. Optional geometry: tiny or giant lettering, mid-screen or far off-centre short fragments.
        if (box != null) {
            val middleX = (box.left + box.right) / 2.0
            val middleY = (box.top + box.bottom) / 2.0
            val lineHeight = (box.bottom - box.top) / maxOf(1, t.count { it == '\n' } + 1)
            if (frameHeight != null && frameHeight > 0) {
                if (lineHeight * frameHeight < 16.0 || lineHeight > 0.14) return true
            } else if (lineHeight > 0.14) return true
            if (middleY > 0.24 && middleY < 0.68 && (abs(middleX - 0.5) > 0.16 || (words.size <= 4 && !endsSent))) return true
            if (abs(middleX - 0.5) > 0.28 && words.size <= 4 && !endsSent) return true
        }
        return false
    }
}

/**
 * Bu oturumda kesin altyazı okunan yükseklikler (karenin yüksekliğine oranla). Altyazı her oyunda kendi yerinde durur;
 * orada okunan kısa satır ("Let's go") tabela sayılmaz ([SceneText.reason]). Kesin altyazı: ortalanmış, sahne yazısı
 * sayılmayan ve en az dört sözcüklü, konuşma noktalamalı ya da konuşan adlı blok. Hat sıfırlanınca unutulur (Mac ve
 * Windows: SubtitleBand).
 */
class SubtitleBand {
    private data class Span(val top: Double, val bottom: Double, val line: Double)

    private val spans = ArrayList<Span>()

    /** Kutunun (karede) dikey ortası hatırlanan bir altyazı yüksekliğine ([MARGIN] satır boyu payla) düşüyor mu. */
    fun contains(box: TextBox): Boolean {
        val middle = (box.top + box.bottom) / 2
        return spans.any { middle >= it.top - MARGIN * it.line && middle <= it.bottom + MARGIN * it.line }
    }

    /** Seçilen altyazı bloğu kesin altyazıysa yüksekliği hatırlanır. Satır kutuları [area]'ya oranlıdır. */
    fun record(block: Reading, area: TextBox) {
        val first = block.lines.firstOrNull() ?: return
        val box = block.box?.placedIn(area) ?: return
        if (!SceneText.isCentered(box)) return
        val sure = SpeakerPrefix.split(first.text) != null || SceneText.wordCount(block.text) >= SURE_WORDS ||
            block.lines.any { SceneText.looksSpoken(it.text) }
        if (!sure || SceneText.isSceneText(block, area)) return
        val line = (box.bottom - box.top) / block.lines.size
        spans.removeAll { abs(it.top - box.top) < line / 2 && abs(it.bottom - box.bottom) < line / 2 }
        spans.add(Span(box.top, box.bottom, line))
        while (spans.size > CAPACITY) spans.removeAt(0)
    }

    fun reset() = spans.clear()

    companion object {
        /** En çok bu kadar yükseklik hatırlanır (en eskisi düşer). */
        const val CAPACITY = 6
        /** Kesin altyazı sayılmak için en az sözcük (noktalaması ya da konuşan adı yoksa). */
        const val SURE_WORDS = 4
        /**
         * Hatırlanan yüksekliğin her yanındaki pay (satır boyuna oranla). GTA 6'da görev satırı ("Follow the plane")
         * altyazının hemen altında belirir; pencere kaynağında orta noktası bir satır payının hemen dışında kalıyordu
         * (Mac/Windows: aynı).
         */
        const val MARGIN = 1.5
    }
}
