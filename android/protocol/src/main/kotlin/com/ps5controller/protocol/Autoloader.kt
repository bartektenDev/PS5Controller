package com.ps5controller.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.OutputStream
import java.io.Serializable
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * One element of the autoloader queue: an ELF file to send, or a pause. A file is copied
 * into the app, so the queue still works next launch even if the original moves.
 */
data class AutoloadItem(
    val id: UUID = UUID.randomUUID(),
    val kind: Kind = Kind.FILE,
    val name: String = "",
    /** How long a pause lasts. */
    val seconds: Int = 5,
) : Serializable {
    enum class Kind { FILE, PAUSE }

    val storedFileName get() = "$id.elf"

    // shortcut: Java serialization as the save format; changing these fields needs a migration.
    private companion object { private const val serialVersionUID = 1L }
}

private const val LONGEST_PAUSE = 3600

/** Keeps the ordered list of ELF files and sends them to the PS5 one after another (Autoloader.swift). */
class Autoloader(private val folder: File, private val scope: CoroutineScope) {
    sealed interface Step {
        data object Sending : Step
        data class Waiting(val seconds: Int) : Step   // seconds left before the next file
        data object Sent : Step
        data object Failed : Step
    }

    private val list = File(folder, "queue.bin")
    private val _items = MutableStateFlow(load())
    private val _steps = MutableStateFlow<Map<UUID, Step>>(emptyMap())
    private val _isRunning = MutableStateFlow(false)
    private val _message = MutableStateFlow<String?>(null)
    val items: StateFlow<List<AutoloadItem>> = _items
    val steps: StateFlow<Map<UUID, Step>> = _steps
    val isRunning: StateFlow<Boolean> = _isRunning
    val message: StateFlow<String?> = _message
    private val _runsEnded = MutableStateFlow(0)
    val runsEnded: StateFlow<Int> = _runsEnded   // counts finished runs; isRunning can flip back unseen
    private var runJob: Job? = null

    val fileCount get() = _items.value.count { it.kind == AutoloadItem.Kind.FILE }

    private fun load(): List<AutoloadItem> {
        folder.mkdirs()
        @Suppress("UNCHECKED_CAST")
        return runCatching { ObjectInputStream(list.inputStream()).use { it.readObject() as List<AutoloadItem> } }.getOrDefault(emptyList())
    }

    /** Copies the picked files (name and opener) into the app and adds them to the end of the queue. */
    fun add(files: List<Pair<String, () -> InputStream>>) {
        if (!_isRunning.value) append(stage(files))
    }

    /** The slow half of [add]: only writes each file under its own new name, so it may run off the main thread. */
    fun stage(files: List<Pair<String, () -> InputStream>>): List<Pair<AutoloadItem, Boolean>> = files.map { (name, open) ->
        val item = AutoloadItem(name = name)
        item to runCatching { open().use { input -> writeAtomically(File(folder, item.storedFileName)) { input.copyTo(it) } } }.isSuccess
    }

    /** The other half: changes the queue, so it runs where the other edits do. */
    fun append(staged: List<Pair<AutoloadItem, Boolean>>) {
        _items.value += staged.filter { it.second }.map { it.first }
        val unreadable = staged.filterNot { it.second }.map { it.first.name }
        edited(if (unreadable.isEmpty()) null else "Couldn't add: ${unreadable.joinToString(", ")}")
    }

    /** Same behaviour as SwiftUI's Array.move(fromOffsets:toOffset:). */
    fun move(from: Set<Int>, to: Int) {
        if (_isRunning.value) return
        val moved = _items.value.filterIndexed { i, _ -> i !in from }.toMutableList()
        moved.addAll(to - from.count { it < to }, from.sorted().map { _items.value[it] })
        _items.value = moved
        edited()
    }

    fun remove(offsets: Set<Int>) {
        if (_isRunning.value) return
        offsets.forEach { File(folder, _items.value[it].storedFileName).delete() }
        _items.value = _items.value.filterIndexed { i, _ -> i !in offsets }
        edited()
    }

    /** Adds a pause at the very start or the end. Drag it to wherever you want it. */
    fun addPause(atStart: Boolean) {
        if (_isRunning.value) return
        val pause = AutoloadItem(kind = AutoloadItem.Kind.PAUSE)
        _items.value = if (atStart) listOf(pause) + _items.value else _items.value + pause
        edited()
    }

    /** Sets how long a pause lasts, from 0 seconds to an hour. */
    fun setSeconds(seconds: Int, id: UUID) {
        if (_isRunning.value) return
        _items.value = _items.value.map {
            if (it.id == id && it.kind == AutoloadItem.Kind.PAUSE) it.copy(seconds = seconds.coerceIn(0, LONGEST_PAUSE)) else it
        }
        save()
    }

    /** Sends every file in order. Stops at the first one that fails. */
    fun run(send: suspend (ByteArray) -> RunResult) {
        if (_isRunning.value || fileCount == 0) return
        _isRunning.value = true
        _steps.value = emptyMap()
        _message.value = null

        val queue = _items.value
        runJob = scope.launch {
            try {
                for ((index, item) in queue.withIndex()) {
                    ensureActive()
                    if (item.kind == AutoloadItem.Kind.PAUSE) {
                        // A pause after the last file would only hold up "Done".
                        if (queue.drop(index + 1).any { it.kind == AutoloadItem.Kind.FILE }) {
                            for (remaining in item.seconds downTo 1) {
                                set(item, Step.Waiting(remaining))
                                delay(1_000)
                            }
                        }
                        set(item, Step.Sent)
                        continue
                    }

                    set(item, Step.Sending)
                    val data = runCatching { File(folder, item.storedFileName).readBytes() }.getOrNull()
                    if (data == null) {
                        fail(item, "${item.name} is missing. Remove it and add it again.")
                        return@launch
                    }
                    // Stop does not cut a send off: the file finishes and its result still counts.
                    val result = withContext(NonCancellable) { send(data) }
                    if (!result.ok) {
                        var reason = "Stopped at ${item.name}: ${result.error ?: "send failed"}"
                        if (item.name.startsWith("elfldr", ignoreCase = true)) {
                            reason += " (elfldr is the loader itself, so it has to be started on the PS5. You can remove it from this list.)"
                        }
                        fail(item, reason)
                        return@launch
                    }
                    set(item, Step.Sent)
                }
                ensureActive()
                val sent = queue.count { it.kind == AutoloadItem.Kind.FILE }
                _message.value = "Done. Sent $sent file${if (sent == 1) "" else "s"}."
            } catch (e: CancellationException) {
                _message.value = "Stopped."
                throw e
            }
        }.also { job -> job.invokeOnCompletion { _isRunning.value = false; _runsEnded.value++ } }
    }

    /** Cancels the run. A file that's already being sent will finish. */
    fun stop() { runJob?.cancel() }

    private fun set(item: AutoloadItem, step: Step) { _steps.value += item.id to step }

    private fun fail(item: AutoloadItem, text: String) {
        set(item, Step.Failed)
        _message.value = text
    }

    /** After a change to the list: the last run's status no longer applies. */
    private fun edited(text: String? = null) {
        _steps.value = emptyMap()
        _message.value = text
        save()
    }

    private fun save() {
        try {
            writeAtomically(list) { out -> ObjectOutputStream(out).use { it.writeObject(ArrayList(_items.value)) } }
        } catch (e: Exception) {
            _message.value = "Couldn't save the list: ${e.message}"
        }
    }

    private fun writeAtomically(target: File, write: (OutputStream) -> Unit) {
        val part = File(folder, "${target.name}.part")
        try {
            part.outputStream().use(write)
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            part.delete()
        }
    }
}
