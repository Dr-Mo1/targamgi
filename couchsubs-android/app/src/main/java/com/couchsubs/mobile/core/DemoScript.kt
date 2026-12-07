// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

/**
 * Deneme modu (iPhone/Mac `DemoScript` ile aynı): konsol olmadan uygulamanın bütün hattını gösteren örnek altyazılar.
 * Satırlar özgündür (oyun, marka ya da logo yok); kareler [com.couchsubs.mobile.remoteplay.SampleFrameSource]'ta çizilir.
 */
object DemoScript {
    data class Line(val english: String, val turkish: String, val arabic: String)

    val lines = listOf(
        Line("We should reach the lighthouse before dark.", "Hava kararmadan deniz fenerine varmalıyız.", "علينا الوصول إلى المنارة قبل حلول الظلام."),
        Line("The bridge is gone. We need another way across.", "Köprü yıkılmış. Karşıya geçmek için başka bir yol lazım.", "لقد انهار الجسر. نحتاج إلى طريق آخر للعبور."),
        Line("Stay close to me and keep your voice down.", "Yanımdan ayrılma ve sesini alçak tut.", "ابقَ قريبًا مني واخفض صوتك."),
        Line("I found a map in the old captain's cabin.", "Yaşlı kaptanın kamarasında bir harita buldum.", "عثرتُ على خريطة في مقصورة القبطان القديم."),
        Line("Do you hear that? Something is moving in the fog.", "Duydun mu? Siste bir şey hareket ediyor.", "هل تسمع ذلك؟ هناك شيء يتحرك وسط الضباب."),
        Line("Light the lantern. We can't see a thing out here.", "Feneri yak. Burada hiçbir şey göremiyoruz.", "أشعِل المصباح. لا نستطيع رؤية أي شيء هنا."),
        Line("The storm will reach the harbor within an hour.", "Fırtına bir saat içinde limana ulaşacak.", "ستصل العاصفة إلى الميناء خلال ساعة."),
        Line("If we take the boat, we can be there by morning.", "Tekneyi alırsak sabaha orada olabiliriz.", "إذا أخذنا القارب، يمكننا الوصول قبل الصباح."),
        Line("Thank you for coming back for me.", "Benim için geri döndüğün için teşekkürler.", "شكرًا لك لأنك عدتَ من أجلي."),
        Line("Keep the key safe. We will need it at the gate.", "Anahtarı sakla. Kapıda ona ihtiyacımız olacak.", "حافِظ على المفتاح جيدًا. سنحتاجه عند البوابة."),
        Line("Follow the river north until you see the tower.", "Kuleyi görene kadar nehri kuzeye doğru takip et.", "اتبع النهر شمالًا حتى ترى البرج."),
        Line("Rest now. Tomorrow will be a long day.", "Şimdi dinlen. Yarın uzun bir gün olacak.", "استرح الآن. سيكون الغد يومًا طويلًا."),
    )

    /** Karenin sol üstündeki görev yazısı ("Ekranı çevir" ve ek alanlar bunu da çevirir). */
    val objective = Line("Objective: Reach the lighthouse", "Görev: Deniz fenerine ulaş", "المهمة: الوصول إلى المنارة")

    /** Her satırın görünme süresi ve aradaki altyazısız süre (ms). */
    const val LINE_MS = 3600L
    const val GAP_MS = 900L

    /** Başlangıçtan [elapsedMs] sonra gösterilen satırın sırası (altyazısız aralıkta null); ilk satır kısa boşluktan sonra. */
    fun lineIndex(elapsedMs: Long, lineMs: Long = LINE_MS, gapMs: Long = GAP_MS): Int? {
        val shifted = elapsedMs - gapMs
        if (shifted < 0) return null
        val cycle = lineMs + gapMs
        if (shifted % cycle >= lineMs) return null
        return ((shifted / cycle) % lines.size).toInt()
    }

    /** Built-in offline demo translation for [language] ("tr" or "ar"); no network or API key required. */
    fun translation(text: String, language: String = "tr"): String? {
        val wanted = TextMatch.normalize(text)
        if (wanted.isEmpty()) return null
        val all = lines + objective
        val match = all.firstOrNull { TextMatch.normalize(it.english) == wanted }
            ?: all.firstOrNull { TextMatch.isSimilar(TextMatch.normalize(it.english), wanted, 0.8) }
            ?: return null
        return if (language == "ar") match.arabic else match.turkish
    }
}

/**
 * Deneme modunun çevirmeni: seçili motor (varsayılanı cihazdaki ücretsiz çeviri) çevirir; motor çeviremezse (model
 * inmemiş, ağ ya da anahtar yok) örnek satırların gömülü hazır çevirisi gösterilir.
 */
class DemoTranslator(private val base: TextTranslator?, private val language: String = "tr") : TextTranslator {
    override val translationLanguage: String get() = base?.translationLanguage ?: language

    override fun translate(text: String): String {
        if (base != null) {
            try {
                val result = base.translate(text)
                if (result.isNotBlank()) return result
            } catch (error: InterruptedException) {
                throw error
            } catch (error: Exception) {
                // Hazır çeviriye düşülür.
            }
        }
        return DemoScript.translation(text, language) ?: text
    }

    override fun translateAll(texts: List<String>): List<String> {
        if (base != null) {
            try {
                val results = base.translateAll(texts)
                if (results.size == texts.size) return results
            } catch (error: InterruptedException) {
                throw error
            } catch (error: Exception) {
                // Hazır çeviriye düşülür.
            }
        }
        return texts.map { DemoScript.translation(it, language) ?: it }
    }

    override val translatesTogether: Boolean get() = base?.translatesTogether ?: false

    override fun noteSpeaker(name: String) {
        base?.noteSpeaker(name)
    }
}
