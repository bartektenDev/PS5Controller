package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

const val FAN = "/data/ps5upload/fan_threshold.conf"
const val ORIGINAL = "/data/ps5upload/fan_threshold.conf.ps5controller-backup"
const val COPY = "/data/ps5upload/fan_threshold.conf.before-"

/** A console with PS5 Upload's folder and, unless null, its fan file. */
fun fanConsole(fan: String? = "v2 70\n") = FakeFtp().apply {
    folder("/data/ps5upload")
    if (fan != null) file(FAN, fan.toByteArray())
}

fun FakeFtp.settings() = FtpSettings("127.0.0.1", port, "anonymous", "")
fun FakeFtp.text(path: String) = files[path]?.let { String(it) }
fun FakeFtp.copies() = files.keys.filter { it.startsWith(COPY) && !it.endsWith("-new") }.sorted()

/** The store never writes, renames or deletes the fan file itself: only PS5 Upload does. */
fun FakeFtp.assertFanFileUntouched() {
    val touched = commands.filter { it in listOf("STOR $FAN", "RNFR $FAN", "RNTO $FAN", "DELE $FAN") }
    assertTrue("the app changed the fan file over FTP: $touched", touched.isEmpty())
}

/** Spec: FanStore.swift, with PLAN.md fix 7. */
class FanStoreTest {

    // Written beside the file, read back from there, and only then swapped into place
    // (supervisor decision: safer than the Swift, which reads back after the swap). Written once.
    @Test(timeout = 20_000) fun keepOriginalSavesTheFanFileOnceThroughAStagingName() = runBlocking<Unit> {
        fanConsole().use { ftp ->
            val store = FanStore(ftp.settings())
            val snapshot = store.keepOriginal()
            assertEquals("v2 70\n", ftp.text(ORIGINAL))
            assertEquals("v2 70\n", snapshot.target?.let { String(it) })
            assertEquals("v2 70\n", snapshot.original?.let { String(it) })    // fix 7: the snapshot includes what it wrote
            val stor = ftp.commands.indexOf("STOR $ORIGINAL.ps5controller-new")
            val back = ftp.commands.indexOf("RETR $ORIGINAL.ps5controller-new")
            val rnto = ftp.commands.indexOf("RNTO $ORIGINAL")
            assertTrue(ftp.commands.toString(), stor >= 0 && stor < back && back < rnto)

            ftp.file(FAN, "v2 60\n".toByteArray())
            ftp.commands.clear()
            assertEquals("v2 70\n", store.keepOriginal().original?.let { String(it) })
            assertTrue(ftp.commandsStartingWith("STOR").isEmpty())
            assertEquals("v2 70\n", ftp.text(ORIGINAL))
            ftp.assertFanFileUntouched()
        }
    }

    // Fix 7: backUp reuses keepOriginal's snapshot, so the fan file is read once. The copy is
    // named after the date in UTC (yyyyMMdd-HHmmss-SSS), whatever the phone's time zone, so a
    // change of zone or winter time never reorders the copies (final audit decision).
    @Test(timeout = 20_000) fun backUpReadsTheFanFileOnceAndSavesADatedCopy() = runBlocking<Unit> {
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))     // UTC+14: local time would show
        try { fanConsole().use { ftp ->
            val date = Date(1_765_432_109_876)
            val name = FanStore(ftp.settings()).backUp(date)
            val utc = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val expected = "fan_threshold.conf.before-" + utc.format(date)
            assertEquals("fan_threshold.conf.before-20251211-054829-876", expected)
            assertEquals(expected, name)
            assertEquals("v2 70\n", ftp.text("/data/ps5upload/$expected"))
            assertEquals("v2 70\n", ftp.text(ORIGINAL))
            assertEquals(1, ftp.commands.count { it == "RETR $FAN" })
            val back = ftp.commands.indexOf("RETR /data/ps5upload/$expected.ps5controller-new")
            assertTrue("not read back before the swap", back >= 0 && back < ftp.commands.indexOf("RNTO /data/ps5upload/$expected"))
            ftp.assertFanFileUntouched()
        } } finally { TimeZone.setDefault(zone) }
    }

    // Fix 7: after a successful backup only the newest 20 dated copies remain. The original stays.
    @Test(timeout = 30_000) fun afterABackupOnlyTheNewest20DatedCopiesRemain() = runBlocking<Unit> {
        fanConsole().use { ftp ->
            ftp.file(ORIGINAL, "v2 65\n".toByteArray())
            val old = (0 until 25).map { "${COPY}20250101-000000-%03d".format(it) }
            old.forEach { ftp.file(it, "v2 6${it.last()}\n".toByteArray()) }
            val name = FanStore(ftp.settings()).backUp(Date(1_765_432_109_876))
            assertEquals(old.takeLast(19) + "/data/ps5upload/$name", ftp.copies())
            assertEquals("v2 65\n", ftp.text(ORIGINAL))
            assertEquals("v2 70\n", ftp.text(FAN))
            ftp.assertFanFileUntouched()
        }
    }

    // Supervisor decision: pruning never deletes the copy just written, even when the phone's
    // clock is behind and 20 newer-named copies exist. The 19 newest others stay with it.
    @Test(timeout = 30_000) fun pruningNeverDeletesTheCopyJustWritten() = runBlocking<Unit> {
        fanConsole().use { ftp ->
            ftp.file(ORIGINAL, "v2 65\n".toByteArray())
            val newer = (0 until 25).map { "${COPY}20250101-000000-%03d".format(it) }
            newer.forEach { ftp.file(it, "v2 60\n".toByteArray()) }
            val name = FanStore(ftp.settings()).backUp(Date(1_577_000_000_000))    // December 2019
            assertEquals("v2 70\n", ftp.text("/data/ps5upload/$name"))
            assertEquals(listOf("/data/ps5upload/$name") + newer.takeLast(19), ftp.copies())
            assertEquals("v2 65\n", ftp.text(ORIGINAL))
        }
    }

    // A corrupt staging write never becomes the original: it throws and no original exists,
    // so the next open tries again.
    @Test(timeout = 20_000) fun aCorruptOriginalIsNeverPutInPlace() = runBlocking<Unit> {
        fanConsole().use { ftp ->
            ftp.shortStor = true
            try {
                FanStore(ftp.settings()).keepOriginal(); fail("a short original counted as a backup")
            } catch (e: FtpException) { }
            assertNull(ftp.text(ORIGINAL))
            assertTrue(ftp.commands.toString(), ftp.commands.none { it == "RNTO $ORIGINAL" })
            ftp.assertFanFileUntouched()

            ftp.shortStor = false
            assertEquals("v2 70\n", FanStore(ftp.settings()).keepOriginal().original?.let { String(it) })
            assertEquals("v2 70\n", ftp.text(ORIGINAL))
        }
    }

    // A copy that doesn't read back the same is a failed backup: it throws, and nothing is pruned.
    @Test(timeout = 20_000) fun aBackupThatDoesNotReadBackTheSameFailsAndDeletesNothing() = runBlocking<Unit> {
        fanConsole().use { ftp ->
            ftp.file(ORIGINAL, "v2 65\n".toByteArray())
            (0 until 25).forEach { ftp.file("${COPY}20250101-000000-%03d".format(it), "v2 60\n".toByteArray()) }
            ftp.shortStor = true
            try {
                FanStore(ftp.settings()).backUp(Date(1_765_432_109_876)); fail("a short copy counted as a backup")
            } catch (e: FtpException) {
                assertTrue(e.message, e.message!!.startsWith("The PS5 didn't save fan_threshold.conf.before-"))
                assertTrue(ftp.copies().none { ftp.text(it) == "v2 " })     // the short copy was not swapped in
            }
            assertTrue(ftp.commandsStartingWith("DELE").toString(), ftp.commandsStartingWith("DELE").isEmpty())
            assertEquals("v2 65\n", ftp.text(ORIGINAL))
        }
    }
}
