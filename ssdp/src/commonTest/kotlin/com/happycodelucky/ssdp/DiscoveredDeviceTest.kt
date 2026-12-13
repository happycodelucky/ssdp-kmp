/*
 * ssdp-kmp — DiscoveredDevice property tests.
 *
 * Covers `address`, the host derived from `location` (scheme/port/path stripped).
 * The host-parsing edge cases live in UpnpUrlTest; here we only assert the
 * property is wired to location and degrades to null when location is absent.
 */
package com.happycodelucky.ssdp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class DiscoveredDeviceTest {
    private fun device(
        location: String?,
        bootId: Int? = null,
        server: String? = null,
        firstSeen: Instant = Instant.fromEpochSeconds(0),
        lastSeen: Instant = Instant.fromEpochSeconds(0),
        expiresAt: Instant? = null,
    ) = DiscoveredDevice(
        usn = "uuid:x::urn:schemas-upnp-org:device:ZonePlayer:1",
        target = SearchTarget.RootDevice,
        location = location,
        server = server,
        cacheControl = null,
        bootId = bootId,
        configId = null,
        firstSeen = firstSeen,
        lastSeen = lastSeen,
        expiresAt = expiresAt,
        otherHeaders = SsdpHeaders.EMPTY,
    )

    @Test
    fun addressIsHostOfLocation() {
        assertEquals(
            "192.168.4.20",
            device("http://192.168.4.20:1400/xml/device_description.xml").address,
        )
    }

    @Test
    fun addressNullWhenNoLocation() {
        assertNull(device(null).address)
    }

    @Test
    fun addressNullWhenLocationUnparseable() {
        assertNull(device("garbage").address)
    }

    @Test
    fun equalityComparesMetadataAndIgnoresLifecycleTimestamps() {
        val a = device("http://192.168.4.20:1400/desc.xml", bootId = 1, server = "Sonos/1")
        val refreshed =
            device(
                location = "http://192.168.4.20:1400/desc.xml",
                bootId = 1,
                server = "Sonos/1",
                firstSeen = Instant.fromEpochSeconds(10),
                lastSeen = Instant.fromEpochSeconds(60),
                expiresAt = Instant.fromEpochSeconds(1860),
            )
        val moved = device("http://192.168.4.21:1400/desc.xml", bootId = 1, server = "Sonos/1")
        val rebooted = device("http://192.168.4.20:1400/desc.xml", bootId = 2, server = "Sonos/1")

        assertEquals(a, refreshed)
        assertEquals(a.hashCode(), refreshed.hashCode())
        assertNotEquals(a, moved)
        assertNotEquals(a, rebooted)
    }
}
