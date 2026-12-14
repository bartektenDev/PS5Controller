package com.ps5controller.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec: PS5Detector.swift DetectedDevice, and the list built at the end of ConsoleLink.scan(). */
class DetectedDeviceTest {

    private fun check(device: DetectedDevice, title: String, summary: String, connectable: Boolean) {
        assertEquals(title, device.title)
        assertEquals(summary, device.summary)
        assertEquals(connectable, device.connectable)
    }

    @Test fun ps5WithLoaderRunning() = check(
        DetectedDevice(ip = "192.168.1.50", isPS5 = true, name = "Living Room", loaderRunning = true, answered = true),
        "Living Room", "ELF loader ready", true)

    @Test fun ps5InRestModeWithoutName() = check(
        DetectedDevice(ip = "192.168.1.50", isPS5 = true, inRestMode = true, answered = true),
        "PS5", "In rest mode", true)

    @Test fun ps5WithLoaderOff() = check(
        DetectedDevice(ip = "192.168.1.50", isPS5 = true, name = "Living Room", answered = true),
        "Living Room", "ELF loader not running", true)

    @Test fun nonPS5LoaderDevice() = check(
        DetectedDevice(ip = "192.168.1.60", loaderRunning = true, answered = true),
        "ELF loader device", "ELF loader ready", true)

    // Ping answered (port refused) but no PS5 reply and no loader: not offered for Connect.
    @Test fun somethingAnsweredIsNotConnectable() = check(
        DetectedDevice(ip = "192.168.1.70", answered = true),
        "ELF loader device", "ELF loader not running", false)

    // Swift sorts with .numeric: .9 before .10 before .100 (a plain string sort gets this wrong).
    @Test fun foundDevicesMergesAndSortsNumerically() {
        val consoles = mapOf(
            "192.168.1.100" to PlayStationDiscovery.Reply("Bedroom", false),
            "192.168.1.9" to PlayStationDiscovery.Reply("Living Room", true),
        )
        val loaders = setOf("192.168.1.10", "192.168.1.9")
        assertEquals(
            listOf(
                DetectedDevice("192.168.1.9", isPS5 = true, name = "Living Room", inRestMode = true, loaderRunning = true, answered = true),
                DetectedDevice("192.168.1.10", isPS5 = false, name = null, inRestMode = false, loaderRunning = true, answered = true),
                DetectedDevice("192.168.1.100", isPS5 = true, name = "Bedroom", inRestMode = false, loaderRunning = false, answered = true),
            ),
            foundDevices(consoles, loaders),
        )
    }
}
