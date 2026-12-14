package com.ps5controller.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Owner feature (not in iOS): the Packages button turns green "Sent" when the payload went out by any route.
 * The routes hand different byte arrays to Link.uploadELF, so the key must depend on the content only.
 */
class PayloadKeyTest {
    @get:Rule val tmp = TemporaryFolder()

    // SHA-256 as 64 lowercase hex digits; "abc" has 0x00 and 0x03 bytes, so a missing zero pad shows.
    @Test fun keyIsTheSha256HexOfTheContent() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", payloadKey("abc".toByteArray()))
        val elf = File("../app/src/main/assets/ps5-client.elf").readBytes()
        assertEquals(payloadKey(elf), payloadKey(elf.copyOf()))   // a fresh read of the same file
        assertNotEquals(payloadKey(elf), payloadKey(elf.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() }))
    }

    // Packages sends the raw asset; the Uploader sends readELF(stream); the Autoloader sends its stored copy.
    // All three must give the key the Packages row looks up.
    @Test(timeout = 15_000) fun everyRouteGivesThePackagesKey() {
        val asset = File("../app/src/main/assets/ps5-client.elf")
        val packages = payloadKey(asset.readBytes())

        assertEquals("uploader", packages, payloadKey(asset.inputStream().use { readELF(it) }))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val loader = Autoloader(File(tmp.root, "Autoload"), scope)
            loader.add(listOf("ps5-client.elf" to { asset.inputStream() }))
            val sent = AtomicReference<ByteArray>()
            loader.run { sent.set(it); RunResult(true, null) }
            val end = System.currentTimeMillis() + 10_000
            while (loader.runsEnded.value == 0 && System.currentTimeMillis() < end) Thread.sleep(20)
            assertEquals("autoloader", packages, payloadKey(sent.get()))
        } finally {
            scope.cancel()
        }
    }
}
