package com.ps5controller.protocol

import com.ps5controller.protocol.FakePayloadManager.Request
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Spec: PLAN.md fix 8 (no Swift). Payload Manager 0.6.6 on 8084, header `X-PLDMGR-Request: 1`:
 * GET /list_payloads; POST /repository_install?id=elfldr only if no item has id "elfldr";
 * then POST /loadpayload:<slot>, which answers "OK". Responses below are the ones the owner's
 * console gave (fields not shown there are made up).
 */
class PayloadManagerTest {

    private val listWithout = """{"self":{"slot":"local/pldmgr@6d2f0c11","id":"pldmgr","name":"Payload Manager","version":"0.6.6"},""" +
        """"items":[{"slot":"repo/elfldr_dev@11111111","id":"elfldr_dev","name":"elfldr dev","version":"v0.29"},""" +
        """{"slot":"repo/ftpsrv@9a8b7c6d","id":"ftpsrv","name":"ftpsrv","version":"v0.18"}]}"""

    // elfldr in the middle, after a decoy whose id only starts with "elfldr".
    private val listWith = """{"self":{"slot":"local/pldmgr@6d2f0c11","id":"pldmgr","name":"Payload Manager","version":"0.6.6"},""" +
        """"items":[{"slot":"repo/elfldr_dev@11111111","id":"elfldr_dev","name":"elfldr dev","version":"v0.29"},""" +
        """{"slot":"repo/elfldr@0a1b2c3d","id":"elfldr","name":"elfldr","version":"v0.28"},""" +
        """{"slot":"repo/ftpsrv@9a8b7c6d","id":"ftpsrv","name":"ftpsrv","version":"v0.18"}]}"""

    private val installOk = """{"ok":true,"slot":"repo/elfldr@e8cce5d1","id":"elfldr","version":"v0.28","filename":"elfldr_v0.28.elf","refreshed":false}"""

    private val list = "GET /list_payloads"
    private val install = "POST /repository_install?id=elfldr"

    @Test fun loaderSlotFindsIdElfldrOnly() {
        assertEquals("repo/elfldr@0a1b2c3d", PayloadManager.loaderSlot(listWith))
        assertNull(PayloadManager.loaderSlot(listWithout))
        assertNull(PayloadManager.loaderSlot("""{"self":{},"items":[]}"""))
    }

    // Valid JSON may have spaces and newlines, and "id" before "slot".
    @Test fun loaderSlotToleratesWhitespaceAndKeyOrder() {
        val pretty = """
            {
              "self": { "id": "pldmgr" },
              "items": [
                { "id": "ftpsrv", "slot": "repo/ftpsrv@9a8b7c6d" },
                { "id" : "elfldr", "name": "elfldr", "slot" : "repo/elfldr@e8cce5d1" }
              ]
            }
        """.trimIndent()
        assertEquals("repo/elfldr@e8cce5d1", PayloadManager.loaderSlot(pretty))
    }

    @Test(timeout = 10_000) fun startLoaderInstallsWhenMissingThenLoadsTheInstalledSlot() = runBlocking<Unit> {
        FakePayloadManager(mapOf(
            list to (200 to listWithout),
            install to (200 to installOk),
            "POST /loadpayload:repo/elfldr@e8cce5d1" to (200 to "OK"),
        )).use { pm ->
            assertEquals(RunResult(ok = true, error = null), PayloadManager.startLoader("127.0.0.1", port = pm.port))
            assertEquals(listOf(
                Request("GET", "/list_payloads", "1"),
                Request("POST", "/repository_install?id=elfldr", "1"),
                Request("POST", "/loadpayload:repo/elfldr@e8cce5d1", "1"),
            ), pm.requests.toList())
        }
    }

    @Test(timeout = 10_000) fun startLoaderSkipsInstallWhenAlreadyListed() = runBlocking<Unit> {
        FakePayloadManager(mapOf(
            list to (200 to listWith),
            install to (200 to installOk),
            "POST /loadpayload:repo/elfldr@0a1b2c3d" to (200 to "OK"),
        )).use { pm ->
            assertEquals(RunResult(ok = true, error = null), PayloadManager.startLoader("127.0.0.1", port = pm.port))
            assertEquals(listOf(
                Request("GET", "/list_payloads", "1"),
                Request("POST", "/loadpayload:repo/elfldr@0a1b2c3d", "1"),
            ), pm.requests.toList())
        }
    }

    // Assumption: a failed install answers {"ok":false,...} (the success answer carries "ok":true).
    @Test(timeout = 10_000) fun startLoaderStopsWhenInstallFails() = runBlocking<Unit> {
        FakePayloadManager(mapOf(
            list to (200 to listWithout),
            install to (200 to """{"ok":false,"error":"download failed"}"""),
        )).use { pm ->
            assertEquals(RunResult(ok = false, error = "Payload Manager couldn't install elfldr."),
                PayloadManager.startLoader("127.0.0.1", port = pm.port))
            assertEquals(listOf(list, install), pm.requests.map { "${it.method} ${it.path}" })
        }
    }

    @Test(timeout = 10_000) fun startLoaderLoadNotOkIsAnError() = runBlocking<Unit> {
        FakePayloadManager(mapOf(
            list to (200 to listWith),
            "POST /loadpayload:repo/elfldr@0a1b2c3d" to (500 to "ERROR: payload failed to start"),
        )).use { pm ->
            assertEquals(RunResult(ok = false, error = "Payload Manager couldn't start elfldr."),
                PayloadManager.startLoader("127.0.0.1", port = pm.port))
        }
    }

    // Nothing on 8084: an error text, not an exception.
    @Test(timeout = 10_000) fun startLoaderUnreachableIsAnError() = runBlocking<Unit> {
        val closedPort = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val result = PayloadManager.startLoader("127.0.0.1", port = closedPort)
        assertFalse(result.ok)
        assertNotNull(result.error)
    }

    // Offer "Start ELF loader" only when 9021 is refused and 8084 answers.
    @Test(timeout = 10_000) fun canStartLoaderOnlyWhenLoaderRefusedAndManagerAnswers() = runBlocking<Unit> {
        val localhost = InetAddress.getByName("127.0.0.1")
        val closedA = ServerSocket(0, 50, localhost).use { it.localPort }
        val closedB = ServerSocket(0, 50, localhost).use { it.localPort }
        FakePayloadManager(emptyMap()).use { pm ->
            assertTrue(PayloadManager.canStartLoader("127.0.0.1", loaderPort = closedA, port = pm.port))
            ServerSocket(0, 50, localhost).use { loader ->
                assertFalse(PayloadManager.canStartLoader("127.0.0.1", loaderPort = loader.localPort, port = pm.port))
            }
            assertTrue("probing must not call the API", pm.requests.isEmpty())
        }
        assertFalse(PayloadManager.canStartLoader("127.0.0.1", loaderPort = closedA, port = closedB))
    }
}
