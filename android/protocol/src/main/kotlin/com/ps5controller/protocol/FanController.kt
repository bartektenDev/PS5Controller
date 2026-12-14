package com.ps5controller.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** State behind the Fan Control screen: live readings, changes and backups. Call from one thread. */
class FanController(
    private val scope: CoroutineScope,
    private val webPort: Int = FanWeb.DEFAULT_PORT,
    private val helperPort: Int = 9120,         // PS5 Upload's main port
) {
    sealed interface Phase {
        data object NoConsole : Phase       // no PS5 selected
        data object Checking : Phase
        data object Offline : Phase         // selected, but not answering
        data object HelperOff : Phase       // the PS5 is there but PS5 Upload isn't running
        data object AccessOff : Phase       // PS5 Upload is running but won't talk to other devices
        data object Ready : Phase           // live readings
        data class Failed(val message: String) : Phase
    }

    data class Notice(val text: String, val isProblem: Boolean)

    private val _phase = MutableStateFlow<Phase>(Phase.Checking)
    private val _history = MutableStateFlow<List<FanReading>>(emptyList())
    private val _original = MutableStateFlow<FanSetting?>(null)
    private val _previous = MutableStateFlow<FanSetting?>(null)
    private val _backupCount = MutableStateFlow(0)
    private val _ftpOff = MutableStateFlow(false)
    private val _backupError = MutableStateFlow<String?>(null)
    private val _step = MutableStateFlow<String?>(null)
    private val _notice = MutableStateFlow<Notice?>(null)
    private val _stale = MutableStateFlow(false)

    val phase: StateFlow<Phase> = _phase
    val history: StateFlow<List<FanReading>> = _history        // oldest first
    val original: StateFlow<FanSetting?> = _original           // how it was before the app
    val previous: StateFlow<FanSetting?> = _previous           // how it was before the last change
    val backupCount: StateFlow<Int> = _backupCount
    val ftpOff: StateFlow<Boolean> = _ftpOff                   // no FTP means no backups, so no changes
    val backupError: StateFlow<String?> = _backupError
    val step: StateFlow<String?> = _step                       // set while working
    val notice: StateFlow<Notice?> = _notice
    val stale: StateFlow<Boolean> = _stale                     // the last read missed; showing the one before

    private val reading get() = _history.value.lastOrNull()
    private val busy get() = _step.value != null
    val canChange: Boolean
        get() = _phase.value == Phase.Ready && !_stale.value && _original.value != null && !_ftpOff.value &&
            _backupError.value == null && !busy

    private var settings = FtpSettings("", 2121, "anonymous", "")
    private var generation = 0      // bumped for a different PS5: results from before are dropped
    private var looking = -1        // the generation being read right now
    private var misses = 0          // readings missed in a row

    private val web get() = FanWeb(settings.host, webPort)
    private val store get() = FanStore(settings)

    // looking

    /** Called when the screen opens or Refresh is tapped. */
    suspend fun connect(settings: FtpSettings) {
        if (busy) return
        if (settings.host != this.settings.host) {      // a different PS5: forget the old one
            generation++
            _history.value = emptyList()
            _original.value = null
            _previous.value = null
            _backupCount.value = 0
            _ftpOff.value = false
            _backupError.value = null
            _notice.value = null
            _stale.value = false
            misses = 0
            _phase.value = Phase.Checking
        }
        this.settings = settings
        look()
        if (_phase.value == Phase.Ready) loadBackups()
    }

    /** Called every few seconds while the screen is open. */
    suspend fun poll(settings: FtpSettings) {
        if (busy) return
        if (settings.host != this.settings.host) return connect(settings)
        val wasReady = _phase.value == Phase.Ready
        look()
        // Fetch the backups when the PS5 comes back, or once FTP gets started.
        if (_phase.value == Phase.Ready && (!wasReady || _ftpOff.value || _backupError.value != null)) loadBackups()
    }

    /** Takes one reading, or works out why it can't. */
    private suspend fun look() {
        val host = settings.host
        if (host.isEmpty()) {
            _phase.value = Phase.NoConsole
            return
        }
        val mine = generation
        if (looking == mine) return
        looking = mine
        try {
            // Ask straight away: the quickest way to know is to try.
            var next: Phase = Phase.Ready
            var fresh: FanReading? = null
            try {
                fresh = web.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only now work out why, so a working connection isn't poked at twice.
                next = when (probe(host, webPort, 3.0)) {
                    PortState.OPEN -> Phase.Failed(e.message ?: "")
                    PortState.REFUSED -> when (probe(host, helperPort, 2.0)) {
                        PortState.OPEN -> Phase.AccessOff
                        PortState.REFUSED -> Phase.HelperOff
                        PortState.NO_ANSWER -> Phase.Offline
                    }
                    PortState.NO_ANSWER -> Phase.Offline
                }
            }
            if (mine != generation) return

            if (fresh != null) {
                misses = 0
                _stale.value = false
                add(fresh)
                _phase.value = Phase.Ready
                return
            }
            // A missed reading on a working screen is usually a blink. Keep the last
            // reading up, marked as old, and only give up if it keeps happening.
            misses++
            if (_phase.value == Phase.Ready && misses < PATIENCE) {
                _stale.value = true
                return
            }
            _stale.value = false
            if (_notice.value?.isProblem == false) _notice.value = null
            _phase.value = next
        } finally {
            if (looking == mine) looking = -1
        }
    }

    private fun add(reading: FanReading) {
        _history.value = (_history.value + reading).takeLast(120)     // about 10 minutes
    }

    /** [keepOriginal] is false after a change, which has just made sure of the original. */
    private suspend fun loadBackups(keepOriginal: Boolean = true) {
        val mine = generation
        val ftpState = probe(settings.host, settings.port, 2.0)
        if (mine != generation) return
        _ftpOff.value = ftpState != PortState.OPEN
        if (_ftpOff.value) return
        try {
            val snapshot = if (keepOriginal) store.keepOriginal() else store.read()
            if (mine != generation) return
            _original.value = snapshot.original?.let { FanSetting.parse(it) }
            _previous.value = snapshot.previous?.let { FanSetting.parse(it) }
            _backupCount.value = snapshot.copies.size
            _backupError.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (mine == generation) _backupError.value = e.message
        }
    }

    // changing

    fun setTarget(celsius: Int) = change(FanSetting.Temperature(celsius))

    fun restoreOriginal() { _original.value?.let { change(it) } }

    fun undo() { _previous.value?.let { change(it) } }

    /** Backup first, then ask PS5 Upload, then check that it took. */
    private fun change(wanted: FanSetting) {
        if (!canChange) return
        val stock = reading?.stock
        if (wanted is FanSetting.Temperature && stock != null && wanted.celsius > stock) {
            _notice.value = Notice("${wanted.celsius} °C is hotter than your PS5's own limit of $stock °C.", true)
            return
        }
        _step.value = "Backing up the fan file…"     // before returning, so a second tap does nothing
        _notice.value = null
        val store = store
        val web = web
        scope.launch {
            try {
                store.backUp()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finish(Notice("Couldn't make a backup, so nothing was changed. Check that FTP is running.", true))
                loadBackups(keepOriginal = false)
                return@launch
            }
            val result = try {
                _step.value = "Telling PS5 Upload…"
                when (wanted) {
                    is FanSetting.Temperature -> {
                        val celsius = wanted.celsius
                        var now = web.setTarget(celsius)
                        _step.value = "Checking it took…"
                        // PS5 Upload caches readings for a second, so give it a moment.
                        repeat(3) {
                            if (now.target != celsius) {
                                delay(1_500)
                                now = web.read()
                            }
                        }
                        add(now)
                        // A failed check here mustn't read as a failed change.
                        val saved = try {
                            FanSetting.parse(store.read().target)
                        } catch (e: FtpException) {
                            null
                        }
                        when {
                            now.target != celsius -> Notice("PS5 Upload accepted it, but the fan still reports ${now.target ?: "?"} °C. Use Undo.", true)
                            saved != wanted -> Notice("The fan is set to $celsius °C, but the app couldn't confirm it was saved for after a restart.", true)
                            else -> Notice("Confirmed: your PS5's fan now aims for $celsius °C. Backup saved first.", false)
                        }
                    }
                    FanSetting.ConsoleDefault -> {
                        add(web.useConsoleDefault())
                        Notice("Your PS5 is back in charge of its own fan.", false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Notice("${e.message} Your backup is safe.", true)
            }
            finish(result)
            loadBackups(keepOriginal = false)
        }
    }

    private fun finish(result: Notice) {
        _notice.value = result
        _step.value = null
    }

    /** Sends the bundled FTP server, which is needed for backups, with [send] (to the PS5's ELF loader). */
    fun startFTP(send: suspend (String) -> RunResult) {
        if (busy) return
        _step.value = "Starting FTP on your PS5…"
        _notice.value = null
        val target = settings
        scope.launch {
            if (send(target.host).ok) {
                for (attempt in 1..10) {
                    delay(1_000)
                    if (probe(target.host, target.port, 1.0) == PortState.OPEN) break
                }
            } else {
                _notice.value = Notice("Couldn't send it. Start the ELF loader on the PS5 first (port 9021).", true)
            }
            _step.value = null
            loadBackups()
        }
    }

    private companion object {
        const val PATIENCE = 3      // about 15 seconds before the screen gives up
    }
}
