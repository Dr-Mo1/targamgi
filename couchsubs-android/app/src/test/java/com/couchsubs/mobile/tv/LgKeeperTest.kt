// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import com.couchsubs.mobile.core.SubtitleServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Windows TvKeeperTests ve Mac/iPhone TVKeeperTests ile aynı senaryolar. */
class LgKeeperTest {
    private class FakeControl(vararg foreground: String) : LgControl {
        val queue = ArrayDeque(foreground.toList())
        var launches = 0
        var closes = 0
        override fun foregroundAppId() = queue.removeFirstOrNull() ?: LgKeeperRule.APP_ID
        override fun launch() { launches++ }
        override fun close() { closes++ }
    }

    @Test fun keeperTellsTheTvAppWhichOtherHdmiInputTheTvWentTo() {
        // DocMo 12-05 / upstream #1598 (LG): PS5 on HDMI 1, the TV app showed its saved HDMI 2 (black). When the TV goes to
        // HDMI 1 the app is relaunched with that input; the shown input (PS button) and live TV are not reported.
        val seen = mutableListOf<Int?>()
        val control = object : LgControl {
            val queue = ArrayDeque(listOf(LgKeeperRule.APP_ID, "com.webos.app.hdmi1", LgKeeperRule.APP_ID,
                "com.webos.app.hdmi2", LgKeeperRule.APP_ID, "com.webos.app.livetv"))
            override fun foregroundAppId() = queue.removeFirstOrNull() ?: LgKeeperRule.APP_ID
            override fun launch() { seen += null }
            override fun launchSeeing(input: Int) { seen += input }
            override fun close() {}
        }
        var clock = 0L
        var steps = 0
        LgKeeper.keep(open = { control }, active = { steps++ < 14 }, consolePort = { 2 }, rule = LgKeeperRule { clock },
            sleep = { clock += it })
        assertEquals(listOf(1, null, null), seen)
        assertEquals(1, LgKeeperRule.seenInput("com.webos.app.hdmi1", 2))
        assertNull(LgKeeperRule.seenInput("com.webos.app.hdmi2", 2))
        assertNull(LgKeeperRule.seenInput("com.webos.app.hdmi7", 2))
        assertNull(LgKeeperRule.seenInput("com.webos.app.externalinput.av1", 2))
        assertEquals(3, LgKeeperRule.seenInput("com.webos.app.hdmi3", null))
    }

    @Test fun psButtonOnTheConsoleInputIsNeverCountedAsInsisting() {
        // X (Kas 2026): oyunda PS tuşu TV'yi PS5'in girişine (CEC) geçiriyor; her basışta geri getirilir.
        var time = 0L
        val rule = LgKeeperRule { time }
        repeat(8) {
            time += 5_000
            assertEquals(LgKeeperRule.Action.LAUNCH, rule.decide("com.webos.app.hdmi2", 2))
            time += 3_000
            assertEquals(LgKeeperRule.Action.NONE, rule.decide(LgKeeperRule.APP_ID, 2))
        }
        assertFalse(rule.stoodDown)
    }

    @Test fun anotherHdmiNumberIsStillRespected() {
        var time = 0L
        val rule = LgKeeperRule { time }
        repeat(LgKeeperRule.STAND_DOWN_AFTER) {
            time += 10_000
            assertEquals(LgKeeperRule.Action.LAUNCH, rule.decide("com.webos.app.hdmi1", 2))
        }
        time += 10_000
        assertEquals(LgKeeperRule.Action.NONE, rule.decide("com.webos.app.hdmi1", 2))
        assertTrue(rule.stoodDown)
        assertEquals(LgKeeperRule.Action.NONE, rule.decide("com.webos.app.hdmi2", 2)) // çekilmişken hiçbir girişten zorlanmaz
        rule.decide(LgKeeperRule.APP_ID, 2) // kullanıcı CouchSubs'ı kendisi açtı
        assertFalse(rule.stoodDown)
    }

    @Test fun otherAppsAreLeftAlone() {
        val rule = LgKeeperRule { 0L }
        assertEquals(LgKeeperRule.Action.NONE, rule.decide("netflix", 2))
        assertEquals(LgKeeperRule.Action.LAUNCH, rule.decide("com.webos.app.livetv", 2))
    }

    @Test fun endlessConsoleBounceStandsDown() {
        var time = 0L
        val rule = LgKeeperRule { time }
        var launches = 0
        repeat(20) {
            time += 3_000
            if (rule.decide("com.webos.app.hdmi3", 3) == LgKeeperRule.Action.LAUNCH) launches++
        }
        assertTrue(rule.stoodDown)
        assertEquals(LgKeeperRule.CONSOLE_LOOP_LIMIT, launches)
    }

    @Test fun keeperBringsTheAppBackWithinTwoSecondsOfThePsButton() {
        // Telefon eskiden LG'de bekçi çalıştırmıyordu: uygulama bir kez açılıp bırakılıyordu.
        val control = FakeControl(LgKeeperRule.APP_ID, "com.webos.app.hdmi2", LgKeeperRule.APP_ID)
        var clock = 0L
        var elapsedAtLaunch = -1L
        var lastSeenInFront = -1L
        val wrapped = object : LgControl by control {
            override fun foregroundAppId() = control.foregroundAppId().also { if (it == LgKeeperRule.APP_ID && elapsedAtLaunch < 0) lastSeenInFront = clock }
            override fun launch() { control.launch(); if (elapsedAtLaunch < 0) elapsedAtLaunch = clock }
        }
        var steps = 0
        LgKeeper.keep(open = { wrapped }, active = { steps++ < 8 }, consolePort = { 2 }, rule = LgKeeperRule { clock },
            sleep = { clock += it })
        // İlk bağlantıda yeni açılmış uygulama yeniden açılmaz; PS tuşundan (ikinci soru) sonra bir kez açılır.
        assertEquals(1, control.launches)
        // Uygulama en son öndeyken görüldükten sonra TV girişe geçti; geri getirme bir sonraki soruda (≤ 2 sn).
        assertTrue("geri getirme ${elapsedAtLaunch - lastSeenInFront} ms", lastSeenInFront >= 0 && elapsedAtLaunch - lastSeenInFront in 1..2_000)
        assertEquals(1, control.closes)
    }

    @Test fun keeperReconnectsAndRelaunchesAfterTheTvWasOff() {
        // Bağlantı koptu (TV kapandı): yeniden bağlanınca uygulama açılır.
        val broken = object : LgControl {
            var closes = 0
            override fun foregroundAppId(): String = throw java.io.IOException("koptu")
            override fun launch() {}
            override fun close() { closes++ }
        }
        val second = FakeControl()
        val controls = ArrayDeque(listOf<LgControl?>(broken, null, second))
        var steps = 0
        LgKeeper.keep(open = { controls.removeFirstOrNull() }, active = { steps++ < 5 }, consolePort = { null }, sleep = { })
        assertEquals(1, broken.closes)
        assertEquals(1, second.launches)
    }

    @Test fun serverParsesTheReportedHdmiInput() {
        assertEquals(4, SubtitleServer.hdmiPort("4"))
        assertNull(SubtitleServer.hdmiPort("9"))
        assertNull(SubtitleServer.hdmiPort("12"))
        assertNull(SubtitleServer.hdmiPort(null))
        assertTrue(LgKeeperRule.isConsoleInput("com.webos.app.hdmi2", 2))
        assertFalse(LgKeeperRule.isConsoleInput("com.webos.app.hdmi2", null))
    }
}
