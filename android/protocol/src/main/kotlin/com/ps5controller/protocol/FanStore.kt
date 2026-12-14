package com.ps5controller.protocol

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What a fan file on the PS5 says. */
sealed interface FanSetting {
    data class Temperature(val celsius: Int) : FanSetting   // the fan aims to hold the console at this many °C
    data object ConsoleDefault : FanSetting                 // no custom target: the PS5 decides

    companion object {
        /** PS5 Upload accepts "v2 <°C>" in this range and ignores anything else. */
        val RANGE = 45..85

        fun parse(file: ByteArray?): FanSetting {
            val words = String(file ?: ByteArray(0), Charsets.UTF_8).split(Regex("\\s+")).filter { it.isNotEmpty() }
            val value = if (words.size >= 2 && words[0] == "v2") words[1].toIntOrNull() else null
            return if (value != null && value in RANGE) Temperature(value) else ConsoleDefault
        }
    }
}

/**
 * Backups of PS5 Upload's fan file (`/data/ps5upload/fan_threshold.conf`), made over
 * FTP before anything changes it. This never edits the fan file itself.
 */
class FanStore(private val ftp: FtpSettings) {
    class Snapshot(
        val folderExists: Boolean = false,
        val target: ByteArray? = null,          // null = no file
        val original: ByteArray? = null,        // null = not backed up yet
        val copies: List<String> = emptyList(), // dated backups, oldest first
        val previous: ByteArray? = null,        // the newest dated backup
    )

    suspend fun read(): Snapshot = session { snapshot(it) }

    /** Makes the one-time original backup if there isn't one yet. Returns what is there afterwards. */
    suspend fun keepOriginal(): Snapshot = session { keepOriginal(it) }

    /**
     * Call before every change: saves a new dated copy of the file as it is right now
     * (and the original, the first time), then drops all but the newest [KEPT] dated copies.
     */
    suspend fun backUp(at: Date = Date()): String = session { client ->
        val now = keepOriginal(client)
        // UTC, so names still sort by age across a time zone or daylight saving change.
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val name = COPY_PREFIX + stamp.format(at)
        write(now.target ?: NO_FILE, name, client)
        // Never the copy just written, even if the phone's clock makes it look old.
        try {
            (now.copies - name).dropLast(KEPT - 1).forEach { client.deleteFile(path(it)) }
        } catch (e: FtpException) {
            // The backup is saved; extra old copies must not block the change.
        }
        name
    }

    private suspend fun keepOriginal(client: FtpClient): Snapshot {
        val now = snapshot(client)
        if (now.original != null) return now
        if (!now.folderExists) client.makeFolder(FOLDER)
        val contents = now.target ?: NO_FILE
        write(contents, ORIGINAL_NAME, client)
        return Snapshot(true, now.target, contents, now.copies, now.previous)
    }

    private suspend fun snapshot(client: FtpClient): Snapshot {
        // Look before reading, so a network error is never mistaken for "no file".
        if (client.list("/data").none { it.name == "ps5upload" && it.isFolder }) return Snapshot()
        val names = client.list(FOLDER).map { it.name }.toSet()

        suspend fun contents(name: String) = if (name in names) fetch(client, name) else null
        val copies = names.filter { it.startsWith(COPY_PREFIX) && !it.endsWith("-new") }.sorted()
        return Snapshot(true, contents(TARGET_NAME), contents(ORIGINAL_NAME), copies, copies.lastOrNull()?.let { contents(it) })
    }

    private suspend fun fetch(client: FtpClient, name: String): ByteArray {
        val (data, complete) = client.read(path(name), 4096)
        if (!complete) throw FtpException("$name is much bigger than expected.")
        return data
    }

    /** Writes beside the file and reads it back, only then swaps it into place, and reads it back again. */
    private suspend fun write(contents: ByteArray, name: String, client: FtpClient) {
        val staging = "$name.ps5controller-new"
        suspend fun check(saved: String) {
            if (!client.read(path(saved), 4096).first.contentEquals(contents)) throw FtpException("The PS5 didn't save $name correctly.")
        }
        client.upload({ contents.inputStream() }, path(staging))
        check(staging)
        client.rename(path(staging), path(name))
        check(name)
    }

    private fun path(name: String) = "$FOLDER/$name"

    private suspend fun <T> session(work: suspend (FtpClient) -> T): T = FtpClient(ftp).use {
        it.logIn()
        work(it)
    }

    private companion object {
        const val FOLDER = "/data/ps5upload"
        const val TARGET_NAME = "fan_threshold.conf"
        /** How the file was the very first time. Written once, never overwritten. */
        const val ORIGINAL_NAME = "fan_threshold.conf.ps5controller-backup"
        /** A dated copy is added before every change. */
        const val COPY_PREFIX = "fan_threshold.conf.before-"
        const val KEPT = 20
        /** What a backup holds when there was no fan file. */
        val NO_FILE = "none\n".toByteArray()
    }
}
