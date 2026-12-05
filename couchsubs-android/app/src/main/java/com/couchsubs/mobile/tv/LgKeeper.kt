// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import com.couchsubs.mobile.settings.AppSettings
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.InetAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * LG bekçisinin kararı: TV kendi HDMI ya da yayın girişine geçtiyse CouchSubs TV yeniden öne getirilir (Windows TvKeeper
 * ve Mac/iPhone TVKeeper ile aynı kural). Eskiden Android telefon LG'de uygulamayı yalnız bir kez açıyordu: PS tuşu
 * (HDMI-CEC) TV'yi PS5'in girişine geçirince uygulama arka planda kalıyor, çeviri bir daha TV'ye gelmiyordu (X, Kas 2026).
 *
 * - Kullanıcının açtığı başka uygulamaya (Netflix) dokunulmaz.
 * - TV uygulamasının gösterdiği HDMI girişine geçiş (PS tuşu) ısrar sayılmaz, her seferinde geri getirilir; yalnız bir
 *   dakikada [CONSOLE_LOOP_LIMIT] kez olursa (bitmeyen CEC döngüsü) bekçi çekilir.
 * - Başka HDMI numarası ya da yayın: [STAND_DOWN_WINDOW_MS] içinde [STAND_DOWN_AFTER] kez geri getirildiyse ve TV yine
 *   girişteyse kullanıcı ısrarlıdır, bekçi çekilir. CouchSubs TV'de yeniden önde görülünce bekçi işine döner.
 * - Geri getirdikten sonra [LAUNCH_SETTLE_MS] beklenir: TV uygulamayı öne alırken önplan bir an eski girişi gösterir.
 */
class LgKeeperRule(private val now: () -> Long = { System.currentTimeMillis() }) {
    enum class Action { NONE, LAUNCH }

    var stoodDown = false
        private set
    private val forced = ArrayDeque<Long>()
    private val consoleReturns = ArrayDeque<Long>()
    private var lastForced: Long? = null

    /** Az önce geri getirildi: önplan henüz sorulmaz. */
    fun settling(): Boolean = lastForced?.let { now() - it < LAUNCH_SETTLE_MS } ?: false

    fun decide(current: String, consolePort: Int?): Action {
        val time = now()
        if (current == APP_ID) {
            // Bekçi çekilmişken uygulama öndeyse kullanıcı onu kendisi açmıştır: bekçi işine döner.
            if (stoodDown) reset()
            return Action.NONE
        }
        if (!isInputOrLiveTv(current) || stoodDown) return Action.NONE
        if (isConsoleInput(current, consolePort)) {
            while (consoleReturns.isNotEmpty() && time - consoleReturns.first() > CONSOLE_LOOP_WINDOW_MS) consoleReturns.removeFirst()
            if (consoleReturns.size >= CONSOLE_LOOP_LIMIT) { stoodDown = true; return Action.NONE }
            consoleReturns.addLast(time)
            lastForced = time
            return Action.LAUNCH
        }
        while (forced.isNotEmpty() && time - forced.first() > STAND_DOWN_WINDOW_MS) forced.removeFirst()
        if (forced.size >= STAND_DOWN_AFTER) { stoodDown = true; return Action.NONE }
        forced.addLast(time)
        lastForced = time
        return Action.LAUNCH
    }

    fun reset() {
        stoodDown = false
        forced.clear()
        consoleReturns.clear()
        lastForced = null
    }

    companion object {
        const val APP_ID = "com.couchsubs.tv"
        const val STAND_DOWN_AFTER = 3
        const val STAND_DOWN_WINDOW_MS = 90_000L
        const val CONSOLE_LOOP_LIMIT = 10
        const val CONSOLE_LOOP_WINDOW_MS = 60_000L
        const val LAUNCH_SETTLE_MS = 2_000L
        /** Önplandaki uygulamanın sorulma aralığı: PS tuşundan sonra en geç ~2 sn'de geri gelinsin. */
        const val FOREGROUND_POLL_MS = 1_000L
        /** Bağlantı kurulamazsa (TV kapalı) yeniden deneme aralığı. */
        const val RECONNECT_MS = 5_000L

        fun isInputOrLiveTv(appId: String) =
            appId.startsWith("com.webos.app.hdmi") || appId.startsWith("com.webos.app.externalinput") || appId == "com.webos.app.livetv"

        fun isConsoleInput(appId: String, port: Int?) = port != null && port in 1..4 && appId == "com.webos.app.hdmi$port"

        /**
         * The HDMI input the TV went to when it is not the one the TV app shows (else null). The app is relaunched with it
         * (`seenInput`): TV app 0.9.131+ moves to that input when it sees it twice, so a wrong saved input (PS5 elsewhere)
         * no longer leaves the TV black while translating (upstream #1598, 9805c0c9).
         */
        fun seenInput(appId: String, port: Int?): Int? {
            if (!appId.startsWith("com.webos.app.hdmi")) return null
            val number = appId.removePrefix("com.webos.app.hdmi").toIntOrNull() ?: return null
            return number.takeIf { it in 1..4 && it != port }
        }
    }
}

/** Bekçinin TV ile konuştuğu bağlantı (testlerde sahtesi verilir). */
interface LgControl {
    fun foregroundAppId(): String
    fun launch()
    /** Launches with the input the TV went to ([LgKeeperRule.seenInput]); a control that cannot tell it just launches. */
    fun launchSeeing(input: Int) = launch()
    fun close()
}

object LgKeeper {
    /**
     * Çeviri sürdükçe CouchSubs TV'yi LG'de önde tutar. [open] bağlanır (olmazsa null); ilk bağlantıda uygulama yeni
     * açılmış olduğundan yeniden açılmaz, sonraki bağlantılarda (TV kapanıp açıldı) açılır. Bloklar.
     */
    fun keep(open: () -> LgControl?, active: () -> Boolean, consolePort: () -> Int?, rule: LgKeeperRule = LgKeeperRule(),
             sleep: (Long) -> Unit = { Thread.sleep(it) }, log: (String) -> Unit = {},
             onOpenResult: (TvOpenProblem?) -> Unit = {}, retry: () -> Boolean = { false }) {
        var control: LgControl? = null
        var first = true
        try {
            while (active()) {
                if (control == null) {
                    control = try { open() } catch (_: Exception) { null }
                    // Ana ekrandaki satır: TV'ye bağlanılamadı (kapalı, başka ağda ya da saklı izin yok).
                    if (control == null) { onOpenResult(TvOpenProblem.UNREACHABLE); sleep(LgKeeperRule.RECONNECT_MS); continue }
                    onOpenResult(null)
                    if (!first || retry()) try { control.launch() } catch (_: Exception) { control.close(); control = null }
                    first = false
                    sleep(LgKeeperRule.FOREGROUND_POLL_MS)
                    continue
                }
                // "Otomatik açmayı dene": TV'de ne açık olursa olsun CouchSubs öne getirilir.
                if (retry()) try { control.launch() } catch (_: Exception) { control.close(); control = null; continue }
                if (!rule.settling()) {
                    try {
                        val current = control.foregroundAppId()
                        val port = consolePort()
                        if (rule.decide(current, port) == LgKeeperRule.Action.LAUNCH) {
                            log("LG: TV $current girişine geçti; CouchSubs TV öne getiriliyor.")
                            val seen = LgKeeperRule.seenInput(current, port)
                            if (seen != null) control.launchSeeing(seen) else control.launch()
                        }
                    } catch (_: Exception) {
                        control.close()
                        control = null
                    }
                }
                sleep(LgKeeperRule.FOREGROUND_POLL_MS)
            }
        } finally {
            control?.close()
        }
    }

    /**
     * Saklı client-key ve sertifika parmak iziyle SSAP bağlantısı (TV'de izin sorusu çıkmaz; anahtar yoksa bağlanılmaz).
     * Açma komutu [TvSessionLauncher.launchMessage] ile aynıdır.
     */
    fun ssapControl(settings: AppSettings, tv: InstalledTv, remote: InetAddress, server: String, key: String): LgControl? {
        val tokenKey = "tv.control.${tv.brand}.${tv.host}"
        val token = settings.secrets.get(tokenKey) ?: return null
        val pin = settings.secrets.get("$tokenKey.certificate")
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw java.security.cert.CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw java.security.cert.CertificateException()
                val seen = MessageDigest.getInstance("SHA-256").digest(chain[0].publicKey.encoded).joinToString("") { "%02x".format(it.toInt() and 255) }
                if (pin != null && pin != seen) throw java.security.cert.CertificateException("TV certificate changed")
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname == tv.host) listOf(remote) else throw java.net.UnknownHostException(hostname)
            })
            .sslSocketFactory(tls.socketFactory, trust).hostnameVerifier { host, _ -> host == tv.host }.build()
        val host = if (tv.host.contains(':')) "[${tv.host}]" else tv.host
        for (url in listOf("wss://$host:3001", "ws://$host:3000")) {
            val session = SsapSession(client, url, token, TvSessionLauncher.launchMessage(TvBrand.LG, server, key))
            if (session.connect()) return session
            session.release()
        }
        client.dispatcher.executorService.shutdown()
        return null
    }

    private class SsapSession(private val client: OkHttpClient, private val url: String, private val token: String,
                              private val launchMessage: String) : LgControl {
        private val inbox = LinkedBlockingQueue<JSONObject>()
        private var socket: WebSocket? = null
        private var next = 1

        fun connect(): Boolean {
            socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(TvSessionLauncher.registerMessage(token))
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    try { inbox.put(JSONObject(text)) } catch (_: Exception) {}
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.put(JSONObject().put("type", "closed")) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { inbox.put(JSONObject().put("type", "closed")) }
            })
            // Saklı anahtarla kayıt sorusuz ve hızlıdır; soru çıkarsa (anahtar geçersiz) beklenmez.
            val deadline = System.currentTimeMillis() + 5_000
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return false
                val message = inbox.poll(left, TimeUnit.MILLISECONDS) ?: return false
                when (message.optString("type")) {
                    "registered" -> return true
                    "error", "closed" -> return false
                }
            }
        }

        private fun request(uri: String): JSONObject {
            val id = "keep_${next++}"
            inbox.clear()
            val sent = socket?.send(JSONObject().put("type", "request").put("id", id).put("uri", uri).toString()) == true
            if (!sent) throw java.io.IOException("SSAP مغلق")
            return awaitReply(id)
        }

        private fun awaitReply(id: String): JSONObject {
            val deadline = System.currentTimeMillis() + 3_000
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) throw java.io.IOException("لا رد من SSAP")
                val message = inbox.poll(left, TimeUnit.MILLISECONDS) ?: throw java.io.IOException("لا رد من SSAP")
                if (message.optString("type") == "closed") throw java.io.IOException("أُغلق SSAP")
                if (message.optString("id") != id) continue
                if (message.optString("type") == "error") throw java.io.IOException(message.optString("error"))
                return message.optJSONObject("payload") ?: JSONObject()
            }
        }

        override fun foregroundAppId(): String =
            request("ssap://com.webos.applicationManager/getForegroundAppInfo").optString("appId")

        override fun launch() = send(JSONObject(launchMessage))

        override fun launchSeeing(input: Int) {
            val message = JSONObject(launchMessage)
            message.optJSONObject("payload")?.optJSONObject("params")?.put("seenInput", input)
            send(message)
        }

        private fun send(base: JSONObject) {
            inbox.clear()
            val message = base.put("id", "keep_${next++}")
            if (socket?.send(message.toString()) != true) throw java.io.IOException("SSAP مغلق")
            val payload = awaitReply(message.getString("id"))
            if (payload.has("returnValue") && !payload.optBoolean("returnValue")) throw java.io.IOException("launch")
        }

        /** Yalnız bu bağlantıyı kapatır; istemci başka adres denemesinde kullanılır. */
        fun release() {
            socket?.close(1000, null)
            socket?.cancel()
            socket = null
        }

        override fun close() {
            release()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
