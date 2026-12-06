// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile

import android.app.Application
import android.content.Context
import com.couchsubs.mobile.account.AccountRules
import com.couchsubs.mobile.account.ActivityLog
import com.couchsubs.mobile.account.Backend
import com.couchsubs.mobile.account.MeasurementPolicy
import com.couchsubs.mobile.account.Meta
import com.couchsubs.mobile.account.SecureData
import com.couchsubs.mobile.account.SecureDataRules
import com.couchsubs.mobile.account.SubTvAccount
import com.couchsubs.mobile.core.GamePackLibrary
import com.couchsubs.mobile.core.Log
import com.couchsubs.mobile.packs.HttpPackServer
import com.couchsubs.mobile.packs.PackStore
import com.couchsubs.mobile.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Uygulama açılınca: Firebase ve Meta (varsa) ve paket yenilemesi. Hesap ve reklam SDK'sı yok (yalnız kendi ürünlerimizin tanıtımı, bkz. promo); uygulama ve paketler ücretsiz. */
class CouchSubsApp : Application() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate() {
        super.onCreate()
        // The in-app log must never stop the app from starting.
        runCatching {
            Log.init(filesDir)
            Log.i("CouchSubsApp", "session start v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        }
        if (com.couchsubs.mobile.update.RescueMarker.onAppStart(filesDir, BuildConfig.VERSION_CODE)) {
            rescueMode = true
            return
        }
        Services.init(this)
        // A process that stays alive 5 s did not crash at startup. Background starts (the translation service, the
        // update receiver) never draw MainActivity's first frame, so without this they would count as crashes and open
        // rescue mode by mistake; a real startup crash happens within a second or two.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
            { com.couchsubs.mobile.update.RescueMarker.clear(filesDir) }, 5_000L)
    }

    companion object {
        @Volatile var rescueMode: Boolean = false
            private set

        fun exitRescue(app: Application) {
            com.couchsubs.mobile.update.RescueMarker.clear(app.filesDir)
            rescueMode = false
            if (!Services.isInitialized) Services.init(app)
        }
    }
}

/** Uygulama genelindeki hizmetler. */
object Services {
    private const val TAG = "CouchSubsServices"
    lateinit var settings: AppSettings
        private set
    val isInitialized: Boolean get() = ::settings.isInitialized
    lateinit var packStore: PackStore
        private set
    /** Paket sunucusu: workers.dev, ulaşılamazsa yedek adres (couchsubs-packs.enmeraapps.com); çalışan adres hatırlanır. */
    private val packServer by lazy { HttpPackServer(listOf(BuildConfig.PACKS_URL, BuildConfig.PACKS_FALLBACK_URL)) }
    /** Ayarlar › Oyun paketleri'nden içe aktarılan topluluk paketleri (yalnız bu telefonda; sunucuya gitmez). */
    lateinit var importedPacksDirectory: File
        private set
    /** Çalışan çeviri hizmeti: paket içe aktarılınca ya da silinince kitaplığını yeniden okur. */
    @Volatile var onLocalPacksChanged: (() -> Unit)? = null
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Paket listesi değişince (indirme) artar; ekranlar yeniden okur. */
    val packsVersion = MutableStateFlow(0)

    /** Paket güncellemesinin durumu (iPhone'daki AppModel.PackStatus): Oyun paketleri ekranı gösterir. */
    enum class PackStatus { IDLE, DOWNLOADING, READY, OFFLINE, FAILED }

    /** Son paket güncellemesinin durumu; hata sessizce yutulmaz, ekranda yazar ("Paketleri güncelle" işe yaramıyor sanılıyordu). */
    val packStatus = MutableStateFlow(PackStatus.IDLE)

    /** Ağ hatası mı (ulaşılamadı) yoksa sunucu/doğrulama hatası mı. */
    fun packStatus(error: Throwable): PackStatus =
        if (error is com.couchsubs.mobile.packs.PackDownloadException && error.status == null) PackStatus.OFFLINE else PackStatus.FAILED

    fun packStatus(result: PackStore.Refresh): PackStatus = when {
        result.failed.isEmpty() -> PackStatus.READY
        result.offline -> PackStatus.OFFLINE
        else -> PackStatus.FAILED
    }

    /** Xbox (Beta) Microsoft girişi ve jetonları: kullanıcı jetonu her yenilendiğinde Keystore'a yazılır. */
    val xboxAuth: com.couchsubs.mobile.xbox.XboxAuth by lazy {
        com.couchsubs.mobile.xbox.XboxAuth(userToken = com.couchsubs.mobile.xbox.XboxUserToken.parse(settings.xboxUserToken),
            onUserToken = { settings.xboxUserToken = it?.serialize() })
    }

    /** Bu ve önceki oturumlarda çevrilen son 200 altyazı (history.json; "Geçmiş" ekranı, iPhone ile aynı). */
    var history = com.couchsubs.mobile.core.SubtitleHistory()
        private set
    /** Geçmiş değişince artar; ekran yeniden okur. */
    val historyVersion = MutableStateFlow(0)
    private var historyFile: File? = null
    private val historyWriter = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "CouchSubs history").apply { isDaemon = true } }

    fun addToHistory(source: String, translation: String, origin: String, review: Boolean = true) {
        if (review) {
            val playing = com.couchsubs.mobile.service.PlayedGame.sense.current
            val game = playing?.titleId ?: playing?.name.orEmpty()
            val at = System.currentTimeMillis()
            val enabled = com.couchsubs.mobile.reporting.ProblemReporter.improveTranslation
            historyWriter.execute {
                if (enabled) runCatching { com.couchsubs.mobile.reporting.ProblemReporter.recordLine(game, source, translation, origin, at) }
            }
        }
        history.add(source, translation, origin)
        historyChanged()
    }

    fun flushReviewReports() {
        historyWriter.execute { com.couchsubs.mobile.reporting.ProblemReporter.flush() }
    }

    fun clearHistory() {
        history.clear()
        historyChanged()
    }

    private fun historyChanged() {
        historyVersion.value++
        val file = historyFile ?: return
        historyWriter.execute { runCatching { history.save(file) } }
    }

    /** Türkçe dublaj (telefonun kendi sesi; iPhone PhoneDubber ile aynı). Ayarlardaki "Dinle" çeviri dışında da çalar. */
    private val dubberHolder = lazy { com.couchsubs.mobile.service.PhoneDubber(application) }
    val dubber: com.couchsubs.mobile.service.PhoneDubber by dubberHolder
    /** Dublaj hiç kullanılmadıysa ses motoru kurulmaz (oturum sonunda durdurmak için kurulmasın). */
    val dubberIfCreated: com.couchsubs.mobile.service.PhoneDubber? get() = if (dubberHolder.isInitialized()) dubber else null
    private lateinit var application: Application

    fun init(app: Application) {
        application = app
        historyFile = File(app.filesDir, "history.json").also { file ->
            historyWriter.execute {
                history = com.couchsubs.mobile.core.SubtitleHistory.load(file)
                historyVersion.value++
            }
        }
        settings = AppSettings(app)
        com.couchsubs.mobile.reporting.ProblemReporter.init(app)
        scope.launch {
            com.couchsubs.mobile.service.LiveState.status.map { it.error }.distinctUntilChanged().collect { error ->
                if (error != null) com.couchsubs.mobile.reporting.ProblemReporter.error("translation.status", error)
            }
        }
        Backend.init(app)
        Meta.init(app)
        applyMeasurement()
        // 1.0.48 SubTV: the anonymous account, activity events, and off-APK Arabic data via pack-gate.
        SubTvAccount.init(app)
        ActivityLog.init(app)
        SecureData.init(app, onUpdated = { localPacksChanged() })
        scope.launch {
            SubTvAccount.refreshStatus()
            SecureData.sync(force = true)
            while (true) {
                kotlinx.coroutines.delay(SubTvAccount.STATUS_INTERVAL_MS)
                if (com.couchsubs.mobile.service.LiveState.status.value.running) SubTvAccount.refreshStatus()
            }
        }
        // Re-check pack-gate every 12 h while the app stays open.
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(SecureDataRules.SYNC_INTERVAL_MS)
                SecureData.sync(force = false)
            }
        }
        // 1.0.48 part B: no subscription = no translation at all (stop any running session immediately),
        // and sync secure-data as soon as an inactive account becomes active (e.g. after redeeming a code).
        scope.launch {
            combine(SubTvAccount.status, SubTvAccount.gateBlock) { s, g -> s to g }.collect { (s, g) ->
                if (AccountRules.blocksTranslation(s, g, SubTvAccount.effectiveNowMs())) {
                    if (com.couchsubs.mobile.service.LiveState.status.value.running) {
                        com.couchsubs.mobile.service.TranslationService.stop(app)
                    }
                } else if (s != null && !SecureData.isReadyAll()) {
                    SecureData.sync(force = false)
                }
            }
        }
        packStore = PackStore(File(app.filesDir, "packs-remote"), packServer, bundledHashes = { bundledPackHashes(app) })
        importedPacksDirectory = File(app.filesDir, "packs-imported")
        // Açılışta hemen, sonra uygulama açık kaldıkça günde bir yeni ve güncellenen paketlere bakılır (iPhone'daki gibi).
        refreshPacks(force = true)
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(PackStore.REFRESH_INTERVAL_MS)
                refreshPacks(force = false)
            }
        }
        reportPreviousExits(app)
    }

    /**
     * Önceki kapanış yerel çökme, bellek yetmemesi ya da ANR idiyse raporlanır (Crashlytics bunları kendisi görmez;
     * bkz. ExitReport). Süreç yeni açıldığı için çeviri hizmeti çalışmıyor: "translating" kaldıysa süreç çeviri
     * sürerken ölmüştür.
     */
    private fun reportPreviousExits(app: Application) {
        val duringTranslation = settings.translating
        val lastHealth = settings.lastHealth
        settings.translating = false
        scope.launch(Dispatchers.IO) {
            settings.lastExitReportAt = Backend.reportPreviousExits(app, settings.lastExitReportAt, duringTranslation, lastHealth)
        }
    }

    /**
     * 1.0.48 part B: no game packs are bundled in APK assets (Arabic packs live in filesDir/secure-data via pack-gate).
     * Kept for the legacy Turkish PackStore interface, which is unused in Arabic mode.
     */
    private fun bundledPackHashes(context: Context): Map<String, String> = emptyMap()

    /** Profil › Kullanım verisi değişince ya da karşılama geçilince (iPhone'daki gibi). */
    fun applyMeasurement() {
        val flags = MeasurementPolicy.flags(settings.usageData, settings.welcomeSeen)
        Backend.apply(flags)
        Meta.apply(flags)
    }

    fun setUsageData(enabled: Boolean) {
        settings.usageData = enabled
        applyMeasurement()
    }

    /**
     * Paket sunucusuna bakar (son bakış [maxAgeMs]'den eskiyse; [force] ile hemen). Yeni ya da güncellenen paket inince
     * [onChanged] çağrılır (çalışan çeviri hizmeti kendi kitaplığını yeniden okur).
     */
    fun refreshPacks(force: Boolean, maxAgeMs: Long = PackStore.REFRESH_INTERVAL_MS, onChanged: (() -> Unit)? = null) {
        if (settings.translationLanguage != "tr" || BuildConfig.PACKS_URL.isBlank()) return
        if (force) packStatus.value = PackStatus.DOWNLOADING
        scope.launch(Dispatchers.IO) { runRefresh(force, maxAgeMs, onChanged) }
    }

    /**
     * Oyun paketleri › "Paketleri güncelle": süresine bakmadan listeyi sunucudan (önbelleksiz, gerekirse yedek adresten)
     * alır, değişen paketleri indirir ve neyin geldiğini özetler. [before]: ekrandaki kurulu paketler (kimlik → satır).
     * Paket sunucusu yapılandırılmamışsa null.
     */
    suspend fun updatePacksNow(before: List<Pair<String, Int>>): com.couchsubs.mobile.packs.PackUpdateOutcome? {
        if (settings.translationLanguage != "tr" || BuildConfig.PACKS_URL.isBlank()) return null
        packStatus.value = PackStatus.DOWNLOADING
        val (result, error) = kotlinx.coroutines.withContext(Dispatchers.IO) {
            // Çalışan çeviri hizmeti de yeni paketleri okusun (TranslationService'teki yenilemede olduğu gibi).
            runRefresh(force = true, maxAgeMs = 0, onChanged = { onLocalPacksChanged?.invoke() })
        }
        return com.couchsubs.mobile.packs.PackUpdateOutcome.of(before, result, error)
    }

    /** Yenilemeyi şimdi yapar (bloklar); durumu ve ekranın sürümünü günceller. Sonuç ya da hata döner. */
    private fun runRefresh(force: Boolean, maxAgeMs: Long, onChanged: (() -> Unit)?): Pair<PackStore.Refresh?, Throwable?> =
        try {
            val result = packStore.refresh(force, maxAgeMs)
            if (result.downloaded.isNotEmpty() || result.removed.isNotEmpty()) onChanged?.invoke()
            // "Yeni bir paket geldiğinde" (Profil; iPhone ile aynı): yeni ya da güncellenen paket bildirilir.
            if (com.couchsubs.mobile.packs.PackNotice.shouldNotify(settings.notifyNewPacks, result.firstCheck, result.downloadedPacks.size,
                    com.couchsubs.mobile.service.ConnectionAlert.appVisible()))
                application.let { app -> com.couchsubs.mobile.packs.PackNotice.post(app, result.downloadedPacks.map { it.title }) }
            if (!result.skipped) {
                packStatus.value = packStatus(result)
                if (result.failed.isNotEmpty()) Log.w(TAG, "paketler inemedi: ${result.failed}")
                packsVersion.value++
            }
            result to null
        } catch (error: Throwable) {
            // Exception değil Throwable: bellek yetmezse (OutOfMemoryError) durum "güncelleniyor"da kalıyor, düğme bir
            // daha basılamıyordu.
            Log.w(TAG, "paketler", error)
            packStatus.value = packStatus(error)
            // Ekran yeniden okusun: sunucudaki liste alınamadıysa yalnız bu telefondakiler görünür.
            packsVersion.value++
            null to error
        }

    /** Paket ekranında gösterilen oyun; [installed] false ise sunucuda var ama henüz inmedi. */
    data class CatalogEntry(val id: String, val title: String, val entries: Int, val installed: Boolean)

    /** Bu telefondaki paketler ve sunucuda olup henüz inmemiş olanlar (bloklar). Sunucu listesi alınamazsa durum yazılır. */
    fun catalog(context: Context): List<CatalogEntry> {
        val local = packLibrary(context).infos
        val remote = if (settings.translationLanguage != "tr" || BuildConfig.PACKS_URL.isBlank()) emptyList()
        else try {
            packServer.list()
        } catch (error: Exception) {
            Log.w(TAG, "paket listesi", error)
            if (packStatus.value != PackStatus.DOWNLOADING) packStatus.value = packStatus(error)
            emptyList()
        }
        return merge(local, remote)
    }

    /** Kurulu paketler, ardından sunucuda olup henüz inmemiş olanlar (aynı kimlik bir kez). */
    fun merge(local: List<GamePackLibrary.Info>, remote: List<com.couchsubs.mobile.packs.RemotePack>): List<CatalogEntry> =
        local.map { CatalogEntry(it.id, it.title, it.entries, true) } +
            remote.filter { pack -> local.none { it.id == pack.id } }.map { CatalogEntry(it.id, it.title, it.entries, false) }

    /**
     * Okuma hattının paket kitaplığı: Arapça paketler APK yerine filesDir/secure-data klasöründen okunur (pack-gate).
     */
    fun packLibrary(context: Context, game: (() -> String?)? = null): GamePackLibrary {
        // The pack of the style in force: the chosen style, or clean when the running game is not a GTA. Read again before every
        // lookup (see GamePackLibrary.contentKey), so switching style or game during a session switches the pack too.
        val styleInForce = { com.couchsubs.mobile.translation.TranslationStyle.effective(settings.translationStyle, game?.invoke()) }
        val bundled: () -> List<Pair<String, () -> ByteArray>> = {
            if (settings.translationLanguage == "ar") {
                val file = SecureData.packFile(context, styleInForce())
                if (file.isFile) listOf(file.name to { file.readBytes() }) else emptyList()
            } else {
                val directory = com.couchsubs.mobile.translation.TranslationLanguage.packDirectory(settings.translationLanguage, styleInForce())
                if (directory == null) emptyList() else (context.assets.list(directory) ?: emptyArray()).map { name ->
                    name to { context.assets.open("$directory/$name").use { s -> s.readBytes() } } }
            }
        }
        return GamePackLibrary(bundled, if (settings.translationLanguage == "tr") packStore.directory else null,
            if (settings.translationLanguage == "tr") importedPacksDirectory else null,
            contentKey = if (settings.translationLanguage == "ar") styleInForce else null).also { it.setDisabled(settings.disabledPacks) }
    }

    /** İçe aktarılan bir paket (Ayarlar › Oyun paketleri'ndeki liste). */
    data class ImportedPack(val id: String, val title: String, val entries: Int, val file: File)

    /** İçe aktarılan paketler, ada göre (bloklar). */
    fun importedPacks(): List<ImportedPack> =
        importedPacksDirectory.listFiles()?.filter { it.isFile && it.name.endsWith(".json") && !it.name.startsWith(".") }?.mapNotNull { file ->
            try {
                val pack = com.couchsubs.mobile.core.GamePack.decode(file.readBytes(), GamePackLibrary.baseName(file.name))
                ImportedPack(pack.id, pack.title, pack.size, file)
            } catch (error: java.io.IOException) {
                null
            }
        }?.sortedBy { it.title.lowercase() }.orEmpty()

    /** Paket içe aktarıldı ya da silindi: ekranlar ve çalışan çeviri yeniden okur. */
    fun localPacksChanged() {
        packsVersion.value++
        onLocalPacksChanged?.invoke()
    }

    fun deleteImportedPack(pack: ImportedPack) {
        if (pack.file.parentFile == importedPacksDirectory) pack.file.delete()
        localPacksChanged()
    }
}
