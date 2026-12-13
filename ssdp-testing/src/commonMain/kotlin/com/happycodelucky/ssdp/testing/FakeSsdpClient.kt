/*
 * :ssdp-testing — public, scriptable fake for the SsdpClient interface.
 *
 * Unlike reachable (which has a process singleton + installForTesting), SsdpClient
 * is always constructed per-use, so the fake simply implements SsdpClient directly
 * with an in-memory registry tests can drive. No real multicast socket, no
 * platform dependency — usable from commonTest on every target.
 */
package com.happycodelucky.ssdp.testing

import com.happycodelucky.kotlinresult.Result
import com.happycodelucky.ssdp.DescriptionException
import com.happycodelucky.ssdp.DeviceChange
import com.happycodelucky.ssdp.DeviceDescription
import com.happycodelucky.ssdp.DiscoveredDevice
import com.happycodelucky.ssdp.SearchSession
import com.happycodelucky.ssdp.SearchTarget
import com.happycodelucky.ssdp.SsdpClient
import com.happycodelucky.ssdp.SsdpDeviceListener
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.experimental.ExperimentalObjCName
import kotlin.native.ObjCName

/**
 * Scriptable fake [SsdpClient] for tests.
 *
 * Drives [devices] and [changes] from in-memory state instead of a multicast
 * socket. Push devices in with [emitFound] / [emitUpdated] / [emitRemoved] (which
 * keep [devices] and [changes] consistent) or replace the whole set with
 * [setDevices]. Records every [search] / [stopSearch] / [close] call so a test can
 * assert the unit under test drove discovery as expected.
 *
 * Searches are modeled as [SearchSession]s, additive like the real client's:
 * [search] returns a session that stays in [openSessions] until it is closed,
 * [stopSearch] or [close] runs, and [searchingTargets] is the union the real client
 * would be M-SEARCHing for. The fake sends nothing and keeps no clock, so a
 * session's `timeout` is only recorded (in [searchedTimeouts]); to model it
 * elapsing, close the session.
 *
 * Registered [SsdpDeviceListener]s are driven in lockstep with the emit helpers —
 * each `emit*` (and [clearDevices]) synchronously invokes the matching listener
 * callback right after emitting on [changes], so a test asserting on a listener
 * sees callbacks without advancing the scheduler.
 *
 * ### Driving discovery
 *
 * ```kotlin
 * val fake = FakeSsdpClient()
 * fake.emitFound(device)          // adds to devices, emits DeviceChange.Found
 * fake.emitRemoved(device, DeviceChange.Removed.Reason.Byebye)
 * ```
 *
 * ### Asserting calls
 *
 * ```kotlin
 * val search = fake.search(setOf(SearchTarget.All))
 * assertEquals(listOf(setOf(SearchTarget.All)), fake.searchedTargets)
 * assertEquals(1, fake.searchCallCount)
 * assertEquals(setOf(SearchTarget.All), fake.searchingTargets)
 * search.close()
 * assertEquals(emptySet(), fake.searchingTargets)
 * ```
 *
 * Renames cleanly across the Swift bridge: in Swift the class reads as
 * `FakeSsdpClient` with `emitFound(_:)`, `emitRemoved(_:reason:)`, etc.
 */
@OptIn(ExperimentalObjCName::class)
@ObjCName(name = "SsdpTestingFakeSsdpClient", swiftName = "FakeSsdpClient")
@Suppress("TooManyFunctions")
public class FakeSsdpClient : SsdpClient {
    // @Suppress("TooManyFunctions"): this test double necessarily mirrors the full
    // SsdpClient surface (every interface method) plus its scripting/assertion
    // helpers, so its function count tracks the interface and only grows.
    private val _devices = MutableStateFlow<Map<String, DiscoveredDevice>>(emptyMap())
    override val devices: StateFlow<Map<String, DiscoveredDevice>> = _devices.asStateFlow()

    private val _changes = MutableSharedFlow<DeviceChange>(replay = 0, extraBufferCapacity = 64)
    override val changes: SharedFlow<DeviceChange> = _changes.asSharedFlow()

    // Registered listeners, driven in lockstep with the emit* helpers below.
    // Single-threaded test usage, so a plain list suffices (no lock).
    private val listeners = mutableListOf<SsdpDeviceListener>()

    /**
     * Non-assertion exceptions thrown by registered [SsdpDeviceListener]s during
     * [emitFound] / [emitUpdated] / [emitRemoved] / [clearDevices], in order.
     *
     * Mirrors the real client's listener isolation (one throwing listener does
     * not prevent subsequent listeners from running) while keeping unexpected
     * failures observable in tests. [AssertionError]s propagate immediately so
     * failing assertions inside a listener are never masked.
     */
    public val listenerErrors: MutableList<Throwable> = mutableListOf()

    private val _searchCallCount = atomic(0)
    private val _stopSearchCallCount = atomic(0)
    private val _clearDevicesCallCount = atomic(0)
    private val _closeCallCount = atomic(0)

    /** Targets passed to each [search] call, in order. */
    public val searchedTargets: MutableList<Set<SearchTarget>> = mutableListOf()

    /** Timeout passed to each [search] call, in order (`null` = no timeout). */
    public val searchedTimeouts: MutableList<kotlin.time.Duration?> = mutableListOf()

    // Every session [search] returned, in order. Guarded by `sessionLock`, so a
    // unit under test may open and close sessions from several threads.
    private val sessionLock = SynchronizedObject()
    private val sessions = mutableListOf<FakeSearchSession>()

    /**
     * Every [SearchSession] returned by [search], in call order, whether still
     * active or not. Check [SearchSession.isActive] to see which have ended.
     */
    public val openedSessions: List<SearchSession> get() = synchronized(sessionLock) { sessions.toList() }

    /** The sessions that are still active (not closed, stopped or ended by [close]), in open order. */
    public val openSessions: List<SearchSession> get() = synchronized(sessionLock) { sessions.filter { it.active } }

    /**
     * The union of every active session's targets: what the real client would be
     * M-SEARCHing for right now. Empty when no session is active.
     */
    public val searchingTargets: Set<SearchTarget>
        get() = synchronized(sessionLock) { sessions.filter { it.active }.flatMapTo(mutableSetOf()) { it.targets } }

    /** Number of [search] invocations. */
    public val searchCallCount: Int get() = _searchCallCount.value

    /** Number of [stopSearch] invocations. */
    public val stopSearchCallCount: Int get() = _stopSearchCallCount.value

    /** Number of [clearDevices] invocations. */
    public val clearDevicesCallCount: Int get() = _clearDevicesCallCount.value

    /** Number of [close] invocations. */
    public val closeCallCount: Int get() = _closeCallCount.value

    /** `true` once [close] has been called at least once. */
    public val wasClosed: Boolean get() = _closeCallCount.value > 0

    // --- Description scripting -----------------------------------------------

    private val scriptedDescriptions = mutableMapOf<String, Result<DeviceDescription>>()

    /**
     * Result returned by [description] for a USN with no specific stub. `null`
     * (the default) fails with [DescriptionException.NotFound] for that USN
     * (discovery doesn't auto-fetch, so an un-stubbed device legitimately has no
     * description yet).
     */
    public var defaultDescriptionResult: Result<DeviceDescription>? = null

    /** USNs passed to [description], in call order — asserts lazy-fetch timing. */
    public val descriptionRequests: MutableList<String> = mutableListOf()

    /**
     * USNs passed to [description] with `refresh = true`, in call order — lets a
     * test assert a manual reload actually requested a refresh.
     */
    public val descriptionRefreshRequests: MutableList<String> = mutableListOf()

    // Fake cache backing [cachedDescription]: populated when a [description] call
    // resolves to Success (mirroring the real client's cache-on-success), and
    // directly settable via [stubCachedDescription].
    private val cachedDescriptions = mutableMapOf<String, DeviceDescription>()

    /**
     * Script the [description] result for a specific USN: `Result.success(...)`,
     * or `Result.failure(...)` with a [DescriptionException].
     */
    public fun stubDescription(usn: String, result: Result<DeviceDescription>) {
        scriptedDescriptions[usn] = result
    }

    /**
     * Seed the synchronous [cachedDescription] cache for [usn] directly, without a
     * [description] call — for testing a consumer's render-time cache peek.
     */
    public fun stubCachedDescription(usn: String, description: DeviceDescription) {
        cachedDescriptions[usn] = description
    }

    // --- Scripting the registry ---------------------------------------------

    /** Add [device] to [devices] and emit a [DeviceChange.Found]. */
    @OptIn(ExperimentalObjCName::class)
    @ObjCName("emitFound")
    public suspend fun emitFound(device: DiscoveredDevice) {
        _devices.value = _devices.value + (device.usn to device)
        val change = DeviceChange.Found(device)
        _changes.emit(change)
        notifyListeners(change)
    }

    /** Replace [device] in [devices] and emit a [DeviceChange.Updated]. */
    @OptIn(ExperimentalObjCName::class)
    @ObjCName("emitUpdated")
    public suspend fun emitUpdated(device: DiscoveredDevice) {
        _devices.value = _devices.value + (device.usn to device)
        val change = DeviceChange.Updated(device)
        _changes.emit(change)
        notifyListeners(change)
    }

    /** Remove [device] from [devices] and emit a [DeviceChange.Removed] with [reason]. */
    @OptIn(ExperimentalObjCName::class)
    @ObjCName("emitRemoved")
    public suspend fun emitRemoved(device: DiscoveredDevice, reason: DeviceChange.Removed.Reason) {
        _devices.value = _devices.value - device.usn
        cachedDescriptions.remove(device.usn)
        val change = DeviceChange.Removed(device, reason)
        _changes.emit(change)
        notifyListeners(change)
    }

    /** Replace the entire device set without emitting change events. */
    public fun setDevices(devices: List<DiscoveredDevice>) {
        _devices.value = devices.associateBy { it.usn }
    }

    // --- SsdpClient ---------------------------------------------------------

    override suspend fun search(targets: Set<SearchTarget>, maxWaitSeconds: Int, timeout: kotlin.time.Duration?): SearchSession {
        _searchCallCount.incrementAndGet()
        searchedTargets.add(targets)
        searchedTimeouts.add(timeout)
        // Like the real client: an empty target set, or a closed client, yields a
        // session that is inactive from the start.
        val session = FakeSearchSession(targets, active = targets.isNotEmpty() && !wasClosed)
        synchronized(sessionLock) { sessions.add(session) }
        return session
    }

    override suspend fun stopSearch() {
        _stopSearchCallCount.incrementAndGet()
        endAllSessions()
    }

    /** End every active session, as the real client's stopSearch() and close() do. */
    private fun endAllSessions() {
        synchronized(sessionLock) { sessions.forEach { it.active = false } }
    }

    /** The fake's [SearchSession]: an active flag guarded by [sessionLock]. */
    private inner class FakeSearchSession(override val targets: Set<SearchTarget>, active: Boolean) : SearchSession {
        var active: Boolean = active

        override val isActive: Boolean get() = synchronized(sessionLock) { active }

        override fun close() {
            synchronized(sessionLock) { active = false }
        }

        override fun toString(): String = "FakeSearchSession(targets=$targets, isActive=$isActive)"
    }

    override suspend fun clearDevices() {
        _clearDevicesCallCount.incrementAndGet()
        val evicted = _devices.value.values.toList()
        _devices.value = emptyMap()
        cachedDescriptions.clear()
        evicted.forEach { device ->
            val change = DeviceChange.Removed(device, DeviceChange.Removed.Reason.Cleared)
            _changes.emit(change)
            notifyListeners(change)
        }
    }

    override fun addListener(listener: SsdpDeviceListener) {
        if (wasClosed) return
        if (listener !in listeners) listeners.add(listener)
    }

    override fun removeListener(listener: SsdpDeviceListener) {
        listeners.remove(listener)
    }

    /** Mirror [change] to registered listeners, matching the real client's fan-out. */
    private fun notifyListeners(change: DeviceChange) {
        listeners.toList().forEach { listener ->
            try {
                when (change) {
                    is DeviceChange.Found -> listener.onFound(change.device)
                    is DeviceChange.Updated -> listener.onUpdated(change.device)
                    is DeviceChange.Removed -> listener.onRemoved(change.device, change.reason)
                }
            } catch (e: AssertionError) {
                throw e
            } catch (e: Throwable) {
                listenerErrors.add(e)
            }
        }
    }

    override suspend fun description(device: DiscoveredDevice, refresh: Boolean): Result<DeviceDescription> =
        recordAndResolve(device.usn, refresh)

    override suspend fun description(usn: String, refresh: Boolean): Result<DeviceDescription> = recordAndResolve(usn, refresh)

    private fun recordAndResolve(usn: String, refresh: Boolean): Result<DeviceDescription> {
        descriptionRequests.add(usn)
        if (refresh) descriptionRefreshRequests.add(usn)
        val result =
            scriptedDescriptions[usn]
                ?: defaultDescriptionResult
                ?: Result.failure(DescriptionException.NotFound(usn))
        // Mirror the real client: a successful fetch populates the sync cache.
        result.getOrNull()?.let { cachedDescriptions[usn] = it }
        return result
    }

    override fun cachedDescription(device: DiscoveredDevice): DeviceDescription? = cachedDescriptions[device.usn]

    override fun cachedDescription(usn: String): DeviceDescription? = cachedDescriptions[usn]

    override fun close() {
        _closeCallCount.incrementAndGet()
        endAllSessions()
        listeners.clear()
    }
}
