package com.ps5controller.protocol

import com.ps5controller.protocol.FanController.Notice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/**
 * Spec: FanController.swift, with PLAN.md fix 7. A console with ftpsrv ([FakeFtp]) and
 * PS5 Upload ([FakePS5Upload], which saves its fan file over the same fake FTP).
 */
class FanControllerTest {

    private class Rig(val ftp: FakeFtp, val ps5: FakePS5Upload, val fan: FanController, val job: Job) {
        /** Waits for everything the controller started (the change, then reloading the backups). */
        suspend fun settle() {
            while (true) job.children.toList().ifEmpty { return }.joinAll()
        }
    }

    private fun closedPort() = ServerSocket(0).use { it.localPort }

    /** Opens the screen on a console whose fan file holds [fanFile] (null: no file); FTP on unless [ftpOn] is false. */
    private fun rig(fanFile: String? = "v2 70\n", ftpOn: Boolean = true, test: suspend Rig.() -> Unit): Unit = runBlocking {
        fanConsole(fanFile).use { ftp ->
            FakePS5Upload().use { ps5 ->
                ps5.saveTo = ftp
                val job = SupervisorJob()
                val fan = FanController(CoroutineScope(coroutineContext + job), webPort = ps5.port, helperPort = closedPort())
                fan.connect(FtpSettings("127.0.0.1", if (ftpOn) ftp.port else closedPort(), "anonymous", ""))
                assertEquals(FanController.Phase.Ready, fan.phase.value)
                Rig(ftp, ps5, fan, job).apply {
                    if (ftpOn) {
                        assertEquals("the original is backed up when the screen opens", fanFile ?: "none\n", ftp.text(ORIGINAL))
                        assertTrue("can't change after connecting", fan.canChange)
                    }
                    ftp.commands.clear()
                    ps5.requests.clear()
                    test()
                    job.cancel()
                }
            }
        }
    }

    // Backup first, then ask PS5 Upload, then check that it took. A second tap while busy does nothing.
    @Test(timeout = 30_000) fun aChangeIsBackedUpBeforePS5UploadIsAsked() = rig {
        assertEquals(FanSetting.Temperature(70), fan.original.value)
        var copiesWhenAsked: List<String?> = emptyList()
        ps5.onSet = { copiesWhenAsked = ftp.copies().map { ftp.text(it) } }
        fan.setTarget(65)
        fan.setTarget(60)
        settle()
        assertEquals(listOf("v2 70\n"), copiesWhenAsked)
        assertEquals("""{"target_c":65}""", ps5.sets().single().body)
        assertEquals(Notice("Confirmed: your PS5's fan now aims for 65 °C. Backup saved first.", false), fan.notice.value)
        assertNull(fan.step.value)
        ftp.assertFanFileUntouched()
    }

    // Fix 7: loadBackups after a change does not run keepOriginal again, and backUp reuses its
    // snapshot. The Swift reads the fan file 5 times per change (keepOriginal, backUp, check,
    // keepOriginal, read); the port at most 3 (backup, check, reload).
    @Test(timeout = 30_000) fun aChangeReadsTheFanFileAtMostThreeTimes() = rig {
        fan.setTarget(65)
        settle()
        assertEquals(Notice("Confirmed: your PS5's fan now aims for 65 °C. Backup saved first.", false), fan.notice.value)
        val reads = ftp.commands.count { it == "RETR $FAN" }
        assertTrue("fan file read $reads times", reads <= 3)
    }

    // A target above the console's own limit is refused before any backup or request.
    @Test(timeout = 30_000) fun nothingIsHotterThanTheConsolesOwnLimit() = rig {
        assertEquals(80, fan.history.value.last().stock)
        fan.setTarget(81)
        settle()
        assertEquals(Notice("81 °C is hotter than your PS5's own limit of 80 °C.", true), fan.notice.value)
        assertTrue(ps5.sets().isEmpty())
        assertTrue(ftp.commandsStartingWith("STOR").isEmpty())
    }

    // Final audit: Start FTP sends through the app (like FtpBrowser.startServer), to the console's
    // host. A failed send says so and frees the screen; a second tap while sending sends nothing.
    @Test(timeout = 30_000) fun startFtpSendsOnceToTheConsoleAndReportsAFailedSend() = rig(ftpOn = false) {
        val hosts = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val send: suspend (String) -> RunResult = { host -> hosts += host; gate.await(); RunResult(false, "refused") }
        coroutineScope {
            launch { fan.startFTP(send) }
            launch { fan.startFTP(send) }       // the second tap, while the first is still sending
            launch { gate.complete(Unit) }
        }
        settle()
        assertEquals(listOf("127.0.0.1"), hosts)
        assertEquals(Notice("Couldn't send it. Start the ELF loader on the PS5 first (port 9021).", true), fan.notice.value)
        assertNull(fan.step.value)
        assertTrue(fan.ftpOff.value)
    }

    // Final audit: one or two missed readings keep the screen up but marked stale, and changes
    // are locked meanwhile; a good read unlocks them; the third miss in a row leaves Ready.
    @Test(timeout = 60_000) fun missedReadingsLockChangesUntilAGoodRead() = rig {
        val settings = FtpSettings("127.0.0.1", ftp.port, "anonymous", "")
        suspend fun miss() { ps5.down = true; fan.poll(settings) }
        miss()
        assertEquals(FanController.Phase.Ready, fan.phase.value)
        assertTrue(fan.stale.value)
        assertFalse(fan.canChange)
        fan.setTarget(65)
        settle()
        assertTrue(ps5.sets().isEmpty())
        assertTrue(ftp.commandsStartingWith("STOR").isEmpty())

        ps5.down = false
        fan.poll(settings)
        assertFalse(fan.stale.value)
        assertTrue(fan.canChange)

        miss()
        miss()
        assertEquals(FanController.Phase.Ready, fan.phase.value)
        assertTrue(fan.stale.value)
        assertFalse(fan.canChange)
        miss()
        assertTrue(fan.phase.value != FanController.Phase.Ready)
        assertFalse(fan.stale.value)
        assertFalse(fan.canChange)
    }

    // No FTP means no backups, so no changes.
    @Test(timeout = 30_000) fun nothingChangesWithoutFtp() = rig(ftpOn = false) {
        assertTrue(fan.ftpOff.value)
        assertFalse(fan.canChange)
        fan.setTarget(65)
        settle()
        assertTrue(ps5.sets().isEmpty())
    }

    @Test(timeout = 30_000) fun nothingChangesWhenTheBackupFails() = rig {
        ftp.failStor = true
        fan.setTarget(65)
        settle()
        assertTrue(ps5.sets().isEmpty())
        assertEquals(Notice("Couldn't make a backup, so nothing was changed. Check that FTP is running.", true), fan.notice.value)
    }

    // PS5 Upload said yes but the fan still aims for the old target (after a few re-reads).
    @Test(timeout = 30_000) fun aChangeThatDidNotTakeIsReported() = rig {
        ps5.ignoreSet = true
        fan.setTarget(65)
        settle()
        assertEquals(Notice("PS5 Upload accepted it, but the fan still reports 70 °C. Use Undo.", true), fan.notice.value)
    }

    // The fan took it, but the fan file read back over FTP doesn't say "v2 65".
    @Test(timeout = 30_000) fun aChangeNotSavedForAfterARestartIsReported() = rig {
        ps5.saveTo = null
        fan.setTarget(65)
        settle()
        assertEquals(Notice("The fan is set to 65 °C, but the app couldn't confirm it was saved for after a restart.", true),
            fan.notice.value)
    }

    // Undo goes back to the newest dated copy, made just before the last change.
    @Test(timeout = 30_000) fun undoGoesBackToHowItWasBeforeTheLastChange() = rig {
        fan.setTarget(65)
        settle()
        assertEquals(FanSetting.Temperature(70), fan.previous.value)
        fan.undo()
        settle()
        assertEquals("""{"target_c":70}""", ps5.sets().last().body)
        assertEquals("v2 70\n", ftp.text(FAN))
    }

    // No fan file at first: the original is "none", and restoring it hands the fan back to the console.
    @Test(timeout = 30_000) fun restoringAnOriginalWithoutAFanFileHandsTheFanBack() = rig(fanFile = null) {
        assertEquals(FanSetting.ConsoleDefault, fan.original.value)
        fan.restoreOriginal()
        settle()
        assertEquals("""{"stock":true}""", ps5.sets().single().body)
        assertEquals(listOf("none\n"), ftp.copies().map { ftp.text(it) })
        assertEquals(Notice("Your PS5 is back in charge of its own fan.", false), fan.notice.value)
    }
}
