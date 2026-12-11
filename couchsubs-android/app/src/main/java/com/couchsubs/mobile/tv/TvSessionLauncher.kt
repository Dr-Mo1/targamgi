// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import com.couchsubs.mobile.settings.AppSettings
import com.couchsubs.mobile.core.SubtitleAccess
import okhttp3.*
import org.json.JSONObject
import org.json.JSONArray
import java.net.InetAddress
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** iPhone/Windows ile aynı oturum teslimi. Android TV yalnız kullanıcı onaylı /pair yolunu kullanır. */
object TvSessionLauncher {
    const val SAMSUNG_APP_ID = "CouchSubsT.CouchSubs"

    /**
     * Samsung'da `actionType` TV'nin uygulama listesinde bildirdiği türe göre seçilir ([samsungActionType]); bilinmiyorsa
     * DEEP_LINK.
     */
    fun launchMessage(brand: TvBrand, server: String, key: String, actionType: String = "DEEP_LINK"): String {
        val params = JSONObject().put("server", server).put("key", key)
        return if (brand == TvBrand.LG) JSONObject().put("type", "request").put("id", "launch_1")
            .put("uri", "ssap://system.launcher/launch").put("payload", JSONObject().put("id", "com.couchsubs.tv").put("params", params)).toString()
        else JSONObject().put("method", "ms.channel.emit").put("params", JSONObject().put("event", "ed.apps.launch").put("to", "host")
            .put("data", JSONObject().put("appId", SAMSUNG_APP_ID).put("action_type", actionType).put("metaTag", params.toString()))).toString()
    }

    /**
     * Samsung TV'de kurulu uygulamaların listesini ister; listede geliştirici modunda kurulan (mağazada olmayan)
     * uygulamalar da bulunur.
     */
    const val SAMSUNG_INSTALLED_APPS_REQUEST = """{"method":"ms.channel.emit","params":{"event":"ed.installedApp.get","to":"host"}}"""

    /** TV'nin kurulu uygulama listesine göre CouchSubs: yoksa [installed] false; varsa TV'nin bildirdiği `app_type`. */
    data class SamsungAppPresence(val installed: Boolean, val appType: Int?)

    /** Kurulu uygulama listesi yanıtında [appId] var mı; yanıt bu değilse null. */
    fun samsungInstalledApp(text: String, appId: String = SAMSUNG_APP_ID): SamsungAppPresence? = try {
        val message = JSONObject(text)
        val apps = message.optJSONObject("data")?.optJSONArray("data")
        if (message.optString("event") != "ed.installedApp.get" || apps == null) null
        else (0 until apps.length()).mapNotNull { apps.optJSONObject(it) }.firstOrNull { it.optString("appId") == appId }
            ?.let { SamsungAppPresence(true, if (it.has("app_type")) it.optInt("app_type") else null) }
            ?: SamsungAppPresence(false, null)
    } catch (_: Exception) { null }

    /**
     * `ed.apps.launch` açılış türü: `app_type` 4 (yerel Tizen uygulaması) NATIVE_LAUNCH, 2 (web uygulaması; CouchSubs .wgt)
     * ve bilinmeyen DEEP_LINK.
     */
    fun samsungActionType(appType: Int?): String = if (appType == 4) "NATIVE_LAUNCH" else "DEEP_LINK"

    /**
     * TV uygulamasının bu Samsung TV'de kurulu olduğu biliniyor mu: bu telefon kurdu ya da sürümünü TV'den okudu
     * ([InstalledTv.version]), ya da uygulama bu TV'den daha önce bağlandı ([seenHost]). Bilinen TV'de açma komutundan
     * önce TV'nin kurulu uygulama listesine bakılmaz: listenin geliştirici moduyla kurulan uygulamayı içerdiği gerçek
     * TV'de doğrulanmadı; içermiyorsa telefon uygulamayı hiç açmıyordu (beta.63).
     */
    fun samsungKnownInstalled(tv: InstalledTv, seenHost: String?): Boolean =
        tv.brand == TvBrand.SAMSUNG && (!tv.version.isNullOrEmpty() || (!seenHost.isNullOrEmpty() && seenHost == tv.host))

    /**
     * Açma kararı (Windows ve Mac/iPhone'daki SamsungAppKnowledge ile aynı). Kurulu olduğu bilinen TV'de liste ne derse
     * desin eski yol (DEEP_LINK); bilinmeyen TV'de listede yoksa gönderilmez (#637), liste yanıtsızsa DEEP_LINK. Dönen
     * değer gönderilecek tür, gönderilmeyecekse null.
     */
    fun samsungAction(knownInstalled: Boolean, presence: SamsungAppPresence?): String? = when {
        knownInstalled -> "DEEP_LINK"
        presence?.installed == false -> null
        else -> samsungActionType(presence?.appType)
    }

    /** Sahadan öğrenmek için yapılan liste sorgusu çalışma boyunca bir kez yapılır. */
    private val samsungProbed = java.util.concurrent.atomic.AtomicBoolean(false)
    fun registerMessage(key: String?): String {
        val payload = JSONObject().put("forcePairing", false).put("pairingType", "PROMPT")
            .put("manifest", JSONObject().put("manifestVersion", 1).put("appVersion", "1.0")
                .put("permissions", JSONArray(listOf("LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "READ_RUNNING_APPS", "READ_INSTALLED_APPS"))))
        if (!key.isNullOrEmpty()) payload.put("client-key", key)
        return JSONObject().put("type", "register").put("id", "register_0").put("payload", payload).toString()
    }
    /** Android TV uygulaması bağlı değilken en çok bu aralıkla yeniden açılır. */
    const val ANDROID_RELAUNCH_MS = 30_000L

    /** Android TV bekçisi bağlantıya bu aralıkla bakar (açmanın kendisi [AndroidTvOpenRule]'un aralığına uyar). */
    const val ANDROID_CHECK_MS = 5_000L

    /**
     * Android TV: ADB açıksa (uygulama bu telefondan kurulduysa) CouchSubs TV telefonun adresiyle açılır. Ne zaman açılacağı
     * [AndroidTvOpenRule]'dadır: bu çeviride bağlanmış uygulama bir daha açılmaz, hiç bağlanmadıysa en çok üç kez, 30 sn
     * arayla; TV'de zaten çalışıyorsa `am start` gönderilmez (Windows, Mac ve iPhone'la aynı). Yalnız adres gider; TV yine
     * ekrandaki kodun onayıyla (/pair) eşleşir. Eskiden telefon Android TV'ye hiç dokunmuyor, TV uygulaması telefonu ağ
     * taramasıyla bulamazsa "Ağda CouchSubs aranıyor…"da kalıyordu. ADB kapalıysa sessizce vazgeçilir; tarama yolu sürer.
     *
     * @param open (adres, ADB portu, başlatma parametreleri) → `am start` çıktısı ya da AndroidTvInstaller.ALREADY_RUNNING;
     *   testlerde sahtesi verilir.
     * @param sleep en çok verilen süre bekler; "Otomatik açmayı dene" istendiyse true döner (sayaç sıfırlanır).
     */
    internal fun keepAndroidTvOpen(
        tv: InstalledTv, server: String, active: () -> Boolean, connected: () -> Boolean,
        open: (String, Int, String?) -> String, log: (String) -> Unit = {},
        sleep: (Long) -> Boolean = { TvOpenRetry.waitOrRetry(it) },
        onOpenResult: (TvOpenProblem?) -> Unit = {}, now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
        rule: AndroidTvOpenRule = AndroidTvOpenRule(),
    ) = keepAndroidTvOpen(tv, { server }, active, connected, open, log, sleep, onOpenResult, now, rule)

    internal fun keepAndroidTvOpen(
        tv: InstalledTv, server: () -> String?, active: () -> Boolean, connected: () -> Boolean,
        open: (String, Int, String?) -> String, log: (String) -> Unit = {},
        sleep: (Long) -> Boolean = { TvOpenRetry.waitOrRetry(it) },
        onOpenResult: (TvOpenProblem?) -> Unit = {}, now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
        rule: AndroidTvOpenRule = AndroidTvOpenRule(),
    ) {
        val adbPort = tv.port.takeIf { it > 0 } ?: com.couchsubs.mobile.tv.android.AdbConnection.DEFAULT_PORT
        var last: String? = null
        while (active()) {
            if (rule.shouldTry(connected(), now())) {
                val currentServer = server()
                if (currentServer == null) {
                    onOpenResult(TvOpenProblem.DEBUG_OFF)
                } else {
                    val params = com.couchsubs.mobile.tv.android.AndroidTvInstaller.launchParams(currentServer)
                    val result = try {
                        val output = open(tv.host, adbPort, params)
                        // Uygulama TV'de çalışırken bulunduysa `am start` gönderilmedi: açılış sayılmaz.
                        if (output != com.couchsubs.mobile.tv.android.AndroidTvInstaller.ALREADY_RUNNING) rule.opened()
                        onOpenResult(null)
                        "açıldı: $output"
                    } catch (error: Exception) {
                        onOpenResult(TvOpenProblem.ofAndroidTv(error))
                        "açılamadı: ${error.message ?: error.javaClass.simpleName}"
                    }
                    // Aynı sonuç her denemede yeniden yazılmaz.
                    if (result != last) log("Android TV (${tv.host}:$adbPort) telefonun adresiyle $result")
                    last = result
                }
            }
            if (sleep(ANDROID_CHECK_MS)) rule.reset()
        }
    }

    /** Telefonun TV'ye bakan adresiyle altyazı sunucusu ("http://192.168.1.20:8787"); bilinemezse null. */
    private fun serverAddress(remote: InetAddress, port: Int): String? = runCatching {
        val own = DatagramSocket().use { it.connect(InetSocketAddress(remote, 9)); it.localAddress.hostAddress } ?: return null
        "http://${if (own.contains(':')) "[$own]" else own}:$port"
    }.getOrNull()

    /**
     * LG: [launch]'tan sonra çeviri sürdükçe CouchSubs TV'yi önde tutar ([LgKeeper]; Windows/Mac/iPhone'daki bekçiyle aynı
     * kural). Eskiden Android telefon uygulamayı bir kez açıp bırakıyordu; PS tuşu TV'yi PS5'in girişine geçirince çeviri
     * bir daha TV'ye gelmiyordu. TV'nin izin sorusu [launch]'ta yanıtlanmış olmalı (saklı anahtar yoksa bağlanılmaz). Bloklar.
     */
    fun keepLgOpen(settings: AppSettings, port: Int, key: String, consolePort: () -> Int?, log: (String) -> Unit = {},
                   onOpenResult: (TvOpenProblem?) -> Unit = {}, active: () -> Boolean) {
        val tv = settings.installedTv ?: return
        if (tv.brand != TvBrand.LG || !active()) return
        val remote = runCatching { InetAddress.getByName(tv.host) }.getOrNull() ?: return
        if (!SubtitleAccess.isLocalPeer(remote)) return
        LgKeeper.keep(open = { serverAddress(remote, port)?.let { LgKeeper.ssapControl(settings, tv, remote, it, key) } },
            active = active, consolePort = consolePort, log = log, onOpenResult = onOpenResult, retry = TvOpenRetry::take)
    }

    /**
     * Samsung'da açma komutu gittikten sonra TV uygulamasının bağlanması için beklenen süre; bağlanmazsa ana ekranda "TV
     * açmadı" yazar ([TvOpenProblem.NOT_OPENED]). Samsung `ed.apps.launch`'ın açılışı söyleyen bir yanıtını vermez: bazı
     * TV'ler komutu alıp uygulamayı açmıyor, neden satırı boş kalıyordu (iPhone, TestFlight build 27; Windows/Mac/iPhone ile aynı).
     */
    const val SAMSUNG_OPEN_CHECK_MS = 15_000L

    /**
     * Samsung: [launch]'tan sonra TV uygulaması bağlı değilken en çok [ANDROID_RELAUNCH_MS]'de bir yeniden açar (Windows,
     * Mac ve iPhone'daki bekçiyle aynı; Samsung önplandaki uygulamayı söylemez, yalnız açılır). "Otomatik açmayı dene"
     * beklemeyi keser. Eskiden Android telefon Samsung'da uygulamayı yalnız bir kez açmayı deniyordu. Bloklar.
     * [openWithSdb]: önce geliştirici bağlantısıyla (sdb `was_execute`) açmayı dener (bkz. [launch]). [lastResult]: ana
     * ekranda şu an gösterilen neden.
     */
    fun keepSamsungOpen(settings: AppSettings, port: Int, key: String, connected: () -> Boolean, log: (String) -> Unit = {},
                        onOpenResult: (TvOpenProblem?) -> Unit = {}, openWithSdb: (() -> Boolean)? = null,
                        lastResult: () -> TvOpenProblem? = { null }, active: () -> Boolean) =
        keepSamsungOpen(settings.installedTv, connected, active,
            notOpened = { if (lastResult() == null) onOpenResult(TvOpenProblem.NOT_OPENED) }) {
            // TV bir önceki komutta da açmadıysa neden satırı yeniden gönderilen komutla silinmez (her 30 sn'de yanıp sönmesin).
            val keep = lastResult() == TvOpenProblem.NOT_OPENED
            launch(settings, port, key, connected = connected, log = log, openWithSdb = openWithSdb,
                onOpenResult = { if (!(keep && it == null)) onOpenResult(it) }, active = active)
        }

    /**
     * [SAMSUNG_OPEN_CHECK_MS] sonra uygulama hâlâ bağlı değilse [notOpened]; [ANDROID_RELAUNCH_MS] dolunca yeniden [open].
     * "Otomatik açmayı dene" ([sleep] true dönerse) beklemeden açar.
     */
    internal fun keepSamsungOpen(tv: InstalledTv?, connected: () -> Boolean, active: () -> Boolean,
                                 sleep: (Long) -> Boolean = { TvOpenRetry.waitOrRetry(it) }, notOpened: () -> Unit = {},
                                 open: () -> Unit) {
        if (tv?.brand != TvBrand.SAMSUNG) return
        while (active()) {
            if (!sleep(SAMSUNG_OPEN_CHECK_MS)) {
                if (active() && !connected()) notOpened()
                sleep(ANDROID_RELAUNCH_MS - SAMSUNG_OPEN_CHECK_MS)
            }
            if (active() && !connected()) open()
        }
    }

    /** [onOpenResult]: açma denemesinin sonucu (ana ekrandaki satır); TV izni alındıysa ya da açıldıysa null. */
    fun launch(settings: AppSettings, port: Int, key: String, adbKeyFile: java.io.File? = null, connected: () -> Boolean = { false },
               log: (String) -> Unit = {}, onOpenResult: (TvOpenProblem?) -> Unit = {}, openWithSdb: (() -> Boolean)? = null,
               active: () -> Boolean) {
        val tv = settings.installedTv ?: return
        if (!active()) return
        val remote = runCatching { InetAddress.getByName(tv.host) }.getOrNull() ?: return
        if (!SubtitleAccess.isLocalPeer(remote)) return
        if (tv.brand == TvBrand.ANDROID_TV) {
            if (adbKeyFile == null) return
            keepAndroidTvOpen(tv, { serverAddress(remote, port) }, active, connected, open = { host, adbPort, params ->
                if (!com.couchsubs.mobile.tv.android.AndroidTvInstaller.isReachable(host, adbPort)) throw java.io.IOException("ADB kapalı")
                com.couchsubs.mobile.tv.android.AndroidTvInstaller(host, adbPort,
                    adbKey = { com.couchsubs.mobile.tv.samsung.AdbKey.loadOrCreate(adbKeyFile) }).open(params)
            }, log = log, onOpenResult = onOpenResult)
            return
        }
        val server = serverAddress(remote, port) ?: return
        // Samsung: önce geliştirici bağlantısı (sdb `was_execute`; Windows, Mac ve iPhone ile aynı). Uzaktan kumanda
        // bağlantısıyla açmayı bazı TV'ler sessizce yok sayıyor (Tizen 9.0, #412; iPhone build 27). sdb yalnız geliştirici modu
        // açık ve Host PC IP bu telefonsa çalışır (telefondan kurulduysa öyledir); değilse uzaktan kumandaya geçilir.
        if (tv.brand == TvBrand.SAMSUNG && openWithSdb?.invoke() == true) {
            log("Samsung (${tv.host}) TV uygulaması geliştirici bağlantısıyla açıldı")
            onOpenResult(null)
            return
        }
        val tokenKey = "tv.control.${tv.brand}.${tv.host}"
        val pinKey = "$tokenKey.certificate"
        val storedPin = settings.secrets.get(pinKey)
        var certificatePin: String? = null
        var certRejected = false
        // TV sertifikaları kendinden imzalıdır. İlk TV izninden sonra sertifika parmak izi sabitlenir.
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw java.security.cert.CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw java.security.cert.CertificateException()
                val pin = MessageDigest.getInstance("SHA-256").digest(chain[0].publicKey.encoded).joinToString("") { "%02x".format(it.toInt() and 255) }
                if (storedPin != null && storedPin != pin) {
                    certRejected = true
                    throw java.security.cert.CertificateException("TV certificate changed")
                }
                certificatePin = pin
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname == tv.host) listOf(remote) else throw java.net.UnknownHostException(hostname)
            })
            .sslSocketFactory(tls.socketFactory, trust).hostnameVerifier { host, _ -> host == tv.host }.build()
        val token = settings.secrets.get(tokenKey)
        val host = if (tv.host.contains(':')) "[${tv.host}]" else tv.host
        val urls = if (tv.brand == TvBrand.LG) listOf("wss://$host:3001", "ws://$host:3000") else listOf(
            "wss://$host:8002/api/v2/channels/samsung.remote.control?name=Q291Y2hTdWJz" + (token?.let { "&token=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""))
        try {
            for (url in urls) {
                if (!active()) return
                val done = CountDownLatch(1)
                var registered = false
                var sent = false
                // Samsung: kurulu uygulama listesinin yanıtı bekleniyor mu. Yanıt 3 saniyede gelmezse eski yol (DEEP_LINK).
                val awaitingList = java.util.concurrent.atomic.AtomicBoolean(false)
                // Uygulamanın bu TV'de kurulu olduğu biliniyorsa listeye bakılmaz, eskisi gibi doğrudan açılır.
                val known = samsungKnownInstalled(tv, settings.samsungAppSeenHost) ||
                    TvMissingPolicy.normalizeHost(tv.host)?.let(settings.knownTvHosts::contains) == true
                // Bilinen TV'de açma komutundan sonra, yalnız günlük için listeye bir kez bakılıyor mu.
                val probing = java.util.concurrent.atomic.AtomicBoolean(false)
                fun samsungLaunch(webSocket: WebSocket, presence: SamsungAppPresence?) {
                    if (!awaitingList.getAndSet(false)) return
                    // Kurulu değilken DEEP_LINK gönderilirse Smart Hub uygulamayı mağazada arıyor ve TV'de "Sunucu bakım
                    // altında (1544007)" çıkıyordu (#402, #511, #637); listede yoksa hiçbir şey gönderilmez.
                    samsungAction(false, presence)?.let { sent = webSocket.send(launchMessage(tv.brand, server, key, it)) }
                    webSocket.close(1000, null)
                }
                fun samsungProbeDone(webSocket: WebSocket, presence: SamsungAppPresence?) {
                    if (!probing.getAndSet(false)) return
                    android.util.Log.i("CouchSubsTvLaunch", when {
                        presence == null -> "Samsung ${tv.host}: kurulu uygulama listesi yanıtsız; uygulama daha önce bağlandığı için doğrudan açıldı."
                        !presence.installed -> "Samsung ${tv.host}: kurulu uygulama listesinde CouchSubs YOK ama uygulama daha önce bağlandı/kuruldu; doğrudan açıldı."
                        else -> "Samsung ${tv.host}: kurulu uygulama listesinde CouchSubs var (app_type ${presence.appType ?: "?"})."
                    })
                    webSocket.close(1000, null)
                }
                val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (!active()) { done.countDown(); return }
                        if (tv.brand == TvBrand.LG) webSocket.send(registerMessage(token))
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        try {
                            if (awaitingList.get()) {
                                samsungInstalledApp(text)?.let { samsungLaunch(webSocket, it) }
                                return
                            }
                            if (probing.get()) {
                                samsungInstalledApp(text)?.let { samsungProbeDone(webSocket, it) }
                                return
                            }
                            val message = JSONObject(text)
                            val approved = if (tv.brand == TvBrand.LG) message.optString("type") == "registered" else message.optString("event") == "ms.channel.connect"
                            if (approved && !registered && active()) {
                                registered = true
                                val received = if (tv.brand == TvBrand.LG) message.optJSONObject("payload")?.optString("client-key") else message.optJSONObject("data")?.optString("token")
                                if (!received.isNullOrEmpty()) settings.secrets.put(tokenKey, received)
                                certificatePin?.let { settings.secrets.put(pinKey, it) }
                                if (tv.brand == TvBrand.SAMSUNG && known) {
                                    sent = webSocket.send(launchMessage(tv.brand, server, key, samsungAction(true, null)!!))
                                    if (samsungProbed.compareAndSet(false, true) && webSocket.send(SAMSUNG_INSTALLED_APPS_REQUEST)) {
                                        probing.set(true)
                                        Thread { Thread.sleep(3000); samsungProbeDone(webSocket, null) }.apply { isDaemon = true }.start()
                                    } else webSocket.close(1000, null)
                                } else if (tv.brand == TvBrand.SAMSUNG) {
                                    awaitingList.set(true)
                                    if (!webSocket.send(SAMSUNG_INSTALLED_APPS_REQUEST)) samsungLaunch(webSocket, null)
                                    else Thread { Thread.sleep(3000); samsungLaunch(webSocket, null) }.apply { isDaemon = true }.start()
                                } else sent = webSocket.send(launchMessage(tv.brand, server, key))
                            } else if (message.optString("id") == "launch_1" || message.optString("type") == "error" || message.optString("event") in listOf("ms.channel.unauthorized", "ms.channel.timeOut")) done.countDown()
                        } catch (_: Exception) { done.countDown() }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.countDown() }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.countDown() }
                })
                try { done.await(60, TimeUnit.SECONDS) } finally { socket.close(1000, null); socket.cancel() }
                // Açılış başarısız olsa bile TV /pair ile onay isteyebilir; sürekli yeniden başlatma yok.
                // Once an LG has a TLS pin, never downgrade its saved client key to plaintext ws://:3000.
                if (registered || sent || storedPin != null || certRejected) {
                    onOpenResult(if (sent) null else TvOpenProblem.UNREACHABLE)
                    return
                }
            }
            if (active()) onOpenResult(TvOpenProblem.UNREACHABLE)
        } finally { client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
    }
}
