// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.couchsubs.mobile.core.Log
import com.couchsubs.mobile.BuildConfig
import com.couchsubs.mobile.R
import com.couchsubs.mobile.Services
import com.couchsubs.mobile.account.AccountRules
import com.couchsubs.mobile.account.ActivityLog
import com.couchsubs.mobile.account.ActivityRules
import com.couchsubs.mobile.account.Backend
import com.couchsubs.mobile.account.SecureData
import com.couchsubs.mobile.account.SecureDataSyncResult
import com.couchsubs.mobile.account.SessionHealth
import com.couchsubs.mobile.account.SubTvAccount
import com.couchsubs.mobile.account.Telemetry
import com.couchsubs.mobile.core.CropRegion
import com.couchsubs.mobile.core.PhoneChatMemory
import com.couchsubs.mobile.core.ScreenPhoneFollow
import com.couchsubs.mobile.ocr.CopiedPhoneImage
import com.couchsubs.mobile.core.DemoTranslator
import com.couchsubs.mobile.core.watched
import com.couchsubs.mobile.core.GamePackLibrary
import com.couchsubs.mobile.core.GameSense
import com.couchsubs.mobile.core.LinePool
import com.couchsubs.mobile.packs.PackStore
import com.couchsubs.mobile.core.PackLookup
import com.couchsubs.mobile.core.ScreenTranslation
import com.couchsubs.mobile.core.SubtitleEvent
import com.couchsubs.mobile.core.SubtitlePairing
import com.couchsubs.mobile.core.SubtitlePipeline
import com.couchsubs.mobile.core.SubtitleServer
import com.couchsubs.mobile.core.TestSubtitle
import com.couchsubs.mobile.core.TextTranslator
import com.couchsubs.mobile.ocr.RegionPixels
import com.couchsubs.mobile.ocr.SubtitleReader
import com.couchsubs.mobile.remoteplay.ConsoleDiscovery
import com.couchsubs.mobile.remoteplay.DisconnectKind
import com.couchsubs.mobile.remoteplay.FrameSource
import com.couchsubs.mobile.remoteplay.FrameSourceFactory
import com.couchsubs.mobile.remoteplay.RegisteredConsole
import com.couchsubs.mobile.remoteplay.FrameSources
import com.couchsubs.mobile.remoteplay.NativeBridge
import com.couchsubs.mobile.remoteplay.SampleFrameSource
import com.couchsubs.mobile.remoteplay.SessionState
import com.couchsubs.mobile.remoteplay.StreamSession
import com.couchsubs.mobile.remoteplay.WifiHint
import com.couchsubs.mobile.settings.AppSettings
import com.couchsubs.mobile.settings.EngineChoice
import com.couchsubs.mobile.settings.SubtitleTarget
import com.couchsubs.mobile.translation.AiModel
import com.couchsubs.mobile.translation.AiProvider
import com.couchsubs.mobile.translation.AiTranslator
import com.couchsubs.mobile.translation.DeepLTranslator
import com.couchsubs.mobile.translation.Glossary
import com.couchsubs.mobile.translation.MlKitTranslator
import com.couchsubs.mobile.translation.ModelDownloadProblem
import com.couchsubs.mobile.translation.ModelDownloadRecovery
import com.couchsubs.mobile.translation.TranslationCache
import com.couchsubs.mobile.ui.MainActivity
import com.couchsubs.mobile.xbox.XboxError
import com.couchsubs.mobile.xbox.XboxStreamSession
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Çeviri sürerken çalışan ön plan hizmeti (kalıcı bildirimle): PS5 oturumu → kare → yazı tanıma → paket/çeviri →
 * SSE sunucusu (TV) ve telefon ekranı. Ekran kapansa ya da uygulama arka plana geçse de okuma sürer.
 */
class TranslationService : Service() {
    // Notifications in the app's language (AppLanguage), not the phone's.
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(com.couchsubs.mobile.AppLanguage.wrap(newBase))

    companion object {
        private const val TAG = "CouchSubsService"
        /** Değişmeyen bölgenin son okuması kaç kare yeniden kullanılır (Mac/iPhone/Windows ReadScheduler ile aynı). */
        private const val DEFAULT_MAX_REUSE = 20
        private const val FAST_MAX_REUSE = 2
        private const val CHANNEL = "translation"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.couchsubs.mobile.STOP"
        /** Yazı tanıma en çok saniyede bu kadar kare okur (telefon ısınmasın; altyazı için yeterli). */
        private const val MAX_READS_PER_SECOND = 5
        /** PS5'e çalışan oyunun sorulma aralığı (ortak havuz). */
        private const val GAME_PROBE_MS = 2 * 60 * 1000L
        /** Delay after Wi-Fi changes or returns before reconnecting PS5 and TV so routing/DHCP settles. */
        private const val WIFI_RECONNECT_DELAY_MS = 3_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TranslationService::class.java))
        }

        /** Sıradaki başlatma deneme modunda mı (bkz. [startDemo]); hizmet başlarken okunup sıfırlanır. */
        @Volatile private var demoRequested = false

        /**
         * Deneme modu: konsol, hesap ve TV olmadan kodda çizilmiş örnek karelerle ([SampleFrameSource]) çeviri başlar;
         * hattın geri kalanı (yazı tanıma, çeviri, telefon/TV) gerçekteki gibi çalışır (iPhone ve Mac ile aynı).
         */
        fun startDemo(context: Context) {
            demoRequested = true
            start(context)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TranslationService::class.java).setAction(ACTION_STOP))
        }

        /**
         * "Yeniden bağlan": konsol oturumu kapatılıp yenisi açılır, çeviri sürer. Eskiden oturum yeniden denemeyi
         * bırakınca (görüntü gelmiyor, PS5'te Uzaktan Oynatma çöktü) ya da uzun süre bağlanamayınca tek çare çeviriyi ya
         * da uygulamayı kapatıp açmaktı (Mac/iPhone ile aynı).
         */
        fun reconnect() {
            val service = current ?: return
            runCatching { service.background.execute { service.reconnectSession() } }
        }

        /** Çalışan hizmet ("ekranı çevir" düğmesi buraya gelir). */
        @Volatile private var current: TranslationService? = null

        /**
         * "Ekranı çevir": PS5'in şu anki karesinin tamamı bir kez okunur, yazı grupları tek istekte çevrilir; sonuçlar
         * telefonda ve TV'de yazının yerinde görünür. Çeviri sürerken ya da sonuçlar ekrandayken yeniden çağrılmak onları
         * kaldırır (Mac'in ekranı çevir kısayolu ve iPhone ile aynı). Çeviri çalışmıyorsa false.
         */
        fun resolvePairing(id: String, accept: Boolean) {
            val pairing = liveServer?.pairing
            val resolved = pairing?.resolve(id, accept) == true
            Log.i(TAG, "TV eşleştirme isteği ${if (accept) "onaylandı" else "reddedildi"}${if (resolved) "" else " (istek artık geçerli değil)"}")
            // Onaylanan istek geçersizdiyse (süresi doldu, TV yeniden denedi) bekleyen yeni istek hemen gösterilir; yeni
            // istek yoksa "süresi doldu" yazılır (iPhone ve Mac ile aynı).
            val pending = pairing?.pending
            LiveState.update { it.copy(pairing = pending, error = if (accept && !resolved && pending == null) current?.getString(R.string.tv_pair_expired) else it.error) }
            if (pairing != null) syncPairing(pairing)
        }

        @Volatile private var pairingWatch: Thread? = null

        /**
         * Arayüzdeki isteği sunucudaki bekleyen istekle eşitler. İstek geldiğinde, bir ekran öne geldiğinde ve istek
         * beklerken saniyede bir çağrılır: gösterilemeyen istek kaybolmaz, süresi dolan ya da yerini yenisi alan istek
         * ekranda kalmaz (iPhone'daki `syncTVPairing` ile aynı). Çeviri durunca sunucu eşleştirmeyi kapatır, izleme biter.
         */
        fun syncPairing(pairing: SubtitlePairing? = liveServer?.pairing) {
            val pending = pairing?.pending
            LiveState.update { if (it.pairing != pending) it.copy(pairing = pending) else it }
            if (pairing == null || pending == null) return
            synchronized(this) {
                if (pairingWatch != null) return
                pairingWatch = Thread({
                    try {
                        while (true) {
                            Thread.sleep(1000)
                            val waiting = pairing.pending
                            LiveState.update { if (it.pairing != waiting) it.copy(pairing = waiting) else it }
                            if (waiting == null) break
                        }
                    } catch (_: InterruptedException) {
                    } finally { synchronized(this) { pairingWatch = null } }
                }, "CouchSubs TV pairing").apply { isDaemon = true; start() }
            }
        }
        fun viewerAddress(): String? {
            val host = localHost() ?: return null
            return "http://$host:${current?.subtitlePort ?: 8787}/obs?k=${Services.settings.subtitleAccessKey}"
        }
        /** "Başka bir cihazda göster" adresi (QR kodu da bundan): telefonun ev ağındaki adresi ve erişim anahtarı. */
        fun secondScreenAddress(): String? {
            val host = localHost() ?: return null
            return com.couchsubs.mobile.core.SecondScreen.address(host, current?.subtitlePort ?: 8787, Services.settings.subtitleAccessKey)
        }
        private fun localHost(): String? =
            current?.let { com.couchsubs.mobile.ui.phoneLocalNetwork(it)?.address } ?: ConsoleDiscovery.localIPv4()
        fun renewAccessKey() {
            val key = Services.settings.renewSubtitleAccessKey()
            liveServer?.rotateKey(key)
            current?.launchTv(key)
            LiveState.update { it.copy(pairing = null) }
        }
        /** Ayarlar'da "Konuşana göre renk" değişti: çeviri sürüyorsa sonraki satırlar hemen yeni ayarla gider. */
        fun setSpeakerColors(on: Boolean) {
            liveServer?.speakerColors = on
        }

        /** "Ekran yazılarını altyazıdan ayır" değişti: TV yeni çizimi hemen alır (style olayı). */
        fun setTextApart(on: Boolean) {
            val server = liveServer ?: return
            server.setApart = on
            server.sendStyle(Services.settings.style)
        }

        /** Settings kill switch for phone-side placement shaping (A2). */
        fun setAccuratePlacement(on: Boolean) {
            liveServer?.shapePlacementBox = on
        }

        /** Pushes current [AppSettings.style] to the active server (running session or standby, B1). */
        fun pushStyle() {
            val server = liveServer ?: return
            server.sendStyle(Services.settings.style)
            if (standby === server) scheduleStandbyClose()
        }

        /** Opens the standby server if neither translation nor standby is running (used by the phone remote). */
        fun ensureServer(context: Context): Boolean {
            val server = liveServer
            if (server != null) {
                if (standby === server) scheduleStandbyClose()
                return true
            }
            return openStandby(context)
        }

        fun clearSubtitles() {
            testClear?.cancel(false)
            testClear = null
            liveServer?.clear()
        }

        fun connectedTvVersion(): String? = liveServer?.tvVersion

        fun translateScreen(): Boolean {
            val service = current ?: return false
            service.toggleScreen()
            return true
        }

        /** Çeviri sürerken açık altyazı sunucusu ("TV'de test et" için). */
        @Volatile private var liveServer: SubtitleServer? = null
        @Volatile private var testClear: java.util.concurrent.ScheduledFuture<*>? = null

        private fun sendTestOnServer(server: SubtitleServer, text: String) {
            val box = TestSubtitle.boxFor(Services.settings.tvPlacement)
            server.sendSubtitle(text, TestSubtitle.DURATION_MS, box)
            val seq = server.subtitleSequence
            testClear?.cancel(false)
            testClear = standbyTimer.schedule({
                if (liveServer === server && server.subtitleSequence == seq) server.clear()
            }, TestSubtitle.CLEAR_DELAY_MS, TimeUnit.MILLISECONDS)
            if (standby === server) scheduleStandbyClose()
        }

        /**
         * Deneme altyazısı (iPhone'daki "Deneme altyazısı gönder"): TV'de ya da telefon ekranında yazının nasıl
         * göründüğü. Çeviri çalışmıyorsa (TV bağlı değil) false.
         */
        fun sendTestSubtitle(text: String): Boolean {
            val server = liveServer ?: return false
            sendTestOnServer(server, text)
            return true
        }

        /** Altyazı sunucusuna bağlı TV sayısı (telefonun kendi altyazı ekranı sayılmaz); çeviri çalışmıyorsa 0. */
        fun connectedTvs(): Int = liveServer?.connectedClients ?: 0

        /**
         * Çeviri dışında açılan bekleme sunucusu ("TV'yi eşle" ve deneme altyazısı; iPhone `openTVPairing` ile aynı): TV
         * uygulaması telefonu bulup eşleşebilsin diye altyazı sunucusu iki dakika açık kalır. Çeviri başlayınca kapanır
         * (aynı kapıyı oturumun sunucusu açar). Eskiden Android'de eşleşme yalnız çeviri sürerken yapılabiliyordu.
         */
        @Volatile private var standby: SubtitleServer? = null
        @Volatile private var standbyStyleListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
        private val standbyTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "CouchSubs standby").apply { isDaemon = true } }
        private var standbyClose: java.util.concurrent.ScheduledFuture<*>? = null
        /** Bekleme sunucusuna TV bağlanınca gönderilecek deneme altyazısı. */
        @Volatile private var pendingTest: String? = null
        const val STANDBY_MS = 120_000L

        /** "TV'yi eşle": çeviri sürüyorsa onun sunucusunda, değilse bekleme sunucusunda 2 dakikalık eşleşme açılır. */
        fun openPairing(context: Context): Boolean {
            liveServer?.let { live ->
                live.pairing.open()
                return true
            }
            return openStandby(context)
        }

        /**
         * Deneme altyazısı her zaman gönderilebilir (iPhone ile aynı): çeviri sürmüyorsa bekleme sunucusu açılır, TV
         * uygulaması bağlanınca altyazı gider. Sunucu açılamazsa false.
         */
        fun testSubtitle(context: Context, text: String): Boolean {
            val server = liveServer
            if (server != null && (standby == null || server.connectedClients > 0)) {
                sendTestOnServer(server, text)
                return true
            }
            pendingTest = text
            return openStandby(context)
        }

        /** Sends one line of the phone remote's continuous preview loop (with synthetic box for anchored modes). */
        fun sendPreviewSubtitle(context: Context, text: String, durationMs: Int): Boolean {
            testClear?.cancel(false)
            testClear = null
            if (!ensureServer(context)) return false
            val server = liveServer ?: return false
            if (standby != null && server.connectedClients == 0) return false
            val box = TestSubtitle.boxFor(Services.settings.tvPlacement)
            server.sendSubtitle(text, durationMs, box)
            if (standby === server) scheduleStandbyClose()
            return true
        }

        @Synchronized private fun openStandby(context: Context): Boolean {
            standby?.let { open ->
                open.pairing.open()
                scheduleStandbyClose()
                return true
            }
            if (current != null) return false
            val settings = Services.settings
            val app = context.applicationContext
            val server = SubtitleServer(instanceId = installationId(app), key = settings.subtitleAccessKey,
                obsOverlay = runCatching { app.assets.open("obs-overlay.html").bufferedReader().use { it.readText() } }.getOrDefault(""),
                secondScreenPage = runCatching { app.assets.open("second-screen.html").bufferedReader().use { it.readText() } }.getOrDefault(""))
            server.onPairingRequest = { _ -> syncPairing(server.pairing) }
            server.sendsToTv = true
            server.speakerColors = settings.speakerColors
            server.setApart = settings.setTextApart
            server.shapePlacementBox = settings.accuratePlacement
            server.onClientsChanged = { count ->
                if (count > 0) settings.markTvAppConnected()
                LiveState.update { it.copy(connectedTvs = count) }
                if (count > 0) pendingTest?.let { text ->
                    pendingTest = null
                    // Bağlanan TV önce görünümü (style) alır, sonra deneme altyazısını.
                    Thread({ Thread.sleep(500); sendTestOnServer(server, text) }, "CouchSubs test subtitle").apply { isDaemon = true }.start()
                }
            }
            try {
                server.start()
            } catch (error: Exception) {
                Log.w(TAG, "Bekleme sunucusu açılamadı", error)
                return false
            }
            server.sendStyle(settings.style)
            server.pairing.open()
            standby = server
            liveServer = server
            standbyStyleListener?.let(settings::removeListener)
            standbyStyleListener = settings.onStyleChanged { pushStyle() }
            scheduleStandbyClose()
            Log.i(TAG, "Bekleme sunucusu açıldı (TV eşleşmesi / deneme altyazısı)")
            return true
        }

        private fun scheduleStandbyClose() {
            standbyClose?.cancel(false)
            standbyClose = standbyTimer.schedule({ stopStandby() }, STANDBY_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        }

        /** Bekleme sunucusunu kapatır (süre doldu ya da çeviri başlıyor). */
        @Synchronized fun stopStandby() {
            val server = standby ?: return
            standby = null
            pendingTest = null
            standbyClose?.cancel(false)
            testClear?.cancel(false)
            testClear = null
            standbyStyleListener?.let { Services.settings.removeListener(it) }
            standbyStyleListener = null
            if (liveServer === server) liveServer = null
            runCatching { server.stop() }
            LiveState.update { it.copy(connectedTvs = 0, pairing = null) }
        }

        /** Bekleme sunucusu açık mı (Ayarlar'daki "eşleşme açık" notu). */
        val standbyOpen: Boolean get() = standby != null
    }

    @Volatile private var subtitlePort = 8787
    @Volatile private var tvLaunchGeneration = 0
    @Volatile private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var pendingWifiReconnect: java.util.concurrent.ScheduledFuture<*>? = null
    private val tvDeliveryOk = java.util.concurrent.atomic.AtomicInteger(0)
    private val tvDeliveryFail = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var tvEverConnected = false
    @Volatile private var tvRelocated = false
    @Volatile private var tvLastLaunchOk: Boolean? = null
    @Volatile private var tvLastDeliveryFailLogAt = 0L

    private fun tvTelemetrySnapshot(): Map<String, Any?>? {
        if (!settings.target.showsOnTv) return null
        val tv = settings.installedTv
        val phoneNet = com.couchsubs.mobile.ui.phoneLocalNetwork(this)
        val decision = com.couchsubs.mobile.tv.TvOpenProblem.networkDecisionFor(tv?.host, phoneNet)
        return com.couchsubs.mobile.account.SetupTelemetry.tvNetworkData(
            brand = (tv?.brand ?: settings.tvInstallBrand)?.name,
            tvHost = tv?.host,
            phoneIpv4 = phoneNet?.address,
            phonePrefix = phoneNet?.prefixLength,
            decision = decision.label,
            relocated = tvRelocated,
            launchOk = tvLastLaunchOk,
            problem = LiveState.status.value.tvOpenProblem?.name,
            connected = (server?.connectedClients ?: 0) > 0 || tvEverConnected,
            deliveryOk = tvDeliveryOk.get(),
            deliveryFail = tvDeliveryFail.get(),
        )
    }

    /**
     * Rediscovers a moved/DHCP-changed or interface-switched TV (e.g. Wi-Fi -> Ethernet cable) on the current LAN.
     * Tries SSDP first, then falls back to a bounded unicast /24 subnet probe for routers that block Wi-Fi <-> Ethernet multicast.
     */
    private fun tryRelocateTv(reason: String, phoneNet: com.couchsubs.mobile.remoteplay.LocalIpv4?): Boolean {
        val currentTv = settings.installedTv ?: return false
        val ssdpFound = runCatching { com.couchsubs.mobile.tv.TvDiscovery.search(2_500) }.getOrDefault(emptyList())
        var replacement = com.couchsubs.mobile.tv.TvRelocation.pickReplacement(currentTv, settings.tvName, ssdpFound, phoneNet)
        var via = "ssdp"
        if (replacement == null && phoneNet != null) {
            val unicastFound = runCatching {
                com.couchsubs.mobile.tv.TvDiscovery.discoverOnSubnet(currentTv.brand, phoneNet, hintHost = currentTv.host)
            }.getOrDefault(emptyList())
            replacement = com.couchsubs.mobile.tv.TvRelocation.pickReplacement(currentTv, settings.tvName, unicastFound, phoneNet)
            if (replacement != null) via = "unicast"
        }
        val msg = "TV rediscovery ($reason/$via): brand=${currentTv.brand} oldHost=${currentTv.host} ssdp=${ssdpFound.size} " +
            "phone=${phoneNet?.address ?: "none"}/${phoneNet?.prefixLength ?: 0} relocatedTo=${replacement?.host ?: "none"}"
        Log.i(TAG, msg)
        Backend.breadcrumb(msg)
        if (replacement == null) return false
        val updated = settings.relocateInstalledTv(replacement.host, replacement.name) ?: return false
        tvRelocated = true
        val movedMsg = "TV auto-relocated ($via): ${currentTv.brand} ${currentTv.host} -> ${updated.host}"
        Log.i(TAG, movedMsg)
        Backend.breadcrumb(movedMsg)
        return true
    }

    /** Adopts a single matching TV on the current LAN when [AppSettings.installedTv] is null (never saved or cleared). */
    private fun tryAdoptDiscoveredTv(phoneNet: com.couchsubs.mobile.remoteplay.LocalIpv4?): Boolean {
        if (settings.installedTv != null) return false
        val savedBrand = settings.tvInstallBrand
        if (savedBrand == com.couchsubs.mobile.tv.TvBrand.ANDROID_TV) return false
        val ssdpFound = runCatching { com.couchsubs.mobile.tv.TvDiscovery.search(2_500) }.getOrDefault(emptyList())
        var adopted = com.couchsubs.mobile.tv.TvRelocation.pickAdoptableTv(savedBrand, settings.tvName, ssdpFound, phoneNet)
        var via = "ssdp"
        if (adopted == null && phoneNet != null) {
            val unicastFound = runCatching { com.couchsubs.mobile.tv.TvDiscovery.discoverOnSubnet(savedBrand, phoneNet) }.getOrDefault(emptyList())
            adopted = com.couchsubs.mobile.tv.TvRelocation.pickAdoptableTv(savedBrand, settings.tvName, unicastFound, phoneNet)
            if (adopted != null) via = "unicast"
        }
        if (adopted == null) return false
        settings.installedTv = com.couchsubs.mobile.tv.InstalledTv(adopted.brand, adopted.host)
        if (settings.tvInstallBrand == null) settings.tvInstallBrand = adopted.brand
        if (settings.tvName.isNullOrBlank()) settings.tvName = adopted.name
        tvRelocated = true
        val msg = "TV auto-adopted ($via): ${adopted.brand} ${adopted.host} (${adopted.name})"
        Log.i(TAG, msg)
        Backend.breadcrumb(msg)
        return true
    }

    private fun launchTv(key: String) {
        if (!settings.target.showsOnTv) return
        val generation = synchronized(lifecycle) { ++tvLaunchGeneration }
        val active = { !destroyed && server?.accessKey == key && tvLaunchGeneration == generation }
        val connected = { (server?.connectedClients ?: 0) > 0 }
        val rediscoveredOnFailure = AtomicBoolean(false)
        val lastLoggedProblem = java.util.concurrent.atomic.AtomicReference<String?>(null)
        com.couchsubs.mobile.tv.TvOpenRetry.clear()
        // Açma denemesinin sonucu ana ekrana gider (TV uygulaması bağlı değilken nedeni söylenir).
        val report: (com.couchsubs.mobile.tv.TvOpenProblem?) -> Unit = { problem ->
            val tv = settings.installedTv
            val shown = if (tv == null || connected() || !active()) null else com.couchsubs.mobile.tv.TvOpenProblem.shown(problem, tv.brand,
                hasKey = settings.secrets.get("tv.control.${tv.brand}.${tv.host}") != null)
            tvLastLaunchOk = (shown == null)
            val resultTag = "${tv?.host}:${shown?.name ?: "ok"}"
            if (lastLoggedProblem.getAndSet(resultTag) != resultTag) {
                val msg = "TV launch result: brand=${tv?.brand ?: "none"} host=${tv?.host ?: "none"} ok=${shown == null} problem=${shown?.name ?: "none"}"
                Log.i(TAG, msg)
                Backend.breadcrumb(msg)
            }
            if (LiveState.status.value.tvOpenProblem != shown) LiveState.update { it.copy(tvOpenProblem = shown) }
            // Self-heal once per launch generation if the saved TV host is unreachable (e.g. DHCP lease changed on same Wi-Fi).
            if (active() && !connected() &&
                com.couchsubs.mobile.tv.TvRelocation.shouldRediscover(tv, com.couchsubs.mobile.ui.phoneLocalNetwork(this), problem) &&
                rediscoveredOnFailure.compareAndSet(false, true)
            ) {
                runCatching {
                    Thread({
                        if (active() && !connected() && tryRelocateTv("unreachable", com.couchsubs.mobile.ui.phoneLocalNetwork(this))) {
                            LiveState.update { it.copy(tvOpenProblem = null) }
                            launchTv(key)
                        }
                    }, "CouchSubs TV relocation").apply { isDaemon = true; start() }
                }
            }
        }
        // Samsung: önce geliştirici bağlantısı (sdb `was_execute`); sdb portu kapalıysa beklemeden uzaktan kumandaya geçilir.
        val openWithSdb: () -> Boolean = {
            val tv = settings.installedTv
            tv != null && tv.brand == com.couchsubs.mobile.tv.TvBrand.SAMSUNG &&
                com.couchsubs.mobile.tv.android.AndroidTvInstaller.isReachable(tv.host, com.couchsubs.mobile.tv.samsung.SdbConnection.PORT) &&
                com.couchsubs.mobile.tv.samsung.SamsungInstaller(
                    host = tv.host,
                    profilesDirectory = java.io.File(noBackupFilesDir, "samsung"),
                    adbKey = { com.couchsubs.mobile.tv.samsung.AdbKey.loadOrCreate(java.io.File(noBackupFilesDir, "sdb/adbkey")) },
                    certificates = com.couchsubs.mobile.tv.samsung.SamsungCertificates(),
                    signIn = null,
                    log = com.couchsubs.mobile.tv.samsung.InstallLog(java.io.File(filesDir, "tvinstall.log")),
                ).openApp()
        }
        Thread({
            val phoneNet = com.couchsubs.mobile.ui.phoneLocalNetwork(this)
            val savedTv = settings.installedTv
            val decision = com.couchsubs.mobile.tv.TvOpenProblem.networkDecisionFor(savedTv?.host, phoneNet)
            val checkMsg = "TV network check: brand=${savedTv?.brand ?: "none"} tvHost=${savedTv?.host ?: "none"} " +
                "phone=${phoneNet?.address ?: "none"}/${phoneNet?.prefixLength ?: 0} iface=${phoneNet?.interfaceName ?: "-"} " +
                "decision=${decision.label}"
            Log.i(TAG, checkMsg)
            Backend.breadcrumb(checkMsg)
            if (active() && !connected()) {
                if (savedTv == null) {
                    tryAdoptDiscoveredTv(phoneNet)
                } else if (com.couchsubs.mobile.tv.TvRelocation.shouldRediscover(savedTv, phoneNet, null)) {
                    rediscoveredOnFailure.set(true)
                    tryRelocateTv("subnet_mismatch", phoneNet)
                }
            }
            runCatching {
                com.couchsubs.mobile.tv.TvSessionLauncher.launch(settings, subtitlePort, key,
                    adbKeyFile = java.io.File(noBackupFilesDir, "adb/adbkey"), connected = connected,
                    log = { Log.i(TAG, it) }, onOpenResult = report, openWithSdb = openWithSdb, active = active)
            }
            // LG: PS tuşu TV'yi PS5'in girişine geçirince uygulama geri getirilir (Windows/Mac/iPhone bekçisiyle aynı).
            runCatching {
                com.couchsubs.mobile.tv.TvSessionLauncher.keepLgOpen(settings, subtitlePort, key, consolePort = { server?.consolePort },
                    log = { Log.i(TAG, it) }, onOpenResult = report) { active() && settings.target.showsOnTv }
            }
            // Samsung: TV uygulaması bağlı değilken arada bir (ya da "Otomatik açmayı dene"de hemen) yeniden açılır.
            runCatching {
                com.couchsubs.mobile.tv.TvSessionLauncher.keepSamsungOpen(settings, subtitlePort, key, connected = connected,
                    log = { Log.i(TAG, it) }, onOpenResult = report, openWithSdb = openWithSdb,
                    lastResult = { LiveState.status.value.tvOpenProblem }, active = { active() && settings.target.showsOnTv })
            }
        }, "CouchSubs TV launch").apply { isDaemon = true }.start()
    }
    private lateinit var settings: AppSettings
    @Volatile private var session: FrameSource? = null
    /** Konsol oturumunu yeniden kuran üretici ("Yeniden bağlan"); her yeni oturum [sourceGeneration]'ı artırır. */
    @Volatile private var sourceFactory: (() -> FrameSource)? = null
    @Volatile private var sourceGeneration = 0
    /** "Yeniden bağlan" düğmesi için bağlantının ne zamandan beri gittiği (Mac/iPhone ile aynı; bkz. [ReconnectOffer]). */
    private val reconnectOffer = com.couchsubs.mobile.remoteplay.ReconnectOffer()
    @Volatile private var server: SubtitleServer? = null
    @Volatile private var pipeline: SubtitlePipeline? = null
    @Volatile private var reader: SubtitleReader? = null
    @Volatile private var pool: LinePool? = null
    @Volatile private var freeTranslator: MlKitTranslator? = null
    @Volatile private var packs: GamePackLibrary? = null
    private val ocr = Executors.newSingleThreadExecutor { Thread(it, "CouchSubs OCR").apply { isDaemon = true } }
    private val background = Executors.newSingleThreadScheduledExecutor { Thread(it, "CouchSubs background").apply { isDaemon = true } }
    private val reading = AtomicBoolean(false)
    private var lastRead = 0L
    private var lastSignature = 0L
    private var lastReading = com.couchsubs.mobile.core.Reading.Empty
    @Volatile private var lastOcrMs: Int? = null
    /** Süren altyazı okumasının başladığı an (hattın saatiyle); okuma yokken 0. */
    @Volatile private var readStartedAt = 0L
    private var reusedReads = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    /**
     * Oynanan oyunun hazır ek alanları ([com.couchsubs.mobile.core.GameAreaPresets]); kullanıcının kendi ek alanı yoksa
     * sürekli okunanlara eklenir. Ayarlara yazılmaz; oyun ya da ayar değişince yeniden hesaplanır.
     */
    @Volatile private var presetAreas: List<com.couchsubs.mobile.core.ExtraArea> = emptyList()
    /** Altyazı hattının altyazıdan ayırdığı görev satırının ek alanı ([com.couchsubs.mobile.core.MissionLine]); yoksa boş. */
    @Volatile private var missionAreas: List<com.couchsubs.mobile.core.ExtraArea> = emptyList()
    /** Altyazı hattının altyazıdan ayırdığı kenar bildirimlerinin ek alanları ([com.couchsubs.mobile.core.ScreenNotices]); yoksa boş. */
    @Volatile private var noticeAreas: List<com.couchsubs.mobile.core.ExtraArea> = emptyList()
    @Volatile private var playedGame: String? = null

    /**
     * "GTA 6'daki telefonu otomatik çevir": GTA 6 oynanırken oyun içi telefonun pozu izlenir; telefon açıkken ekranı
     * [regionWatcher]'da okunup "game-phone" alanı olarak gönderilir, hazır telefon mesajı alanı ve otomatik ekran yazısı
     * okunmaz (Mac ve Windows ile aynı).
     */
    private val phoneTracker = com.couchsubs.mobile.core.GamePhoneTracker()
    @Volatile private var playsGta6 = false
    @Volatile private var phoneTracking = false
    @Volatile private var phoneOpen = false
    /** "Altyazı zeminini izle": yeniden kullanılan okumada zeminin durumu (yalnız okuma iş parçacığında). */
    private val panelWatch = com.couchsubs.mobile.core.SubtitleBackground.Watch()

    /**
     * Ekranda beliren yazı kutularını bulan ("Ekran yazılarını otomatik çevir"); bulduğu geçici alanlar ek alanlarla
     * birlikte [regionWatcher]'a verilir. Karo örneği kare iş parçacığında alınır, işlenmesi [detectorWork]'te.
     */
    private val detector = com.couchsubs.mobile.core.ScreenTextDetector()
    @Volatile private var autoAreas: List<com.couchsubs.mobile.core.ExtraArea> = emptyList()
    @Volatile private var fullScreenArea = false
    private val detectorWork = Executors.newSingleThreadExecutor { Thread(it, "CouchSubs screen text").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    /** Altyazı bölgesi ve ek alanlar (Ayarlar › Altyazı alanı); çeviri sürerken değişirse hemen yenisi okunur. */
    @Volatile private var region = CropRegion()
    @Volatile private var extraAreas: List<com.couchsubs.mobile.core.ExtraArea> = emptyList()
    @Volatile private var areasListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
    /** Ek alanları ana altyazıdan ayrı ve seyrek (saniyede bir) okuyan; kendi okuyucusu ve iş parçacığı var. */
    @Volatile private var regionWatcher: com.couchsubs.mobile.core.RegionWatcher? = null
    @Volatile private var regionReader: SubtitleReader? = null
    private val regionWork = Executors.newSingleThreadExecutor { Thread(it, "CouchSubs extra areas").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    /** Ek alan yazısı kararlı mı diye beklenirken çevirisinin önceden istendiği iş parçacığı (turu bekletmesin). */
    private val regionPrefetch = Executors.newSingleThreadExecutor { Thread(it, "CouchSubs extra area translations").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val lifecycle = Any()
    @Volatile private var destroyed = false
    @Volatile private var streaming = false
    /** When the console stream was last lost (or the session began); see [IdleStop]. */
    @Volatile private var offlineSince = System.currentTimeMillis()
    /** Bu oturum deneme modunda (örnek kareler; bkz. [startDemo]). */
    @Volatile private var demo = false
    private var begun = false
    @Volatile private var styleListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
    @Volatile private var targetListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val fallbackTracker = com.couchsubs.mobile.translation.FallbackTracker()
    private val packSkipTracker = com.couchsubs.mobile.translation.PackSkipTracker()
    private val activeOnlineTranslators = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<com.couchsubs.mobile.translation.SentenceTranslator<*>, Boolean>(),
    )
    @Volatile private var sessionFallbackNotice: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /** Hazır alanlar: ayar açık, oyunun tabloda satırı var, kullanıcının etkin ek alanı ve etkin alan profili yok. */
    private fun refreshPresetAreas() {
        presetAreas = com.couchsubs.mobile.core.GameAreaPresets.active(
            settings.gameAreaPresets, playedGame, settings.areaPreset, settings.extraAreas, settings.activeAreaProfile != null,
            phoneOpen)
    }

    /** Oyun telefonu: izleyici saniyede üç kez bakar; telefon açıkken o kare kopyalanıp telefon oturumuna verilir. */
    private fun offerGamePhone(frame: com.couchsubs.mobile.remoteplay.VideoFrame) {
        val watcher = regionWatcher ?: return
        // Telefonun kendi ayarı ya da otomatik ekran yazısında Telefon türü (Mac/Windows readsGamePhone).
        if (!playsGta6 || !settings.readsGamePhone) {
            if (phoneTracking) resetGamePhone()
            return
        }
        phoneTracking = true
        val capture = try {
            val sample = phoneTracker.sample(com.couchsubs.mobile.ocr.LivePhoneImage(frame), com.couchsubs.mobile.core.monotonicClock())
            if (!sample.sampled) return
            sample.pose?.let { com.couchsubs.mobile.ocr.PhoneFrames.copy(frame, it) }
        } catch (error: Exception) {
            null
        }
        if (capture != null) watcher.observePhone(capture) else watcher.closePhone()
        setPhoneOpen(capture != null)
    }

    private fun resetGamePhone() {
        phoneTracking = false
        phoneTracker.reset()
        regionWatcher?.closePhone()
        setPhoneOpen(false)
    }

    private fun setPhoneOpen(open: Boolean) {
        if (phoneOpen == open) return
        phoneOpen = open
        refreshPresetAreas()
    }

    /**
     * "Ekran yazılarını otomatik çevir": en çok 10 Hz karo örneği alınır (kare iş parçacığında yalnız 32×18×144 nokta
     * okunur), arkada işlenir. Ayar kapalıyken ya da altyazı alanı Tam ekranken bulunan alanlar bırakılır.
     */
    private fun offerScreenText(frame: com.couchsubs.mobile.remoteplay.VideoFrame) {
        if (regionWatcher == null) return
        // Oyun telefonu açıkken ekranı telefon oturumu okur; otomatik ekran yazısı aynı yazıyı ikinci kez çevirmesin.
        if (fullScreenArea || !settings.autoScreenText || phoneOpen) {
            if (autoAreas.isNotEmpty()) resetScreenText()
            return
        }
        if (!detector.begin()) return
        val sample = try {
            val buffer = frame.buffer
            val stride = frame.rowStride
            detector.sample(frame.width, frame.height) { x, y -> buffer.get(y * stride + x).toInt() and 0xff }
        } catch (error: Exception) {
            detector.finished()
            return
        }
        // Altyazı alanı, kullanıcının ek alanları ve oyunun hazır alanları zaten okunuyor: oradaki yazı ikinci kez önerilmez.
        val excluded = (extraAreas + presetAreas).map { it.region }
        val subtitle = region
        try {
            detectorWork.execute {
                try {
                    autoAreas = detector.update(sample, excluded, subtitle = subtitle)
                } finally {
                    detector.finished()
                }
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            detector.finished()
        }
    }

    private fun resetScreenText() {
        detector.reset()
        autoAreas = emptyList()
    }

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (!begun) {
            begun = true
            begin()
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_translation), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TranslationService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
        // Android 14+: ağdaki cihazlarla (PS5, TV) sürekli konuşan hizmet "connectedDevice" türündedir.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTIFICATION_ID, notification)
    }

    private fun isPlayDemo(): Boolean = BuildConfig.IS_PLAY_BUILD && demo

    private fun isAccessAllowed(): Boolean =
        isPlayDemo() || AccountRules.canTranslate(SubTvAccount.status.value, SubTvAccount.gateBlock.value, SubTvAccount.effectiveNowMs())

    private fun stopForInactiveAccess(offlineUnverified: Boolean = false) {
        if (!offlineUnverified) SecureData.wipe(applicationContext)
        val msg = getString(if (offlineUnverified) R.string.account_unreachable else R.string.account_access_ended)
        LiveState.update { it.copy(running = false, error = msg) }
        stopSelf()
    }

    private fun stopForIdle() {
        LiveState.update { it.copy(running = false, error = getString(R.string.translation_idle_stopped)) }
        stopSelf()
    }

    private fun begin() {
        // Çeviri dışında açılan bekleme sunucusu aynı kapıyı tutar; oturumun sunucusundan önce kapanır.
        stopStandby()
        demo = demoRequested
        demoRequested = false
        if (!isAccessAllowed()) {
            stopForInactiveAccess()
            return
        }
        val xbox = settings.xbox && !demo
        val console = settings.console
        val accountId = settings.accountId
        // Xbox (Beta): Microsoft girişi ve seçili Xbox yeter; PSN ve PS5 eşlemesi gerekmez.
        if (demo) {
            // Deneme modunda eşleme gerekmez.
        } else if (xbox && (settings.xboxConsole == null || !Services.xboxAuth.signedIn)) {
            LiveState.update { it.copy(running = false, error = getString(R.string.error_xbox_not_ready)) }
            stopSelf()
            return
        }
        if (!demo && !xbox && (console == null || accountId == null)) {
            LiveState.update { it.copy(running = false, error = getString(R.string.error_not_paired)) }
            stopSelf()
            return
        }
        // Yerine geçen kaynak yalnız debug yapısında kurulur (Play görüntüleri için kayıtlı klip); PS5 kitaplığı gerekmez.
        val replacement = if (demo) FrameSourceFactory { _, onFrame, onState -> SampleFrameSource(onFrame, onState) }
            else FrameSources.replacement
        if (replacement == null && !xbox && !NativeBridge.available) {
            LiveState.update { it.copy(running = false, error = getString(R.string.error_native)) }
            stopSelf()
            return
        }
        acquireLocks()
        settings.lastHealth = null
        settings.translating = true
        fallbackTracker.reset()
        packSkipTracker.reset()
        activeOnlineTranslators.clear()
        val resolvedEngine = resolveEngine()
        sessionFallbackNotice = if (demo) null else onDeviceNoticeFor(resolvedEngine.onDeviceReason)
        val engineLogNote = if (resolvedEngine.redirectedFrom != null) {
            "${resolvedEngine.effective.name} [from ${resolvedEngine.redirectedFrom.name}]"
        } else {
            resolvedEngine.effective.name
        }
        Backend.breadcrumb("çeviri: başlıyor (${settings.target.name}, $engineLogNote, paketler ${settings.packsEnabled})")
        if (!demo && resolvedEngine.redirectedFrom != null) {
            val from = resolvedEngine.redirectedFrom.name.lowercase()
            val to = resolvedEngine.effective.name.lowercase()
            val reason = resolvedEngine.onDeviceReason ?: "missing_key_redirected"
            Log.w(TAG, "engine redirected: from=$from to=$to reason=$reason")
            Backend.breadcrumb("çeviri: motor yönlendirildi ($from -> $to, $reason)")
            ActivityLog.translationFallback(reason, from, to)
        } else if (!demo && resolvedEngine.onDeviceReason != null) {
            val reason = resolvedEngine.onDeviceReason
            val eng = resolvedEngine.effective.name.lowercase()
            Log.w(TAG, "on-device engine active at start: engine=$eng reason=$reason")
            Backend.breadcrumb("çeviri: cihaz üstü motor aktif ($eng, $reason)")
            ActivityLog.translationFallback(reason, eng)
        }
        // Çevrimiçi motor satırı ücretsiz çeviriye bıraktığında nedeni günlüğe gider (Mac/Windows ile aynı).
        com.couchsubs.mobile.translation.SentenceTranslator.fallbackLog = Backend::breadcrumb
        startedAt = System.currentTimeMillis()
        LiveState.update {
            LiveStatus(
                running = true,
                demo = demo,
                phase = getString(R.string.phase_preparing),
                startedAt = startedAt,
                engineLabel = engineLabel(resolvedEngine.effective),
                fallbackNotice = sessionFallbackNotice,
            )
        }
        Telemetry.event(Telemetry.SESSION_START, "target" to settings.target.name.lowercase(), "engine" to resolvedEngine.effective.name.lowercase(),
            "packs" to settings.packsEnabled)
        // Paketlerin açılması, çeviri modeli ve sunucu kurulumu ana iş parçacığında yapılırsa zayıf telefonda
        // "CouchSubs yanıt vermiyor" uyarısı çıkar; kurulum kendi iş parçacığında yapılır.
        Thread({
            try {
                setup(console, accountId, replacement)
            } catch (error: Throwable) {
                // Exception değil Throwable: bu iş parçacığında yakalanmayan hata (ör. OutOfMemoryError) bütün uygulamayı
                // kapatır, PS5 bağlantısı da kopar. Kurulum sürerken durdurulduysa (zamanlayıcı kapanmış olur) yalnız
                // kurulanlar kapatılır.
                ActivityLog.error(error)
                if (destroyed) releaseParts()
                else {
                    Log.e(TAG, "setup", error)
                    LiveState.update { it.copy(error = getString(R.string.error_native)) }
                    stopSelf()
                }
            }
        }, "CouchSubs start").start()
    }

    private fun setup(console: RegisteredConsole?, accountId: ByteArray?, replacement: FrameSourceFactory?) {
        // Anti-tamper check: refuse to run translation on re-signed/modded/cloned release APKs.
        if (!com.couchsubs.mobile.account.AppIntegrity.verify(applicationContext)) {
            SecureData.wipe(applicationContext)
            LiveState.update { it.copy(error = getString(R.string.integrity_blocked_body)) }
            stopSelf()
            return
        }
        // 1.0.52: verify subscription status online when uncached or offline grace expired (closes firewall/offline local-pack bypass).
        // Play-only reviewer demo mode runs purely on built-in sample frames + DemoScript lines without requiring a live subscription.
        if (!isPlayDemo()) {
            if (SubTvAccount.needsOnlineVerification()) kotlinx.coroutines.runBlocking { SubTvAccount.refreshStatus() }
            if (!SubTvAccount.canTranslateVerifiedNow()) {
                val blocked = AccountRules.blocksTranslation(SubTvAccount.status.value, SubTvAccount.gateBlock.value, SubTvAccount.effectiveNowMs())
                stopForInactiveAccess(offlineUnverified = !blocked)
                return
            }
            // 1.0.48 part B: Arabic data lives off the APK in filesDir/secure-data/. Never run translation without it.
            if (settings.translationLanguage == "ar") {
                val style = settings.translationStyle
                while (!destroyed && !SecureData.isReady(style)) {
                    if (!isAccessAllowed()) {
                        stopForInactiveAccess()
                        return
                    }
                    LiveState.update { it.copy(phase = getString(R.string.phase_preparing_dictionary)) }
                    val sync = SecureData.syncBlocking(force = true)
                    if (sync is SecureDataSyncResult.AccessInactive) {
                        SubTvAccount.onGateError(
                            com.couchsubs.mobile.translation.GateException(com.couchsubs.mobile.translation.GateError.ACCESS_ENDED, "access_inactive"),
                        )
                        stopForInactiveAccess()
                        return
                    }
                    if (SecureData.isReady(style)) break
                    var waited = 0L
                    while (!destroyed && waited < 5_000L) {
                        try {
                            Thread.sleep(250L)
                        } catch (_: InterruptedException) {
                            break
                        }
                        waited += 250L
                    }
                }
                if (destroyed) {
                    releaseParts()
                    return
                }
                if (!isAccessAllowed()) {
                    stopForInactiveAccess()
                    return
                }
                LiveState.update { it.copy(phase = getString(R.string.phase_preparing)) }
            }
        }
        translationLoggedStarted = true
        val startEngine = resolveEngine()
        ActivityLog.translateStart(
            style = settings.translationStyle.id,
            game = playedGame,
            tv = tvTelemetrySnapshot(),
            tvHost = settings.installedTv?.host,
            engine = startEngine.effective.name.lowercase(),
            configuredEngine = settings.engine.name.lowercase(),
        )
        val xboxConsole = if (settings.xbox && !demo) settings.xboxConsole else null
        // Paketler ücretsiz: uygulamayla gelenler ve sunucudan inmiş güncel sürümler. Ayardan kapatılırsa aranmaz.
        val library = Services.packLibrary(this) { playedGame }
        packs = library
        // Terim sözlüğü ve kalıcı önbellek (iPhone ile aynı biçim): önceki oturumlarda çevrilen cümleler hemen gelir.
        val glossary = if (settings.translationLanguage == "tr") Glossary.load(this) else Glossary.Empty
        glossaryInUse = glossary
        val free = MlKitTranslator(cache(MlKitTranslator.ENGINE_ID), glossary, if (settings.translationLanguage == "tr") "tr" else "ar").also { freeTranslator = it }
        // A new session reads the style files from disk again (they may have been updated); every chain below is built from the
        // data of ONE style and is rebuilt when the style in force changes (see styledTranslator).
        styleDataByStyle.clear()
        lastStyleInForce = styleInForce()
        val translator = styledTranslator { free }
        styleSwitchListener = settings.onTranslationStyleChanged { styleMayHaveChanged() }
        val subtitleServer = SubtitleServer(instanceId = installationId(this), key = settings.subtitleAccessKey, obsOverlay = assets.open("obs-overlay.html").bufferedReader().use { it.readText() },
            secondScreenPage = assets.open("second-screen.html").bufferedReader().use { it.readText() }).also { server = it }
        subtitleServer.pairing.setSession(true)
        subtitleServer.onPairingRequest = { _ ->
            Log.i(TAG, "TV eşleştirme istedi; onay bekleniyor")
            syncPairing(subtitleServer.pairing)
        }
        subtitleServer.onLegacyClient = { LiveState.update { it.copy(legacyTv = true) }; Log.i(TAG, "TV uygulamasını güncelleyin; geçiş bağlantısı.") }
        subtitleServer.sendsToTv = settings.target.showsOnTv
        subtitleServer.speakerColors = settings.speakerColors
        subtitleServer.setApart = settings.setTextApart
        subtitleServer.shapePlacementBox = settings.accuratePlacement
        // Konuşan renkleri oturum boyunca sabittir; yeni oturum yeni defterle başlar.
        com.couchsubs.mobile.core.SpeakerColors.session.reset()
        subtitleServer.onClientsChanged = { count ->
            if (count > 0) {
                tvEverConnected = true
                settings.markTvAppConnected()
            }
            val before = LiveState.status.value.connectedTvs
            LiveState.update { it.copy(connectedTvs = count, tvOpenProblem = if (count > 0) null else it.tvOpenProblem) }
            if (before == 0 && count > 0) Telemetry.event(Telemetry.TV_CONNECTED, "count" to count)
            // TV uygulaması bağlandı: bu Samsung TV'de kurulu olduğu artık biliniyor (liste "yok" demiş olsa da).
            if (count > 0) settings.installedTv?.takeIf { it.brand == com.couchsubs.mobile.tv.TvBrand.SAMSUNG }
                ?.let { if (settings.samsungAppSeenHost != it.host) settings.samsungAppSeenHost = it.host }
        }
        subtitleServer.onTvClientConnected = { peerHost, count, version ->
            val msg = "TV SSE connected: peer=${peerHost ?: "?"} count=$count version=${version ?: "?"}"
            Log.i(TAG, msg)
            Backend.breadcrumb(msg)
            val phoneNet = com.couchsubs.mobile.ui.phoneLocalNetwork(this)
            val savedTv = settings.installedTv
            if (savedTv != null && !peerHost.isNullOrBlank()) {
                val peer = peerHost.trim()
                Thread({
                    val savedReachable = com.couchsubs.mobile.tv.TvDiscovery.controlPortOpen(savedTv.host, savedTv.brand)
                    val probed = if (!savedReachable) runCatching {
                        com.couchsubs.mobile.tv.TvDiscovery.probeHost(peer, savedTv.brand)
                    }.getOrNull() else null
                    if (com.couchsubs.mobile.tv.TvRelocation.shouldAcceptPeerHost(
                            savedTv, peer, phoneNet, savedReachable, probed,
                        )) {
                        settings.relocateInstalledTv(peer, probed?.name)?.let { updated ->
                            tvRelocated = true
                            val healMsg = "TV auto-relocated (inbound SSE): ${updated.brand} -> ${updated.host}"
                            Log.i(TAG, healMsg)
                            Backend.breadcrumb(healMsg)
                        }
                    }
                }, "CouchSubs TV peer check").apply { isDaemon = true; start() }
            } else if (com.couchsubs.mobile.tv.TvRelocation.shouldAdoptInboundPeer(savedTv, peerHost, phoneNet)) {
                val peer = peerHost!!.trim()
                runCatching {
                    background.execute {
                        if (destroyed || settings.installedTv != null) return@execute
                        val probed = runCatching { com.couchsubs.mobile.tv.TvDiscovery.probeHost(peer) }.getOrNull()
                        val brand = probed?.brand ?: settings.tvInstallBrand ?: return@execute
                        settings.installedTv = com.couchsubs.mobile.tv.InstalledTv(brand, peer)
                        settings.markTvAppKnown(peer)
                        if (settings.tvName.isNullOrBlank() && probed != null) settings.tvName = probed.name
                        tvRelocated = true
                        val adoptMsg = "TV auto-adopted (inbound SSE): $brand -> $peer"
                        Log.i(TAG, adoptMsg)
                        Backend.breadcrumb(adoptMsg)
                    }
                }
            }
        }
        subtitleServer.onTvDelivery = { ok, clientCount ->
            if (ok) {
                if (tvDeliveryOk.incrementAndGet() == 1) {
                    val msg = "TV subtitle delivery ok (clients=$clientCount)"
                    Log.i(TAG, msg)
                    Backend.breadcrumb(msg)
                }
            } else {
                val fails = tvDeliveryFail.incrementAndGet()
                val now = System.currentTimeMillis()
                if (now - tvLastDeliveryFailLogAt >= 30_000L) {
                    tvLastDeliveryFailLogAt = now
                    val msg = "TV subtitle delivery failed (fails=$fails clients=$clientCount)"
                    Log.w(TAG, msg)
                    Backend.breadcrumb(msg)
                }
            }
        }
        subtitleServer.onEvent = { event ->
            LiveState.update { it.phoneEvent(event) }
        }
        // Çeviri sürerken Ayarlar'da yazı boyu ya da rengi değişirse TV hemen yeni görünüme geçer (iPhone ile aynı).
        styleListener = settings.onStyleChanged { server?.sendStyle(settings.style) }
        // Çeviri sürerken hedef TV'ye (ya da telefona) çevrilirse altyazı hemen oraya gider (iPhone ile aynı).
        targetListener = settings.onTargetChanged { server?.sendsToTv = settings.target.showsOnTv }
        region = settings.region
        extraAreas = settings.extraAreas.watched(settings.areaPreset)
        fullScreenArea = settings.areaPreset == com.couchsubs.mobile.core.AreaPreset.FULL
        refreshPresetAreas()
        areasListener = settings.onAreasChanged {
            region = settings.region
            extraAreas = settings.extraAreas.watched(settings.areaPreset)
            fullScreenArea = settings.areaPreset == com.couchsubs.mobile.core.AreaPreset.FULL
            refreshPresetAreas()
        }
        try {
            subtitlePort = subtitleServer.start()
            subtitleServer.sendStyle(settings.style)
            liveServer = subtitleServer
            launchTv(subtitleServer.accessKey)
        } catch (error: Exception) {
            Log.e(TAG, "SSE server", error)
            LiveState.update { it.copy(error = getString(R.string.error_port)) }
        }

        // Klipten okunan satırlar ortak havuza gönderilmez (oyun yazısı değildir).
        val linePool = LinePool(File(filesDir, "line-pool.json"), "CouchSubs Android ${BuildConfig.VERSION_NAME}",
            enabled = settings.sharePool && replacement == null)
        pool = linePool
        // Paketler burada açılır (ilk altyazı beklemesin); kapalıysa hiç açılmaz. Bellek yetmezse paketsiz sürülür:
        // çeviri motoru çalışır, uygulama kapanmaz ve PS5 bağlantısı kopmaz.
        // Deneme satırları paketlerde aranmaz.
        var packTitles = if (!settings.packsEnabled || demo) null else try {
            library.infos.associate { it.id to it.title }
        } catch (error: OutOfMemoryError) {
            Log.e(TAG, "packs", error)
            null
        }
        Backend.breadcrumb("çeviri: paketler ${packTitles?.size ?: "yok"}")
        // Ayarlardan paket içe aktarılınca ya da silinince bu oturumun paketleri hemen yeniden okunur.
        Services.onLocalPacksChanged = {
            try {
                library.reload()
                if (packTitles != null) packTitles = library.infos.associate { it.id to it.title }
            } catch (error: OutOfMemoryError) {
                Log.e(TAG, "packs reload", error)
            }
        }
        reader = SubtitleReader()
        pipeline =SubtitlePipeline(translator, subtitleServer).apply {
            // Yarım ya da bozuk okuma hemen çevrilmez; aynı satırın en iyi okuması çevrilir (Windows ve iPhone ile aynı).
            holdReadings = true
            applyWaits(settings.misreadWaitMs, settings.partialWaitMs)
            echo = com.couchsubs.mobile.core.SubtitleEcho.shared
            packLookup = { text ->
                if (!isAccessAllowed()) {
                    stopForInactiveAccess()
                    null
                } else if (packTitles != null && settings.packsEnabled) {
                    library.setDisabled(settings.disabledPacks)
                    PackLookup.match(library, text)?.let { match ->
                        if (settings.translationLanguage == "ar" && mustBeClean())
                            match.copy(text = com.couchsubs.mobile.translation.ArabicProfanityFilter.clean(match.text))
                        else match
                    }
                } else null
            }
            translationLanguage = settings.translationLanguage
            playerCharacter = if (playsGta6) settings.playerCharacter else "auto"
            skipsTurkish = settings.translationLanguage == "tr"
            showSpeakerNames = { settings.showSpeakerNames }
            // Görev satırı altyazıya girmez; otomatik ekran yazısı açıksa "auto-mission" ek alanı olarak kendi yerinde ve
            // özgün stilinde gösterilir (Windows ve Mac ile aynı). Kapalıysa ayrıca gösterilmez.
            missionAreas = emptyList()
            onDialogueArrived = { regionWatcher?.dialogueArrived() }
            onMissionChanged = { region ->
                missionAreas = if (region != null && (settings.autoScreenText || settings.translationLanguage == "ar"))
                    listOf(com.couchsubs.mobile.core.ExtraArea(com.couchsubs.mobile.core.MissionLine.AREA_ID, "Mission", region, auto = true))
                else emptyList()
            }
            // "Tam ekran" alanda ekranın kenarındaki bildirim kartı (sağ altta mesaj önizlemesi, solda kayan bildirim) altyazıya
            // girmez; kendi yerinde ve özgün stilinde gösterilir, ekranın ortasına çizilmez (Windows ve Mac ile aynı).
            noticeAreas = emptyList()
            onNoticesChanged = { areas -> noticeAreas = areas }
            onPackMissed = { text -> linePool.offer(text) }
            // Altyazı alanında okunup sahne yazısı sayılan bloklar nedeniyle günlüğe (GitHub #822).
            onLog = { Log.i(TAG, it) }
            onPairShown = { pair ->
                LiveState.shown(pair, pair.packId?.let { packTitles?.get(it) ?: it })
                // Türkçe dublaj (iPhone ve masaüstüyle aynı): yeni altyazının cümleleri telefonun Türkçe sesiyle okunur.
                if (settings.dubbingEnabled) Services.dubber.apply {
                    server = this@TranslationService.server
                    onCastChanged = { json -> settings.dubbingCast = json }
                }.speak(com.couchsubs.mobile.core.SpokenLine.of(pair.source, pair.translation), settings.dubbingCast, settings.dubbingOutput)
                if (replacement == null) PlayedGame.noteLine(pair.origin == "paket", library)
                Services.addToHistory(pair.source, pair.translation,
                    if (pair.origin == "paket") com.couchsubs.mobile.core.SubtitleHistory.PACK else com.couchsubs.mobile.core.SubtitleHistory.ENGINE, review = !demo)
                // Paket başına oturumda bir kez (her satırda olay göndermeyelim); toplam sayı oturum sonunda gider.
                pair.packId?.let { id -> if (packsUsed.add(id)) Telemetry.event(Telemetry.PACK_HIT, "pack" to id) }
            }
            onTranslationResult = { error ->
                // A refusal from our server (trial ended, daily cap, maintenance) is not an engine fault: say why, do not report it.
                if (error != null && error !is com.couchsubs.mobile.translation.GateException) {
                    com.couchsubs.mobile.reporting.ProblemReporter.error("translation.engine", error.toString())
                    ActivityLog.error(error)
                }
                LiveState.update { it.copy(error = error?.let { cause -> gateMessage(cause) ?: getString(R.string.error_translation) }) }
            }
        }
        // Ek alanlar aynı paketlerle ve aynı motorla (ayrı bir örnekle; altyazının bağlamına karışmasın) çevrilir; satırları
        // ortak havuza önerilmez (arayüz yazıları havuzu kirletmesin). Mac ve iPhone ile aynı.
        val areaReader = SubtitleReader().also { regionReader = it }
        // Ön okuma, bulut kotasını tüketmemeli veya paketin son eşleşmesini (oyun tanıma) değiştirmemeli.
        val areaTranslator = styledTranslator { free.separate() }
        val earlyTranslator = if (settings.engine == EngineChoice.FREE && packTitles == null) styledTranslator { free.separate() } else null
        regionWatcher = com.couchsubs.mobile.core.RegionWatcher({ crop -> areaReader.read(crop.pixels as RegionPixels) },
            areaTranslator, subtitleServer,
            prefetchWork = regionPrefetch,
            prefetchTranslator = earlyTranslator ?: areaTranslator,
            readPhone = { flat -> areaReader.read(RegionPixels(flat.nv21, flat.width, flat.height, 0L)) }).apply {
            skipsTurkish = settings.translationLanguage == "tr"
            prefetchesTranslations = earlyTranslator != null
            subtitleEcho = com.couchsubs.mobile.core.SubtitleEcho.shared
            // Ayarlar'daki ekran yazısı türleri (telefon, görev, yardım/eylemler, menüler, diğer).
            allows = { kind -> settings.screenTextAllows(kind) }
            // Altyazı okuması yavaşsa ya da uzun süredir bitmediyse ek alanlar seyrek okunur (Mac, iPhone ve Windows ile aynı).
            slowdown = {
                val since = readStartedAt
                com.couchsubs.mobile.core.ReadPressure.slowdown(lastOcrMs,
                    if (since == 0L) 0L else com.couchsubs.mobile.core.monotonicClock() - since)
            }
            // Okunup yazı bulunamayan ya da gürültü çıkan otomatik alan: bulucu o görüntüyü bir daha önermez.
            onAutoRejected = { id ->
                detector.rejected(id)
                autoAreas = detector.areas
            }
            packLookup = { text ->
                if (!isAccessAllowed()) {
                    stopForInactiveAccess()
                    null
                } else if (packTitles != null && settings.packsEnabled) {
                    library.setDisabled(settings.disabledPacks)
                    PackLookup.match(library, text)?.let { match ->
                        if (settings.translationLanguage == "ar" && mustBeClean())
                            match.copy(text = com.couchsubs.mobile.translation.ArabicProfanityFilter.clean(match.text))
                        else match
                    }
                } else null
            }
        }
        background.scheduleWithFixedDelay({ linePool.flush() }, LinePool.FLUSH_INTERVAL_MS, LinePool.FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS)
        // Ücretsiz modelin ilk indirilmesi (yaklaşık 30 MB); oyun paketleri beklemeden çalışır.
        background.execute {
            try {
                if (com.couchsubs.mobile.translation.TranslationLanguage.supportsLocal(settings.translationLanguage)) free.prepare()
            } catch (error: Exception) {
                Log.w(TAG, "ML Kit model", error)
                // Deneme modu model olmadan da hazır çeviriyle sürer; uyarı gösterilmez.
                if (!demo) {
                    val message = when (ModelDownloadRecovery.classify(error)) {
                        ModelDownloadProblem.NETWORK -> R.string.error_model_network
                        ModelDownloadProblem.STORAGE -> R.string.error_model_storage
                        ModelDownloadProblem.UNAVAILABLE -> R.string.error_model_unavailable
                        ModelDownloadProblem.TIMEOUT -> R.string.error_model_timeout
                        ModelDownloadProblem.UNKNOWN -> R.string.error_model
                    }
                    LiveState.update { it.copy(error = getString(message)) }
                }
            }
        }

        val onFrame: (com.couchsubs.mobile.remoteplay.VideoFrame) -> Unit = { frame ->
            val now = System.currentTimeMillis()
            if (screenRequested.compareAndSet(true, false)) startScreen(frame)
            else if (screenRefreshRequested.compareAndSet(true, false)) startScreen(frame, refresh = true)
            else followTick(frame, now)
            // Menü açıkken (tekerlek, duraklatma menüsü) altyazı okunmaz: menünün alt ortadaki etiketleri altyazı sanılmasın.
            if (!reading.get() && !detector.menu && now - lastRead >= 1000 / MAX_READS_PER_SECOND) {
                val area = region
                // Karenin geldiği an: gecikme buradan TV'ye gidene kadar ölçülür (hattın saatiyle).
                val capturedAt = com.couchsubs.mobile.core.monotonicClock()
                SubtitleReader.copyRegion(frame, area)?.let { pixels ->
                    lastRead = now
                    reading.set(true)
                    ocr.execute { read(pixels, area, capturedAt) }
                }
            }
            offerGamePhone(frame)
            offerScreenText(frame)
            // Ek alanlar saniyede bir, kendi iş parçacığında okunur; altyazı okumasını beklemez, onu bekletmez.
            // Oyun telefonu açıkken telefonun yazıları telefon okuyucusundadır; kenar bildirimi sayılmaz.
            val notices = if (phoneOpen) emptyList() else noticeAreas
            regionWatcher?.offer(extraAreas + presetAreas + missionAreas + notices + autoAreas, { r ->
                SubtitleReader.copyRegion(frame, r)?.let {
                    com.couchsubs.mobile.core.RegionWatcher.Crop(it, com.couchsubs.mobile.core.RegionSignature.of(it.nv21, it.width, it.height), it.gray, it.color)
                }
            }) { task -> regionWork.execute(task) }
            FramePreview.offer(frame, now)
        }
        val onState: (SessionState) -> Unit = { state ->
            val wasStreaming = streaming
            streaming = state == SessionState.Streaming
            if (streaming || wasStreaming) offlineSince = System.currentTimeMillis()
            // "PS5 bağlantısı koptuğunda bildir" (iPhone ile aynı): uygulama ekranda değilken akış koparsa bildirim.
            if (streaming) ConnectionAlert.cancel(this)
            else if (ConnectionAlert.shouldPost(wasStreaming, (state as? SessionState.Disconnected)?.kind, demo,
                    settings.notifyDisconnect, ConnectionAlert.appVisible())) ConnectionAlert.post(this)
            if (!streaming) {
                PlayedGame.consoleReported(null)
                resetGamePhone()
                regionWatcher?.reset()
                resetScreenText()
            }
            // Bağlantı koptuysa (görüntü bekçisi dahil) TV'de eski altyazı kalmasın (iPhone, Mac ve Windows'taki gibi).
            if (state is SessionState.Disconnected) {
                pipeline?.reset()
                server?.clear()
            }
            val now = System.currentTimeMillis()
            val gaveUp = synchronized(reconnectOffer) {
                reconnectOffer.update(state == SessionState.Streaming, now)
                session?.hasGivenUp == true
            }
            if (!demo && !settings.xbox) {
                if (!wasStreaming && streaming) {
                    ActivityLog.ps5Connect()
                } else if (state is SessionState.Disconnected) {
                    val code = ActivityRules.safePs5ErrorCode(state.kind, state.detail)
                    if (wasStreaming) ActivityLog.ps5Disconnect(code)
                    if (state.kind != DisconnectKind.STOPPED) ActivityLog.ps5Error(code, settings.console?.host ?: console?.host)
                }
            }
            if (!demo && state is SessionState.Disconnected && state.kind != DisconnectKind.STOPPED) {
                com.couchsubs.mobile.reporting.ProblemReporter.error(
                    if (settings.xbox) "xbox.connection" else "ps5.connection", "${state.kind}: ${state.detail.orEmpty()}")
            }
            if (!demo && gaveUp) com.couchsubs.mobile.reporting.ProblemReporter.error(
                if (settings.xbox) "xbox.gave_up" else "ps5.gave_up", describe(state))
            LiveState.update {
                it.withStreaming(state == SessionState.Streaming)
                    .copy(phase = describe(state), notLiveSince = reconnectOffer.notLiveSince, gaveUp = gaveUp)
            }
        }
        // Oynanan oyun (PS5'in bildirdiği, kullanıcının seçtiği ya da paketten tanınan; bkz. PlayedGame): havuza giden
        // satırlar bu oyunla gider. Klipte oyun aranmaz, sorulmaz.
        if (replacement == null) {
            PlayedGame.packTitles = { packTitles?.filterKeys { it != GameSense.GENERAL_PACK }?.values?.toList() ?: emptyList() }
            // Elle seçilen oyunda satırlar yalnız o oyunun paketinde aranır, paketi yoksa hiç aranmaz (#218).
            PlayedGame.packs = library
            PlayedGame.onChange = { game ->
                resetGamePhone()
                regionWatcher?.reset()
                playedGame = game?.name
                playsGta6 = game?.name?.let { com.couchsubs.mobile.core.GameName.key(it) == "gta 6" } == true
                refreshPresetAreas()
                resetScreenText()
                // The game decides whether street Arabic is allowed: a game that is not a GTA turns a street choice into clean.
                styleMayHaveChanged()
                linePool.setGame(game)
                reportPackSkipState(library)
                // Yeni oyun: o oyunun (havuzdan otomatik) paketi sunucuda yeni çıkmış olabilir; inerse bu oturumun
                // paketleri hemen yeniden okunur (iPhone'daki gibi).
                if (game != null) Services.refreshPacks(force = false, maxAgeMs = PackStore.GAME_CHECK_MS) {
                    try {
                        library.reload()
                        if (packTitles != null) packTitles = library.infos.associate { it.id to it.title }
                        reportPackSkipState(library)
                    } catch (error: OutOfMemoryError) {
                        Log.e(TAG, "packs reload", error)
                    }
                }
            }
            PlayedGame.start(xboxConsole?.name?.ifEmpty { "Xbox" } ?: console!!.name.ifEmpty { console.host }, settings, startedAt)
            reportPackSkipState(library)
            // Oyun iki dakikada tanınmazsa kart açılır (ayar ve ortak havuz açıksa, oturumda bir kez).
            background.scheduleWithFixedDelay({ PlayedGame.checkAsk(System.currentTimeMillis()) }, 15, 15, TimeUnit.SECONDS)
            // Bağlıyken iki dakikada bir PS5'e çalışan oyun sorulur (Xbox'ta bu soru yok; oyun paketten tanınır).
            if (xboxConsole == null) background.scheduleWithFixedDelay({
                try {
                    val host = settings.console?.host ?: console!!.host
                    if (streaming) PlayedGame.consoleReported(ConsoleDiscovery.runningGame(host))
                } catch (error: Exception) {
                    Log.w(TAG, "running game", error)
                }
            }, GAME_PROBE_MS / 4, GAME_PROBE_MS, TimeUnit.MILLISECONDS)
        } else {
            // Klipte oyun seçimi geçmez: önceki oturumun seçimi paket aramasını sınırlamasın.
            PlayedGame.packs = null
            library.limitToGame(null)
        }
        val makeSource: () -> FrameSource = {
            // Yeniden bağlanırken kapatılan eski oturumun geç gelen durumu yeni oturumun durumunu ezmez.
            val generation = ++sourceGeneration
            val stateOf: (SessionState) -> Unit = { state -> if (generation == sourceGeneration) onState(state) }
            replacement?.create(this, onFrame, stateOf)
                ?: xboxConsole?.let { XboxStreamSession(this, Services.xboxAuth, it, onFrame, stateOf, ::describeXbox,
                    playAudio = settings.xboxAudioOnDevice) }
                ?: StreamSession(settings.console ?: console!!, accountId!!, onFrame, stateOf,
                    onConsoleMoved = { moved -> settings.console = moved }, loginPasscode = settings.loginPasscode)
        }
        sourceFactory = makeSource
        val source = makeSource()
        synchronized(lifecycle) {
            // Kurulum sürerken durdurulduysa (onDestroy çalıştı) açılan bağlantı başlatılmaz.
            if (destroyed) {
                source.dispose()
                releaseParts()
                return
            }
            session = source
            Backend.breadcrumb(if (xboxConsole != null) "çeviri: Xbox oturumu açılıyor" else "çeviri: PS5 oturumu açılıyor")
            source.start()
        }
        registerWifiCallback()
        markReconnectStart()
        background.scheduleWithFixedDelay({
            // Kare sayacıyla "oyunun kendi altyazısını açın" ipucu da güncellenir (SubtitleOffTip; GitHub #503, #566).
            session?.let { s -> LiveState.update { it.withFrames(s.framesReceived, System.currentTimeMillis()) } }
            if (!demo && IdleStop.due(streaming, offlineSince, System.currentTimeMillis())) stopForIdle()
        }, 2, 2, TimeUnit.SECONDS)
        background.scheduleWithFixedDelay({ writeHealth() }, SessionHealth.INTERVAL_MS, SessionHealth.INTERVAL_MS, TimeUnit.MILLISECONDS)
        background.scheduleWithFixedDelay(
            { ActivityLog.heartbeat(settings.translationStyle.id, playedGame) },
            ActivityRules.HEARTBEAT_INTERVAL_MS,
            ActivityRules.HEARTBEAT_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    // --- Uzun oturum tanısı ---

    /** Bu oturumda sistemin gönderdiği bellek uyarıları (onTrimMemory/onLowMemory). */
    @Volatile private var memoryWarnings = 0

    /**
     * Telefon uygulaması uzun oyunda (40-45 dk) kendiliğinden kapanıyordu, iz kalmıyordu. On dakikada bir (ve bellek
     * uyarısında) bellek, ısı ve süre Crashlytics izine yazılır ve saklanır; süreç ölürse sonraki açılışta kapanış
     * nedeniyle birlikte raporlanır (iPhone ile aynı).
     */
    private fun writeHealth(note: String? = null) {
        if (startedAt <= 0 || destroyed) return
        try {
            val memory = android.app.ActivityManager.MemoryInfo()
            getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(memory)
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                SessionHealth.thermalLevel(getSystemService(PowerManager::class.java).currentThermalStatus) else 0
            val runtime = Runtime.getRuntime()
            val line = SessionHealth.line((System.currentTimeMillis() - startedAt) / 60_000, android.os.Debug.getPss() / 1024,
                memory.availMem / 1_048_576, memoryWarnings, thermal) +
                "; java ${(runtime.totalMemory() - runtime.freeMemory()) / 1_048_576}/${runtime.maxMemory() / 1_048_576} MB" +
                "; yerel ${android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576} MB"
            val text = note?.let { "$it; $line" } ?: line
            Backend.breadcrumb("sağlık: $text")
            settings.lastHealth = text
        } catch (error: RuntimeException) {
            Log.w(TAG, "health", error)
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Ön plan hizmeti için RUNNING_LOW ve üstü: sistemin belleği azalıyor (arka plan uygulamaları kapatılıyor).
        if (level >= TRIM_MEMORY_RUNNING_LOW && level < TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_COMPLETE) {
            memoryWarnings++
            // Hizmet kapanırken zamanlayıcı durmuş olabilir.
            runCatching { background.execute { writeHealth("Android bellek uyarısı ($level)") } }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        memoryWarnings++
        runCatching { background.execute { writeHealth("Android bellek az") } }
    }

    // --- Ekranı çevir ---

    /** Düğmeye basıldı: sıradaki PS5 karesi tam okunsun. */
    private val screenRequested = AtomicBoolean(false)
    private val screenWork = Executors.newSingleThreadExecutor { Thread(it, "CouchSubs screen").apply { isDaemon = true } }
    private val screenExpiry = Executors.newSingleThreadScheduledExecutor { Thread(it, "CouchSubs screen expiry").apply { isDaemon = true } }
    /** Her istek ve kaldırma bir üst numara alır; eski işin sonuçları yok sayılır. */
    private val screenGeneration = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var screenTask: java.util.concurrent.Future<*>? = null
    @Volatile private var screenReader: SubtitleReader? = null

    /**
     * Çeviri sürerken basmak onu durdurur. Sonuçlar ekrandayken basınca kare yine okunur: ekran değiştiyse (telefonda
     * başka sohbet) yenisi çevrilir, değişmediyse sonuçlar kalkar (Mac/iPhone ve Windows ile aynı).
     */
    private fun toggleScreen() {
        if (!isAccessAllowed()) {
            stopForInactiveAccess()
            return
        }
        val server = server ?: return
        val state = LiveState.status.value.screenState
        if (state == LiveStatus.ScreenState.WORKING) {
            hideScreen()
            return
        }
        if (!streaming) {
            server.sendSubtitle(getString(R.string.screen_no_picture), 4000)
            return
        }
        val shown = state == LiveStatus.ScreenState.SHOWN
        // Düğmeye basıldı: süren telefon izlemesi bırakılır; yeni çeviri telefonu yeniden izlemeye başlar.
        screenFollow = null
        screenRefreshRequested.set(false)
        screenRecheck = shown
        // Yeni kuşak: önceki sonuçların süresi dolup yeni okumayı kesmez.
        screenGeneration.incrementAndGet()
        LiveState.update { it.copy(screenState = LiveStatus.ScreenState.WORKING) }
        server.sendStyle(settings.style)
        if (!shown) server.sendSubtitle(getString(R.string.screen_translating), 2500)
        screenRequested.set(true)
    }

    /** Sonuçlar ekrandayken basıldı: okunan kare öncekiyle aynıysa sonuçlar kalkar. */
    @Volatile private var screenRecheck = false
    /** Ekrandaki sonuçların okunduğu karenin yazı izi ([ScreenTranslation.fingerprint]). */
    @Volatile private var screenFingerprint = ""
    /** Ekrandaki son sonuçlar ve kalkacakları an (ms): telefon kartı izlenirken süre bunlarla uzatılır. */
    @Volatile private var screenShown: List<ScreenTranslation.Item> = emptyList()
    @Volatile private var screenShownUntil = 0L
    /** Telefon kartı ekrandayken sohbeti izleyen yoklama ([ScreenPhoneFollow]); kart yoksa null. */
    @Volatile private var screenFollow: ScreenPhoneFollow? = null
    @Volatile private var lastFollowCheck = 0L
    private val followBusy = AtomicBoolean(false)
    /** İzleme telefonun değişip durulduğunu gördü: sıradaki kare sessizce yeniden çevrilsin. */
    private val screenRefreshRequested = AtomicBoolean(false)
    /** "Ekranı çevir" çevirilerinin hafızası (telefon mesajları sohbet başlığıyla); dil ya da motor değişince yenilenir. */
    @Volatile private var screenMemory = PhoneChatMemory()
    @Volatile private var screenMemoryKey = ""

    /** Sonuçlar gönderildi: kalkacakları an ve süre dolunca (bu kuşakta uzatılmadıysa) kaldırılmaları. */
    private fun scheduleScreenExpiry(items: List<ScreenTranslation.Item>, milliseconds: Int, generation: Int) {
        screenShown = items
        screenShownUntil = System.currentTimeMillis() + milliseconds
        screenExpiry.schedule({
            if (screenGeneration.get() == generation && System.currentTimeMillis() >= screenShownUntil - 100) hideScreen()
        }, milliseconds.toLong(), TimeUnit.MILLISECONDS)
    }

    /**
     * Telefon kartı ekrandayken her [ScreenPhoneFollow.INTERVAL_MS]'de bir telefon yoklanır (Mac/iPhone ve Windows ile
     * aynı): sohbet değişip durulunca ekran sessizce yeniden çevrilir (hafızadaki mesajlar hemen gelir), telefon aynıyken kartın süresi
     * uzar, telefon kapanınca kart kalkar. Önceden kart tek karenin çevirisiydi: başka sohbete geçince eskisi kalıyor,
     * süresi dolunca kayboluyordu.
     */
    private fun followTick(frame: com.couchsubs.mobile.remoteplay.VideoFrame, now: Long) {
        val follow = screenFollow ?: return
        if (now - lastFollowCheck < ScreenPhoneFollow.INTERVAL_MS) return
        if (LiveState.status.value.screenState != LiveStatus.ScreenState.SHOWN || screenRequested.get()) return
        if (!followBusy.compareAndSet(false, true)) return
        lastFollowCheck = now
        val pixels = SubtitleReader.copyRegion(frame, CropRegion(0.0, 1.0, 0.0, 1.0))
        if (pixels == null) {
            followBusy.set(false)
            return
        }
        val generation = screenGeneration.get()
        try {
            screenWork.execute {
                try {
                    val look = ScreenPhoneFollow.look(CopiedPhoneImage(pixels.width, pixels.height, pixels))
                    if (screenFollow === follow && screenGeneration.get() == generation) {
                        when (follow.step(look?.first, look?.second)) {
                            ScreenPhoneFollow.Step.WAIT -> Unit
                            ScreenPhoneFollow.Step.KEEP -> keepScreen(generation)
                            ScreenPhoneFollow.Step.REFRESH -> screenRefreshRequested.set(true)
                            ScreenPhoneFollow.Step.STOP -> hideScreen()
                        }
                    }
                } catch (error: Exception) {
                    Log.w(TAG, "screen follow", error)
                } finally {
                    followBusy.set(false)
                }
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            followBusy.set(false)
        }
    }

    /** Telefon kartı izlenirken telefon aynı: sonuçlar süresi dolmak üzereyse yeniden gönderilip uzatılır. */
    private fun keepScreen(generation: Int) {
        val items = screenShown
        if (items.isEmpty() || screenShownUntil - System.currentTimeMillis() >= 5000) return
        val milliseconds = ScreenTranslation.displayMilliseconds(items)
        server?.sendScreen(items, milliseconds)
        scheduleScreenExpiry(items, milliseconds, generation)
    }

    /** Ekran bu kareyle çevrildi: karede telefon varsa kart ekrandayken telefon izlenir ([followTick]). */
    private fun followPhone(pixels: com.couchsubs.mobile.ocr.RegionPixels, generation: Int) {
        if (screenGeneration.get() != generation) return
        val look = ScreenPhoneFollow.look(CopiedPhoneImage(pixels.width, pixels.height, pixels))
        if (look == null) {
            screenFollow = null
            return
        }
        val follow = screenFollow ?: ScreenPhoneFollow()
        follow.settled(look.first, look.second)
        screenFollow = follow
    }

    /** Çeviriyi durdurur, sonuçları telefondan ve TV'den kaldırır. */
    private fun hideScreen() {
        screenGeneration.incrementAndGet()
        screenRequested.set(false)
        screenRefreshRequested.set(false)
        screenFollow = null
        screenShown = emptyList()
        screenShownUntil = 0L
        screenRecheck = false
        screenFingerprint = ""
        screenTask?.cancel(true)
        screenTask = null
        server?.clearScreen()
        server?.clear()
        LiveState.update { it.copy(screen = emptyList(), screenState = LiveStatus.ScreenState.IDLE) }
    }

    /**
     * Sıradaki kare geldi: bütün kare kopyalanır, okuma ve çeviri kendi iş parçacığında sürer. [refresh]: telefon
     * izlemesinin yenilemesi (düğmeye basılmadı): "çevriliyor" yazısı çıkmaz, aynı sonuçlar yeniden gönderilmez, hata
     * olursa eski kart kalır.
     */
    private fun startScreen(frame: com.couchsubs.mobile.remoteplay.VideoFrame, refresh: Boolean = false) {
        if (!isAccessAllowed()) {
            stopForInactiveAccess()
            return
        }
        val pixels = SubtitleReader.copyRegion(frame, CropRegion(0.0, 1.0, 0.0, 1.0))
        val generation = screenGeneration.get()
        if (pixels == null) {
            if (!refresh) failScreen(generation, getString(R.string.screen_no_picture))
            return
        }
        val free = freeTranslator
        val server = server
        if (free == null || server == null) {
            if (!refresh) failScreen(generation, getString(R.string.error_translation))
            return
        }
        val memoryKey = com.couchsubs.mobile.translation.ScreenMemoryKey.of(
            settings.target.toString(), settings.engine.toString(), styleInForce(), settings.localAiServer?.engineId)
        if (memoryKey != screenMemoryKey) {
            screenMemoryKey = memoryKey
            screenMemory = PhoneChatMemory()
        }
        val memory = screenMemory
        screenTask = screenWork.submit(Runnable {
            try {
                val reader = screenReader ?: SubtitleReader().also { screenReader = it }
                val read = reader.read(pixels)
                // Altyazı zaten kendi yerinde çevriliyor: ekran çevirisinde ikinci kez çizilmez (bkz. SubtitleEcho).
                val echo = com.couchsubs.mobile.core.SubtitleEcho.shared
                val reading = echo.filter(read, geometry = echo.hasRecent)
                val fingerprint = ScreenTranslation.fingerprint(reading)
                if (screenRecheck && !refresh) {
                    if (screenGeneration.get() != generation) return@Runnable
                    if (ScreenTranslation.isSameScreen(fingerprint, screenFingerprint)) {
                        hideScreen()
                        return@Runnable
                    }
                    server.sendSubtitle(getString(R.string.screen_translating), 2500)
                }
                val wasShown = screenRecheck && !refresh
                if (!refresh) screenRecheck = false
                screenFingerprint = fingerprint
                // Yapay zekâda ekranın bütün yazıları tek istekte gider (bkz. AiTranslator.translateAll).
                val translator = styledTranslator { free.separate() }
                // Yazıların içindeki kumanda simgeleri okunan kareden kesilir (ButtonIcons). Çeviriler özgün yazının
                // stilinde kendi yerlerine çizilir; GTA 6 telefonunun yazıları yanında mesaj kartında (ScreenPhoneCard).
                val phone = com.couchsubs.mobile.core.ScreenPhoneCard.phone(
                    CopiedPhoneImage(pixels.width, pixels.height, pixels))
                val items = ScreenTranslation.translate(reading, translator, { screenGeneration.get() != generation }, pixels.gray,
                    pixels.color, phone, memory) { shown ->
                    if (screenGeneration.get() != generation) return@translate
                    // İzlemenin yenilemesinde aynı çeviriler yeniden gönderilmez (TV'de kart yeniden çizilmesin).
                    if (refresh && shown == screenShown) return@translate
                    val milliseconds = ScreenTranslation.displayMilliseconds(shown)
                    server.sendScreen(shown, milliseconds)
                    scheduleScreenExpiry(shown, milliseconds, generation)
                }
                if (screenGeneration.get() != generation) return@Runnable
                if (!refresh) server.clear()
                if (items.isEmpty()) {
                    // Yeni karede yazı yok: önceki ekranın sonuçları da kalkar.
                    if (wasShown || refresh) hideScreen()
                    LiveState.update { it.copy(screenState = LiveStatus.ScreenState.IDLE) }
                    if (!refresh) server.sendSubtitle(getString(R.string.screen_none), 2500)
                } else {
                    followPhone(pixels, generation)
                }
            } catch (error: InterruptedException) {
                return@Runnable
            } catch (error: Exception) {
                Log.w(TAG, "screen", error)
                if (error !is com.couchsubs.mobile.translation.GateException) ActivityLog.error(error)
                // İzlemenin yenilemesi başarısızsa eski kart kalır; aynı görüntü yeniden denenmez.
                if (refresh) followPhone(pixels, generation)
                else failScreen(generation, getString(R.string.screen_failed, gateMessage(error) ?: getString(R.string.error_translation)))
            }
        })
    }

    /** The line the user reads when our server refused the translation (see GateException); null for any other error. */
    private fun gateMessage(error: Throwable): String? = (error as? com.couchsubs.mobile.translation.GateException)?.let {
        when (it.error) {
            com.couchsubs.mobile.translation.GateError.ACCESS_ENDED -> getString(R.string.account_access_ended)
            com.couchsubs.mobile.translation.GateError.CAP_REACHED -> getString(R.string.account_cap_reached)
            com.couchsubs.mobile.translation.GateError.MAINTENANCE -> it.serverMessage ?: getString(R.string.account_maintenance)
            com.couchsubs.mobile.translation.GateError.ACCOUNT_PROBLEM -> getString(R.string.account_problem)
        }
    }

    private fun failScreen(generation: Int, message: String) {
        if (screenGeneration.get() != generation) return
        com.couchsubs.mobile.reporting.ProblemReporter.error("translation.screen", message)
        LiveState.update { it.copy(screenState = LiveStatus.ScreenState.IDLE) }
        server?.clear()
        server?.sendSubtitle(message, 6000)
    }

    @Volatile private var lastOcrErrorLogAt = 0L

    private fun read(pixels: RegionPixels, area: CropRegion, capturedAt: Long) {
        try {
            if (!isAccessAllowed()) {
                stopForInactiveAccess()
                return
            }
            // Bölge değişmediyse (aynı altyazı duruyor) yeniden okunmaz; son okuma hattı yine besler (kararlılık ve
            // silme saate bağlıdır, Windows'taki ReadScheduler gibi). Aynı okuma en çok 20 kare (hızlı okumada 2) kullanılır.
            val current = pipeline ?: return
            // Bekleme ayarları çeviri sürerken de değişebilir (Ayarlar'daki kaydırıcılar); her karede güncel değer uygulanır.
            current.applyWaits(settings.misreadWaitMs, settings.partialWaitMs)
            current.playerCharacter = if (playsGta6) settings.playerCharacter else "auto"
            val maxReuse = if (settings.fastSubtitleDetection) FAST_MAX_REUSE else DEFAULT_MAX_REUSE
            var reused = pixels.signature == lastSignature && reusedReads < maxReuse
            // "Altyazı zeminini izle" (GTA 6): yalnız koyu lacivert zeminin üstündeki satırlar hatta girer. Aynı okuma yeniden
            // kullanılırken zemin yeniden sınanır; zemin yeni bir satırın altına geldiyse kare yeniden okunur.
            val watchPanel = settings.watchSubtitleBackground
            if (!watchPanel) panelWatch.reset()
            val onPanel: (com.couchsubs.mobile.core.Reading) -> com.couchsubs.mobile.core.Reading =
                { com.couchsubs.mobile.core.SubtitleBackground.filter(it, pixels.width, pixels.height, pixels.color) }
            val step = if (reused && watchPanel) panelWatch.reuse(lastReading, onPanel) else null
            if (reused && watchPanel && step == null) reused = false
            reusedReads = if (reused) reusedReads + 1 else 0
            val started = com.couchsubs.mobile.core.monotonicClock()
            if (!reused) readStartedAt = started
            val result = if (reused) lastReading else reader?.read(pixels) ?: return
            val ocrMs = if (reused) lastOcrMs else (com.couchsubs.mobile.core.monotonicClock() - started).toInt()
            lastSignature = pixels.signature
            lastReading = result
            lastOcrMs = ocrMs
            val visible = if (!watchPanel) result else step?.visible ?: panelWatch.read(result, onPanel)
            // Zemin kalktıysa bu boşluk bir OCR kaçağı değildir: bölge izi verilmez, satır hemen silinir.
            current.process(visible, area.box,
                if (step?.panelLeft == true) null else com.couchsubs.mobile.core.RegionSignature.of(pixels.nv21, pixels.width, pixels.height),
                capturedAt, ocrMs)
        } catch (error: java.util.concurrent.TimeoutException) {
            // Okuma süresinde bitmedi: takılan tanıyıcı bırakılır, sonraki kare yenisiyle okunur (yoksa yeni okuma da
            // aynı tanıyıcının arkasında beklerdi; #679).
            Log.w(TAG, "OCR: okuma süresinde bitmedi; okuyucu yeniden kuruldu", error)
            val stuck = reader
            if (stuck != null && pipeline != null) {
                reader = SubtitleReader()
                runCatching { stuck.close() }
            }
        } catch (error: Exception) {
            Log.w(TAG, "OCR", error)
            val now = System.currentTimeMillis()
            if (now - lastOcrErrorLogAt >= 30_000L) {
                lastOcrErrorLogAt = now
                ActivityLog.error(error)
            }
        } finally {
            readStartedAt = 0L
            reading.set(false)
        }
    }

    /**
     * The Arabic style in force right now: the chosen one, or clean while the running game is not a GTA. Everything that
     * depends on the style (cache, prompt, glossary, corrections, pack) is chosen from this one answer.
     */
    private fun styleInForce(): com.couchsubs.mobile.translation.TranslationStyle =
        com.couchsubs.mobile.translation.TranslationStyle.effective(settings.translationStyle, playedGame)

    /** The output must be cleaned of crude words: clean style chosen, or a game where street Arabic is not allowed. */
    private fun mustBeClean(): Boolean =
        com.couchsubs.mobile.translation.TranslationStyle.mustBeClean(settings.translationStyle, playedGame)

    /** Prompt, glossary and corrections of one style, read from the secure-data folder once per session. */
    private val styleDataByStyle = java.util.concurrent.ConcurrentHashMap<com.couchsubs.mobile.translation.TranslationStyle,
        com.couchsubs.mobile.translation.ArabicStyleData>()

    private fun styleData(style: com.couchsubs.mobile.translation.TranslationStyle) =
        styleDataByStyle.getOrPut(style) { com.couchsubs.mobile.translation.ArabicStyleAssets.load(this, style) }

    @Volatile private var lastStyleInForce = com.couchsubs.mobile.translation.TranslationStyle.DEFAULT
    @Volatile private var styleSwitchListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    /**
     * Arabic: a chain (pack, corrections, engine) built for the style in force, built again whenever that style changes, inside
     * a filter that cleans every result while clean Arabic is required. Other languages: the plain chain.
     * [free]: the free engine, asked again for every chain that is built.
     */
    private fun styledTranslator(free: () -> TextTranslator): TextTranslator =
        if (settings.translationLanguage == "ar")
            com.couchsubs.mobile.translation.CleanArabicTranslator(
                com.couchsubs.mobile.translation.StyleSwitchingTranslator(::styleInForce) { style -> engineTranslator(free(), style) },
            ) { mustBeClean() }
        else engineTranslator(free(), com.couchsubs.mobile.translation.TranslationStyle.DEFAULT)

    private fun styleMayHaveChanged() {
        try {
            background.execute { onStyleSwitched() }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The service is closing; nothing is left to clean.
        }
    }

    /**
     * The style in force changed during a session (the user switched, or the game is not a GTA). Chains rebuild themselves at
     * their next call; this drops everything the old style already produced and is still held in memory: the line on screen,
     * the queue, the stabilizer's last rows, the extra areas' translations, the phone-chat memory and the phone screen's lists.
     * Results still in flight carry the old session number and are discarded.
     */
    private fun onStyleSwitched() {
        val now = styleInForce()
        if (destroyed || now == lastStyleInForce) return
        lastStyleInForce = now
        pipeline?.reset()
        regionWatcher?.reset()
        resetGamePhone()
        resetScreenText()
        screenMemory = PhoneChatMemory()
        screenMemoryKey = ""
        hideScreen()
        server?.clear()
        server?.clearRegions()
        LiveState.update { it.withoutShownLines() }
    }

    private fun resolveEngine(): com.couchsubs.mobile.translation.EngineResolution.ResolvedEngine =
        com.couchsubs.mobile.translation.EngineResolution.resolve(
            chosen = settings.engine,
            target = settings.translationLanguage,
            serverAvailable = com.couchsubs.mobile.translation.TargamgiGate.isAvailable(),
            hasKey = { choice -> !settings.apiKey(choice).isNullOrBlank() },
            hasLocalServer = settings.localAiServer != null,
        )

    private fun onDeviceNoticeFor(reason: String?): String? = when {
        reason == null -> null
        reason == "free_engine_selected" -> getString(R.string.fallback_notice_free_engine)
        reason.startsWith("missing_api_key:") -> getString(R.string.fallback_notice_missing_key)
        reason == "missing_local_server" -> getString(R.string.fallback_notice_missing_local)
        else -> getString(R.string.fallback_notice_temporary)
    }

    private fun attachOnlineCallbacks(
        translator: com.couchsubs.mobile.translation.SentenceTranslator<*>,
        engineId: String,
        isServer: Boolean,
    ) {
        activeOnlineTranslators.add(translator)
        translator.onFallback = { reason, state ->
            val realFailure = com.couchsubs.mobile.translation.FallbackPolicy.shouldLog(reason, state)
            if (!demo && realFailure && fallbackTracker.onFallback(engineId, reason)) {
                Log.w(TAG, "translation fallback: engine=$engineId reason=$reason state=${state?.name ?: "none"}")
                ActivityLog.translationFallback(reason, engineId, state?.name)
            }
            if (!demo && com.couchsubs.mobile.translation.FallbackPolicy.shouldShowNotice(reason, state)) {
                val notice = if (!isServer && (state == com.couchsubs.mobile.translation.OnlineKeyState.INVALID ||
                        state == com.couchsubs.mobile.translation.OnlineKeyState.QUOTA_EXCEEDED ||
                        state == com.couchsubs.mobile.translation.OnlineKeyState.MODEL_REJECTED)) {
                    getString(R.string.fallback_notice_byok_key)
                } else {
                    getString(R.string.fallback_notice_temporary)
                }
                LiveState.update { it.copy(fallbackNotice = notice) }
            }
        }
        translator.onFailureChanged = { state ->
            if (state == null) {
                fallbackTracker.onRecovered()
                LiveState.update { it.copy(fallbackNotice = sessionFallbackNotice) }
            }
        }
    }

    private fun reportPackSkipState(library: GamePackLibrary?) {
        if (demo || library == null) {
            LiveState.update { it.copy(packSkipNotice = null, packSkipSuggestedGame = null) }
            return
        }
        val skip = library.skipStatus(settings.packsEnabled)
        if (skip.reason == null) {
            LiveState.update { it.copy(packSkipNotice = null, packSkipSuggestedGame = null) }
            return
        }
        if (packSkipTracker.shouldLog(skip.reason, playedGame)) {
            val msg = "pack skipped: reason=${skip.reason} game=${playedGame ?: "none"} loaded=${skip.loadedPacks}"
            Log.w(TAG, msg)
            Backend.breadcrumb(msg)
            ActivityLog.packSkipped(skip.reason, playedGame, skip.loadedPacks)
        }
        val selected = playedGame
        val packTitle = skip.firstPackTitle
        if (skip.reason == "game_mismatch" && selected != null && packTitle != null) {
            val packLabel = com.couchsubs.mobile.ui.gameLabel(this, packTitle)
            val selectedLabel = com.couchsubs.mobile.ui.gameLabel(this, selected)
            LiveState.update {
                it.copy(
                    packSkipNotice = getString(R.string.pack_skip_game_mismatch, packLabel, selectedLabel),
                    packSkipSuggestedGame = packTitle,
                )
            }
        } else {
            LiveState.update { it.copy(packSkipNotice = null, packSkipSuggestedGame = null) }
        }
    }

    /** Seçili motor; deneme modunda motor çeviremezse örnek satırların hazır çevirisi ([DemoTranslator]). */
    private fun engineTranslator(free: TextTranslator, style: com.couchsubs.mobile.translation.TranslationStyle): TextTranslator =
        run {
            val target = settings.translationLanguage
            if (isPlayDemo()) return@run DemoTranslator(null, language = target)
            val data = styleData(style)
            val resolved = resolveEngine()
            val effective = resolved.effective
            val fallback = if (target == "ar") {
                if (effective == EngineChoice.SERVER) free
                else settings.apiKey(EngineChoice.DEEPL)?.takeIf { it.isNotBlank() }?.let {
                    DeepLTranslator(it, free, cache = cache(DeepLTranslator.ENGINE_ID), target = "ar")
                        .also { translator -> attachOnlineCallbacks(translator, "deepl", isServer = false) }
                } ?: free
            } else if (target == "tr") free else object : TextTranslator {
                override val translationLanguage: String get() = target
                override fun translate(text: String): String = throw java.io.IOException("Select an online AI engine for $target")
            }
            val engine = onlineTranslator(effective, fallback, style, data) ?: fallback
            val wrapped = if (target == "ar") com.couchsubs.mobile.translation.PackFirstTranslator(engine) { text ->
                // [data] and [style] belong to THIS chain: the corrections can only be the ones of its own style.
                val allowStreet = com.couchsubs.mobile.translation.TranslationStyle.allowsStreet(playedGame)
                val fromCorrections = if (allowStreet || style == com.couchsubs.mobile.translation.TranslationStyle.CLEAN) {
                    data.corrections[com.couchsubs.mobile.core.PackKey.canon(text)]?.let { com.couchsubs.mobile.core.PackMatch(it) }
                } else null
                val rawMatch = fromCorrections ?: if (settings.packsEnabled) packs?.let { PackLookup.match(it, text) } else null
                rawMatch?.let { match ->
                    if (!allowStreet) match.copy(text = com.couchsubs.mobile.translation.ArabicProfanityFilter.clean(match.text))
                    else match
                }
            } else if (demo && target == "tr") DemoTranslator(engine) else engine
            com.couchsubs.mobile.translation.AccessGatedTranslator(wrapped, ::isAccessAllowed) { stopForInactiveAccess() }
        }

    private fun onlineTranslator(
        engine: EngineChoice,
        free: TextTranslator,
        style: com.couchsubs.mobile.translation.TranslationStyle,
        data: com.couchsubs.mobile.translation.ArabicStyleData,
    ): TextTranslator? {
        if (engine == EngineChoice.SERVER) {
            val model = com.couchsubs.mobile.translation.TargamgiProxy.MODEL
            val account = com.couchsubs.mobile.account.SubTvAccount
            // 1.0.48 SubTV: the same translator, prompt, pack and corrections; only the address and the headers change
            // (the account's token and device id instead of the build-time app token).
            return AiTranslator(
                AiProvider.GEMINI, "", model, free,
                cache = styledCache(AiTranslator.proxyEngineId(model), style),
                playedGame = { PlayedGame.sense.current?.name },
                instruction = { settings.aiInstruction },
                target = settings.translationLanguage,
                slang = data.glossary,
                proxyUrl = com.couchsubs.mobile.translation.TargamgiGate.BASE_URL,
                arabicPrompt = data.prompt,
                corrections = data.corrections,
                gate = com.couchsubs.mobile.translation.TargamgiGate.Session(
                    deviceId = account.deviceId(),
                    token = account::accessTokenBlocking,
                    refresh = account::refreshTokenBlocking,
                    onRefusal = account::onGateError,
                    hardwareId = account.hardwareId(),
                ),
            ).also { attachOnlineCallbacks(it, "server", isServer = true) }
        }
        if (engine == EngineChoice.LOCAL) {
            // Yerel model: anahtar isteğe bağlıdır; adres ya da model geçersizse ücretsiz çeviri kullanılır.
            val server = settings.localAiServer ?: return null
            val model = AiModel(server.model, server.model)
            return AiTranslator(AiProvider.LOCAL, settings.apiKey(engine).orEmpty(), model, free, cache = styledCache(server.engineId, style),
                playedGame = { PlayedGame.sense.current?.name }, instruction = { settings.aiInstruction }, server = server,
                target = settings.translationLanguage, slang = data.glossary, arabicPrompt = data.prompt, corrections = data.corrections)
                .also { attachOnlineCallbacks(it, "local", isServer = false) }
        }
        val key = settings.apiKey(engine)?.takeIf { it.isNotBlank() } ?: return null
        return when (engine) {
            EngineChoice.FREE, EngineChoice.SERVER -> null
            EngineChoice.DEEPL -> if (settings.translationLanguage == "ar") free else if (settings.translationLanguage == "tr")
                DeepLTranslator(key, free, cache = cache(DeepLTranslator.ENGINE_ID), glossary = glossaryInUse,
                    playedGame = { packs?.scopeTitle }, target = "tr")
                    .also { attachOnlineCallbacks(it, "deepl", isServer = false) } else null
            else -> {
                val provider = when (engine) {
                    EngineChoice.GEMINI -> AiProvider.GEMINI
                    EngineChoice.OPENAI -> AiProvider.OPENAI
                    else -> AiProvider.CLAUDE
                }
                // Seçilen model (Ayarlar); dakikalık hakkı da modelin kendi sınırıdır (RequestBudget.shared).
                val model = AiModel.selected(aiModels()[provider.id].orEmpty(), settings.aiModel(provider)) ?: return null
                AiTranslator(provider, key, model, free, cache = styledCache(AiTranslator.engineId(provider, model), style),
                    // Kararlı oyun (GameSense.current), son eşleşen paket değil: tek satır adı başka oyuna geçirmez (#27).
                    playedGame = { PlayedGame.sense.current?.name }, instruction = { settings.aiInstruction },
                    target = settings.translationLanguage, slang = data.glossary, arabicPrompt = data.prompt, corrections = data.corrections)
                    .also { attachOnlineCallbacks(it, provider.id, isServer = false) }
            }
        }
    }

    private fun aiModels(): Map<String, List<AiModel>> = AiModel.load(this)

    /** Motorun kalıcı önbelleği: files/Translations/v1-<motor>-en-tr.jsonl (iPhone'daki Translations klasörüyle aynı biçim). */
    private fun cache(engine: String) = TranslationCache.shared(File(filesDir, "Translations"), engine, target = settings.translationLanguage)

    /**
     * Cache of an AI engine that writes in the given Arabic style: clean style has its own cache file, so a line cached in
     * street style never comes back in clean style. The free engine (raw output, cleaned afterwards by the filter around the
     * whole chain) and DeepL (one wording whatever the style) keep [cache].
     */
    private fun styledCache(engine: String, style: com.couchsubs.mobile.translation.TranslationStyle) =
        com.couchsubs.mobile.translation.TranslationStyle.cache(File(filesDir, "Translations"), engine, settings.translationLanguage, style)

    @Volatile private var glossaryInUse = Glossary.Empty

    /** Xbox hatasının ekrandaki anlatımı. */
    private fun describeXbox(kind: XboxError): String = getString(when (kind) {
        XboxError.SIGN_IN_REQUIRED, XboxError.CODE_EXPIRED, XboxError.SIGN_IN_DECLINED -> R.string.xbox_error_sign_in
        XboxError.NO_XBOX_ACCOUNT -> R.string.xbox_error_no_account
        XboxError.CONSOLE_UNAVAILABLE -> R.string.xbox_error_console
        XboxError.BUSY -> R.string.xbox_error_busy
        XboxError.TIMEOUT -> R.string.xbox_error_timeout
        XboxError.NETWORK -> R.string.xbox_error_network
        XboxError.SERVICE -> R.string.xbox_error_service
        XboxError.NO_PICTURE -> R.string.xbox_error_no_picture
        XboxError.NO_FIRST_FRAME -> R.string.xbox_error_no_first_frame
    })

    private fun describe(state: SessionState): String =
        // Xbox oturumu nedeni kullanıcının dilinde verir.
        if (state is SessionState.Disconnected && state.kind == DisconnectKind.OTHER && settings.xbox && state.detail != null) state.detail
        else describePs(state)

    private fun describePs(state: SessionState): String = when (state) {
        SessionState.Connecting -> getString(R.string.phase_connecting)
        SessionState.Streaming -> getString(R.string.phase_streaming)
        is SessionState.Disconnected -> when (state.kind) {
            DisconnectKind.IN_USE -> getString(R.string.phase_in_use)
            DisconnectKind.NOT_FOUND -> if (WifiHint.useNoWifiStatus(state.kind, ConsoleDiscovery.localIPv4() != null)) {
                getString(R.string.phase_not_on_wifi)
            } else {
                state.detail?.let { getString(R.string.phase_not_found_host, it) } ?: getString(R.string.phase_not_found)
            }
            DisconnectKind.NETWORK -> getString(R.string.phase_network)
            DisconnectKind.REGISTRATION_INVALID -> getString(R.string.phase_registration_invalid)
            // Eskiden "Bağlantı koptu, yeniden bağlanılıyor…" görünüyordu, neden anlaşılmıyordu (GitHub #33, #202).
            // 0x80108b12: PS5'te Uzaktan Oynatma kapalı (GitHub #9); genel "başka Remote Play açık olabilir" metni yanıltıyordu.
            DisconnectKind.REJECTED -> when (state.detail) {
                DisconnectKind.REMOTE_PLAY_DISABLED -> getString(R.string.phase_remote_play_disabled, state.detail)
                null -> getString(R.string.phase_rejected)
                else -> getString(R.string.phase_rejected_code, state.detail)
            }
            DisconnectKind.NO_PICTURE -> getString(R.string.phase_no_picture)
            // Eskiden İngilizce "Remote Play on Console has crashed" ile sonsuza kadar yeniden bağlanılıyordu (GitHub #519).
            DisconnectKind.CONSOLE_RP_CRASHED -> getString(R.string.phase_console_rp_crashed)
            // PS5 akışı kendisi kapattı (ör. oyun sırasında PS5'te kullanıcı değişti): eskiden "kabloyla bağla" deniyordu.
            DisconnectKind.CONSOLE_CLOSED -> getString(R.string.phase_console_closed)
            DisconnectKind.CONSOLE_ASLEEP -> getString(R.string.phase_asleep)
            DisconnectKind.LOGIN_PASSCODE -> getString(R.string.phase_passcode)
            DisconnectKind.LOGIN_PASSCODE_INCORRECT -> getString(R.string.phase_passcode_incorrect)
            DisconnectKind.REFUSED -> getString(R.string.phase_refused)
            else -> getString(R.string.phase_reconnecting)
        }
    }

    private fun acquireLocks() {
        // Ekran kapalıyken de Wi-Fi uyumasın ve işlemci kareleri işlemeye devam etsin.
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CouchSubs:translate").apply { acquire() }
        wifiLocks = wifiLockModes(Build.VERSION.SDK_INT).mapNotNull { mode ->
            try {
                (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(mode, "CouchSubs:$mode").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Wi-Fi kilidi alınamadı ($mode)", error)
                null
            }
        }
    }

    private val packsUsed = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var startedAt = 0L
    @Volatile private var translationLoggedStarted = false

    /** Ana ekrandaki "Çeviri · DeepL" karosu ve satırlardaki motor hapı için. */
    private fun engineLabel(choice: EngineChoice = resolveEngine().effective): String = when (choice) {
        EngineChoice.SERVER -> getString(R.string.engine_server)
        EngineChoice.FREE -> getString(R.string.engine_free_short)
        EngineChoice.DEEPL -> "DeepL"
        EngineChoice.GEMINI -> "Gemini"
        EngineChoice.OPENAI -> "OpenAI"
        EngineChoice.CLAUDE -> "Claude"
        EngineChoice.LOCAL -> getString(R.string.engine_local)
    }

    /** Kurulan parçaları kapatır; onDestroy'dan ve hizmet kurulum bitmeden durdurulduysa kurulum iş parçacığından çağrılır. */
    /** Yeni oturum açıldı: "Yeniden bağlan" düğmesinin süresi baştan sayılır. */
    private fun markReconnectStart() {
        val now = System.currentTimeMillis()
        synchronized(reconnectOffer) { reconnectOffer.reset(now) }
        LiveState.update { it.copy(notLiveSince = now, gaveUp = false) }
    }

    private fun registerWifiCallback() {
        if (demo || destroyed) return
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        val hadWifi = runCatching {
            connectivity.allNetworks.any { network ->
                connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrDefault(false)
        val tracker = WifiChangeTracker(hadWifiAtStart = hadWifi, initialIpv4 = com.couchsubs.mobile.ui.phoneLocalNetwork(this)?.address)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (destroyed) return
                if (tracker.onAvailable(network.networkHandle)) {
                    scheduleWifiReconnect()
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (destroyed) return
                val ipv4 = linkProperties.linkAddresses
                    .map { it.address }
                    .filterIsInstance<java.net.Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && ConsoleDiscovery.isPrivate(it.hostAddress.orEmpty()) }
                    ?.hostAddress
                if (tracker.onLinkAddressChanged(ipv4)) {
                    scheduleWifiReconnect()
                }
            }

            override fun onLost(network: Network) {
                tracker.onLost(network.networkHandle)
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        try {
            connectivity.registerNetworkCallback(request, callback)
            synchronized(lifecycle) {
                if (destroyed) {
                    runCatching { connectivity.unregisterNetworkCallback(callback) }
                } else {
                    wifiCallback = callback
                }
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Wi-Fi callback registration failed", error)
        }
    }

    private fun unregisterWifiCallback() {
        val callback = synchronized(lifecycle) {
            val existing = wifiCallback
            wifiCallback = null
            existing
        }
        pendingWifiReconnect?.cancel(false)
        pendingWifiReconnect = null
        if (callback != null) {
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
    }

    private fun scheduleWifiReconnect() {
        synchronized(lifecycle) {
            if (destroyed) return
            pendingWifiReconnect?.cancel(false)
            pendingWifiReconnect = runCatching {
                background.schedule({
                    if (!destroyed) {
                        Log.i(TAG, "Wi-Fi changed or returned: reconnecting session and TV")
                        Backend.breadcrumb("çeviri: Wi-Fi değişti, yeniden bağlanılıyor")
                        reconnect()
                    }
                }, WIFI_RECONNECT_DELAY_MS, TimeUnit.MILLISECONDS)
            }.getOrNull()
        }
    }

    /** [reconnect]: arka plan iş parçacığında. */
    private fun reconnectSession() {
        val factory = sourceFactory ?: return
        val key = synchronized(lifecycle) {
            if (destroyed || session == null) return
            val text = "çeviri: kullanıcı yeniden bağlandı (son durum: ${LiveState.status.value.phase})"
            Log.i(TAG, text)
            Backend.breadcrumb(text)
            session?.dispose()
            val source = factory()
            session = source
            source.start()
            server?.accessKey
        }
        markReconnectStart()
        activeOnlineTranslators.forEach { it.resetPause() }
        pipeline?.reset()
        server?.clear()
        // Only a TV that is not listening is re-opened (new phone address after a Wi-Fi change); a TV that still shows
        // subtitles is left alone, so «إعادة الاتصال» for the PS5 does not reload the TV app mid-game.
        if (key != null && settings.target.showsOnTv && (server?.connectedClients ?: 0) == 0) {
            LiveState.update { it.copy(tvOpenProblem = null) }
            launchTv(key)
        }
    }

    private fun releaseParts() = synchronized(lifecycle) {
        PlayedGame.stop()
        activeOnlineTranslators.clear()
        sessionFallbackNotice = null
        styleListener?.let(settings::removeListener)
        styleListener = null
        targetListener?.let(settings::removeListener)
        targetListener = null
        areasListener?.let(settings::removeListener)
        areasListener = null
        styleSwitchListener?.let(settings::removeListener)
        styleSwitchListener = null
        resetGamePhone()
        regionWatcher?.reset()
        regionWatcher = null
        resetScreenText()
        regionReader?.close()
        regionReader = null
        session?.dispose()
        session = null
        sourceFactory = null
        pipeline?.reset()
        pipeline?.shutdown()
        pipeline = null
        testClear?.cancel(false)
        testClear = null
        liveServer = null
        server?.stop()
        LiveState.update { it.copy(pairing = null) }
        server = null
        reader?.close()
        reader = null
        freeTranslator?.close()
        freeTranslator = null
        pool?.let { linePool -> Thread { linePool.flush() }.start() }
        pool = null
    }

    override fun onDestroy() {
        synchronized(lifecycle) { destroyed = true }
        unregisterWifiCallback()
        Services.onLocalPacksChanged = null
        Services.dubberIfCreated?.stop()
        Services.dubberIfCreated?.server = null
        settings.translating = false
        if (startedAt > 0) settings.lastSessionMs = System.currentTimeMillis() - startedAt
        if (startedAt > 0 && translationLoggedStarted) {
            val seconds = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(0L)
            ActivityLog.translateStop(seconds, LiveState.status.value.shownLines, settings.translationStyle.id, playedGame)
            ActivityLog.flushAsync()
        }
        if (startedAt > 0) Telemetry.event(Telemetry.SESSION_STOP, "seconds" to (System.currentTimeMillis() - startedAt) / 1000,
            "pack_lines" to (pipeline?.packHits ?: 0), "lines" to LiveState.status.value.recent.size)
        releaseParts()
        background.shutdownNow()
        ocr.shutdownNow()
        regionWork.shutdownNow()
        detectorWork.shutdownNow()
        regionPrefetch.shutdownNow()
        screenGeneration.incrementAndGet()
        screenTask?.cancel(true)
        screenWork.shutdownNow()
        screenExpiry.shutdownNow()
        screenReader?.close()
        screenReader = null
        if (current === this) current = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLocks.forEach { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wifiLocks = emptyList()
        LiveState.update { it.copy(running = false, phase = "", streaming = false, framesSince = null, subtitleOffTip = false, tvOpenProblem = null, fallbackNotice = null, packSkipNotice = null, packSkipSuggestedGame = null, current = "", previous = "", regions = emptyList(), screen = emptyList(), screenState = LiveStatus.ScreenState.IDLE) }
        Services.flushReviewReports()
        super.onDestroy()
    }
}

/**
 * Çeviri sürerken tutulan Wi-Fi kilitleri. Android 10+'da yalnız WIFI_MODE_FULL_LOW_LATENCY tutuluyordu; bu kilit yalnız
 * ekran açık ve uygulama ön plandayken etkilidir: telefon kilitlenince hiçbir kilit kalmıyor, Wi-Fi güç tasarrufuna
 * geçiyor, PS5 görüntüsü takılıp bağlantı kopabiliyordu. WifiManager belgesindeki gibi ikisi birlikte tutulur: ekran
 * açıkken düşük gecikme, kapalıyken ya da arka plandayken HIGH_PERF etkilidir. (Android 14 ve sonrası HIGH_PERF'i de düşük
 * gecikme kısıtlarıyla uygulayabilir; orada ekran kapalıyken Wi-Fi'ın uykuya geçmesini uygulama önleyemez, bkz.
 * settings_screen_on_note.)
 */
/**
 * With the console off (rest mode) and translation left on, the service waited for hours holding the CPU and Wi-Fi locks
 * (one phone: 13 hours on 12-05), draining the battery. After [AFTER_MS] with no console stream, translation stops.
 */
internal object IdleStop {
    const val AFTER_MS = 15 * 60_000L
    fun due(streaming: Boolean, offlineSinceMs: Long, nowMs: Long): Boolean = !streaming && nowMs - offlineSinceMs >= AFTER_MS
}

@Suppress("DEPRECATION")
internal fun wifiLockModes(sdk: Int): List<Int> =
    if (sdk >= Build.VERSION_CODES.Q) listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
    else listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)

/**
 * Bu kurulumun kalıcı kimliği (`/hello` yanıtında; Mac ve Windows'taki gibi): ilk istekte rastgele üretilir ve saklanır.
 * TV uygulaması aynı ağdaki iki CouchSubs'tan kendisininkini bununla seçer (GitHub #425).
 */
private fun installationId(context: Context): String {
    val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)
    prefs.getString("id", null)?.takeIf { it.isNotEmpty() }?.let { return it }
    val made = java.util.UUID.randomUUID().toString()
    prefs.edit().putString("id", made).apply()
    return made
}
