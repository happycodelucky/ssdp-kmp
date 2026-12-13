/*
 * ssdp-kmp — client wiring tests: socket → parser → registry, and
 * search() → M-SEARCH send + retransmit. All under runTest virtual time with a
 * fake socket (no real multicast).
 */
package com.happycodelucky.ssdp.internal

import app.cash.turbine.test
import com.happycodelucky.ssdp.DescriptionException
import com.happycodelucky.ssdp.DeviceChange
import com.happycodelucky.ssdp.DiscoveredDevice
import com.happycodelucky.ssdp.SearchTarget
import com.happycodelucky.ssdp.SsdpDeviceListener
import com.happycodelucky.ssdp.cachedDescription
import com.happycodelucky.ssdp.description
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SsdpClientImplTest {
    // A MockEngine serving the Sonos description fixture, so the client's
    // description() path is exercised without real HTTP. (The default
    // descriptionHttpClient() would build a real CIO client — fine for tests
    // that never call description(), but we pass a mock so the one that does
    // gets a deterministic body.)
    private fun descriptionMock(): HttpClient =
        HttpClient(
            MockEngine {
                respond(
                    content = ByteReadChannel(DescriptionFixtures.SONOS_ZONEPLAYER),
                    status = HttpStatusCode.OK,
                    headers = headersOf("Content-Type", "text/xml"),
                )
            },
        )

    private fun TestScope.newClient(socket: FakeMulticastSocket, httpClient: HttpClient = descriptionMock()): SsdpClientImpl =
        SsdpClientImpl(
            socketFactory = { socket },
            parentScope = this,
            clock = TestClock(testScheduler),
            timeSource = TestTimeSource(testScheduler),
            httpClient = httpClient,
        )

    @Test
    fun incomingResponseLandsInRegistry() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent() // let the receive-loop coroutine start collecting.

            client.devices.test {
                assertEquals(emptyMap(), awaitItem()) // initial StateFlow value.
                socket.deliver(Fixtures.MSEARCH_RESPONSE_SONOS)
                runCurrent()
                val devices = awaitItem()
                assertEquals(1, devices.size)
                val device = devices.values.single()
                assertEquals(
                    "uuid:RINCON_000E58A1B2C300400::urn:schemas-upnp-org:device:ZonePlayer:1",
                    device.usn,
                )
                assertEquals(1800.seconds, device.cacheControl)
                cancelAndIgnoreRemainingEvents()
            }
            client.close()
        }

    @Test
    fun searchSendsMSearchPerTargetThenRetransmits() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            client.search(setOf(SearchTarget.All, SearchTarget.RootDevice), maxWaitSeconds = 2)
            runCurrent()
            // First immediate M-SEARCH for each of the two targets.
            assertEquals(2, socket.sent.size)
            assertTrue(socket.sentText.any { it.contains("ST: ssdp:all") })
            assertTrue(socket.sentText.any { it.contains("ST: upnp:rootdevice") })

            // Advance 1s → one retransmit per target → +2.
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(4, socket.sent.size)

            client.close()
        }

    @Test
    fun stopSearchHaltsRetransmission() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            client.search(setOf(SearchTarget.All))
            runCurrent()
            assertEquals(1, socket.sent.size)

            client.stopSearch()
            advanceTimeBy(10.seconds)
            runCurrent()
            // No further sends after stopSearch.
            assertEquals(1, socket.sent.size)

            client.close()
        }

    @Test
    fun searchTimeoutStopsRetransmissionButKeepsDevicesAndListening() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            // Retransmit only for 5s.
            client.search(setOf(SearchTarget.All), timeout = 5.seconds)
            runCurrent()
            assertEquals(1, socket.sent.size) // first M-SEARCH.

            // During the window, the stepped cadence retransmits (1s steps to 5s).
            advanceTimeBy(5.seconds)
            runCurrent()
            val sentDuringWindow = socket.sent.size
            assertTrue(sentDuringWindow > 1, "expected retransmits during the window")

            // Well past the timeout — no further broadcasts.
            advanceTimeBy(60.seconds)
            runCurrent()
            assertEquals(sentDuringWindow, socket.sent.size)

            // Passive NOTIFY listening still works after the search timed out:
            // a device arriving now still lands in the registry.
            socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            assertEquals(1, client.devices.value.size)

            client.close()
        }

    @Test
    fun emptyTargetSetOpensAnInactiveSessionAndLeavesOthersSearching() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            val all = client.search(setOf(SearchTarget.All))
            runCurrent()
            assertEquals(1, socket.sent.size)

            // Searches are additive, so an empty set no longer stops the others.
            val empty = client.search(emptySet())
            assertFalse(empty.isActive)
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(2, socket.sent.size)
            assertTrue(all.isActive)

            client.close()
        }

    @Test
    fun onNetworkChangedResetsRegistry() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            client.changes.test {
                socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
                runCurrent()
                assertTrue(awaitItem() is DeviceChange.Found)

                client.onNetworkChanged(NetworkKey("Wifi", "192.168.1.0/24"), NetworkKey("Wifi", "10.0.0.0/24"))
                val change = awaitItem()
                assertTrue(change is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.NetworkChanged, change.reason)
                cancelAndIgnoreRemainingEvents()
            }
            client.close()
        }

    @Test
    fun clearDevicesEmptiesRegistryWithClearedReason() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            client.changes.test {
                socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
                runCurrent()
                assertTrue(awaitItem() is DeviceChange.Found)

                client.clearDevices()
                val change = awaitItem()
                assertTrue(change is DeviceChange.Removed)
                assertEquals(DeviceChange.Removed.Reason.Cleared, change.reason)
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(client.devices.value.isEmpty())
            client.close()
        }

    @Test
    fun closeClosesSocket() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()
            client.close()
            assertTrue(socket.closed)
        }

    @Test
    fun descriptionFetchesForDiscoveredDevice() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            // Discover the Sonos device (its description fixture is what the mock serves).
            socket.deliver(Fixtures.MSEARCH_RESPONSE_SONOS)
            runCurrent()
            val device =
                client.devices.value.values
                    .single()

            val result = client.description(device)
            assertEquals("Sonos Arc Ultra", result.assertSuccess().device.modelName)

            client.close()
        }

    @Test
    fun descriptionByUsnLooksUpRegistry() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()
            socket.deliver(Fixtures.MSEARCH_RESPONSE_SONOS)
            runCurrent()
            val usn =
                client.devices.value.keys
                    .single()

            val result = client.description(usn)
            result.assertSuccess()

            // Unknown USN → NotFound.
            client.description("uuid:does-not-exist").assertFailure<DescriptionException.NotFound>()

            client.close()
        }

    @Test
    fun descriptionAfterCloseReturnsNotFound() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()
            socket.deliver(Fixtures.MSEARCH_RESPONSE_SONOS)
            runCurrent()
            val device =
                client.devices.value.values
                    .single()

            client.close()
            client.description(device).assertFailure<DescriptionException.NotFound>()
        }

    // A device built directly (not via the registry) with NO cache-control, so no
    // expiry timer exists to fire under runTest's virtual-time auto-advance and
    // evict the description cache between two description() calls. description() /
    // cachedDescription() read only device.location/usn, so registry membership is
    // irrelevant for these — the point is the client → service → cache wiring.
    private fun sonosDevice(): DiscoveredDevice =
        DiscoveredDevice(
            usn = "uuid:RINCON_000E58A1B2C300400::urn:schemas-upnp-org:device:ZonePlayer:1",
            target = SearchTarget.RootDevice,
            location = "http://192.168.1.42:1400/xml/device_description.xml",
            server = null,
            cacheControl = null, // <-- no expiry timer
            bootId = null,
            configId = null,
            firstSeen = kotlin.time.Instant.fromEpochMilliseconds(0),
            lastSeen = kotlin.time.Instant.fromEpochMilliseconds(0),
            expiresAt = null,
            otherHeaders = com.happycodelucky.ssdp.SsdpHeaders.EMPTY,
        )

    @Test
    fun cachedDescriptionIsNullUntilFetchedThenReadableSynchronously() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()
            val device = sonosDevice()

            // Discovery never auto-fetches → nothing cached yet.
            assertEquals(null, client.cachedDescription(device))
            assertEquals(null, client.cachedDescription(device.usn))

            // After an explicit fetch, the synchronous peek returns the parsed doc.
            val fetched = client.description(device)
            fetched.assertSuccess()
            val cached = client.cachedDescription(device)
            assertEquals(fetched.assertSuccess(), cached)
            assertEquals(fetched.assertSuccess(), client.cachedDescription(device.usn))
            // The device-centric Kotlin extension reads the same cached value.
            assertEquals(fetched.assertSuccess(), device.cachedDescription(client))

            client.close()
        }

    @Test
    fun refreshThreadsThroughClientAndRefetches() =
        runTest {
            // A counting mock so we can prove refresh causes a second HTTP hit.
            val hits = atomic(0)
            val engine =
                MockEngine {
                    hits.incrementAndGet()
                    respond(
                        content = ByteReadChannel(DescriptionFixtures.SONOS_ZONEPLAYER),
                        status = HttpStatusCode.OK,
                        headers = headersOf("Content-Type", "text/xml"),
                    )
                }
            val socket = FakeMulticastSocket()
            val client = newClient(socket, httpClient = HttpClient(engine))
            runCurrent()
            val device = sonosDevice()

            client.description(device) // first fetch
            client.description(device) // cached — no new hit
            assertEquals(1, hits.value)

            client.description(device, refresh = true) // forced refetch
            assertEquals(2, hits.value)
            // The Kotlin extension's refresh path reaches the same code.
            device.description(client, refresh = true)
            assertEquals(3, hits.value)

            client.close()
        }

    // --- Listener fan-out (SsdpDeviceListener) -------------------------------

    /** Records listener callbacks as tagged strings for order/content assertions. */
    private class RecordingListener(private val onEach: (() -> Unit)? = null) : SsdpDeviceListener {
        val events = mutableListOf<String>()

        override fun onFound(device: DiscoveredDevice) {
            events.add("found:${device.usn}")
            onEach?.invoke()
        }

        override fun onUpdated(device: DiscoveredDevice) {
            events.add("updated:${device.usn}")
            onEach?.invoke()
        }

        override fun onRemoved(device: DiscoveredDevice, reason: DeviceChange.Removed.Reason) {
            events.add("removed:${device.usn}:$reason")
            onEach?.invoke()
        }
    }

    @Test
    fun listenerReceivesFoundThenRemovedWithReason() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            val listener = RecordingListener()
            client.addListener(listener)

            socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            client.clearDevices()
            runCurrent()

            val roku = "uuid:roku:ecp:YR0070123456::urn:dial-multiscreen-org:device:dial:1"
            assertEquals(
                listOf("found:$roku", "removed:$roku:Cleared"),
                listener.events,
            )
            client.close()
        }

    @Test
    fun listenerRegisteredAfterSearchStillReceivesChanges() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            // Start a search, then register — a late listener still gets deltas.
            client.search(setOf(SearchTarget.All))
            runCurrent()
            val listener = RecordingListener()
            client.addListener(listener)

            socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            assertEquals(1, listener.events.size)
            assertTrue(listener.events.single().startsWith("found:"))
            client.close()
        }

    @Test
    fun removeListenerStopsDelivery() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            val listener = RecordingListener()
            client.addListener(listener)
            client.removeListener(listener)

            socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            assertTrue(listener.events.isEmpty())
            client.close()
        }

    @Test
    fun closeClearsListenersAndPostCloseAddIsNoOp() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            val before = RecordingListener()
            client.addListener(before)
            client.close()

            // Registering after close is ignored; no delivery occurs (the
            // collector is cancelled anyway, but adding must also be a no-op).
            val after = RecordingListener()
            client.addListener(after)
            socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            assertTrue(before.events.isEmpty())
            assertTrue(after.events.isEmpty())
        }

    @Test
    fun throwingListenerDoesNotStopOtherListeners() =
        runTest {
            val socket = FakeMulticastSocket()
            val client = newClient(socket)
            runCurrent()

            val thrower = RecordingListener(onEach = { throw IllegalStateException("boom") })
            val healthy = RecordingListener()
            client.addListener(thrower)
            client.addListener(healthy)

            // First event: the thrower throws (caught + logged), the healthy one
            // still receives it — and the collector survives for the next event.
            socket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            client.clearDevices()
            runCurrent()

            assertEquals(2, healthy.events.size)
            assertTrue(healthy.events[0].startsWith("found:"))
            assertTrue(healthy.events[1].startsWith("removed:"))
            client.close()
        }

    @Test
    fun onNetworkChangedRebindsSocketClosesOldAndProbesActiveSearches() =
        runTest {
            val firstSocket = FakeMulticastSocket()
            val secondSocket = FakeMulticastSocket()
            val sockets = ArrayDeque(listOf(firstSocket, secondSocket))
            val tags = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
            var subnet = "192.168.1.0/24"
            val client =
                SsdpClientImpl(
                    socketFactory = { sockets.removeFirst() },
                    parentScope = this,
                    clock = TestClock(testScheduler),
                    timeSource = TestTimeSource(testScheduler),
                    networkTransportTags = tags,
                    subnetProbe = { subnet },
                    httpClient = descriptionMock(),
                )
            runCurrent()

            // Seed initial network and start an active search.
            tags.emit("Wifi")
            runCurrent()
            client.search(setOf(SearchTarget.All))
            runCurrent()
            assertEquals(1, firstSocket.sent.size)
            assertEquals(0, secondSocket.sent.size)

            firstSocket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            assertEquals(1, client.devices.value.size)

            // Switch LAN subnet: registry resets, old socket closes, new socket
            // binds, and active search immediately probes the new socket.
            subnet = "10.0.0.0/24"
            tags.emit("Wifi")
            runCurrent()

            assertTrue(firstSocket.closed)
            assertFalse(secondSocket.closed)
            assertTrue(client.devices.value.isEmpty())
            assertEquals(1, secondSocket.sent.size)

            // New socket receives datagrams into the registry.
            secondSocket.deliver(Fixtures.MSEARCH_RESPONSE_SONOS)
            runCurrent()
            assertEquals(1, client.devices.value.size)

            client.close()
            assertTrue(secondSocket.closed)
        }

    @Test
    fun onNetworkChangedStopsOldReceiveLoopBeforeResetSoBufferedLanADatagramCannotLeak() =
        runTest {
            val firstSocket = FakeMulticastSocket()
            val secondSocket = FakeMulticastSocket()
            val sockets = ArrayDeque(listOf(firstSocket, secondSocket))
            val client =
                SsdpClientImpl(
                    socketFactory = { sockets.removeFirst() },
                    parentScope = this,
                    clock = TestClock(testScheduler),
                    timeSource = TestTimeSource(testScheduler),
                    httpClient = descriptionMock(),
                )
            runCurrent()

            // Buffer a LAN-A datagram on firstSocket without advancing the
            // receive loop, then switch networks immediately. Because rebindSocket
            // cancels and joins the old receive loop before registry.reset(), the
            // buffered LAN-A datagram cannot leak into LAN-B's registry.
            firstSocket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            client.onNetworkChanged(NetworkKey("Wifi", "192.168.1.0/24"), NetworkKey("Wifi", "10.0.0.0/24"))
            runCurrent()

            assertTrue(firstSocket.closed)
            assertTrue(client.devices.value.isEmpty())

            // LAN-B socket is actively collecting after the reset.
            secondSocket.deliver(Fixtures.MSEARCH_RESPONSE_SONOS)
            runCurrent()
            assertEquals(1, client.devices.value.size)

            client.close()
        }

    @Test
    fun onNetworkChangedKeepsPreviousSocketWhenReopenFails() =
        runTest {
            val firstSocket = FakeMulticastSocket()
            var calls = 0
            val client =
                SsdpClientImpl(
                    socketFactory = {
                        calls++
                        if (calls == 1) {
                            firstSocket
                        } else {
                            throw com.happycodelucky.ssdp.SsdpError
                                .MulticastJoinFailed("offline")
                        }
                    },
                    parentScope = this,
                    clock = TestClock(testScheduler),
                    timeSource = TestTimeSource(testScheduler),
                    httpClient = descriptionMock(),
                )
            runCurrent()

            client.onNetworkChanged(NetworkKey("Wifi", "192.168.1.0/24"), NetworkKey("None", null))
            assertFalse(firstSocket.closed)

            firstSocket.deliver(Fixtures.NOTIFY_ALIVE_ROKU)
            runCurrent()
            assertEquals(1, client.devices.value.size)
            client.close()
        }

    @Test
    fun socketFactoryFailureClosesOwnedHttpClient() =
        runTest {
            val httpClient = descriptionMock()
            val error =
                runCatching {
                    SsdpClientImpl(
                        socketFactory = {
                            throw com.happycodelucky.ssdp.SsdpError
                                .MulticastJoinFailed("boom")
                        },
                        parentScope = this,
                        clock = TestClock(testScheduler),
                        timeSource = TestTimeSource(testScheduler),
                        httpClient = httpClient,
                    )
                }.exceptionOrNull()
            assertTrue(error is com.happycodelucky.ssdp.SsdpError.MulticastJoinFailed)
            assertFalse(httpClient.coroutineContext[kotlinx.coroutines.Job]?.isActive ?: true)
        }
}
