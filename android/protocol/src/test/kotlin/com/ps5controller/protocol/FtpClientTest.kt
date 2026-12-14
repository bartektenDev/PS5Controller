package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Spec: FTPClient.swift (actor FTPClient) against [FakeFtp]. One client per operation:
 * FtpClient(FtpSettings(...)), logIn(), the operation, close().
 */
class FtpClientTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ftp = FakeFtp()

    @After fun tearDown() = ftp.close()

    private suspend fun <T> FakeFtp.client(block: suspend (FtpClient) -> T): T =
        FtpClient(FtpSettings(host = "127.0.0.1", port = port, username = "anonymous", password = "")).use { it.logIn(); block(it) }

    /** Runs [block], which must fail with an FtpException; returns its message. */
    private suspend fun ftpError(block: suspend () -> Unit): String {
        try { block() } catch (e: FtpException) { return e.message ?: "" }
        fail("expected an FtpException"); return ""
    }

    // The data connection goes to the address already in use, not the one in the PASV reply
    // ("some servers report a wrong one"). 192.0.2.1 is unroutable: using it would fail or time out.
    @Test(timeout = 15_000) fun dataGoesToControlHostNotPasvAddress() = runBlocking<Unit> {
        FakeFtp(pasvHost = "192,0,2,1").use { wrong ->
            wrong.file("/data/a.txt", "a".toByteArray())
            assertEquals(listOf("data"), wrong.client { it.list("/") }.map { it.name })
        }
    }

    // No command carries a line break (Swift: "Names can't contain line breaks."), checked before
    // anything is sent, so a name can't smuggle a second command such as DELE.
    @Test(timeout = 15_000) fun lineBreaksInNamesAreRefusedBeforeSending() = runBlocking<Unit> {
        ftp.file("/data/keep.txt", "keep".toByteArray())
        ftp.file("/data/a.txt", "a".toByteArray())
        ftp.client { c ->
            for (smuggled in listOf("\r\nDELE /data/keep.txt", "\nDELE /data/keep.txt", "\rDELE /data/keep.txt")) {
                assertEquals("Names can't contain line breaks.", ftpError { c.deleteFile("/data/x$smuggled") })
                assertEquals("Names can't contain line breaks.", ftpError { c.makeFolder("/data/x$smuggled") })
                assertEquals("Names can't contain line breaks.", ftpError { c.rename("/data/a.txt", "/data/b$smuggled") })
            }
        }
        assertTrue(ftp.commandsStartingWith("DELE").isEmpty())
        assertTrue(ftp.commandsStartingWith("MKD").isEmpty())
        assertTrue(ftp.commandsStartingWith("RNTO").isEmpty())
        assertArrayEquals("keep".toByteArray(), ftp.files["/data/keep.txt"])
        assertTrue("/data/a.txt" in ftp.files)
    }

    // A transfer is done only when the server answers 2xx after the data: a download cut short
    // (426) and an upload the server could not keep (452) are errors, not successes.
    @Test(timeout = 15_000) fun transferNeedsTheFinalReply() = runBlocking<Unit> {
        ftp.file("/data/save.bin", elf(100_000))
        ftp.abortRetr = true
        val message = ftpError { ftp.client { it.download("/data/save.bin", File(tmp.root, "save.bin")) } }
        assertTrue(message, message.startsWith("Server said: 426"))

        ftp.failStor = true
        val source = File(tmp.root, "up.bin").apply { writeBytes(elf(100_000)) }
        val refused = ftpError { ftp.client { it.upload(source, "/data/up.bin") } }
        assertTrue(refused, refused.startsWith("Server said: 452"))
    }

    // deleteFolder tries DELE first: on the PS5 that removes a shortcut (even to a folder) without
    // touching its target. Only "not permitted" / "not empty" / "is a directory" means a real
    // folder to empty first, child by child, then RMD.
    @Test(timeout = 15_000) fun deleteFolderRemovesShortcutsNotTheirTargets() = runBlocking<Unit> {
        ftp.file("/data/keep/precious.txt", "mine".toByteArray())
        ftp.link("/data/toplink", "/data/keep")
        ftp.file("/data/real/a.txt", "a".toByteArray())
        ftp.file("/data/real/sub/b.txt", "b".toByteArray())
        ftp.link("/data/real/shortcut", "/data/keep")

        ftp.client { it.deleteFolder("/data/toplink") }
        ftp.client { it.deleteFolder("/data/real") }

        assertFalse("/data/toplink" in ftp.links)
        assertTrue(ftp.files.keys.none { it.startsWith("/data/real") } && ftp.folders.none { it.startsWith("/data/real") })
        assertTrue(ftp.links.isEmpty())
        assertArrayEquals("mine".toByteArray(), ftp.files["/data/keep/precious.txt"])
        assertTrue(ftp.commands.none { it.startsWith("CWD /data/toplink") || it.startsWith("CWD /data/real/shortcut") })
        assertEquals(listOf("RMD /data/real/sub", "RMD /data/real"), ftp.commandsStartingWith("RMD"))
    }

    // Copying a folder: MKD the copy, then each child; devices (c, b, p, s) are skipped because
    // reading them can hang or crash the console. The phone's temporary file is removed.
    @Test(timeout = 15_000) fun copyFolderSkipsDevicesAndLeavesNoTempFile() = runBlocking<Unit> {
        ftp.file("/data/dev/ok.txt", elf(70_000))
        ftp.device("/data/dev/null")
        val temp = tmp.newFolder("cache")
        ftp.client { it.copy("/data/dev", isFolder = true, destination = "/data/dev copy", tempDir = temp) }
        assertArrayEquals(elf(70_000), ftp.files["/data/dev copy/ok.txt"])
        assertTrue(ftp.commands.none { it == "RETR /data/dev/null" })
        assertFalse("/data/dev copy/null" in ftp.devices)
        assertTrue(temp.walk().none { it.isFile })
    }
}
