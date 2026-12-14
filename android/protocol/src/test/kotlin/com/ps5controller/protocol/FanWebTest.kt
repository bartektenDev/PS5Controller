package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Spec: FanStore.swift (FanSetting) and FanWeb.swift; PLAN.md step 6 test "FanSetting range". */
class FanWebTest {

    // PS5 Upload accepts "v2 <°C>" for 45...85 and ignores anything else, so anything else
    // (including "v2 90") means the console decides.
    @Test fun fanSettingIsATemperatureOnlyForV2From45To85() {
        assertEquals(45..85, FanSetting.RANGE)
        fun parse(text: String?) = FanSetting.parse(text?.toByteArray())
        assertEquals(FanSetting.Temperature(70), parse("v2 70\n"))
        assertEquals(FanSetting.Temperature(45), parse("v2 45"))
        assertEquals(FanSetting.Temperature(85), parse("  v2\t85 \n"))
        assertEquals(FanSetting.ConsoleDefault, parse("v2 90\n"))
        assertEquals(FanSetting.ConsoleDefault, parse("v2 86"))
        assertEquals(FanSetting.ConsoleDefault, parse("v2 44"))
        assertEquals(FanSetting.ConsoleDefault, parse("v2 -60"))
        assertEquals(FanSetting.ConsoleDefault, parse("v1 70"))
        assertEquals(FanSetting.ConsoleDefault, parse("v2 seventy"))
        assertEquals(FanSetting.ConsoleDefault, parse("none\n"))
        assertEquals(FanSetting.ConsoleDefault, parse(""))
        assertEquals(FanSetting.ConsoleDefault, parse(null))
    }

    // FanWeb.parse: status and body only once the whole reply is in.
    @Test fun httpReplyIsParsedOnlyWhenComplete() {
        fun parse(text: String, finished: Boolean) =
            FanWeb.parse(text.toByteArray(), finished)?.let { (status, body) -> status to String(body) }
        val head = "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n"
        assertNull(parse("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n", false))      // headers not finished
        assertNull(parse(head + "abc", false))                                       // body short
        assertNull(parse(head + "abc", true))                                        // closed early: still incomplete
        assertEquals(200 to "abcde", parse(head + "abcde", false))
        assertEquals(200 to "abcde", parse(head + "abcdefg", false))                 // extra bytes dropped
        assertEquals(401 to "{}", parse("HTTP/1.1 401 X\r\ncontent-length:  2 \r\n\r\n{}", false))
        assertNull(parse("HTTP/1.1 500 X\r\n\r\npart", false))                       // no length: wait for close
        assertEquals(500 to "part", parse("HTTP/1.1 500 X\r\n\r\npart", true))
        assertNull(parse("hello\r\n\r\n{}", true))                                   // no status code
    }

    // Token fetched from /api/token and sent as X-PS5U-Token; "{}" asks for a reading.
    // Zero or negative temperatures mean "no sensor"; the fan percent must be 0...100.
    @Test(timeout = 15_000) fun readSendsTheTokenAndParsesTheReading() = runBlocking<Unit> {
        FakePS5Upload().use { ps5 ->
            ps5.cpu = 0; ps5.soc = 64; ps5.duty = 0; ps5.target = 70; ps5.stock = 80
            val web = FanWeb("127.0.0.1", ps5.port)
            val reading = web.read()
            assertNull(reading.cpu)
            assertEquals(64, reading.soc)
            assertEquals(0, reading.fanPercent)
            assertEquals(70, reading.target)
            assertEquals(80, reading.stock)
            assertEquals(64, reading.temperature)
            val post = ps5.reads().single()
            assertEquals("0a1b2c3d", post.token)
            assertEquals("{}", post.body)
            assertEquals("application/json", post.headers["content-type"])

            ps5.cpu = 66; ps5.duty = 101
            val second = web.read()
            assertNull(second.fanPercent)
            assertEquals(66, second.temperature)        // the hotter sensor
        }
    }

    // The exact bodies PS5 Upload expects; a value outside 45...85 never leaves the phone.
    @Test(timeout = 15_000) fun setTargetSendsTheExactBodyAndRefusesOutsideTheRange() = runBlocking<Unit> {
        FakePS5Upload().use { ps5 ->
            val web = FanWeb("127.0.0.1", ps5.port)
            assertEquals(65, web.setTarget(65).target)
            assertEquals("""{"target_c":65}""", ps5.sets().single().body)
            for (bad in listOf(44, 86, 90, 0, -1)) {
                try {
                    web.setTarget(bad); fail("setTarget($bad) was accepted")
                } catch (e: FtpException) {
                    assertEquals("$bad °C is outside the safe range.", e.message)
                }
            }
            assertEquals(1, ps5.sets().size)
            web.useConsoleDefault()
            assertEquals("""{"stock":true}""", ps5.sets().last().body)
        }
    }

    // A 401 forgets the token and tries once more with a new one; never a third time.
    @Test(timeout = 15_000) fun unauthorizedIsRetriedOnceWithAFreshToken() = runBlocking<Unit> {
        FakePS5Upload().use { ps5 ->
            ps5.unauthorized = 1
            assertEquals(70, FanWeb("127.0.0.1", ps5.port).read().target)
            assertEquals(2, ps5.reads().size)
            assertEquals("GET", ps5.requests[ps5.requests.lastIndexOf(ps5.reads()[1]) - 1].method)   // fresh token first

            ps5.requests.clear()
            ps5.unauthorized = 99
            try {
                FanWeb("127.0.0.1", ps5.port).setTarget(65); fail("kept going after two 401s")
            } catch (e: FtpException) { }
            assertEquals(2, ps5.sets().size)
        }
    }

    // The token goes into a header: one that isn't plain hex (here with a line break) is never sent.
    @Test(timeout = 15_000) fun aTokenThatIsNotHexIsNeverSent() = runBlocking<Unit> {
        FakePS5Upload(token = "ab\r\nX-Evil: 1").use { ps5 ->
            try {
                FanWeb("127.0.0.1", ps5.port).setTarget(65); fail("a bad token was accepted")
            } catch (e: FtpException) { }
            assertTrue(ps5.requests.none { "x-evil" in it.headers })
            assertTrue(ps5.requests.none { it.token != null && it.token != "0a1b2c3d" })   // only an old cached token, if any
            assertEquals(70, ps5.target)
        }
    }
}
