// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import com.couchsubs.mobile.remoteplay.ConsoleDiscovery
import com.couchsubs.mobile.remoteplay.LocalIpv4
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.math.abs

enum class TvBrand { LG, SAMSUNG, ANDROID_TV }

data class FoundTv(val name: String, val host: String, val brand: TvBrand)

/**
 * Ev ağındaki TV'leri SSDP ile bulur (Windows: LgDiscovery / SamsungTv, aynı arama hedefleri). Telefon TV'yi denetlemez:
 * CouchSubs TV uygulaması açılınca ağı tarar ve telefondaki altyazı sunucusunu kendisi bulur (`/hello`). Bu liste
 * kullanıcıya hangi TV'nin görüldüğünü gösterir; Android TV'ler DIAL üzerinden görünür.
 */
object TvDiscovery {
    private const val PROBE_CONNECT_TIMEOUT_MS = 150
    private const val SUBNET_SCAN_TIMEOUT_MS = 4_000
    private const val SUBNET_SCAN_COOLDOWN_MS = 60_000L
    private var lastScanSubnet: String? = null
    private var lastScanNetwork: String? = null
    private var lastScanAt = 0L
    private val targets = mapOf(
        "urn:lge-com:service:webos-second-screen:1" to TvBrand.LG,
        "urn:samsung.com:device:RemoteControlReceiver:1" to TvBrand.SAMSUNG,
        "urn:dial-multiscreen-org:service:dial:1" to TvBrand.ANDROID_TV,
    )

    /** Yedek arama: webOS 3.x (2017) LG TV'ler ikinci ekran hedefine cevap vermiyor, "ssdp:all"a veriyor (#498). */
    private const val ALL_TARGET = "ssdp:all"

    /**
     * SSDP yanıtından (adres, marka); hedeflerden biri değilse null. Kendini LG webOS TV olarak tanıtan her yanıt
     * (bkz. [isLgHeader]) LG sayılır: "ssdp:all" aramasında eski LG'ler yalnız böyle görünür.
     */
    fun parse(response: String): Pair<String, TvBrand>? {
        var location: String? = null
        var brand: TvBrand? = null
        var lg = false
        for (line in response.split("\r\n")) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val name = line.substring(0, colon).trim().uppercase()
            val value = line.substring(colon + 1).trim()
            if (name == "LOCATION") location = value
            if (name == "ST" || name == "NT") targets[value]?.let { brand = it }
            if (name in setOf("ST", "NT", "USN", "SERVER") && isLgHeader(value)) lg = true
        }
        if (lg) brand = TvBrand.LG
        val host = location?.let { runCatching { URL(it).host }.getOrNull() } ?: return null
        return brand?.let { host to it }
    }

    /**
     * LG webOS TV'nin SSDP başlığı mı: sunucu adında "webOS" (webOS 3: "... LGE WebOS TV ...") ya da cihaz kimliğinde
     * "LGTV" (webOS 3: "uuid:LGTV2017..."). Windows/Mac: LgDiscovery, aynı kural.
     */
    fun isLgHeader(value: String): Boolean {
        val text = value.lowercase()
        return "webos" in text || "lgtv" in text
    }

    /** Ağda arar (bloklar, ~[timeoutMs]); aynı adreste LG/Samsung, DIAL'dan önce gelir. */
    fun search(timeoutMs: Int = 3000): List<FoundTv> {
        val found = linkedMapOf<String, Pair<TvBrand, String?>>()
        // Bind to the phone's real LAN IPv4 when available so Android does not route SSDP multicast out cellular/VPN.
        val socket = ConsoleDiscovery.localIPv4()?.let { ip ->
            runCatching { DatagramSocket(InetSocketAddress(InetAddress.getByName(ip), 0)) }.getOrNull()
        } ?: DatagramSocket()
        socket.use { sock ->
            sock.soTimeout = 300
            val group = InetAddress.getByName("239.255.255.250")
            repeat(2) {
                for (target in targets.keys + ALL_TARGET) {
                    val request = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $target\r\n\r\n"
                    val bytes = request.toByteArray(Charsets.US_ASCII)
                    runCatching { sock.send(DatagramPacket(bytes, bytes.size, group, 1900)) }
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    sock.receive(packet)
                } catch (error: SocketTimeoutException) {
                    continue
                }
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val (host, brand) = parse(text) ?: continue
                val location = text.split("\r\n").firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }?.substringAfter(':')?.trim()
                val existing = found[host]
                if (existing == null || existing.first == TvBrand.ANDROID_TV) found[host] = brand to location
            }
        }
        return found.map { (host, value) -> FoundTv(friendlyName(value.second) ?: defaultName(value.first), host, value.first) }
    }

    /** Parses Samsung TV `GET http://<host>:8001/api/v2/` JSON response; returns a [FoundTv] only if it identifies a Samsung TV. */
    fun parseSamsungInfoJson(host: String, body: String): FoundTv? = try {
        val root = JSONObject(body)
        val device = root.optJSONObject("device") ?: return null
        val type = device.optString("type", "")
        val name = device.optString("name", "").trim()
        if (!type.contains("Samsung", ignoreCase = true) && !root.optString("name", "").contains("Samsung", ignoreCase = true) && name.isEmpty()) {
            null
        } else {
            FoundTv(name.ifEmpty { defaultName(TvBrand.SAMSUNG) }, host, TvBrand.SAMSUNG)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Pure fingerprint check for LG webOS SSAP ports (3000 WS + 3001 WSS): true when both LG SSAP ports answer,
     * or a single open SSAP port replies with an LG/webOS banner. Avoids accepting an unrelated service by port alone.
     */
    fun isLgWebOsProbe(port3000Open: Boolean, port3001Open: Boolean, httpReply: String? = null): Boolean {
        if (!port3000Open && !port3001Open) return false
        if (port3000Open && port3001Open) return true
        val lower = httpReply?.lowercase().orEmpty()
        return "webos" in lower || "lge" in lower || "hello world" in lower
    }

    /** Probes one specific host over unicast TCP/HTTP to identify an LG or Samsung TV (works across Wi-Fi <-> Ethernet). */
    fun probeHost(host: String, brand: TvBrand? = null, connectTimeoutMs: Int = PROBE_CONNECT_TIMEOUT_MS): FoundTv? {
        if (!ConsoleDiscovery.isPrivate(host)) return null
        return when (brand) {
            TvBrand.SAMSUNG -> probeSamsung(host, connectTimeoutMs)
            TvBrand.LG -> probeLg(host, connectTimeoutMs)
            TvBrand.ANDROID_TV -> null
            null -> {
                // Unknown brand: probe each brand's primary port concurrently so one closed/slow port cannot hide the other.
                val samsung = FutureTask { probeSamsung(host, connectTimeoutMs) }
                val lg = FutureTask { probeLg(host, connectTimeoutMs) }
                Thread(samsung, "CouchSubs Samsung probe").apply { isDaemon = true; start() }
                Thread(lg, "CouchSubs LG probe").apply { isDaemon = true; start() }
                runCatching { samsung.get() }.getOrNull() ?: runCatching { lg.get() }.getOrNull()
            }
        }
    }

    private fun probeSamsung(host: String, timeoutMs: Int): FoundTv? {
        if (!tcpOpen(host, 8001, timeoutMs)) return null
        val body = runCatching {
            val conn = URL("http://$host:8001/api/v2/").openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = timeoutMs
                conn.readTimeout = 600
                if (conn.responseCode in 200..299) conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
        return body?.let { parseSamsungInfoJson(host, it) }
    }

    private fun probeLg(host: String, timeoutMs: Int): FoundTv? {
        val p3001 = tcpOpen(host, 3001, timeoutMs)
        if (p3001) {
            val tlsReply = lgTlsHttpReply(host, timeoutMs)
            if (isLgWebOsProbe(port3000Open = false, port3001Open = true, httpReply = tlsReply)) {
                return FoundTv(defaultName(TvBrand.LG), host, TvBrand.LG)
            }
            // Older webOS sets commonly expose both SSAP ports. Keep that established fingerprint path.
            if (tcpOpen(host, 3000, timeoutMs) && isLgWebOsProbe(port3000Open = true, port3001Open = true)) {
                return FoundTv(defaultName(TvBrand.LG), host, TvBrand.LG)
            }
            return null
        }
        if (!tcpOpen(host, 3000, timeoutMs)) return null
        val reply = httpReply(host, 3000, timeoutMs)
        return if (isLgWebOsProbe(port3000Open = true, port3001Open = false, httpReply = reply)) {
            FoundTv(defaultName(TvBrand.LG), host, TvBrand.LG)
        } else null
    }

    private fun httpReply(host: String, port: Int, timeoutMs: Int): String? = runCatching {
        val conn = URL("http://$host:$port/").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = 600
            val stream = if (conn.responseCode >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            "${conn.headerFields}\n$body"
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /** TLS is trusted only inside this credential-free identity probe; the real control session pins its certificate. */
    private fun lgTlsHttpReply(host: String, timeoutMs: Int): String? = runCatching {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val socket = context.socketFactory.createSocket() as SSLSocket
        socket.use {
            it.connect(InetSocketAddress(host, 3001), timeoutMs)
            it.soTimeout = 600
            it.startHandshake()
            it.outputStream.write("GET / HTTP/1.1\r\nHost: $host:3001\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            it.outputStream.flush()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (output.size() < 8192) {
                val read = try { it.inputStream.read(buffer) } catch (_: SocketTimeoutException) { break }
                if (read < 0) break
                output.write(buffer, 0, read)
            }
            output.toString(Charsets.UTF_8.name())
        }
    }.getOrNull()

    /**
     * Unicast /24 subnet scan fallback when SSDP multicast finds nothing (e.g. routers isolating multicast between
     * Wi-Fi phone and Ethernet-cabled TV). Always scans only the phone's /24 and is bounded to four seconds.
     */
    fun discoverOnSubnet(
        brand: TvBrand?,
        local: LocalIpv4?,
        timeoutMs: Int = SUBNET_SCAN_TIMEOUT_MS,
        hintHost: String? = null,
    ): List<FoundTv> {
        if (brand == TvBrand.ANDROID_TV) return emptyList()
        val own = local?.address?.takeIf { ConsoleDiscovery.isPrivate(it) } ?: return emptyList()
        local.interfaceName?.let { name ->
            if (!ConsoleDiscovery.isLanInterfaceName(name) && !ConsoleDiscovery.isHotspotInterfaceName(name)) return emptyList()
        }
        val prefix = own.substringBeforeLast('.')
        val network = "$own|${local.interfaceName.orEmpty()}"
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (lastScanSubnet == prefix && lastScanNetwork == network && now - lastScanAt < SUBNET_SCAN_COOLDOWN_MS) return emptyList()
            lastScanSubnet = prefix
            lastScanNetwork = network
            lastScanAt = now
        }
        val hosts = orderedSubnetHosts(own, hintHost)
        val pool = Executors.newFixedThreadPool(64) { r -> Thread(r, "CouchSubs TV probe").apply { isDaemon = true } }
        return try {
            val tasks = if (brand == null) hosts.flatMap { host ->
                listOf(
                    Callable { probeHost(host, TvBrand.LG, connectTimeoutMs = PROBE_CONNECT_TIMEOUT_MS) },
                    Callable { probeHost(host, TvBrand.SAMSUNG, connectTimeoutMs = PROBE_CONNECT_TIMEOUT_MS) },
                )
            } else hosts.map { host -> Callable { probeHost(host, brand, connectTimeoutMs = PROBE_CONNECT_TIMEOUT_MS) } }
            val futures = pool.invokeAll(tasks, timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            futures.mapNotNull { f -> if (f.isDone && !f.isCancelled) runCatching { f.get() }.getOrNull() else null }
                .distinctBy { it.host }
        } catch (_: Exception) {
            emptyList()
        } finally {
            pool.shutdownNow()
        }
    }

    /** Pure host ordering used by the bounded scanner: saved TV octet first, then nearest neighbours. */
    fun orderedSubnetHosts(ownHost: String, hintHost: String? = null): List<String> {
        val own = ConsoleDiscovery.ipv4ToLong(ownHost) ?: return emptyList()
        val ownOctet = (own and 255).toInt()
        val prefix = ownHost.substringBeforeLast('.', "")
        if (prefix.isEmpty()) return emptyList()
        val hint = ConsoleDiscovery.ipv4ToLong(hintHost)?.let { (it and 255).toInt() }
        val octets = (1..254).filter { it != ownOctet }
            .let { values -> if (hint == null) values else values.sortedWith(compareBy<Int> { abs(it - hint) }.thenBy { it }) }
        return octets.map { "$prefix.$it" }
    }

    /** Cheap reachability check for the saved brand's primary control port. */
    fun controlPortOpen(host: String, brand: TvBrand, timeoutMs: Int = PROBE_CONNECT_TIMEOUT_MS): Boolean = when (brand) {
        TvBrand.LG -> tcpOpen(host, 3001, timeoutMs)
        TvBrand.SAMSUNG -> tcpOpen(host, 8001, timeoutMs)
        TvBrand.ANDROID_TV -> false
    }

    private fun tcpOpen(host: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (_: Exception) {
        false
    }

    /** Generic name used when a probe cannot read the TV's own name (unicast LG probes never can). */
    fun defaultName(brand: TvBrand) = when (brand) {
        TvBrand.LG -> "LG TV"
        TvBrand.SAMSUNG -> "Samsung TV"
        TvBrand.ANDROID_TV -> "Android TV"
    }

    /** Cihaz tanımındaki ad ("[LG] webOS TV UK7550"); okunamazsa null. */
    private fun friendlyName(location: String?): String? {
        location ?: return null
        return try {
            val connection = URL(location).openConnection() as HttpURLConnection
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            val xml = connection.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            connection.disconnect()
            xml.substringAfter("<friendlyName>", "").substringBefore("</friendlyName>").takeIf { it.isNotBlank() }
        } catch (error: Exception) {
            null
        }
    }
}
