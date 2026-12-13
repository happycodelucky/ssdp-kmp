/*
 * ssdp-kmp — device registry lifecycle tests, all under runTest virtual time.
 *
 * Covers the transition/removal paths the registry adds over swift-ssdp:
 * Found on first sight, Updated on a material change (bootId), Removed on
 * byebye, Removed on max-age expiry, a full NetworkChanged reset, and a
 * Cleared reset (consumer-initiated clear).
 */
package com.happycodelucky.ssdp.internal

import app.cash.turbine.test
import com.happycodelucky.ssdp.DeviceChange
import com.happycodelucky.ssdp.Notification
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceRegistryTest {
    private fun TestScope.newRegistry(): DeviceRegistry = DeviceRegistry(scope = this, clock = TestClock(testScheduler))

    @Test
    fun aliveAddsDeviceAsFound() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry)
                val change = awaitItem()
                assertTrue(change is DeviceChange.Found)
                assertEquals(ROKU_USN, change.device.usn)
                assertEquals("http://192.168.1.77:8060/dial/dd.xml", change.device.location)
                assertEquals(1800.seconds, change.device.cacheControl)
                cancelAndIgnoreRemainingEvents()
            }
            assertEquals(1, registry.deviceSet.value.size)
        }

    @Test
    fun bootIdChangeYieldsUpdatedAndUpdatesDeviceSet() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry, bootId = 7)
                assertTrue(awaitItem() is DeviceChange.Found)
                assertEquals(7, registry.deviceSet.value[ROKU_USN]?.bootId)

                // Re-announce with a new BOOTID → device rebooted → Updated and
                // deviceSet reflects the new value (not conflated by USN-only equals).
                ingestAlive(registry, bootId = 8)
                val change = awaitItem()
                assertTrue(change is DeviceChange.Updated)
                assertEquals(8, change.device.bootId)
                assertEquals(8, registry.deviceSet.value[ROKU_USN]?.bootId)

                // Subsequent refresh with the same new BOOTID must NOT spam Updated.
                ingestAlive(registry, bootId = 8)
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun deviceSetStateFlowEmitsWhenLocationChangesAndConflatesPureRefreshes() =
        runTest {
            val registry = newRegistry()
            registry.deviceSet.test {
                assertEquals(emptyMap(), awaitItem())
                ingestAlive(registry, location = "http://192.168.1.77:8060/dial/dd.xml")
                assertEquals("http://192.168.1.77:8060/dial/dd.xml", awaitItem()[ROKU_USN]?.location)

                // Pure refresh at a later timestamp: lastSeen/expiresAt advance,
                // but metadata is unchanged → StateFlow conflates, no extra UI emit.
                advanceTimeBy(60.seconds)
                ingestAlive(registry, location = "http://192.168.1.77:8060/dial/dd.xml")
                expectNoEvents()

                ingestAlive(registry, location = "http://192.168.1.99:8060/dial/dd.xml")
                assertEquals("http://192.168.1.99:8060/dial/dd.xml", awaitItem()[ROKU_USN]?.location)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun updateNotificationAppliesNextBootIdAndConfigIdChange() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry, bootId = 7, configId = 1)
                assertTrue(awaitItem() is DeviceChange.Found)

                registry.ingestNotification(
                    parseNotify(
                        wire(
                            "NOTIFY * HTTP/1.1",
                            "LOCATION: http://192.168.1.77:8060/dial/dd.xml",
                            "NT: urn:dial-multiscreen-org:device:dial:1",
                            "NTS: ssdp:update",
                            "USN: $ROKU_USN",
                            "BOOTID.UPNP.ORG: 7",
                            "NEXTBOOTID.UPNP.ORG: 8",
                            "CONFIGID.UPNP.ORG: 2",
                        ),
                    ),
                )
                val updated = awaitItem()
                assertTrue(updated is DeviceChange.Updated)
                assertEquals(8, updated.device.bootId)
                assertEquals(2, updated.device.configId)
                assertEquals(8, registry.deviceSet.value[ROKU_USN]?.bootId)

                // Follow-up alive with bootId = 8 & configId = 2 is a pure refresh.
                ingestAlive(registry, bootId = 8, configId = 2)
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun identicalReannouncementYieldsNoEvent() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry, bootId = 7)
                assertTrue(awaitItem() is DeviceChange.Found)

                // Same bootId/location/cacheControl → pure refresh, no event.
                ingestAlive(registry, bootId = 7)
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun byebyeRemovesDevice() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry)
                assertTrue(awaitItem() is DeviceChange.Found)

                registry.ingestNotification(
                    parseNotify(
                        wire(
                            "NOTIFY * HTTP/1.1",
                            "NT: urn:dial-multiscreen-org:device:dial:1",
                            "NTS: ssdp:byebye",
                            "USN: $ROKU_USN",
                        ),
                    ),
                )
                val change = awaitItem()
                assertTrue(change is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.Byebye, change.reason)
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(registry.deviceSet.value.isEmpty())
        }

    @Test
    fun maxAgeExpiryRemovesDevice() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                // max-age = 1800s. After it elapses with no re-announce → expire.
                ingestAlive(registry)
                assertTrue(awaitItem() is DeviceChange.Found)

                advanceTimeBy(1800.seconds + 1.seconds)
                runCurrent()

                val change = awaitItem()
                assertTrue(change is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.Expired, change.reason)
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(registry.deviceSet.value.isEmpty())
        }

    @Test
    fun reannouncementBeforeExpiryKeepsDeviceAlive() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry, bootId = 7)
                assertTrue(awaitItem() is DeviceChange.Found)

                // Halfway to expiry, re-announce identically → refresh resets the
                // timer; no Updated (nothing material changed) and no Expired.
                advanceTimeBy(900.seconds)
                ingestAlive(registry, bootId = 7)
                runCurrent()
                expectNoEvents()

                // Advance past the *original* deadline (1800s) but within the
                // refreshed window (900 + 1800 = 2700s) — must NOT expire.
                advanceTimeBy(1000.seconds)
                runCurrent()
                expectNoEvents()
                assertEquals(1, registry.deviceSet.value.size)

                // Advance past the *refreshed* deadline (2700s) — MUST now expire.
                advanceTimeBy(801.seconds)
                runCurrent()
                val expired = awaitItem()
                assertTrue(expired is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.Expired, expired.reason)
                assertTrue(registry.deviceSet.value.isEmpty())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun reannouncementWithoutCacheControlKeepsExpiryActive() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry, maxAgeSeconds = 1800)
                assertTrue(awaitItem() is DeviceChange.Found)

                advanceTimeBy(900.seconds)
                // Re-announce omitting CACHE-CONTROL: preserves previous max-age
                // and must still reschedule expiry rather than making the device immortal.
                ingestAlive(registry, maxAgeSeconds = null)
                runCurrent()
                expectNoEvents()

                advanceTimeBy(1801.seconds)
                runCurrent()
                val expired = awaitItem()
                assertTrue(expired is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.Expired, expired.reason)
                assertTrue(registry.deviceSet.value.isEmpty())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun largeResetDoesNotSuspendWhenNoCollectorIsAttached() =
        runTest {
            val registry = newRegistry()
            repeat(300) { i ->
                ingestAlive(registry, usn = "uuid:device-$i::upnp:rootdevice", maxAgeSeconds = null)
            }
            assertEquals(300, registry.deviceSet.value.size)

            registry.reset(DeviceChange.Removed.Reason.Cleared)
            assertTrue(registry.deviceSet.value.isEmpty())
        }

    @Test
    fun largeResetDeliversEveryDeltaToActiveCollectorWithoutDrops() =
        runTest {
            val registry = newRegistry()
            val expectedUsns = (0 until 300).map { "uuid:device-$it::upnp:rootdevice" }
            expectedUsns.forEach { usn ->
                ingestAlive(registry, usn = usn, maxAgeSeconds = null)
            }
            assertEquals(300, registry.deviceSet.value.size)

            registry.changes.test {
                registry.reset(DeviceChange.Removed.Reason.Cleared)
                val removedUsns =
                    buildList {
                        repeat(300) {
                            val change = awaitItem()
                            assertTrue(change is DeviceChange.Removed)
                            assertEquals(DeviceChange.Removed.Reason.Cleared, change.reason)
                            add(change.device.usn)
                        }
                    }
                assertEquals(expectedUsns, removedUsns)
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(registry.deviceSet.value.isEmpty())
        }

    @Test
    fun resetEvictsAllWithNetworkChangedReason() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry)
                assertTrue(awaitItem() is DeviceChange.Found)

                registry.reset()
                val change = awaitItem()
                assertTrue(change is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.NetworkChanged, change.reason)
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(registry.deviceSet.value.isEmpty())
        }

    @Test
    fun resetWithClearedReasonEvictsAllAsCleared() =
        runTest {
            val registry = newRegistry()
            registry.changes.test {
                ingestAlive(registry)
                assertTrue(awaitItem() is DeviceChange.Found)

                registry.reset(DeviceChange.Removed.Reason.Cleared)
                val change = awaitItem()
                assertTrue(change is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.Cleared, change.reason)
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(registry.deviceSet.value.isEmpty())
        }

    // --- helpers ------------------------------------------------------------

    private suspend fun ingestAlive(
        registry: DeviceRegistry,
        bootId: Int = 7,
        configId: Int = 1,
        location: String = "http://192.168.1.77:8060/dial/dd.xml",
        usn: String = ROKU_USN,
        maxAgeSeconds: Int? = 1800,
    ) {
        val headers =
            buildList {
                add("NOTIFY * HTTP/1.1")
                if (maxAgeSeconds != null) add("CACHE-CONTROL: max-age=$maxAgeSeconds")
                add("LOCATION: $location")
                add("NT: urn:dial-multiscreen-org:device:dial:1")
                add("NTS: ssdp:alive")
                add("USN: $usn")
                add("BOOTID.UPNP.ORG: $bootId")
                add("CONFIGID.UPNP.ORG: $configId")
            }
        registry.ingestNotification(parseNotify(wire(*headers.toTypedArray())))
    }

    private fun wire(vararg lines: String): String = lines.joinToString("\r\n") + "\r\n\r\n"

    private fun parseNotify(raw: String): Notification = (SsdpMessageParser.parse(raw) as SsdpMessage.Notify).notification

    private companion object {
        const val ROKU_USN = "uuid:roku:ecp:YR0070123456::urn:dial-multiscreen-org:device:dial:1"
    }
}
