package com.ps5controller.protocol

import java.security.MessageDigest

/** A payload that ships inside the app (EssentialsScreen.swift); [file] is the asset name without ".elf". */
data class Package(val file: String, val name: String, val detail: String, val symbol: String) {
    companion object {
        val essential = listOf(
            Package("pldmgr_v0.6.6", "Payload Manager 0.6.6", "Manage and launch payloads from a web page.", "▦"),
            Package("kstuff-ng-1.04", "kstuff-ng 1.04", "Kernel patches that many homebrew apps need.", "⚙"),
            Package("ftpsrv-ps5", "FTP Server", "Browse the PS5's files. Used by the FTP screen.", "▤"),
            Package("shadowmountplus", "ShadowMount+", "Finds and mounts your game folders and images.", "⛁"),
            Package("ps5upload", "PS5 Upload", "Receives fast transfers from the PS5 Upload computer app.", "⇧"),
            Package("bfpilot", "BFpilot", "File manager you use from a web browser.", "◍"),
        )
        val more = listOf(
            Package("ps5-client", "Remote Service", "Lets this phone act as a controller.", "✜"),
            Package("GhosttoothAPI", "Ghosttooth", "Bluetooth pairing service.", "✺"),
            Package("patch-bundle-loader-prospero_gta6_mods", "GTA 6 Mods Loader", "Loads the GTA 6 patch bundle.", "✎"),
            Package("airplay-installer", "AirPlay", "Stream from an Apple device to the PS5. Needs elfldr 0.25 or newer.", "▷"),
            Package("liveshell", "LiveShell", "Animated wallpapers and profile pictures on the PS5 home screen.", "✦"),
            Package("ytps5", "YouTube Mod (ytps5)", "YouTube app mod with ad block, SponsorBlock and extra settings.", "▶"),
        )
    }
}

/** Identifies a payload by its content, however it was sent (button, autoloader copy, Remote). */
fun payloadKey(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
