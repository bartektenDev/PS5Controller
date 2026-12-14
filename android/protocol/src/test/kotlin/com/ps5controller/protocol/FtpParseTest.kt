package com.ps5controller.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec: FTPClient.swift (parseListing, the PASV reply in openDataConnection, FTPEntry),
 * FTPBrowser.swift (freeName, FTPItem.isProtected / isSystem).
 */
class FtpParseTest {

    // parseListing: 8 fields then the name (spaces kept); "name -> target" cut for shortcuts, the
    // target kept in `target` as the server wrote it ("" for anything else);
    // ".", "..", names with "/" and short lines dropped; CRLF endings (ftpsrv sends them);
    // sizes above 2 GB; `changed` is fields 6-8 joined by one space.
    @Test fun parseListingReadsPS5Lines() {
        val text = "total 12\r\n" +
            "drwxr-xr-x   2 0 0        512 Dec 11 04:02 .\r\n" +
            "drwxr-xr-x   2 0 0        512 Dec 11 04:02 ..\r\n" +
            "-rw-r--r--   1 0 0 5000000000 Jan 01  2024 big game.pkg\r\n" +
            "lrwxr-xr-x   1 0 0         11 Dec 11 04:02 sdcard -> /mnt/sdcard\r\n" +
            "crw-rw-rw-   1 0 0          0 Dec 11 04:02 null\r\n" +
            "-rw-r--r--   1 0 0         10 Dec 11 04:02 a/b\r\n" +
            "\r\n" +
            "drwxr-xr-x   3 0 0        512 Mar 05 10:00 data\r\n"
        val entries = FtpClient.parseListing(text)
        assertEquals(
            listOf(
                FtpEntry("data", isFolder = true, size = 512, permissions = "drwxr-xr-x", changed = "Mar 05 10:00"),
                FtpEntry("sdcard", isFolder = true, size = 11, permissions = "lrwxr-xr-x", changed = "Dec 11 04:02", target = "/mnt/sdcard"),
                FtpEntry("big game.pkg", isFolder = false, size = 5_000_000_000, permissions = "-rw-r--r--", changed = "Jan 01 2024"),
                FtpEntry("null", isFolder = false, size = 0, permissions = "crw-rw-rw-", changed = "Dec 11 04:02"),
            ),
            entries,
        )
        assertTrue(entries[1].isLink)
        assertFalse(entries[0].isLink)
        assertTrue(entries[3].isSpecial)     // b, c, p, s: reading it can hang the console
        assertFalse(entries[2].isSpecial)
    }

    // Folders first, then names like Finder (localizedStandardCompare): case-insensitive, numbers by value.
    @Test fun parseListingSortsFoldersFirstThenNaturalOrder() {
        val text = listOf(
            "-rw-r--r-- 1 0 0 1 Dec 11 04:02 file10.txt",
            "drwxr-xr-x 1 0 0 1 Dec 11 04:02 Zeta",
            "-rw-r--r-- 1 0 0 1 Dec 11 04:02 File2.txt",
            "-rw-r--r-- 1 0 0 1 Dec 11 04:02 b",
            "drwxr-xr-x 1 0 0 1 Dec 11 04:02 alpha",
            "-rw-r--r-- 1 0 0 1 Dec 11 04:02 a.txt",
        ).joinToString("\r\n")
        assertEquals(listOf("alpha", "Zeta", "a.txt", "b", "File2.txt", "file10.txt"), FtpClient.parseListing(text).map { it.name })
    }

    // PASV: only the port is used, p1 * 256 + p2; spaces around numbers are fine; anything but
    // six numbers 0-255 inside the parentheses is refused (null; the client then says "Couldn't understand: ...").
    @Test fun pasvPort() {
        assertEquals(2123, FtpClient.pasvPort("227 Entering Passive Mode (192,168,100,13,8,75)."))
        assertEquals(1025, FtpClient.pasvPort("227 Entering Passive Mode ( 127, 0, 0, 1, 4, 1 )"))
        assertNull(FtpClient.pasvPort("227 Entering Passive Mode (127,0,0,1,300,1)"))
        assertNull(FtpClient.pasvPort("227 Entering Passive Mode (127,0,0,1,4)"))
        assertNull(FtpClient.pasvPort("227 Entering Passive Mode"))
    }

    // freeName: "game.elf" -> "game copy.elf" -> "game copy 2.elf", case-insensitive, extension kept
    // (NSString.pathExtension: last dot only; none for folders; none for a leading dot).
    @Test fun freeName() {
        assertEquals("game.elf", FtpBrowser.freeName("game.elf", isFolder = false, existing = listOf("other.elf")))
        assertEquals("game copy.elf", FtpBrowser.freeName("game.elf", isFolder = false, existing = listOf("GAME.ELF")))
        assertEquals("game copy 3.elf", FtpBrowser.freeName("game.elf", isFolder = false, existing = listOf("game.elf", "game copy.elf", "Game Copy 2.ELF")))
        assertEquals("archive.tar copy.gz", FtpBrowser.freeName("archive.tar.gz", isFolder = false, existing = listOf("archive.tar.gz")))
        assertEquals("my.folder copy", FtpBrowser.freeName("my.folder", isFolder = true, existing = listOf("my.folder")))
        assertEquals("README copy", FtpBrowser.freeName("README", isFolder = false, existing = listOf("README")))
        assertEquals(".bashrc copy", FtpBrowser.freeName(".bashrc", isFolder = false, existing = listOf(".bashrc")))
    }

    // FTPItem: top-level folders, mounted drives and /dev/... are protected; isSystem matches whole path parts only.
    @Test fun protectedAndSystemPaths() {
        fun item(path: String) = FtpItem(FtpEntry(path.substringAfterLast('/'), isFolder = true, size = 0), path)
        for (p in listOf("/data", "/user", "/mnt/usb0", "/mnt/ext0", "/dev/null")) assertTrue(p, item(p).isProtected)
        for (p in listOf("/data/x", "/mnt/usb0/games", "/user/app")) assertFalse(p, item(p).isProtected)
        assertEquals("/data", item("/data/x").parent)
        assertEquals("/", item("/data").parent)
        for (p in listOf("/system", "/system_ex/app", "/preinst2", "/original_user/x")) assertTrue(p, item(p).isSystem)
        for (p in listOf("/systemx", "/data/system", "/user/app")) assertFalse(p, item(p).isSystem)
    }
}
