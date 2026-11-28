// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.update

import com.couchsubs.mobile.account.BinaryHttp
import com.couchsubs.mobile.translation.AppUserAgent
import com.couchsubs.mobile.translation.Http
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * Cloudflare Bot Fight Mode on dl.subtv.app answers 403 to the default Java/Dalvik agent. Every request the app makes to its own
 * hosts (update.json, the APK) must carry [AppUserAgent.VALUE]; a local server records what each one really sends.
 */
class AppUserAgentTest {
    private val body = "{\"versionCode\":53}".toByteArray()
    private val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
    private lateinit var socket: ServerSocket
    private lateinit var base: String
    private lateinit var dir: File

    @Before
    fun start() {
        dir = Files.createTempDirectory("ua-test").toFile()
        socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        base = "http://127.0.0.1:${socket.localPort}"
        Thread {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (error: java.io.IOException) { break }
                Thread {
                    client.use {
                        val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@Thread
                        var agent: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("User-Agent:", ignoreCase = true)) agent = line.substringAfter(':').trim()
                        }
                        seen.add(path to agent)
                        // Like the real edge: no app agent, no answer.
                        val ok = agent == AppUserAgent.VALUE
                        val payload = if (ok) body else ByteArray(0)
                        val head = "HTTP/1.0 ${if (ok) 200 else 403} X\r\nContent-Length: ${payload.size}\r\n\r\n"
                        it.getOutputStream().apply { write(head.toByteArray(Charsets.ISO_8859_1)); write(payload); flush() }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    @After
    fun stop() {
        socket.close()
        dir.deleteRecursively()
    }

    private fun agentOf(path: String) = seen.last { it.first == path }.second

    @Test
    fun theAgentIsTheAppsOwnName() {
        assertEquals("Targamgi-Android", AppUserAgent.VALUE)
    }

    @Test
    fun theUpdateCheckSendsTheAppAgent() {
        val text = UpdateDownload.fetchText("$base/update.json")
        assertEquals(String(body), text)
        assertEquals("Targamgi-Android", agentOf("/update.json"))
    }

    @Test
    fun theUpdateCheckWithOtherAgentWouldHaveFailedLikeCloudflare() {
        val connection = java.net.URL("$base/update.json").openConnection() as java.net.HttpURLConnection
        connection.setRequestProperty("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14)")
        assertEquals(403, connection.responseCode)
        assertFalse(agentOf("/update.json") == AppUserAgent.VALUE)
    }

    @Test
    fun theApkDownloadSendsTheAppAgent() = runBlocking {
        val sha = UpdatePolicy.hex(java.security.MessageDigest.getInstance("SHA-256").digest(body))
        val info = UpdateInfo(53, "1.0.53", "$base/apk", sha, body.size.toLong(), "", "")
        val target = File(dir, "app.apk")
        UpdateDownload.downloadVerified(info, target)
        assertTrue(target.isFile)
        assertEquals("Targamgi-Android", agentOf("/apk"))
    }

    @Test
    fun theSharedHttpHelpersSendTheAppAgentToo() {
        val (status, text) = Http.Default.send("GET", "$base/http", emptyMap(), null, 5_000)
        assertEquals(200, status)
        assertEquals(String(body), text)
        assertEquals("Targamgi-Android", agentOf("/http"))
        val (binaryStatus, _) = BinaryHttp.Default.get("$base/binary", emptyMap(), 5_000)
        assertEquals(200, binaryStatus)
        assertEquals("Targamgi-Android", agentOf("/binary"))
    }

    /** Whatever reaches subtv.app must go through the helpers above: no other Kotlin file may name the host. */
    @Test
    fun noOtherCodeTalksToSubtvAppDirectly() {
        val root = File(System.getProperty("targamgi.repoRoot", ".."), "couchsubs-android/app/src/main/java")
        val comment = Regex("^\\s*(//|/\\*|\\*)")
        val files = root.walkTopDown().filter { file ->
            file.isFile && file.extension == "kt" && file.readLines().any { it.contains("subtv.app") && !comment.containsMatchIn(it) }
        }.map { it.name }.toSet()
        // SupportContact holds the support e-mail address (a mailto: link, not an HTTP call).
        assertEquals(setOf("SupportContact.kt"), files)
    }
}
