package com.ps5controller.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Modifier
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Spec: Autoloader.swift (AutoloadItem, Autoloader) and AutoloaderScreen.swift, plus PLAN.md fix 4
 * (no `delay` migration: the item has kind, name, seconds only) and fix 1 (the queue sends through uploadELF).
 *
 * API assumed (see the step 4 report):
 *   AutoloadItem(id: UUID, kind: Kind, name: String, seconds: Int), Kind { FILE, PAUSE }, storedFileName
 *   Autoloader(folder: File, scope: CoroutineScope) with StateFlows items, steps, isRunning, message;
 *   add(List<Pair<String, () -> InputStream>>), move(Set<Int>, Int), remove(Set<Int>), addPause(atStart),
 *   setSeconds(seconds, id), fileCount, run(send), stop().
 */
class AutoloaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val folder by lazy { File(tmp.root, "Autoload") }
    private val loaders = ArrayList<AutoCloseable>()

    @After fun tearDown() { scope.cancel(); loaders.forEach { it.close() } }

    private fun queue() = Autoloader(folder, scope)

    private fun Autoloader.addBytes(vararg files: Pair<String, ByteArray>) =
        add(files.map { (name, bytes) -> name to { bytes.inputStream() as InputStream } })

    /** A loader that records each payload in order, then closes (the payload "ran"). */
    private fun recordingLoader(): Pair<FakeLoader, MutableList<ByteArray>> {
        val got = CopyOnWriteArrayList<ByteArray>()
        val loader = FakeLoader { s -> got += s.readToEnd(); s.close() }
        loaders += loader
        return loader to got
    }

    private fun sendTo(port: Int): suspend (ByteArray) -> RunResult = { uploadELF(it, "127.0.0.1", port) }

    private fun Autoloader.runAndWait(port: Int, millis: Long = 8_000) {
        run(sendTo(port))
        waitFor(millis, "run to end") { !isRunning.value }
    }

    private fun ids(q: Autoloader) = q.items.value.map { it.name.ifEmpty { "pause${it.seconds}" } }

    // Fix 4: no `delay` field and no migration. Only id (Identifiable, stored file name), kind, name, seconds.
    @Test fun itemHasOnlyIdKindNameSeconds() {
        val fields = AutoloadItem::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("id", "kind", "name", "seconds"), fields)
    }

    // A file is copied into the app, so the queue still works next launch even if the original is gone.
    // Names come from the file picker and can hold any character; they must survive the reload.
    @Test(timeout = 20_000) fun queueAndCopiesSurviveRestart() {
        val a = elf(5_000); val b = elf(70_000)
        val odd = "weird \"name\", {x}: [1] \\ é\n2.elf"
        queue().apply {
            addBytes("a.elf" to a)
            addPause(atStart = false)
            setSeconds(0, items.value.last().id)
            addBytes(odd to b)
        }
        val before = queue().items.value   // a second instance reads what the first saved
        val again = queue()
        assertEquals(before, again.items.value)
        assertEquals(listOf("a.elf", odd), again.items.value.filter { it.kind == AutoloadItem.Kind.FILE }.map { it.name })
        assertEquals(0, again.items.value[1].seconds)
        assertEquals(AutoloadItem.Kind.PAUSE, again.items.value[1].kind)

        val (loader, got) = recordingLoader()
        again.runAndWait(loader.port)
        assertEquals(2, got.size)
        assertArrayEquals(a, got[0]); assertArrayEquals(b, got[1])
    }

    // A damaged saved list must not crash the app at start (Swift: try? -> empty queue).
    @Test fun damagedSaveStartsEmpty() {
        queue().addBytes("a.elf" to elf())
        folder.listFiles()!!.filter { !it.name.endsWith(".elf") }.forEach { it.writeText("{ not a queue \u0000") }
        assertEquals(emptyList<AutoloadItem>(), queue().items.value)
    }

    // add: unreadable picks are listed in the message, the readable ones are still added.
    @Test fun addReportsUnreadableAndKeepsTheRest() {
        val q = queue()
        q.add(listOf(
            "a.elf" to { elf().inputStream() as InputStream },
            "b.elf" to { throw IOException("gone") },
            "c.elf" to { throw SecurityException("no permission") },
        ))
        assertEquals(listOf("a.elf"), ids(q))
        assertEquals("Couldn't add: b.elf, c.elf", q.message.value)
        q.addBytes("d.elf" to elf())
        assertNull(q.message.value)
        assertEquals(2, q.fileCount)
    }

    // move(from, to) is SwiftUI's Array.move(fromOffsets:toOffset:): `to` is an offset in the list
    // before the move, so moving one row down by one is to = from + 2.
    @Test fun moveMatchesSwiftUI() {
        val q = queue()
        q.addBytes("a" to elf(), "b" to elf(), "c" to elf(), "d" to elf(), "e" to elf())
        q.move(setOf(0), 2); assertEquals(listOf("b", "a", "c", "d", "e"), ids(q))
        q.move(setOf(4), 0); assertEquals(listOf("e", "b", "a", "c", "d"), ids(q))
        q.move(setOf(1, 3), 5); assertEquals(listOf("e", "a", "d", "b", "c"), ids(q))
        assertEquals(listOf("e", "a", "d", "b", "c"), ids(queue()))   // saved
    }

    // remove deletes the app's copy too, so removed files do not fill the phone.
    @Test fun removeDeletesTheCopy() {
        val q = queue()
        q.addBytes("a.elf" to elf(), "b.elf" to elf())
        val a = q.items.value[0]
        assertTrue(File(folder, a.storedFileName).exists())
        q.remove(setOf(0))
        assertEquals(listOf("b.elf"), ids(q))
        assertFalse(File(folder, a.storedFileName).exists())
        assertEquals(listOf("b.elf"), ids(queue()))
    }

    // addPause: a 5 s pause at the very start or the very end.
    @Test fun addPauseAtStartOrEnd() {
        val q = queue()
        q.addBytes("a.elf" to elf())
        q.addPause(atStart = true); q.addPause(atStart = false)
        assertEquals(listOf(AutoloadItem.Kind.PAUSE, AutoloadItem.Kind.FILE, AutoloadItem.Kind.PAUSE), q.items.value.map { it.kind })
        assertEquals(listOf(5, 5), listOf(q.items.value[0].seconds, q.items.value[2].seconds))
        assertEquals(1, q.fileCount)
    }

    // setSeconds: 0 s to an hour, pauses only.
    @Test fun setSecondsClampsAndOnlyForPauses() {
        val q = queue()
        q.addBytes("a.elf" to elf()); q.addPause(atStart = false)
        val (file, pause) = q.items.value
        q.setSeconds(-5, pause.id); assertEquals(0, q.items.value[1].seconds)
        q.setSeconds(99_999, pause.id); assertEquals(3600, q.items.value[1].seconds)
        q.setSeconds(42, pause.id); assertEquals(42, queue().items.value[1].seconds)   // saved
        q.setSeconds(42, file.id); assertEquals(file, q.items.value[0])
    }

    // Run all: every file in order, exact bytes, one connection each; all rows "Sent"; a second tap is ignored.
    @Test(timeout = 15_000) fun runSendsInOrderAndSaysDone() {
        val (loader, got) = recordingLoader()
        val a = elf(1_000); val b = elf(2_000)
        val q = queue()
        q.addBytes("a.elf" to a, "b.elf" to b)
        q.run(sendTo(loader.port))
        assertTrue("isRunning is set before run returns", q.isRunning.value)
        q.run(sendTo(loader.port))   // double tap
        waitFor(8_000, "run to end") { !q.isRunning.value }
        Thread.sleep(300)
        assertEquals(2, loader.connections)
        assertArrayEquals(a, got[0]); assertArrayEquals(b, got[1])
        assertEquals(q.items.value.associate { it.id to Autoloader.Step.Sent }, q.steps.value)
        assertEquals("Done. Sent 2 files.", q.message.value)
    }

    // A run that fails on its first file still counts as ended (MainShell buzzes on runsEnded).
    @Test(timeout = 15_000) fun runsEndedCountsARunThatFailsAtOnce() {
        val q = queue()
        q.addBytes("notes.txt" to "not an elf".toByteArray())
        q.runAndWait(1)
        waitFor(what = "runsEnded") { q.runsEnded.value == 1 }
    }

    // Nothing to send: run does nothing.
    @Test fun runWithOnlyPausesDoesNothing() {
        val q = queue()
        q.addPause(atStart = true)
        q.run { error("must not send") }
        assertFalse(q.isRunning.value)
        assertNull(q.message.value)
        assertEquals(emptyMap<Any, Any>(), q.steps.value)
    }

    // A pause before a file waits its seconds, counting down Waiting(2), Waiting(1).
    @Test(timeout = 15_000) fun pauseWaitsAndCountsDown() {
        val (loader, got) = recordingLoader()
        val q = queue()
        q.addPause(atStart = true); q.setSeconds(2, q.items.value[0].id)
        q.addBytes("a.elf" to elf())
        val pause = q.items.value[0].id
        val seen = LinkedHashSet<Autoloader.Step>()
        val start = System.nanoTime()
        q.run(sendTo(loader.port))
        while (q.isRunning.value) { q.steps.value[pause]?.let { seen += it }; Thread.sleep(20) }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $ms ms", ms in 1_900..5_000)
        assertEquals(1, got.size)
        assertTrue("saw $seen", seen.containsAll(listOf(Autoloader.Step.Waiting(2), Autoloader.Step.Waiting(1))))
        assertEquals(Autoloader.Step.Sent, q.steps.value[pause])
        assertEquals("Done. Sent 1 file.", q.message.value)
    }

    // A pause after the last file would only hold up "Done": skipped and marked done.
    @Test(timeout = 15_000) fun pauseAfterLastFileIsSkipped() {
        val (loader, _) = recordingLoader()
        val q = queue()
        q.addBytes("a.elf" to elf()); q.addPause(atStart = false); q.setSeconds(30, q.items.value[1].id)
        val start = System.nanoTime()
        q.runAndWait(loader.port)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
        assertEquals(Autoloader.Step.Sent, q.steps.value[q.items.value[1].id])
        assertEquals("Done. Sent 1 file.", q.message.value)
    }

    // While running the list cannot change (all edit buttons are no-ops).
    @Test(timeout = 15_000) fun editsAreIgnoredWhileRunning() {
        val (loader, _) = recordingLoader()
        val q = queue()
        q.addPause(atStart = true); q.setSeconds(2, q.items.value[0].id)
        q.addBytes("a.elf" to elf(), "b.elf" to elf())
        val before = q.items.value
        q.run(sendTo(loader.port))
        waitFor(what = "waiting") { q.steps.value[before[0].id] is Autoloader.Step.Waiting }
        q.addBytes("c.elf" to elf())
        q.addPause(atStart = false)
        q.remove(setOf(1))
        q.move(setOf(2), 0)
        q.setSeconds(60, before[0].id)
        assertEquals(before, q.items.value)
        waitFor(8_000, "run to end") { !q.isRunning.value }
        assertEquals(2, loader.connections)
    }

    // Edits after a run clear its rows' status and its message.
    @Test(timeout = 15_000) fun editClearsLastRun() {
        val (loader, _) = recordingLoader()
        val q = queue()
        q.addBytes("a.elf" to elf())
        q.runAndWait(loader.port)
        assertEquals("Done. Sent 1 file.", q.message.value)
        q.addPause(atStart = false)
        assertNull(q.message.value)
        assertEquals(emptyMap<Any, Any>(), q.steps.value)
    }

    // Stops at the first failure: that row Failed, later files never sent, the reason in the message.
    // Fix 1: a non-ELF in the queue is refused by uploadELF like any other sender.
    @Test(timeout = 15_000) fun stopsAtFirstFailure() {
        val (loader, got) = recordingLoader()
        val q = queue()
        val a = elf()
        q.addBytes("a.elf" to a, "notes.txt" to "hello".toByteArray(), "c.elf" to elf())
        val (ia, ib, ic) = q.items.value.map { it.id }
        q.runAndWait(loader.port)
        Thread.sleep(300)
        assertEquals(1, loader.connections)
        assertArrayEquals(a, got[0])
        assertEquals(mapOf(ia to Autoloader.Step.Sent, ib to Autoloader.Step.Failed), q.steps.value)
        assertNull(q.steps.value[ic])
        assertEquals("Stopped at notes.txt: That isn't an ELF file.", q.message.value)
    }

    // A failing file named elfldr* (any case) gets the hint that elfldr has to be started on the PS5.
    @Test(timeout = 15_000) fun elfldrFailureGetsTheHint() {
        val closed = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val reason = "Couldn't reach the ELF loader on 127.0.0.1:9021. Is it running on the PS5?"
        val q = queue()
        q.addBytes("kstuff.elf" to elf())
        q.runAndWait(closed)
        assertEquals("Stopped at kstuff.elf: $reason", q.message.value)
        q.remove(setOf(0))
        q.addBytes("ELFLDR-1.2.elf" to elf())
        q.runAndWait(closed)
        assertEquals("Stopped at ELFLDR-1.2.elf: $reason (elfldr is the loader itself, so it has to be started on the PS5. You can remove it from this list.)", q.message.value)
    }

    // The app's copy is gone: that row fails with this text and nothing is sent.
    @Test(timeout = 15_000) fun missingCopyFails() {
        val (loader, _) = recordingLoader()
        val q = queue()
        q.addBytes("a.elf" to elf())
        val item = q.items.value[0]
        assertTrue(File(folder, item.storedFileName).delete())
        q.runAndWait(loader.port)
        assertEquals("a.elf is missing. Remove it and add it again.", q.message.value)
        assertEquals(Autoloader.Step.Failed, q.steps.value[item.id])
        assertEquals(0, loader.connections)
    }

    // Stop during a pause: ends at once with "Stopped.", nothing after it is sent.
    @Test(timeout = 15_000) fun stopDuringPause() {
        val (loader, _) = recordingLoader()
        val q = queue()
        q.addPause(atStart = true)   // 5 s
        q.addBytes("a.elf" to elf())
        val pause = q.items.value[0].id
        q.run(sendTo(loader.port))
        waitFor(what = "waiting") { q.steps.value[pause] is Autoloader.Step.Waiting }
        q.stop()
        waitFor(1_500, "stopped") { !q.isRunning.value }
        assertEquals("Stopped.", q.message.value)
        assertTrue(q.steps.value[pause] is Autoloader.Step.Waiting)
        Thread.sleep(300)
        assertEquals(0, loader.connections)
    }

    // Stop while a file is being sent: "A file that's already being sent will finish." The whole file
    // arrives, its row shows Sent, the next file is not sent, the run ends with "Stopped.".
    // Here the payload keeps the connection open, so the send takes about 2 s.
    @Test(timeout = 20_000) fun stopDuringSendLetsTheFileFinish() {
        val held = CopyOnWriteArrayList<Socket>()
        val got = CopyOnWriteArrayList<ByteArray>()
        val loader = FakeLoader { s -> got += s.readToEnd(); held += s }.also { loaders += it }
        val big = elf(3_000_000)
        val q = queue()
        q.addBytes("big.elf" to big, "next.elf" to elf())
        val first = q.items.value[0].id
        q.run(sendTo(loader.port))
        waitFor(what = "sending") { q.steps.value[first] == Autoloader.Step.Sending && loader.connections == 1 }
        q.stop()
        waitFor(8_000, "stopped") { !q.isRunning.value }
        Thread.sleep(300)
        assertEquals(1, loader.connections)
        assertArrayEquals(big, got[0])
        assertEquals(Autoloader.Step.Sent, q.steps.value[first])
        assertEquals("Stopped.", q.message.value)
        held.forEach { it.close() }
    }
}
