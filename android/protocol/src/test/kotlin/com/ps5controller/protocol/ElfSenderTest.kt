package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Spec: ELFSender.swift and ConsoleLink.uploadELF(data:to:), plus PLAN.md fix 1
 * (refuse data without the ELF magic 7F 45 4C 46, before any socket).
 */
class ElfSenderTest {

    private fun ms(start: Long) = (System.nanoTime() - start) / 1_000_000

    // The loader reads the ELF until EOF, so the phone must half-close after the last byte
    // (Swift: .finalMessage, isComplete: true) while still reading. Exact bytes, nothing added.
    @Test(timeout = 10_000) fun uploadSendsExactBytesThenHalfCloses() = runBlocking<Unit> {
        val payload = elf(300_000)
        FakeLoader { s -> received.complete(s.readToEnd()); s.getOutputStream().write("[elfldr] ok\n".toByteArray()); s.close() }.use { loader ->
            val result = uploadELF(payload, host = "127.0.0.1", port = loader.port)
            assertArrayEquals(payload, loader.received.get(5, TimeUnit.SECONDS))
            assertEquals(RunResult(ok = true, error = null), result)
            assertEquals(1, loader.connections)
        }
    }

    // Fix 1: not an ELF -> refused with this text, and no connection is made.
    @Test(timeout = 10_000) fun uploadRefusesNonElfBeforeAnySocket() = runBlocking<Unit> {
        FakeLoader { s -> s.close() }.use { loader ->
            val notElf = listOf(
                byteArrayOf(),
                byteArrayOf(0x7F, 0x45, 0x4C),                       // too short
                "MZ\u0090\u0000 a Windows file".toByteArray(),
                "ELF\u007F wrong order".toByteArray(),
                byteArrayOf(0x7F, 0x45, 0x4C, 0x47, 0, 0, 0, 0),     // one byte off
            )
            for (data in notElf) {
                assertEquals(data.toList().toString(), RunResult(ok = false, error = "That isn't an ELF file."),
                    uploadELF(data, host = "127.0.0.1", port = loader.port))
            }
            Thread.sleep(200)
            assertEquals(0, loader.connections)
        }
    }

    // ConsoleLink.uploadELF: an empty host is not sent anywhere.
    @Test(timeout = 10_000) fun uploadWithoutPS5() = runBlocking<Unit> {
        assertEquals(RunResult(ok = false, error = "No PS5 selected. Use Scan Network first."), uploadELF(elf(), host = ""))
    }

    // Any send failure gives the Swift text. Uses the real port 9021; skipped if it is busy here.
    @Test(timeout = 10_000) fun uploadRefusedGivesTheSwiftText() = runBlocking<Unit> {
        assumeTrue("port 9021 busy", runCatching { ServerSocket(9021, 50, InetAddress.getByName("127.0.0.1")).close() }.isSuccess)
        assertEquals(
            RunResult(ok = false, error = "Couldn't reach the ELF loader on 127.0.0.1:9021. Is it running on the PS5?"),
            uploadELF(elf(), host = "127.0.0.1"),
        )
    }

    // Connection refused: false at once (Swift gives up on .waiting/.failed), not after the 8 s connect timeout.
    @Test(timeout = 10_000) fun sendRefusedIsFalseQuickly() = runBlocking<Unit> {
        val closedPort = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val start = System.nanoTime()
        assertFalse(ElfSender.deliver(elf(), host = "127.0.0.1", port = closedPort, reply = AtomicReference("")))
        assertTrue("took ${ms(start)} ms", ms(start) < 2000)
    }

    // The loader closes after the payload ran: success right away, without the 2 s wait.
    @Test(timeout = 10_000) fun sendTrueAsSoonAsLoaderCloses() = runBlocking<Unit> {
        FakeLoader { s -> received.complete(s.readToEnd()); s.getOutputStream().write("done\n".toByteArray()); s.close() }.use { loader ->
            val start = System.nanoTime()
            assertTrue(ElfSender.deliver(elf(), host = "127.0.0.1", port = loader.port, reply = AtomicReference("")))
            assertTrue("took ${ms(start)} ms", ms(start) < 1500)
        }
    }

    // Payload still running and logging: success about 2 s after the bytes went out, and the phone
    // does not hang up (hanging up "can kill the payload the next time it prints"). It keeps reading:
    // 16 MB of log output must flow, otherwise the payload blocks on its next print.
    @Test(timeout = 20_000) fun sendLeavesConnectionOpenAndKeepsReading() = runBlocking<Unit> {
        val open = CompletableFuture<Socket>()
        FakeLoader { s -> received.complete(s.readToEnd()); open.complete(s) }.use { loader ->
            val start = System.nanoTime()
            assertTrue(ElfSender.deliver(elf(), host = "127.0.0.1", port = loader.port, reply = AtomicReference("")))
            assertTrue("took ${ms(start)} ms", ms(start) in 1500..5000)

            val socket = open.get(1, TimeUnit.SECONDS)
            val logged = CompletableFuture<Unit>()
            thread(isDaemon = true) {
                runCatching {
                    val line = "[payload] still running, printing a log line\n".toByteArray()
                    val out = socket.getOutputStream()
                    var total = 0
                    while (total < 16_000_000) { out.write(line); total += line.size }
                    out.flush()
                }.fold({ logged.complete(Unit) }, { logged.completeExceptionally(it) })
            }
            logged.get(8, TimeUnit.SECONDS)   // throws if the phone closed (reset) or stopped reading (timeout)
            socket.close()
        }
    }

    // The loader dies mid-transfer (reset): false, not "sent".
    @Test(timeout = 15_000) fun sendResetMidTransferIsFalse() = runBlocking<Unit> {
        FakeLoader { s -> s.setSoLinger(true, 0); s.close() }.use { loader ->
            assertFalse(ElfSender.deliver(elf(16_000_000), host = "127.0.0.1", port = loader.port, reply = AtomicReference("")))
        }
    }
}
