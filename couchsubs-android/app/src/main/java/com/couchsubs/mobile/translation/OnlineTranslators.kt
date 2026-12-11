// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.translation

import com.couchsubs.mobile.core.PackKey
import com.couchsubs.mobile.core.SubtitleSegmenter
import com.couchsubs.mobile.core.PlayerCharacterInference
import com.couchsubs.mobile.core.TranslationDialogue
import com.couchsubs.mobile.core.TextMatch
import com.couchsubs.mobile.core.TextTranslator
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Çevrimiçi anahtarın durumu (ayarlardaki "Dene" ve ana ekrandaki uyarı için). */
/**
 * Çevrimiçi çeviri anahtarı denendiğinde ne çıktı. BUSY: hizmete ulaşıldı ama şu an yoğun (5xx), yanıt zamanında
 * gelmedi ya da dakikalık sınıra takıldı; anahtar reddedilmedi, internet de çalışıyor (Windows/Mac ile aynı).
 */
enum class OnlineKeyState {
    VALID, INVALID, QUOTA_EXCEEDED, MODEL_REJECTED, UNREACHABLE, BUSY,
    /** Hizmet anahtarı kabul etti ama gizli depoya (Keystore) yazılamadı; kayıt başarılı sayılmaz (Mac ile aynı). */
    KEY_NOT_STORED;

    companion object {
        /** İstek hatasının türü: zaman aşımı yoğunluktur (hizmete ulaşıldı, yanıt gelmedi), diğer ağ hataları ulaşılamadır. */
        fun of(error: Exception): OnlineKeyState = when (error) {
            is OnlineException -> error.state
            is SocketTimeoutException -> BUSY
            else -> UNREACHABLE
        }
    }
}

/** [rateLimited]: hizmet 429 döndü (DeepL: çok sık istek); bekleme süresince istek gönderilmez. */
class OnlineException(val state: OnlineKeyState, val rateLimited: Boolean = false) : IOException("online translation failed: $state")

/** Why our server refused a translation. The UI shows the reason; the line is not quietly handed to the free engine. */
enum class GateError {
    /** 403 trial_expired / plan_expired / trial_used_on_device: the subscribe screen. */
    ACCESS_ENDED,
    /** 429 cap_reached: today's limit. */
    CAP_REACHED,
    /** 503 maintenance: the server's own message. */
    MAINTENANCE,
    /** 401 after the one refresh, 403 account_not_found or any other 403. */
    ACCOUNT_PROBLEM,
}

/** A typed refusal from translate-gate; [code] is the server's `error` value, [serverMessage] its `message` (maintenance). */
class GateException(val error: GateError, val code: String, val serverMessage: String? = null) :
    IOException("translate-gate refused: $code") {
    companion object {
        private val ACCESS_CODES = setOf("trial_expired", "plan_expired", "trial_used_on_device", "device_mismatch")

        /** The refusal for a gate reply (401, 403, 429, 503); null for every other status (those keep the usual error path). */
        fun from(status: Int, body: String): GateException? {
            val json = try {
                JSONObject(body)
            } catch (_: JSONException) {
                null
            }
            val code = json?.takeUnless { it.isNull("error") }?.optString("error").orEmpty()
            val message = json?.takeUnless { it.isNull("message") }?.optString("message")?.ifBlank { null }
            return when (status) {
                401 -> GateException(GateError.ACCOUNT_PROBLEM, code.ifEmpty { "unauthorized" }, message)
                403 -> GateException(if (code in ACCESS_CODES) GateError.ACCESS_ENDED else GateError.ACCOUNT_PROBLEM, code, message)
                429 -> GateException(GateError.CAP_REACHED, code.ifEmpty { "cap_reached" }, message)
                503 -> GateException(GateError.MAINTENANCE, code.ifEmpty { "maintenance" }, message)
                else -> null
            }
        }
    }
}

/**
 * Hizmetin bildirdiği dakikalık istek sınırı aşımı (429; Windows: AiRateLimit). [retryAfterMs]: hizmetin önerdiği
 * bekleme ("retryDelay"), [requestsPerMinute]: bildirdiği dakikalık istek sınırı ("quotaValue"); yoksa null.
 */
data class AiRateLimit(val retryAfterMs: Long? = null, val requestsPerMinute: Int? = null)

/** Dakikalık sınır aşıldı: gün sınırından farklı olarak kısa sürer, kullanıcıya hata gösterilmez. */
class AiRateLimitedException(val limit: AiRateLimit) : IOException("rate limited")

/** Yapay zekâ hizmetleri (Windows: AiProvider, Mac: AIProvider). */
enum class AiProvider(val id: String, val displayName: String) {
    GEMINI("gemini", "Gemini"), OPENAI("openai", "OpenAI"), CLAUDE("claude", "Claude"),
    /** Aynı ağdaki bilgisayarda Ollama, LM Studio ya da başka OpenAI uyumlu sunucu (bkz. [LocalAiServer]). */
    LOCAL("local", "Local model");
}

/** Çevrimiçi motorun yapay zekâ hizmeti (DeepL ve ücretsiz motorda null). */
val com.couchsubs.mobile.settings.EngineChoice.aiProvider: AiProvider?
    get() = when (this) {
        com.couchsubs.mobile.settings.EngineChoice.GEMINI -> AiProvider.GEMINI
        com.couchsubs.mobile.settings.EngineChoice.OPENAI -> AiProvider.OPENAI
        com.couchsubs.mobile.settings.EngineChoice.CLAUDE -> AiProvider.CLAUDE
        com.couchsubs.mobile.settings.EngineChoice.LOCAL -> AiProvider.LOCAL
        else -> null
    }

/** Listedeki bir model ve onunla gönderilen ayarlar (ortak ai-models.json). */
data class AiModel(
    val id: String,
    val label: String,
    val effort: String? = null,
    val thinking: String? = null,
    val freeTier: Boolean = false,
    val requestsPerMinute: Int? = null,
) {
    companion object {
        /** Kayıtlı kimlikteki model; kayıt yoksa ya da listede yoksa listenin ilki (varsayılan; Mac ve iPhone ile aynı). */
        fun selected(models: List<AiModel>, id: String?): AiModel? = models.firstOrNull { it.id == id } ?: models.firstOrNull()

        /** Uygulamayla gelen ai-models.json; okunamazsa boş. */
        fun load(context: android.content.Context): Map<String, List<AiModel>> = try {
            parse(context.assets.open("ai-models.json").use { String(it.readBytes(), Charsets.UTF_8) })
        } catch (error: Exception) {
            emptyMap()
        }

        /** ai-models.json: hizmet adı → modeller; "_comment" gibi dizi olmayan alanlar atlanır. */
        fun parse(json: String): Map<String, List<AiModel>> {
            val root = JSONObject(json)
            val result = mutableMapOf<String, List<AiModel>>()
            for (name in root.keys()) {
                val array = root.optJSONArray(name) ?: continue
                val models = (0 until array.length()).mapNotNull { array.optJSONObject(it) }.map { item ->
                    AiModel(
                        item.getString("id"), item.getString("label"),
                        item.optString("effort").ifEmpty { null }, item.optString("thinking").ifEmpty { null },
                        item.optBoolean("freeTier", false),
                        if (item.has("requestsPerMinute")) item.optInt("requestsPerMinute") else null,
                    )
                }
                if (models.isNotEmpty()) result[name] = models
            }
            return result
        }
    }
}

/**
 * Anahtar kaydedilmeden önce denenir (Mac/iPhone: DeepLTranslator.check ve AITranslationCore.test ile aynı kural):
 * DeepL'de kullanım sorgulanır, yapay zekâ hizmetinde örnek bir satır çevrilir. Geçerli, kotası dolmuş ya da modeli
 * reddedilen anahtar kabul edilir (anahtar doğrudur); geçersiz ya da ulaşılamayan anahtar kaydedilmez.
 */
object KeyCheck {
    /** Denemede çevrilen örnek satır (iPhone ile aynı). */
    const val SAMPLE = "KRATOS: We go now. Stay close, boy."

    fun accepted(state: OnlineKeyState) =
        state == OnlineKeyState.VALID || state == OnlineKeyState.QUOTA_EXCEEDED || state == OnlineKeyState.MODEL_REJECTED ||
            state == OnlineKeyState.BUSY

    /** DeepL anahtarının bu ayki kullanımı (Mac/iPhone: OnlineKeyCheck): durum ve kullanılan / toplam karakter. */
    data class DeepLUsage(val state: OnlineKeyState, val used: Long = 0, val limit: Long = 0)

    /** DeepL: /usage; bu ay kota dolduysa QUOTA_EXCEEDED. Bloklar. */
    fun deepL(key: String, http: Http = Http.Default): OnlineKeyState = deepLUsage(key, http).state

    /** DeepL: /usage (karakter kotasından yemez); Ayarlar'daki "Bu ay: …" satırı bunu gösterir. Bloklar. */
    fun deepLUsage(key: String, http: Http = Http.Default): DeepLUsage {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return DeepLUsage(OnlineKeyState.INVALID)
        return try {
            val (status, body) = http.send("GET", DeepLTranslator.baseUrl(trimmed) + "usage",
                mapOf("Authorization" to "DeepL-Auth-Key $trimmed"), null, 6000)
            if (status !in 200..299) return DeepLUsage(DeepLTranslator.failure(status))
            val usage = JSONObject(body)
            val count = usage.optLong("character_count", 0)
            val limit = usage.optLong("character_limit", 0)
            DeepLUsage(if (limit > 0 && count >= limit) OnlineKeyState.QUOTA_EXCEEDED else OnlineKeyState.VALID, count, limit)
        } catch (error: IOException) {
            DeepLUsage(OnlineKeyState.UNREACHABLE)
        } catch (error: JSONException) {
            DeepLUsage(OnlineKeyState.UNREACHABLE)
        }
    }

    /** Yapay zekâ hizmeti: örnek satır seçilen modelle çevrilir. Bloklar. */
    fun ai(provider: AiProvider, key: String, model: AiModel, http: Http = Http.Default, server: LocalAiServer? = null, target: String = "tr",
           arabicPrompt: String = ArabicPrompt.TEXT): OnlineKeyState =
        aiSample(provider, key, model, http, server, target, arabicPrompt).first

    /**
     * Örnek satırın çevirisi ve durum ("Bağlantıyı dene" çeviriyi de gösterir). Yerel modelde anahtar isteğe bağlıdır;
     * sunucu adresi [server]'dan gelir.
     */
    fun aiSample(provider: AiProvider, key: String, model: AiModel, http: Http = Http.Default, server: LocalAiServer? = null, target: String = "tr",
                 arabicPrompt: String = ArabicPrompt.TEXT): Pair<OnlineKeyState, String?> {
        if (provider != AiProvider.LOCAL && key.isBlank()) return OnlineKeyState.INVALID to null
        if (provider == AiProvider.LOCAL && server == null) return OnlineKeyState.UNREACHABLE to null
        return try {
            var request = AiRequest.build(provider, key, model, listOf(SAMPLE), emptyList(), server = server, target = target, arabicPrompt = arabicPrompt)
            val timeout = if (provider == AiProvider.LOCAL) LocalAiServer.TIMEOUT_MS else 15000
            var (status, body) = http.send("POST", request.url, request.headers, request.body, timeout)
            // Düşünmeyi kapatan alanları tanımayan eski Ollama 400 verir; alanlarsız yeniden denenir.
            if (status == 400 && server?.disablesThinking == true) {
                request = AiRequest.build(provider, key, model, listOf(SAMPLE), emptyList(), server = server, thinkingOff = false, target = target, arabicPrompt = arabicPrompt)
                val retry = http.send("POST", request.url, request.headers, request.body, timeout)
                status = retry.first
                body = retry.second
            }
            // Dakikalık sınıra takıldıysa anahtar geçerlidir, hizmet şu an yoğundur (bakiye bitmedi).
            if (status !in 200..299) return (if (AiRequest.rateLimit(status, body) != null) OnlineKeyState.BUSY else AiRequest.failure(status, body)) to null
            OnlineKeyState.VALID to AiRequest.translations(AiRequest.text(provider, body), 1).first()
        } catch (error: IOException) {
            OnlineKeyState.of(error) to null
        } catch (error: JSONException) {
            OnlineKeyState.UNREACHABLE to null
        }
    }
}

/**
 * The User-Agent every request of the app to its own hosts sends. Cloudflare Bot Fight Mode on subtv.app / dl.subtv.app answers
 * 403 to the default Java/Dalvik agent, so no request may go out without it (update.json, the APK, and any future own host).
 */
object AppUserAgent {
    const val VALUE = "Targamgi-Android"
}

/** Basit HTTP: gövde gönderir, durum kodu ve yanıt gövdesi döner (testlerde sahtesi verilir). */
fun interface Http {
    fun send(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int): Pair<Int, String>

    companion object {
        val Default = Http { method, url, headers, body, timeoutMs ->
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = timeoutMs
                connection.readTimeout = timeoutMs
                connection.setRequestProperty("User-Agent", AppUserAgent.VALUE)
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                if (body != null) {
                    connection.doOutput = true
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                val stream = if (status >= 400) connection.errorStream else connection.inputStream
                // Reading and closing the stream without disconnect() returns the socket to Android's HTTP keep-alive pool.
                status to (stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: "")
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
        }
    }
}

/**
 * Cümle cümle çeviren çevrimiçi motorların ortak düzeni (Windows: DeepLTranslator ve AiTranslator): konuşmacı
 * etiketleri çevrilmez, önbellekteki cümleler yeniden gönderilmez, hata olursa o satır yerel motorla çevrilir ve bir
 * dakika hizmet denenmez. Dakikalık istek sınırında ([budget] bitti ya da hizmet 429 ile dakikalık sınırı bildirdi) hata
 * gösterilmez: satır sessizce yerel motorla çevrilir, hizmet en çok 20 saniye dinlenir (Windows ve iPhone ile aynı).
 */
abstract class SentenceTranslator<C>(
    private val local: TextTranslator?,
    protected val cache: TranslationCache = TranslationCache(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val budget: RequestBudget? = null,
) : TextTranslator {
    companion object {
        /** Hata sonrası bu süre hizmet denenmez (DeepL daha kısa bekler: [DeepLTranslator.RETRY_AFTER_MS]). */
        const val RETRY_AFTER_MS = 60_000L
        /** Dakikalık sınır aşılınca en çok bu kadar beklenir (hizmet bekleme önermezse de bu kadar). */
        const val RATE_LIMIT_PAUSE_MS = 20_000L

        /**
         * Satır ücretsiz (cihaz üstü) çeviriye düştüğünde nedeni buraya yazılır (Mac/Windows'taki altyazı günlüğündeki
         * "ücretsiz yedek: …" ile aynı); uygulama günlüğe bağlar. Anahtar ve hizmet yanıtı yazılmaz.
         */
        @Volatile var fallbackLog: ((String) -> Unit)? = null
    }

    /** Günlükteki motor adı (Mac ile aynı: "deepl", "gemini", "openai", "claude"). */
    protected open val logName: String get() = "deepl"

    private fun noteFallback(reason: String, code: String) {
        fallbackLog?.invoke("çeviri: ücretsiz yedek: $logName $reason")
        onFallback?.invoke(code, lastError)
    }

    private val names = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Cümle içinde çeviriden korunan konuşan adları (#287); yapay zekâya istemde adıyla söylenir. */
    private val speakers = SpeakerNameGuard()
    @Volatile private var pausedUntil = 0L
    /** Bekleme hizmetin 429 yanıtından mı; öyleyse yerel çeviri olmasa da istek gönderilmez. */
    @Volatile private var pauseRateLimited = false

    @Volatile var lastError: OnlineKeyState? = null
        private set
    @Volatile var onFailureChanged: ((OnlineKeyState?) -> Unit)? = null
    /** Called whenever a line falls back to the local on-device translator, with a machine-readable reason code. */
    @Volatile var onFallback: ((reason: String, state: OnlineKeyState?) -> Unit)? = null

    /** Clears any active post-error backoff pause so the next line immediately retries the online service (e.g. after Wi-Fi reconnect). */
    fun resetPause() {
        pausedUntil = 0L
        pauseRateLimited = false
    }

    /** [sentences] cümlelerini aynı sırada çevirir ([game]: oynanan oyun, yapay zekâya bağlam); hata durumunda
     *  [OnlineException] ya da [IOException]. */
    protected abstract fun request(sentences: List<String>, context: C, game: String?, names: List<String>): List<String>

    /** Bu satırdan önce gösterilenler (bağlam); satırı da sonrakilerin bağlamına ekler. */
    protected abstract fun context(text: String, game: String?): C

    protected open fun remember(text: String, translation: String, game: String?) {}

    /** Önbellek anahtarı (DeepL'de sözlük terimi içeren satıra sözlüğün izi girer; yapay zekâda oyun adı). */
    protected open fun cacheKey(text: String, game: String?): String = text

    /** Oynanan oyun (yalnız yapay zekâ kullanır); bilinmiyorsa null. */
    protected open fun game(): String? = null

    /** Hata sonrası hizmetin denenmediği süre. */
    protected open val retryAfterMs: Long get() = RETRY_AFTER_MS

    /** 429 (çok sık istek) sonrası en az bekleme; DeepL Windows ve Mac/iPhone gibi kendi süresini kullanır. */
    protected open val rateLimitPauseMs: Long get() = RATE_LIMIT_PAUSE_MS

    /** Hata sonrası bekleme; 429'da (çok sık istek) en az [rateLimitPauseMs] ve yerel çeviri olmasa da istek gitmez. */
    private fun pauseAfter(error: Exception?) {
        val rateLimited = (error as? OnlineException)?.rateLimited == true
        pausedUntil = clock() + if (rateLimited) maxOf(retryAfterMs, rateLimitPauseMs) else retryAfterMs
        pauseRateLimited = rateLimited
    }

    /** Büyük harfle kalacak ek sözcükler (sözlükteki adlar). */
    protected open val extraNames: Set<String> get() = emptySet()

    /** Konuşan adını öğrenir ("OLD MAN" → "old", "man"); korunacak adlar ayrıca. */
    override fun noteSpeaker(name: String) {
        name.split(' ').filter { it.length >= 2 }.forEach { names.add(it.lowercase(Locale.ROOT)) }
        speakers.learn(name)
        local?.noteSpeaker(name)
    }

    override fun translate(text: String): String {
        // Arama, istek ve kayıt aynı oyunla yapılır; oyun işlem sırasında değişse de sonuç başka oyuna yazılmaz.
        val game = game()
        val context = context(text, game)
        cache.get(cacheKey(text, game))?.let { return it.also { remember(text, it, game) } }
        val pieces = SubtitleSegmenter.split(text)
        for (name in pieces.mapNotNull(SubtitleSegmenter::labelName)) noteSpeaker(name)
        val known = names.toSet() + extraNames
        val translations = pieces.map { if (it.translate) cache.get(cacheKey(it.text, game)) else null }.toMutableList()
        val missing = pieces.indices.filter { pieces[it].translate && translations[it] == null }
        val sources = missing.map { SubtitleSegmenter.normalizeCase(pieces[it].text, known) }
        // Hizmetin beklemesi yalnız eksik çeviriler içindir; önbellekteki parçalar yerel motor istemez. Hata sonrası
        // beklemede yerel çeviri yoksa (indirilmemiş, açılamadı) satır düşmesin: hizmet yine denenir. 429 beklemesi kalır.
        if (sources.isNotEmpty() && clock() < pausedUntil) {
            if (pauseRateLimited) {
                noteFallback("dakikalık hizmet sınırı", "rate_limit_pause")
                return fallback(text, game)
            }
            tryLocal(text)?.let {
                noteFallback("yeniden deneme beklemesi (${lastError ?: "bekleme"})", "retry_pause")
                remember(text, it, game)
                return it
            }
        }
        // Dakikalık hak bittiyse satır sessizce yerel çeviriyle çevrilir (hata değildir). Hak uygulamanın temkinli
        // tahminidir; yerel çeviri yoksa satır denenmeden düşmesin, istek yine gönderilir.
        if (sources.isNotEmpty() && budget?.take() == false) tryLocal(text)?.let {
            noteFallback("uygulama dakikalık sınırı", "budget_limit")
            remember(text, it, game)
            return it
        }
        val translated = try {
            if (sources.isEmpty()) emptyList()
            else request(sources, context, game, SpeakerNameGuard.occurring(speakers.protected, sources.joinToString("\n"), exact = true))
                .also { report(null) }
        } catch (error: AiRateLimitedException) {
            rateLimited(error.limit)
            noteFallback("dakikalık hizmet sınırı", "rate_limit")
            return fallback(text, game)
        } catch (error: GateException) {
            // Our server refused (trial or plan ended, daily cap, maintenance): the typed error goes up so the UI can say why.
            throw error
        } catch (error: IOException) {
            // The pipeline cancelled this line (a newer one is on screen; SubtitlePipeline.abandonUndisplayableTranslation).
            // That is not a service failure: no warning, no pause. A pause sent every line of the next 15 s to the weak
            // on-device translator whenever the server was slow (DocMo's phone, 2026-11-29).
            if ((error is InterruptedIOException && error !is SocketTimeoutException) || Thread.currentThread().isInterrupted) throw error
            val state = OnlineKeyState.of(error)
            report(state)
            pauseAfter(error)
            noteFallback("hizmet durumu: $state", "service_${state.name.lowercase()}")
            return fallback(text, game)
        } catch (error: JSONException) {
            report(OnlineKeyState.UNREACHABLE)
            pauseAfter(null)
            noteFallback("hizmet durumu: ${OnlineKeyState.UNREACHABLE}", "bad_reply")
            return fallback(text, game)
        }
        var local = false
        for ((i, index) in missing.withIndex()) {
            val piece = pieces[index].text
            // Model dizide bu cümleyi boş bıraktıysa (bozuk OCR okumasında olabiliyor, #296) yanıt yok sayılır.
            val empty = translated[i].isBlank()
            if (retriesEcho && (empty || isEcho(piece, translated[i]))) {
                val retried = tryLocal(piece)
                if (retried != null && retried.isNotBlank() && !isEcho(piece, retried)) {
                    // Yerel çeviri bu motorun önbelleğine yazılmaz.
                    noteFallback("boş veya değişmemiş yanıt", "echo_or_empty")
                    translations[index] = retried
                    local = true
                    continue
                }
            }
            if (empty) {
                // Yerel çeviri de yoksa cümle olduğu gibi kalır; boş satır gösterilmez, sonuç önbelleğe yazılmaz.
                local = true
                continue
            }
            translations[index] = translated[i]
            cache.store(cacheKey(piece, game), translated[i])
        }
        val result = pieces.indices.joinToString("") { translations[it] ?: pieces[it].text }
        if (!local) cache.store(cacheKey(text, game), result)
        remember(text, result, game)
        return result
    }

    /**
     * Çevirmeden geri verilen cümle yerel motorla yeniden denensin mi (yalnız yapay zekâ; Windows ve iPhone'da da
     * yalnız AiTranslator/AITranslationCore yapar).
     */
    protected open val retriesEcho: Boolean get() = false

    /**
     * Model cümleyi çevirmeden geri verdi mi (hattın "zaten hedef dilde" eşiğiyle aynı). Küçük yerel modeller İngilizce
     * cümleyi sık sık olduğu gibi döndürüyor ("You think I'm on the run?"); hat bunu Türkçe sanıp hiç göstermiyor,
     * önbellek de öyle saklıyordu (#245).
     */
    private fun isEcho(source: String, translation: String) =
        TextMatch.isSimilar(TextMatch.normalize(source), TextMatch.normalize(translation), 0.90)

    /**
     * Cümle cihaz üstü çeviriyle denenir; yerel çeviri yoksa ya da hata verirse null. Geri verilen cümlede o da aynı
     * kalırsa (ad, konsolun Türkçe menüsü) çevrilecek bir şey yoktur ve modelin yanıtı önbelleğe yazılır; hizmet
     * beklerken null dönerse istek yine gönderilir.
     */
    private fun tryLocal(text: String): String? =
        try {
            local?.translate(text)
        } catch (error: InterruptedException) {
            throw error
        } catch (error: Exception) {
            null
        }

    private fun fallback(text: String, game: String?): String =
        (local ?: throw IOException("no local translator")).translate(text).also { remember(text, it, game) }

    /** Toplu çeviride ("ekranı çevir") hizmet şu an dinleniyor mu (son hatadan sonra bir dakika denenmez). */
    protected fun paused(): Boolean = clock() < pausedUntil

    /** Toplu çevirinin tek isteği kullanıcının tuşa basmasıyla gider: hak bitmiş olsa da gönderilir, ama sayılır. */
    protected fun countRequest() {
        budget?.take()
    }

    /** Toplu çeviri hizmetten döndü: hata durumu temizlenir. */
    protected fun succeeded() = report(null)

    /** Toplu çeviri hata verdi: hata bildirilir ve bir dakika hizmet denenmez (dakikalık sınırda uyarısız, kısa). */
    protected fun failed(error: Exception) {
        if (error is AiRateLimitedException) {
            rateLimited(error.limit)
            noteFallback("dakikalık hizmet sınırı", "rate_limit")
            return
        }
        val state = OnlineKeyState.of(error)
        report(state)
        pauseAfter(error)
        noteFallback("hizmet durumu: $state", "service_${state.name.lowercase()}")
    }

    /**
     * Dakikalık sınır: hizmetin önerdiği kadar (en az 1, en çok 20 saniye) beklenir, ana ekranda uyarı çıkmaz; hizmet
     * daha düşük sınır bildirdiyse ona inilir.
     */
    private fun rateLimited(limit: AiRateLimit) {
        limit.requestsPerMinute?.let { budget?.lower(it) }
        pausedUntil = clock() + (limit.retryAfterMs ?: RATE_LIMIT_PAUSE_MS).coerceIn(1_000L, RATE_LIMIT_PAUSE_MS)
        pauseRateLimited = true
    }

    /** Hizmet yanıt vermeyen parçalar yerel motorla çevrilir; yerel motor yoksa hata yukarı çıkar. */
    protected fun localTranslation(text: String): String =
        (local ?: throw IOException("no local translator")).translate(text)

    private fun report(state: OnlineKeyState?) {
        if (lastError == state) return
        lastError = state
        onFailureChanged?.invoke(state)
    }
}

/**
 * Kullanıcının DeepL anahtarıyla çeviri; son 3 satır `context` olarak gider (ücretlendirilmez). Sözlükteki adlar ve
 * terimler etiketle korunur ([DeepLMarkup], iPhone ile aynı).
 */
class DeepLTranslator(
    key: String,
    fallback: TextTranslator?,
    private val http: Http = Http.Default,
    cache: TranslationCache = TranslationCache(),
    private val glossary: Glossary = Glossary.Empty,
    private val playedGame: (() -> String?)? = null,
    private val target: String = "tr",
) : SentenceTranslator<String>(fallback, cache) {
    override val translationLanguage: String get() = target
    private val key = key.trim()
    private val recent = ArrayDeque<String>()
    private var recentGame: String? = null
    /** Gerçek bağlantıyla (testlerin sahte [Http]'si değil) çalışırken bağlantıyı sıcak tutan. */
    private val warmer = if (http === Http.Default && this.key.isNotEmpty()) DeepLConnectionWarmer.Shared else null

    init {
        // Oturum başında ısınır, oyun boyunca sıcak kalır.
        warmer?.touch(this.key)
    }

    override val retryAfterMs: Long get() = DeepLTranslator.RETRY_AFTER_MS
    override val rateLimitPauseMs: Long get() = DeepLTranslator.RETRY_AFTER_MS

    override fun translate(text: String): String {
        warmer?.touch(key)
        return super.translate(text)
    }

    override fun game(): String? = playedGame?.invoke()?.trim()

    override fun cacheKey(text: String, game: String?) = if (target == "tr") DeepLMarkup.cacheKey(text, glossary) else "$target\u001f${TranslationLanguage.PROMPT_VERSION}\u001f${com.couchsubs.mobile.core.TranslationDialogue.currentSpeaker.orEmpty()}\u001f$text"
    override val extraNames: Set<String> get() = glossary.capitalWords

    companion object {
        /** Kalıcı önbellek dosyasındaki motor adı (iPhone ile aynı). */
        const val ENGINE_ID = "deepl"
        /** Hata sonrası bu süre DeepL denenmez; 1 dk oyunda çok uzundu (Windows ve Mac/iPhone ile aynı). */
        const val RETRY_AFTER_MS = 15_000L

        /**
         * Yeniden denenecek ağ hatası: bağlantı koptu, sıfırlandı vb. Zaman aşımı ([java.net.SocketTimeoutException]) ve
         * kesinti denenmez; DeepL'in durum kodları (429, 456, 403) [OnlineException] olarak gelir, denenmez.
         */
        fun isDroppedConnection(error: IOException) =
            error !is OnlineException && error !is InterruptedIOException && !Thread.currentThread().isInterrupted

        /** Ücretsiz anahtarlar ":fx" ile biter ve ayrı adrese gider. */
        fun baseUrl(key: String) = if (key.trim().endsWith(":fx")) "https://api-free.deepl.com/v2/" else "https://api.deepl.com/v2/"

        fun body(sentences: List<String>, context: String?, tagged: Boolean = false, target: String = "tr"): String = JSONObject()
            .put("text", JSONArray(sentences))
            .put("source_lang", "EN")
            .put("target_lang", target.uppercase(Locale.ROOT))
            .apply { if (!context.isNullOrEmpty()) put("context", context) }
            // Oyun konuşması: "siz" değil "sen".
            .apply { if (target == "tr") put("formality", "prefer_less") }
            .put("preserve_formatting", true)
            .apply {
                // Etiketli terimler çevrilmez.
                if (tagged) put("tag_handling", "xml").put("ignore_tags", JSONArray().put(DeepLMarkup.TAG))
            }
            .toString()

        fun failure(status: Int) = when (status) {
            401, 403 -> OnlineKeyState.INVALID
            456 -> OnlineKeyState.QUOTA_EXCEEDED
            else -> OnlineKeyState.UNREACHABLE
        }
    }

    override fun context(text: String, game: String?): String = synchronized(recent) {
        if (recentGame != game) {
            recent.clear()
            recentGame = game
        }
        val context = recent.joinToString("\n")
        if (recent.lastOrNull() != text) {
            recent.addLast(text)
            if (recent.size > TranslationLanguage.contextLines(target)) recent.removeFirst()
        }
        context
    }

    override fun request(sentences: List<String>, context: String, game: String?, names: List<String>): List<String> {
        // Sözlükteki adlar etiketle korunur; etiket varsa istek XML olarak gider, diğer cümleler de kaçırılır.
        val wrapped = sentences.map { if (target == "tr") DeepLMarkup.wrap(it, glossary) else null }
        val tagged = wrapped.any { it != null }
        val sources = if (tagged) sentences.indices.map { wrapped[it] ?: DeepLMarkup.escape(sentences[it]) } else sentences
        val send = {
            http.send(
                "POST", baseUrl(key) + "translate",
                mapOf("Authorization" to "DeepL-Auth-Key $key", "Content-Type" to "application/json"), body(sources, context, tagged, target), 4000,
            )
        }
        val (status, response) = try {
            send()
        } catch (error: IOException) {
            // Açık tutulan bağlantıyı sunucu sessizce kapatmış olabilir: yeni bağlantıyla hemen bir kez daha denenir,
            // yedek çeviriye (ve DeepL'in beklemesine) ancak ikinci hata düşürür.
            if (!isDroppedConnection(error)) throw error
            send()
        }
        if (status !in 200..299) throw OnlineException(failure(status), rateLimited = status == 429)
        val list = JSONObject(response).optJSONArray("translations") ?: throw OnlineException(OnlineKeyState.UNREACHABLE)
        if (list.length() != sentences.size) throw OnlineException(OnlineKeyState.UNREACHABLE)
        val reply = (0 until list.length()).map { list.getJSONObject(it).getString("text") }
        return if (tagged) reply.map(DeepLMarkup::unwrap) else reply
    }
}

/**
 * Ortak DeepL bağlantısını sıcak tutar (Windows: DeepLTranslator.KeepWarm, Mac/iPhone: DeepLConnectionWarmer): oturum
 * başında ve son çeviriden sonraki [KEEP_WARM_FOR_MS] boyunca her [KEEP_WARM_EVERY_MS]'de bir kullanım sorgusu
 * (`/v2/usage`; karakter kotasından yemez) gönderir. Boşta kalan bağlantı sunucuda genelde 60 sn'de kapanıyor,
 * sessizlikten sonraki ilk satır yeni TLS el sıkışmasını bekliyordu. Süre dolunca durur, sonraki çeviride yeniden başlar.
 */
class DeepLConnectionWarmer(
    private val clock: () -> Long = System::currentTimeMillis,
    private val scheduler: ScheduledExecutorService? = null,
    private val ping: (String) -> Unit,
) {
    companion object {
        const val KEEP_WARM_EVERY_MS = 40_000L
        const val KEEP_WARM_FOR_MS = 10 * 60_000L

        val Shared: DeepLConnectionWarmer by lazy {
            val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "deepl-keep-warm").apply { isDaemon = true }
            }
            DeepLConnectionWarmer(scheduler = executor) { key -> KeyCheck.deepL(key) }
        }
    }

    private var key = ""
    private var lastUsed = Long.MIN_VALUE / 2
    private var task: ScheduledFuture<*>? = null

    /** Anahtarı ve son kullanım anını yazar; sıcak tutma durmuşsa yeniden başlatır. */
    @Synchronized
    fun touch(key: String) {
        if (key.isBlank()) return
        this.key = key
        lastUsed = clock()
        if (task == null) task = scheduler?.scheduleWithFixedDelay({ tick() }, 0, KEEP_WARM_EVERY_MS, TimeUnit.MILLISECONDS)
    }

    /** Şimdi sorgu gönderilecek anahtar; son çeviriden bu yana [KEEP_WARM_FOR_MS] geçtiyse null (döngü durur). */
    @Synchronized
    fun nextPing(): String? {
        if (clock() - lastUsed > KEEP_WARM_FOR_MS || key.isEmpty()) {
            task?.cancel(false)
            task = null
            return null
        }
        return key
    }

    private fun tick() {
        val key = nextPing() ?: return
        try {
            ping(key)
        } catch (_: Exception) {
            // Sıcak tutma sessizdir: hata ana ekrana çıkmaz, sonraki turda yine denenir.
        }
    }
}

/** Targamgi Supabase Edge Function proxy forwarding Gemini generateContent requests with x-app-token. */
object TargamgiProxy {
    const val BASE_URL = "https://bmbjlvbldyxkmxoinzdd.supabase.co/functions/v1/translate"
    /** Same default Gemini model id used by the Windows app for Arabic (ai-models.json). */
    const val MODEL_ID = "gemini-3.5-flash-lite"
    const val TIMEOUT_MS = 15_000
    /** Short retry backoff for our own server so a transient error or Wi-Fi hop never leaves lines on ML Kit for long. */
    const val RETRY_AFTER_MS = 5_000L
    val MODEL = AiModel(MODEL_ID, "Fast and cheap (recommended)")

    fun url(modelId: String = MODEL_ID): String =
        "$BASE_URL?model=${URLEncoder.encode(modelId, "UTF-8")}"

    fun isAvailable(token: String = com.couchsubs.mobile.BuildConfig.TRANSLATE_APP_TOKEN): Boolean =
        token.isNotBlank()
}

/**
 * Our server's gate (1.0.48 "SubTV"): every translation belongs to a signed-in account with an active trial or plan.
 * The request body is the one [TargamgiProxy] takes; only the address and the headers differ (see [GateHeaders]).
 */
object TargamgiGate {
    const val SUPABASE_URL = "https://bmbjlvbldyxkmxoinzdd.supabase.co"
    /** Public by design (a publishable key only names the project; the account token is what authorizes). */
    const val PUBLISHABLE_KEY = "sb_publishable_F3Bcwzd7StCILckukgSyJg_2h-bmuMC"
    const val BASE_URL = "$SUPABASE_URL/functions/v1/translate-gate"
    /** After a refusal the same refusal is replayed for this long instead of asking the server on every retry. */
    const val REFUSAL_REPLAY_MS = 10_000L

    /** No build-time token is needed any more: the account provides the credentials. */
    fun isAvailable(): Boolean = true

    /**
     * What the translator needs from the account (a lambda pair, so the translator stays testable). [token] and [refresh]
     * block; they run on the translation thread. [onRefusal] tells the account (and so the UI) why the server said no.
     */
    class Session(
        val deviceId: String,
        val token: () -> String?,
        val refresh: () -> String?,
        val onRefusal: (GateException) -> Unit = {},
        val hardwareId: String? = null,
    )
}

/** Hizmete giden istek: adres, başlıklar ve gövde (Windows: AiRequest.Build, aynı biçim). */
data class AiHttpRequest(val url: String, val headers: Map<String, String>, val body: String)

/** Gate mode of the proxy request: the account's access token, device id, and hardware fingerprint. */
data class GateHeaders(val token: String, val deviceId: String, val hardwareId: String? = null)

object AiRequest {
    const val MAX_OUTPUT_TOKENS = 1024
    /** "Ekranı çevir"in tek isteğinde çıktı sınırı: ekrandaki bütün yazılar birlikte döner (Mac/iPhone ile aynı). */
    const val SCREEN_OUTPUT_TOKENS = 8192

    const val SYSTEM_PROMPT =
        "You translate English video game subtitles into natural, spoken Turkish, the way people really talk. " +
            "Characters address each other informally (use \"sen\", not \"siz\") unless the line is clearly formal. " +
            "Keep character names, place names and speaker labels such as \"ATREUS:\" exactly as they are. " +
            "Keep line breaks. Keep the meaning and tone; do not add or leave out anything. " +
            // #296: OCR kaçan/yanlış harfler ve önceki altyazının devamı olan satırlar.
            "The text is read from the screen by OCR and may have misread or missing letters (\"Y u ave to ask?\", " +
            "\"Doesn't 00k good.\"); translate the line the speaker clearly meant. " +
            "A subtitle may continue the previous one (it starts in lowercase or with a word like \"and\"); " +
            "translate it so that it reads as that continuation. " +
            // #827: menü ve görev etiketi kısa, tekil emir kipi ("Para Kazan", "Para Kazanın" değil).
            "Short menu items, objectives and button labels without a subject (\"Make Money\", \"Find Donnie's Package\") " +
            "are commands to the player: translate them as short singular informal imperatives (\"Para Kazan\", " +
            "\"Donnie'nin Paketini Bul\"), never polite or plural forms such as \"Para Kazanın\". " +
            "Reply with only the translation, no explanations, notes or quotes."

    /** Kullanıcının ek talimatında en çok bu kadar karakter gider (fazlası kesilir). */
    const val MAX_INSTRUCTION_LENGTH = 1000

    /** Ayarlardaki "Ek talimat": baştaki/sondaki boşluk atılır, sınırdan uzunsa kesilir; boşsa null. */
    fun instruction(text: String?): String? {
        var trimmed = text?.trim().orEmpty()
        if (trimmed.length > MAX_INSTRUCTION_LENGTH) trimmed = trimmed.take(MAX_INSTRUCTION_LENGTH).trimEnd()
        return trimmed.ifEmpty { null }
    }

    /** Sistem talimatı: kullanıcının ek talimatı varsa sona eklenir (#306); boşsa [SYSTEM_PROMPT] olduğu gibi gider. */
    fun systemPrompt(instruction: String?, target: String = "tr", arabicPrompt: String = ArabicPrompt.TEXT): String {
        val base = when (target) {
            "ar" -> arabicPrompt
            "tr" -> SYSTEM_PROMPT
            else -> "Translate English video game subtitles into ${TranslationLanguage.name(target)}. " +
                "Preserve meaning, tone, names and line breaks. Reply only with translations."
        }
        return AiRequest.instruction(instruction)?.let { "$base\n\n$it" } ?: base
    }

    /**
     * Ek talimatın önbellek etiketi: talimat değişince eski çeviriler dönmesin diye anahtarın başına girer. Talimat yoksa
     * null; o zaman anahtar eskisi gibidir ve önceki çeviriler geçerli kalır (iPhone, Mac ve Windows ile aynı).
     */
    fun instructionTag(instruction: String?): String? = AiRequest.instruction(instruction)?.let { extra ->
        MessageDigest.getInstance("SHA-256").digest(extra.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(16)
    }

    /** Bağlam satırı: daha önce gösterilmiş İngilizce ve (biliniyorsa) Türkçesi. */
    data class ContextLine(val source: String, val translation: String? = null, val speaker: String? = null,
        val playerCharacter: String? = null)

    /**
     * Kullanıcı iletisi: önceki satırlar (yalnız bağlam) ve çevrilecek cümleler. [names]: konuşan etiketlerinden öğrenilip
     * cümlelerde geçen adlar; model "Price"ı "Fiyat" diye çevirmesin diye adıyla söylenir (#287).
     */
    fun userMessage(sentences: List<String>, context: List<ContextLine>, game: String? = null, names: List<String> = emptyList(),
        target: String = "tr", slang: List<Pair<String, String>> = emptyList(), speaker: String? = null,
        playerCharacter: String? = null): String {
        val language = TranslationLanguage.name(target)
        val parts = mutableListOf<String>()
        if (!game.isNullOrEmpty()) parts.add("Game: $game")
        if (target == "ar") {
            dialogueHints(parts, sentences, context, speaker)
            PlayerCharacterInference.normalize(playerCharacter)?.let { player ->
                parts.add("Player character: $player (a ${if (player == "Jason") "man" else "woman"})")
            }
        }
        if (names.isNotEmpty()) parts.add(if (target == "ar")
            "Character names (write them in Arabic letters by how they sound, do not translate their meaning): ${names.joinToString(", ")}"
            else "Character names (keep them exactly as written, do not translate them): ${names.joinToString(", ")}")
        if (slang.isNotEmpty()) parts.add("Slang and idioms in these lines; say them with these expressions (the meaning, not the words): " +
            slang.joinToString("; ") { "\"${it.first}\" = \"${it.second}\"" })
        if (context.isNotEmpty()) {
            val lines = mutableListOf("Previous subtitles, for context only (do not translate them again):")
            for (line in context) {
                if (target == "ar" && line.speaker != null) lines.add("Speaker: ${line.speaker}")
                lines.add("English: ${line.source}")
                line.translation?.let { lines.add("$language: $it") }
            }
            parts.add(lines.joinToString("\n"))
        }
        val list = JSONArray(sentences).toString()
        parts.add("Translate each string in this JSON array into $language. Reply with only a JSON array of ${sentences.size} " +
            "$language strings in the same order.\n$list")
        return parts.joinToString("\n\n")
    }

    private val genders = mapOf("Jason" to "man", "Lucia" to "woman", "Cal" to "man", "Brian" to "man",
        "Boobie" to "man", "Raul" to "man", "Dre'Quan" to "man", "Real Dimez" to "women")

    /**
     * Listener guess for gendered Arabic: the last context speaker who is not the current one (port of
     * couchsubs-ar/tools/gender_exam.py infer_listener; exam 2026-11-28: 51.8% -> 59.1% with prompt v10c).
     */
    internal fun inferListener(contextSpeakers: List<String?>, speaker: String?): String {
        val unknown = "Listener: unknown, use neutral wording"
        val current = speaker?.trim()?.replace('’', '\'')?.takeIf { it.isNotEmpty() } ?: return unknown
        val other = contextSpeakers.asReversed().mapNotNull { it?.trim()?.replace('’', '\'')?.takeIf(String::isNotEmpty) }
            .firstOrNull { !it.equals(current, true) } ?: return unknown
        return when (val gender = genders.entries.firstOrNull { it.key.equals(other, true) }?.value) {
            "women" -> "Listeners: $other (women)"
            null -> "Listener: $other (gender unknown, use neutral wording)"
            else -> "Listener: $other (a $gender)"
        }
    }

    private fun dialogueHints(parts: MutableList<String>, sentences: List<String>, context: List<ContextLine>, speaker: String?) {
        if (!speaker.isNullOrBlank()) {
            parts.add("Speaker: $speaker")
            genders.entries.firstOrNull { it.key.equals(speaker.replace('’', '\''), true) }?.value?.let {
                parts.add(if (it == "women") "Speakers are women." else "Speaker is a $it.")
            }
        }
        val text = sentences.joinToString(" ").trim()
        var listenerNamed = false
        for ((name, gender) in genders) {
            if (name.equals(speaker, true)) continue
            val escaped = Regex.escape(name)
            if (Regex("^(?:Hey,?\\s+)?$escaped\\s*,|,\\s*$escaped\\s*[.!?]*$", RegexOption.IGNORE_CASE)
                    .containsMatchIn(text.replace('’', '\''))) {
                parts.add(if (gender == "women") "Listeners ($name) are women." else "Listener ($name) is a $gender.")
                listenerNamed = true
            }
        }
        if (!listenerNamed) parts.add(inferListener(context.map { it.speaker }, speaker))
        parts.add("Understand each whole sentence before translating; when it spans strings, preserve its overall meaning and keep the requested array count and order.")
        val previous = context.lastOrNull() ?: return
        val arabic = previous.translation?.takeIf { it.isNotBlank() } ?: return
        if (speaker != null && previous.speaker != null && !speaker.equals(previous.speaker, true)) return
        val ending = previous.source.trimEnd().trimEnd('"', '\'', '”', '’', ')', ']').trimEnd()
        val first = text.trimStart('"', '\'', '“', '‘', '(', '[')
        val word = first.takeWhile { it.isLetter() }
        if (ending.isEmpty() || first.isEmpty()) return
        if (ending.last() !in ".!?…" || first.first().isLowerCase() || word.lowercase(Locale.ROOT) in listOf("and", "but", "so", "or"))
            parts.add("This subtitle continues the previous one: \"${previous.source}\" (shown as \"$arabic\"); " +
                "translate it so the two read as one natural Arabic sentence. Translate only the current subtitle, without repeating the previous one.")
    }

    fun build(
        provider: AiProvider, key: String, model: AiModel, sentences: List<String>, context: List<ContextLine>,
        maxOutputTokens: Int = MAX_OUTPUT_TOKENS, game: String? = null, names: List<String> = emptyList(),
        // Ayarlardaki "Ek talimat"; sistem talimatının sonuna eklenir, boşsa hiçbir şey değişmez.
        instruction: String? = null,
        // Yerel model sunucusu (yalnız LOCAL); [thinkingOff]: Ollama'da düşünmeyi kapatan alanlar gitsin mi.
        server: LocalAiServer? = null,
        thinkingOff: Boolean = true,
        target: String = "tr", slang: List<Pair<String, String>> = emptyList(), speaker: String? = null,
        playerCharacter: String? = null,
        proxyUrl: String? = null,
        arabicPrompt: String = ArabicPrompt.TEXT,
        // Gate mode (with [proxyUrl]): account headers instead of the build-time app token.
        gate: GateHeaders? = null,
    ): AiHttpRequest {
        val trimmed = key.trim()
        val forceCleanForGame = target == "ar" && !TranslationStyle.allowsStreet(game)
        val effectiveSlang = if (forceCleanForGame) emptyList() else slang
        val effectiveArabicPrompt = if (forceCleanForGame) ArabicPrompt.CLEAN_FALLBACK else arabicPrompt
        val user = userMessage(sentences, context, game, names, target, effectiveSlang, speaker, playerCharacter)
        val system = systemPrompt(instruction, target, effectiveArabicPrompt)
        return when (provider) {
            AiProvider.GEMINI -> {
                val config = JSONObject().put("maxOutputTokens", maxOutputTokens)
                model.thinking?.let { config.put("thinkingConfig", JSONObject().put("thinkingLevel", it)) }
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
                    .put("generationConfig", config)
                if (proxyUrl != null) {
                    AiHttpRequest(
                        "${proxyUrl.trimEnd('/')}?model=${URLEncoder.encode(model.id, "UTF-8")}",
                        if (gate != null) buildMap {
                            put("Authorization", "Bearer ${gate.token}")
                            put("apikey", TargamgiGate.PUBLISHABLE_KEY)
                            put("x-device-id", gate.deviceId)
                            gate.hardwareId?.let { put("x-hardware-id", it) }
                            put("Content-Type", "application/json")
                        } else mapOf("x-app-token" to trimmed, "Content-Type" to "application/json"),
                        body.toString(),
                    )
                } else {
                    AiHttpRequest(
                        "https://generativelanguage.googleapis.com/v1beta/models/${URLEncoder.encode(model.id, "UTF-8")}:generateContent",
                        mapOf("x-goog-api-key" to trimmed, "Content-Type" to "application/json"), body.toString(),
                    )
                }
            }
            AiProvider.OPENAI -> {
                val body = JSONObject()
                    .put("model", model.id)
                    .put("messages", JSONArray()
                        .put(JSONObject().put("role", "developer").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", user)))
                    .put("max_completion_tokens", maxOutputTokens)
                model.effort?.let { body.put("reasoning_effort", it) }
                AiHttpRequest("https://api.openai.com/v1/chat/completions",
                    mapOf("Authorization" to "Bearer $trimmed", "Content-Type" to "application/json"), body.toString())
            }
            AiProvider.CLAUDE -> {
                val body = JSONObject()
                    .put("model", model.id)
                    .put("max_tokens", maxOutputTokens)
                    .put("system", system)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
                model.effort?.let { body.put("output_config", JSONObject().put("effort", it)) }
                model.thinking?.let { body.put("thinking", JSONObject().put("type", it)) }
                AiHttpRequest("https://api.anthropic.com/v1/messages",
                    mapOf("x-api-key" to trimmed, "anthropic-version" to "2023-06-01", "Content-Type" to "application/json"), body.toString())
            }
            AiProvider.LOCAL -> {
                // Ollama ve LM Studio'nun OpenAI uyumlu Chat Completions'ı (Mac/iPhone AIRequest ile aynı alanlar): yalnız
                // iki sunucunun da tanıdığı alanlar gider; anahtar boşsa Authorization başlığı hiç eklenmez.
                val local = server ?: LocalAiServer(LocalAiServer.OLLAMA_URL, model.id)
                val body = JSONObject()
                    .put("model", model.id)
                    .put("messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", user)))
                    .put("temperature", 0.0)
                    .put("max_tokens", maxOutputTokens)
                    .put("stream", false)
                if (thinkingOff && local.disablesThinking) body.put("think", false).put("reasoning_effort", "none")
                if (local.kind == LocalAiServer.Kind.OLLAMA) body.put("keep_alive", LocalAiServer.OLLAMA_KEEP_ALIVE)
                val headers = mutableMapOf("Content-Type" to "application/json")
                if (trimmed.isNotEmpty()) headers["Authorization"] = "Bearer $trimmed"
                AiHttpRequest(local.chatUrl, headers, body.toString())
            }
        }
    }

    /** Yanıttaki düz metin (düşünme bölümleri atlanır). */
    fun text(provider: AiProvider, json: String): String {
        val root = try {
            JSONObject(json)
        } catch (error: JSONException) {
            throw OnlineException(OnlineKeyState.UNREACHABLE)
        }
        val text = when (provider) {
            AiProvider.GEMINI -> root.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                ?.let { parts -> (0 until parts.length()).mapNotNull { parts.optJSONObject(it) }.filter { !it.optBoolean("thought", false) }
                    .joinToString("") { it.optString("text") } }
            AiProvider.OPENAI, AiProvider.LOCAL -> root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
            AiProvider.CLAUDE -> root.optJSONArray("content")?.let { blocks ->
                (0 until blocks.length()).mapNotNull { blocks.optJSONObject(it) }.filter { it.optString("type") == "text" }
                    .joinToString("") { it.optString("text") }
            }
        }
        if (text.isNullOrBlank()) throw OnlineException(OnlineKeyState.UNREACHABLE)
        return text
    }

    /** Yanıttaki JSON dizisi; tek cümlede model diziyi unutup düz metin dönerse o metin alınır. */
    fun translations(text: String, count: Int): List<String> {
        var trimmed = text.trim()
        // Düşünen modeller yanıtın başına <think>…</think> koyar; yalnız sonrası alınır.
        val thought = trimmed.lastIndexOf("</think>")
        if (thought >= 0) trimmed = trimmed.substring(thought + "</think>".length).trim()
        trimmed = stripControlTokens(trimmed)
        if (trimmed.startsWith("```")) trimmed = trimmed.split('\n').drop(1).filter { !it.startsWith("```") }.joinToString("\n").trim()
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        // org.json tırnaksız öğeleri de kabul eder ("[gülüyor]" → "gülüyor", "[Evet, efendim.]" → iki öğe); yalnız
        // ilk öğesi tırnaklı (ya da boş) dizi JSON sayılır, gerisi tırnaksız dizi kuralıyla okunur.
        val quoted = start >= 0 && trimmed.substring(start + 1).trimStart().let { it.startsWith('"') || it.startsWith(']') }
        if (quoted && end > start) {
            try {
                val array = JSONArray(withoutTrailingComma(trimmed.substring(start, end + 1)))
                if ((0 until array.length()).all { array.opt(it) is String }) {
                    if (array.length() != count) throw OnlineException(OnlineKeyState.UNREACHABLE)
                    return (0 until array.length()).map { array.getString(it).trim() }
                }
            } catch (error: JSONException) {
                // Dizi değil; düz metin olabilir.
            }
        }
        unquotedList(trimmed, count)?.let { return it }
        if (count != 1) throw OnlineException(OnlineKeyState.UNREACHABLE)
        return listOf(trimmed.trim('"', '“', '”'))
    }

    private val controlTokens = Regex("""</?s>|<\|[A-Za-z0-9_]{1,32}\|>|</?(?:start|end)_of_turn>|</?(?:eos|bos|pad)>""")
    private val trailingComma = Regex(""",\s*]$""")

    /**
     * Yerel modellerin metne sızan bitiş/rol işaretleri (`</s>`, `<|im_end|>`, `<|eot_id|>`, `<end_of_turn>` …) ekranda
     * görünmesin; yalnız bu kalıplar silinir, altyazıdaki başka yazılara dokunulmaz.
     */
    fun stripControlTokens(text: String): String = controlTokens.replace(text, "").trim()

    /** `["Bir.", "İki.",]` gibi sondaki fazla virgül JSON'u bozmasın. */
    fun withoutTrailingComma(text: String): String = trailingComma.replace(text, "]")

    /**
     * Tırnaksız dizi: bazı modeller JSON istense de `[Hareket etmemiz lazım.]` ya da `[Satır bir., Satır iki.]` döndürür.
     * Yalnız bütün yanıt köşeli parantez içindeyse ve öğe sayısı tam tutuyorsa alınır; tutmazsa null (her zamanki geri
     * dönüş). Cümle içi virgülde yanlış bölmemek için sıra: satır sonu, cümle sonu işaretinden (. ! ? … ") sonra gelen
     * virgül, en son düz virgül (Mac ve Windows ile aynı).
     */
    internal fun unquotedList(text: String, count: Int): List<String>? {
        if (count < 1 || text.length < 2 || !text.startsWith('[') || !text.endsWith(']')) return null
        val inner = text.substring(1, text.length - 1)
        fun clean(item: String): String = item.trim().removeSuffix(",").trim().trim('"', '“', '”').trim()
        val candidates = if (count == 1) listOf(listOf(inner)) else listOf(
            inner.split('\n').filter { it.isNotBlank() },
            sentenceSplit(inner),
            inner.split(','),
        )
        for (parts in candidates) {
            val items = parts.map(::clean)
            if (items.size == count && items.none { it.isEmpty() }) return items
        }
        return null
    }

    /** Cümle sonu işaretinden (. ! ? … " ”) hemen sonra gelen virgüllerden böler; işaret öğede kalır. */
    private fun sentenceSplit(text: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        var last: Char? = null
        for (i in text.indices) {
            val c = text[i]
            if (c == ',' && last != null && last in ".!?…\"”") {
                parts.add(text.substring(start, i))
                start = i + 1
            }
            if (!c.isWhitespace()) last = c
        }
        parts.add(text.substring(start))
        return parts
    }

    /**
     * 429 yalnız dakikalık sınırdan geldiyse onun ayrıntısı; gün sınırı, bakiye ya da tanınmayan 429 için null (bunlar
     * QUOTA_EXCEEDED olarak kullanıcıya gösterilir). Gemini'nin hata gövdesinde error.details[] içinde
     * google.rpc.QuotaFailure (violations[].quotaId, ör. "GenerateRequestsPerMinutePerProjectPerModel-FreeTier",
     * quotaValue "15") ve google.rpc.RetryInfo (retryDelay "37s") bulunur (Windows ve iPhone ile aynı).
     */
    fun rateLimit(status: Int, body: String): AiRateLimit? {
        if (status != 429) return null
        val details = try {
            JSONObject(body).optJSONObject("error")?.optJSONArray("details")
        } catch (error: JSONException) {
            null
        } ?: return null
        val items = (0 until details.length()).mapNotNull { details.optJSONObject(it) }
        val violations = items.flatMap { item ->
            item.optJSONArray("violations")?.let { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it) } }
                ?: emptyList()
        }
        val ids = violations.mapNotNull { it.opt("quotaId") as? String }
        // Günlük sınır doldu: dakikalık beklemeyle geçmez, kullanıcı bilmeli.
        if (ids.any { "PerDay" in it } || ids.none { "PerMinute" in it }) return null
        val retry = items.firstNotNullOfOrNull { it.opt("retryDelay") as? String }
            ?.trimEnd('s')?.toDoubleOrNull()?.let { (it * 1000).toLong() }
        // İstek sınırı (token sınırı değil).
        val requests = violations.firstOrNull { (it.opt("quotaId") as? String)?.contains("Requests") == true }
        val perMinute = when (val value = requests?.opt("quotaValue")) {
            is String -> value.toIntOrNull()
            is Number -> value.toInt()
            else -> null
        }?.takeIf { it > 0 }
        return AiRateLimit(retry, perMinute)
    }

    /** Başarısız yanıtın hatası: dakikalık sınırsa [AiRateLimitedException], değilse [OnlineException]. */
    fun error(status: Int, body: String): IOException =
        rateLimit(status, body)?.let(::AiRateLimitedException) ?: OnlineException(failure(status, body))

    fun failure(status: Int, body: String): OnlineKeyState {
        val message = body.lowercase(Locale.ROOT)
        return when {
            status == 401 || status == 403 -> OnlineKeyState.INVALID
            status == 402 || status == 429 -> OnlineKeyState.QUOTA_EXCEEDED
            status == 400 && ("api_key_invalid" in message || "api key not valid" in message) -> OnlineKeyState.INVALID
            status == 400 && ("credit balance" in message || "insufficient_quota" in message) -> OnlineKeyState.QUOTA_EXCEEDED
            status == 400 || status == 404 -> OnlineKeyState.MODEL_REJECTED
            // Hizmete ulaşıldı ama şu an yoğun ya da arızalı (Gemini 503 "overloaded", Claude 529); internet çalışıyor.
            status == 408 || status in 500..599 -> OnlineKeyState.BUSY
            else -> OnlineKeyState.UNREACHABLE
        }
    }
}

/** Kullanıcının Gemini, OpenAI ya da Claude anahtarıyla çeviri; son 3 satır ve çevirileri bağlam olarak gider. */
class AiTranslator(
    private val provider: AiProvider,
    key: String,
    private val model: AiModel,
    fallback: TextTranslator?,
    private val http: Http = Http.Default,
    cache: TranslationCache = TranslationCache(),
    private val playedGame: (() -> String?)? = null,
    clock: () -> Long = System::currentTimeMillis,
    // Dakikalık istek hakkı; null ise modelin uygulama genelindeki ortak hakkı (Google sınırı proje ve model başına
    // sayar; çeviri hattı yeniden kurulsa da hak sıfırlanmaz). Modelin sınırı yoksa hak da yoktur.
    budget: RequestBudget? = null,
    // Ayarlardaki "Ek talimat" (#306): sistem talimatının sonuna eklenir; boşsa hiçbir şey değişmez. Her istekte
    // sorulur: Ayarlar'da değişince çalışan çeviri hattı yeni talimatı hemen kullanır (iPhone ile aynı).
    private val instruction: (() -> String?)? = null,
    // Yerel model sunucusu (yalnız LOCAL).
    private val server: LocalAiServer? = null,
    private val target: String = "tr",
    private val slang: List<Pair<String, String>> = emptyList(),
    private val proxyUrl: String? = null,
    private val arabicPrompt: String = ArabicPrompt.TEXT,
    private val corrections: Map<String, String> = emptyMap(),
    // Gate mode (with [proxyUrl] = TargamgiGate.BASE_URL): the account's token lambdas; null keeps the old x-app-token proxy.
    private val gate: TargamgiGate.Session? = null,
) : SentenceTranslator<List<AiRequest.ContextLine>>(fallback, cache, clock, budget ?: if (proxyUrl != null) null else RequestBudget.shared(provider, model)) {
    companion object {
        /** Kalıcı önbellek dosyasındaki motor adı (iPhone ile aynı: "gemini:<model>"). */
        fun engineId(provider: AiProvider, model: AiModel) = "${provider.id}:${model.id}"

        /** Cache id for the Targamgi server proxy. */
        fun proxyEngineId(model: AiModel) = "targamgi:${model.id}"

        /** "Ekranı çevir"de bir istekte giden en çok parça; kalabalık ekran birkaç isteğe bölünür (iPhone ile aynı). */
        const val SCREEN_BATCH = 40
        /** "Ekranı çevir"de beklenen en uzun süre: bütün ekranın çevirisi tek yanıtta gelir. */
        const val SCREEN_TIMEOUT_MS = 30_000
    }

    override val translatesTogether: Boolean get() = true

    override val retriesEcho: Boolean get() = true

    override val logName: String get() = if (proxyUrl != null) "targamgi-gemini" else provider.id

    override val retryAfterMs: Long get() = if (proxyUrl != null) TargamgiProxy.RETRY_AFTER_MS else super.retryAfterMs

    override fun translate(text: String): String {
        val currentGame = game()
        val allowStreet = TranslationStyle.allowsStreet(currentGame)
        if (target == "ar" && allowStreet && corrections.isNotEmpty()) {
            val fixed = corrections[PackKey.canon(text)]
            if (fixed != null) {
                context(text, currentGame)
                remember(text, fixed, currentGame)
                return fixed
            }
        }
        val out = super.translate(text)
        return if (target == "ar" && !allowStreet) ArabicProfanityFilter.clean(out) else out
    }

    /**
     * "Ekranı çevir": birbirinden bağımsız parçalar (menü satırı, görev yazısı...) tek istekte, aynı sırada çevrilir
     * (parça başına istek dakikalık hakkı bitirirdi; Mac/iPhone AITranslationCore.translateAll ile aynı). Önbellekteki
     * parçalar gönderilmez. Hata olursa kalan parçalar yerel motorla çevrilir; o da yoksa hata yukarı çıkar.
     */
    override fun translateAll(texts: List<String>): List<String> {
        val game = game()
        val allowStreet = TranslationStyle.allowsStreet(game)
        val results = texts.map { text ->
            (if (target == "ar" && allowStreet && corrections.isNotEmpty()) corrections[PackKey.canon(text)] else null)
                ?: cache.get(cacheKey(text, game))
        }.toMutableList()
        val missing = texts.indices.filter { results[it] == null }
        var stopped = paused()
        for (chunk in missing.chunked(SCREEN_BATCH)) {
            if (stopped) break
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val sentences = chunk.map { texts[it] }
            countRequest()
            try {
                val (status, body) = post(SCREEN_TIMEOUT_MS) { gateHeaders ->
                    AiRequest.build(provider, key, model, sentences, emptyList(), AiRequest.SCREEN_OUTPUT_TOKENS, game,
                        instruction = scope.instruction, server = server, thinkingOff = thinkingOff, target = target,
                        slang = if (target == "ar") ArabicGlossary.inLines(slang, sentences) else emptyList(),
                        playerCharacter = TranslationDialogue.currentPlayerCharacter,
                        proxyUrl = proxyUrl, arabicPrompt = arabicPrompt, gate = gateHeaders)
                }
                if (status !in 200..299) throw AiRequest.error(status, body)
                val translated = AiRequest.translations(AiRequest.text(provider, body), sentences.size)
                succeeded()
                for ((index, translation) in chunk.zip(translated)) {
                    results[index] = translation
                    cache.store(cacheKey(texts[index], game), translation)
                }
            } catch (error: GateException) {
                // Refused by our server: the reason goes up instead of the rest being translated by the free engine.
                throw error
            } catch (error: IOException) {
                failed(error)
                stopped = true
            } catch (error: org.json.JSONException) {
                failed(error)
                stopped = true
            }
        }
        return texts.indices.map {
            val raw = results[it] ?: localTranslation(texts[it])
            if (target == "ar" && !allowStreet) ArabicProfanityFilter.clean(raw) else raw
        }
    }

    override val translationLanguage: String get() = target
    private val key = key.trim()
    private val nowMs = clock

    /** The last gate refusal and when it stops being replayed (the pipeline retries a line every second). */
    @Volatile private var refusal: Pair<Long, GateException>? = null

    /**
     * Sends one request. Without a gate it is the plain call. In gate mode the account token goes in the headers; after a 401
     * the token is refreshed once and the call retried once; 401, 403, 429 and 503 come out as a typed [GateException]
     * (never a silent fall back to the free engine), and the account is told why.
     */
    private fun post(timeoutMs: Int, build: (GateHeaders?) -> AiHttpRequest): Pair<Int, String> {
        val session = gate ?: return build(null).let { http.send("POST", it.url, it.headers, it.body, timeoutMs) }
        val replay = refusal
        if (replay != null && nowMs() < replay.first) throw replay.second
        fun attempt(token: String) =
            build(GateHeaders(token, session.deviceId, session.hardwareId)).let { http.send("POST", it.url, it.headers, it.body, timeoutMs) }
        var reply = attempt(session.token() ?: throw IOException("no account session"))
        if (reply.first == 401) session.refresh()?.let { reply = attempt(it) }
        val refused = GateException.from(reply.first, reply.second) ?: return reply
        refusal = nowMs() + TargamgiGate.REFUSAL_REPLAY_MS to refused
        session.onRefusal(refused)
        throw refused
    }

    /** Geçerli ek talimat ve önbellek etiketi; etiket yalnız talimat değişince yeniden hesaplanır. */
    private class InstructionScope(val instruction: String?, val tag: String?)
    @Volatile private var lastScope = InstructionScope(null, null)
    private val scope: InstructionScope
        get() {
            val current = AiRequest.instruction(instruction?.invoke())
            val last = lastScope
            if (last.instruction == current) return last
            return InstructionScope(current, AiRequest.instructionTag(current)).also { lastScope = it }
        }
    private val recent = ArrayDeque<AiRequest.ContextLine>()
    private var recentGame: String? = null

    override fun context(text: String, game: String?): List<AiRequest.ContextLine> = synchronized(recent) {
        if (recentGame != game) {
            recent.clear()
            recentGame = game
        }
        val speaker = if (target == "ar") TranslationDialogue.currentSpeaker else null
        val player = if (target == "ar") TranslationDialogue.currentPlayerCharacter else null
        val context = if (target == "ar") recent.filter { it.source != text || it.speaker != speaker || it.playerCharacter != player } else recent.toList()
        if (recent.lastOrNull()?.source != text || (target == "ar" &&
                (recent.lastOrNull()?.speaker != speaker || recent.lastOrNull()?.playerCharacter != player))) {
            recent.addLast(AiRequest.ContextLine(text, speaker = speaker, playerCharacter = player))
            if (recent.size > TranslationLanguage.contextLines(target)) recent.removeFirst()
        }
        context
    }

    /** Gösterilen satırın çevirisi sonraki satırların bağlamına girer. */
    override fun remember(text: String, translation: String, game: String?) {
        synchronized(recent) {
            if (recentGame != game) return
            val index = recent.indexOfLast { it.source == text && (target != "ar" ||
                (it.speaker == TranslationDialogue.currentSpeaker && it.playerCharacter == TranslationDialogue.currentPlayerCharacter)) }
            if (index >= 0) recent[index] = recent[index].copy(translation = translation)
        }
    }

    override fun game(): String? = playedGame?.invoke()?.trim()

    /**
     * Oyun bilinmiyorsa eski kayıtlar geçerlidir; biliniyorsa yalnız o oyunun sonucu kullanılır (Windows ve Mac ile aynı).
     * Ek talimat varsa anahtar onun etiketiyle başlar: talimat değişince eski çeviriler dönmez.
     */
    override fun cacheKey(text: String, game: String?): String {
        val base = if (game.isNullOrEmpty()) text else "$game\u001f$text"
        var key = if (target == "tr") base else "$target\u001f${TranslationLanguage.PROMPT_VERSION}\u001f${TranslationLanguage.fingerprint(arabicPrompt)}\u001f${TranslationLanguage.fingerprint(slang.toString())}\u001f${TranslationDialogue.currentSpeaker.orEmpty()}\u001f$base"
        if (target == "ar") TranslationDialogue.currentPlayerCharacter?.let { key = "player:$it\u001f$key" }
        return scope.tag?.let { "i:$it\u001f$key" } ?: key
    }

    /** Ollama düşünmeyi kapatan alanları reddettiyse (eski sürüm) oturum boyunca bu alanlar gönderilmez. */
    @Volatile private var thinkingOff = true

    override fun request(sentences: List<String>, context: List<AiRequest.ContextLine>, game: String?, names: List<String>): List<String> {
        val timeout = when {
            proxyUrl != null -> TargamgiProxy.TIMEOUT_MS
            provider == AiProvider.LOCAL -> LocalAiServer.TIMEOUT_MS
            else -> 5000
        }
        fun send() = post(timeout) { gateHeaders ->
            AiRequest.build(provider, key, model, sentences, context, game = game, names = names, instruction = scope.instruction,
                server = server, thinkingOff = thinkingOff, target = target,
                slang = if (target == "ar") ArabicGlossary.inLines(slang, sentences) else emptyList(),
                speaker = TranslationDialogue.currentSpeaker, playerCharacter = TranslationDialogue.currentPlayerCharacter,
                proxyUrl = proxyUrl, arabicPrompt = arabicPrompt, gate = gateHeaders)
        }
        var (status, body) = send()
        if (status == 400 && thinkingOff && server?.disablesThinking == true) {
            thinkingOff = false
            val retry = send()
            status = retry.first
            body = retry.second
        }
        if (status !in 200..299) throw AiRequest.error(status, body)
        return AiRequest.translations(AiRequest.text(provider, body), sentences.size)
    }
}
