package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ElfReplyTest {
    private fun upload(reply: String, close: Boolean) = runBlocking {
        FakeLoader { s -> s.readToEnd(); s.getOutputStream().write(reply.toByteArray()); if (close) s.close() }.use {
            uploadELF(elf(), host = "127.0.0.1", port = it.port)
        }
    }

    @Test(timeout = 10_000) fun errReplyIsAFailure() {
        for (close in listOf(true, false))   // loader hangs up, or leaves the connection open
            assertEquals(RunResult(false, "The ELF loader refused it: ERR unsupported payload format"),
                upload("ERR unsupported payload format\n", close))
        assertEquals(RunResult(true, null), upload("[payload] ERR later in the log\n", true))
    }

    @Test fun readELFStopsAfterFourBytesOfAWrongFile() {
        val wrong = ByteArray(1000) { 1 }.inputStream()
        assertEquals(4, readELF(wrong).size)
        assertEquals(996, wrong.available())
        assertArrayEquals(elf(), readELF(elf().inputStream()))
        assertEquals(4, readELF(byteArrayOf(0x7F).inputStream()).size)
    }
}
