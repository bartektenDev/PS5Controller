package com.ps5controller.protocol

import kotlinx.coroutines.delay

/** The logic of RemoteGate.swift: send ps5-client.elf, then give the PS5 time to connect back. */
object RemoteGate {
    const val CHECK_MILLIS = 4_000L          // a running service connects by itself within this
    const val CONNECT_BACK_MILLIS = 20_000L

    /** Null when the PS5 connected back; otherwise the reason to show. */
    suspend fun start(upload: suspend () -> RunResult, isLinked: () -> Boolean, waitMillis: Long = CONNECT_BACK_MILLIS): String? {
        val result = upload()
        if (!result.ok) return "${result.error ?: "Couldn't send it."} Make sure the ELF loader is running on the PS5."
        var waited = 0L
        while (!isLinked()) {
            if (waited >= waitMillis) return "It was sent, but the PS5 hasn't connected back. Check that your phone and PS5 are on the same Wi-Fi."
            delay(50); waited += 50
        }
        return null
    }
}
