package com.ps5controller.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Spec: EssentialsScreen.swift Package.essential / Package.more, and PLAN.md (bundle all 12, not ftpsrv-ps4). */
class PackageTest {

    private fun rows(list: List<Package>) = list.map { listOf(it.file, it.name, it.detail) }

    @Test fun essentialMatchesSwiftInOrder() = assertEquals(listOf(
        listOf("pldmgr_v0.6.6", "Payload Manager 0.6.6", "Manage and launch payloads from a web page."),
        listOf("kstuff-ng-1.04", "kstuff-ng 1.04", "Kernel patches that many homebrew apps need."),
        listOf("ftpsrv-ps5", "FTP Server", "Browse the PS5's files. Used by the FTP screen."),
        listOf("shadowmountplus", "ShadowMount+", "Finds and mounts your game folders and images."),
        listOf("ps5upload", "PS5 Upload", "Receives fast transfers from the PS5 Upload computer app."),
        listOf("bfpilot", "BFpilot", "File manager you use from a web browser."),
    ), rows(Package.essential))

    @Test fun moreMatchesSwiftInOrder() = assertEquals(listOf(
        listOf("ps5-client", "Remote Service", "Lets this phone act as a controller."),
        listOf("GhosttoothAPI", "Ghosttooth", "Bluetooth pairing service."),
        listOf("patch-bundle-loader-prospero_gta6_mods", "GTA 6 Mods Loader", "Loads the GTA 6 patch bundle."),
        listOf("airplay-installer", "AirPlay", "Stream from an Apple device to the PS5. Needs elfldr 0.25 or newer."),
        listOf("liveshell", "LiveShell", "Animated wallpapers and profile pictures on the PS5 home screen."),
        listOf("ytps5", "YouTube Mod (ytps5)", "YouTube app mod with ad block, SponsorBlock and extra settings."),
    ), rows(Package.more))

    // Every listed file exists in extras/ and is a real ELF (so fix 1 never refuses a bundled one);
    // the only extras file left out is ftpsrv-ps4.elf. Gradle runs tests from android/protocol.
    @Test fun everyPackageIsABundledElfAndOnlyFtpsrvPs4IsLeftOut() {
        val extras = File("../../PS5Controller/extras")
        val files = (Package.essential + Package.more).map { "${it.file}.elf" }
        for (name in files) {
            val head = File(extras, name).inputStream().use { it.readNBytes(4) }
            assertArrayEquals(name, byteArrayOf(0x7F, 0x45, 0x4C, 0x46), head)
        }
        assertEquals(setOf("ftpsrv-ps4.elf"), extras.list()!!.toSet() - files.toSet())
    }
}
