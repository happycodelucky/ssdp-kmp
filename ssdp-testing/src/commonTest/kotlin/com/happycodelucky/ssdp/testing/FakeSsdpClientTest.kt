/*
 * :ssdp-testing — tests for the public fake.
 */
package com.happycodelucky.ssdp.testing

import app.cash.turbine.test
import com.happycodelucky.kotlinresult.Result
import com.happycodelucky.ssdp.Device
import com.happycodelucky.ssdp.DeviceChange
import com.happycodelucky.ssdp.DeviceDescription
import com.happycodelucky.ssdp.DiscoveredDevice
import com.happycodelucky.ssdp.SearchTarget
import com.happycodelucky.ssdp.SpecVersion
import com.happycodelucky.ssdp.SsdpDeviceListener
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class FakeSsdpClientTest {
    private fun device(usn: String): DiscoveredDevice =
        DiscoveredDevice(
            usn = usn,
            target = SearchTarget.RootDevice,
            location = "http://192.168.1.5/desc.xml",
            server = "Test/1.0",
            cacheControl = null,
            bootId = null,
            configId = null,
            firstSeen = Instant.fromEpochMilliseconds(0),
            lastSeen = Instant.fromEpochMilliseconds(0),
            expiresAt = null,
            otherHeaders = com.happycodelucky.ssdp.SsdpHeaders.EMPTY,
        )

    @Test
    fun emitFoundUpdatesDevicesAndChanges() =
        runTest {
            withFakeSsdpClient { fake ->
                fake.changes.test {
                    fake.emitFound(device("usn-1"))
                    assertTrue(awaitItem() is DeviceChange.Found)
                    cancelAndIgnoreRemainingEvents()
                }
                assertEquals(1, fake.devices.value.size)
            }
        }

    @Test
    fun emitRemovedDropsDeviceWithReason() =
        runTest {
            withFakeSsdpClient { fake ->
                val d = device("usn-1")
                fake.emitFound(d)
                fake.changes.test {
                    fake.emitRemoved(d, DeviceChange.Removed.Reason.Byebye)
                    val change = awaitItem()
                    assertTrue(change is DeviceChange.Removed)
                    assertEquals(DeviceChange.Removed.Reason.Byebye, change.reason)
                    cancelAndIgnoreRemainingEvents()
                }
                assertTrue(fake.devices.value.isEmpty())
            }
        }

    @Test
    fun clearDevicesEmptiesAndEmitsCleared() =
        runTest {
            withFakeSsdpClient { fake ->
                fake.emitFound(device("usn-1"))
                fake.emitFound(device("usn-2"))
                fake.changes.test {
                    fake.clearDevices()
                    val first = awaitItem()
                    assertTrue(first is DeviceChange.Removed)
                    assertEquals(DeviceChange.Removed.Reason.Cleared, first.reason)
                    val second = awaitItem()
                    assertTrue(second is DeviceChange.Removed)
                    assertEquals(DeviceChange.Removed.Reason.Cleared, second.reason)
                    cancelAndIgnoreRemainingEvents()
                }
                assertTrue(fake.devices.value.isEmpty())
                assertEquals(1, fake.clearDevicesCallCount)
            }
        }

    @Test
    fun recordsSearchCalls() =
        runTest {
            withFakeSsdpClient { fake ->
                fake.search(setOf(SearchTarget.All))
                fake.search(setOf(SearchTarget.RootDevice))
                assertEquals(2, fake.searchCallCount)
                assertEquals(
                    listOf(setOf(SearchTarget.All), setOf(SearchTarget.RootDevice)),
                    fake.searchedTargets,
                )
            }
        }

    @Test
    fun sessionsAreAdditiveAndCloseWithdrawsOnlyTheirTargets() =
        runTest {
            withFakeSsdpClient { fake ->
                val roku = SearchTarget.Custom("roku:ecp")
                val a = fake.search(setOf(SearchTarget.All, roku))
                val b = fake.search(setOf(roku))
                assertEquals(setOf(SearchTarget.All, roku), fake.searchingTargets)
                assertEquals(listOf(a, b), fake.openSessions)

                a.close()
                assertFalse(a.isActive)
                assertEquals(setOf(roku), fake.searchingTargets)
                assertEquals(listOf(b), fake.openSessions)
                assertEquals(listOf(a, b), fake.openedSessions)

                a.close() // idempotent
                b.close()
                assertTrue(fake.searchingTargets.isEmpty())
                assertTrue(fake.openSessions.isEmpty())
            }
        }

    @Test
    fun emptyTargetsYieldAnInactiveSession() =
        runTest {
            withFakeSsdpClient { fake ->
                val all = fake.search(setOf(SearchTarget.All))
                val empty = fake.search(emptySet())
                assertFalse(empty.isActive)
                assertTrue(all.isActive)
                assertEquals(setOf(SearchTarget.All), fake.searchingTargets)
            }
        }

    @Test
    fun stopSearchAndCloseEndEverySession() =
        runTest {
            val fake = FakeSsdpClient()
            val a = fake.search(setOf(SearchTarget.All))
            fake.stopSearch()
            assertFalse(a.isActive)
            assertTrue(fake.searchingTargets.isEmpty())

            val b = fake.search(setOf(SearchTarget.RootDevice))
            assertTrue(b.isActive)
            fake.close()
            assertFalse(b.isActive)
            b.close() // a no-op after the client closed

            val late = fake.search(setOf(SearchTarget.All))
            assertFalse(late.isActive, "a session opened on a closed client is born inactive")
            assertEquals(3, fake.openedSessions.size)
        }

    @Test
    fun withFakeSsdpClientClosesOnExit() =
        runTest {
            lateinit var captured: FakeSsdpClient
            withFakeSsdpClient { fake ->
                captured = fake
                assertEquals(0, fake.closeCallCount)
            }
            assertTrue(captured.wasClosed)
        }

    @Test
    fun setDevicesReplacesWithoutEvents() =
        runTest {
            withFakeSsdpClient { fake ->
                fake.setDevices(listOf(device("a"), device("b")))
                assertEquals(setOf("a", "b"), fake.devices.value.keys)
            }
        }

    // --- Listener fan-out ----------------------------------------------------

    private class RecordingListener : SsdpDeviceListener {
        val events = mutableListOf<String>()

        override fun onFound(device: DiscoveredDevice) {
            events.add("found:${device.usn}")
        }

        override fun onUpdated(device: DiscoveredDevice) {
            events.add("updated:${device.usn}")
        }

        override fun onRemoved(device: DiscoveredDevice, reason: DeviceChange.Removed.Reason) {
            events.add("removed:${device.usn}:$reason")
        }
    }

    @Test
    fun listenerReceivesFoundUpdatedRemovedInLockstepWithEmits() =
        runTest {
            withFakeSsdpClient { fake ->
                val listener = RecordingListener()
                fake.addListener(listener)

                val d = device("usn-1")
                fake.emitFound(d)
                fake.emitUpdated(d)
                fake.emitRemoved(d, DeviceChange.Removed.Reason.Byebye)

                assertEquals(
                    listOf("found:usn-1", "updated:usn-1", "removed:usn-1:Byebye"),
                    listener.events,
                )
            }
        }

    @Test
    fun clearDevicesNotifiesListenersWithCleared() =
        runTest {
            withFakeSsdpClient { fake ->
                val listener = RecordingListener()
                fake.emitFound(device("a"))
                fake.emitFound(device("b"))
                fake.addListener(listener)
                fake.clearDevices()

                assertEquals(
                    listOf("removed:a:Cleared", "removed:b:Cleared"),
                    listener.events,
                )
            }
        }

    @Test
    fun removeListenerStopsDelivery() =
        runTest {
            withFakeSsdpClient { fake ->
                val listener = RecordingListener()
                fake.addListener(listener)
                fake.removeListener(listener)
                fake.emitFound(device("usn-1"))
                assertTrue(listener.events.isEmpty())
            }
        }

    @Test
    fun closeClearsListeners() =
        runTest {
            val listener = RecordingListener()
            val fake = FakeSsdpClient()
            fake.addListener(listener)
            fake.close()
            // Post-close registration is ignored; no delivery after close.
            fake.addListener(listener)
            fake.emitFound(device("usn-1"))
            assertTrue(listener.events.isEmpty())
            assertFalse(fake.devices.value.isEmpty()) // emit still mutates state
        }

    @Test
    fun stubbedSuccessPopulatesSyncCacheAndRefreshIsRecorded() =
        runTest {
            withFakeSsdpClient { fake ->
                val d = device("usn-desc")
                val desc =
                    DeviceDescription(
                        specVersion = SpecVersion(1, 0),
                        urlBase = null,
                        device =
                            Device(
                                deviceType = "urn:schemas-upnp-org:device:ZonePlayer:1",
                                friendlyName = "Fake",
                                manufacturer = null,
                                manufacturerUrl = null,
                                modelName = null,
                                modelNumber = null,
                                modelDescription = null,
                                modelUrl = null,
                                serialNumber = null,
                                udn = "uuid:usn-desc",
                                upc = null,
                                presentationUrl = null,
                            ),
                        sourceUrl = "http://192.168.1.5/desc.xml",
                    )
                fake.stubDescription("usn-desc", Result.success(desc))

                // Nothing cached until the (scripted) fetch runs.
                assertEquals(null, fake.cachedDescription(d))

                val result = fake.description(d, refresh = true)
                assertEquals(desc, result.getOrNull())
                // Success populated the sync cache (mirrors the real client).
                assertEquals(desc, fake.cachedDescription(d))
                assertEquals(desc, fake.cachedDescription("usn-desc"))
                // The refresh flag was recorded for assertion.
                assertEquals(listOf("usn-desc"), fake.descriptionRefreshRequests)
            }
        }

    @Test
    fun stubCachedDescriptionSeedsPeekWithoutAFetch() =
        runTest {
            withFakeSsdpClient { fake ->
                val desc =
                    DeviceDescription(
                        specVersion = SpecVersion(1, 1),
                        urlBase = null,
                        device =
                            Device(
                                deviceType = "urn:schemas-upnp-org:device:Basic:1",
                                friendlyName = null,
                                manufacturer = null,
                                manufacturerUrl = null,
                                modelName = null,
                                modelNumber = null,
                                modelDescription = null,
                                modelUrl = null,
                                serialNumber = null,
                                udn = "uuid:seeded",
                                upc = null,
                                presentationUrl = null,
                            ),
                        sourceUrl = "http://host/desc.xml",
                    )
                fake.stubCachedDescription("seeded", desc)
                assertEquals(desc, fake.cachedDescription("seeded"))
                // No description() call was made.
                assertTrue(fake.descriptionRequests.isEmpty())
            }
        }

    @Test
    fun emitUpdatedUpdatesDevicesStateFlow() =
        runTest {
            withFakeSsdpClient { fake ->
                val initial = device("usn-1")
                val moved =
                    DiscoveredDevice(
                        usn = "usn-1",
                        target = SearchTarget.RootDevice,
                        location = "http://192.168.1.99/desc.xml",
                        server = "Test/2.0",
                        cacheControl = null,
                        bootId = 2,
                        configId = null,
                        firstSeen = Instant.fromEpochMilliseconds(0),
                        lastSeen = Instant.fromEpochMilliseconds(1000),
                        expiresAt = null,
                        otherHeaders = com.happycodelucky.ssdp.SsdpHeaders.EMPTY,
                    )
                fake.devices.test {
                    assertEquals(emptyMap(), awaitItem())
                    fake.emitFound(initial)
                    assertEquals("http://192.168.1.5/desc.xml", awaitItem()["usn-1"]?.location)
                    fake.emitUpdated(moved)
                    assertEquals("http://192.168.1.99/desc.xml", awaitItem()["usn-1"]?.location)
                    cancelAndIgnoreRemainingEvents()
                }
            }
        }

    @Test
    fun emitRemovedAndClearDevicesEvictCachedDescriptions() =
        runTest {
            withFakeSsdpClient { fake ->
                val desc =
                    DeviceDescription(
                        specVersion = SpecVersion(1, 0),
                        urlBase = null,
                        device =
                            Device(
                                deviceType = "urn:schemas-upnp-org:device:Basic:1",
                                friendlyName = "Cached",
                                manufacturer = null,
                                manufacturerUrl = null,
                                modelName = null,
                                modelNumber = null,
                                modelDescription = null,
                                modelUrl = null,
                                serialNumber = null,
                                udn = "uuid:1",
                                upc = null,
                                presentationUrl = null,
                            ),
                        sourceUrl = "http://host/desc.xml",
                    )
                val d1 = device("u1")
                val d2 = device("u2")
                fake.emitFound(d1)
                fake.emitFound(d2)
                fake.stubCachedDescription("u1", desc)
                fake.stubCachedDescription("u2", desc)

                fake.emitRemoved(d1, DeviceChange.Removed.Reason.Byebye)
                assertEquals(null, fake.cachedDescription("u1"))
                assertEquals(desc, fake.cachedDescription("u2"))

                fake.clearDevices()
                assertEquals(null, fake.cachedDescription("u2"))
            }
        }

    @Test
    fun throwingListenerIsRecordedAndDoesNotBlockOthersWhileAssertionErrorPropagates() =
        runTest {
            withFakeSsdpClient { fake ->
                val healthy = RecordingListener()
                val boom = IllegalStateException("listener boom")
                fake.addListener(
                    object : SsdpDeviceListener {
                        override fun onFound(device: DiscoveredDevice) = throw boom

                        override fun onUpdated(device: DiscoveredDevice) = Unit

                        override fun onRemoved(device: DiscoveredDevice, reason: DeviceChange.Removed.Reason) = Unit
                    },
                )
                fake.addListener(healthy)

                fake.emitFound(device("u1"))
                assertEquals(listOf("found:u1"), healthy.events)
                assertEquals(listOf<Throwable>(boom), fake.listenerErrors)

                val assertion = AssertionError("test assertion failed")
                fake.addListener(
                    object : SsdpDeviceListener {
                        override fun onFound(device: DiscoveredDevice) = throw assertion

                        override fun onUpdated(device: DiscoveredDevice) = Unit

                        override fun onRemoved(device: DiscoveredDevice, reason: DeviceChange.Removed.Reason) = Unit
                    },
                )
                val caught =
                    try {
                        fake.emitFound(device("u2"))
                        null
                    } catch (e: AssertionError) {
                        e
                    }
                assertEquals(assertion, caught)
            }
        }
}
