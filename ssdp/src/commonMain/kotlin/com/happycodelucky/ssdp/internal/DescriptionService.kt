/*
 * ssdp-kmp — description fetch + cache.
 *
 * One collaborator owning the Ktor HTTP client, the XML parser, and the cache.
 * Folds the design's four concerns:
 *   - lazy fetch+parse of a device's LOCATION description document,
 *   - an in-memory cache keyed by USN, evicted via the registry's change stream,
 *   - in-flight de-duplication so N concurrent callers cause ONE HTTP fetch,
 *   - per-network memory: a network switch parks the successful descriptions
 *     under the network being left, and returning to it restores each one when
 *     its device is re-found at the same LOCATION (LESSONS D-014).
 *
 * Concurrency (CLAUDE.md §6): a single Mutex guards every map. The
 * `scope.async {}` launch is non-suspending, so it is safe to start under the
 * lock; the `await()` always happens OUTSIDE the lock, so a slow fetch never
 * blocks other USNs. Clock is injected for runTest virtual time (negative-TTL).
 */
package com.happycodelucky.ssdp.internal

import com.happycodelucky.kotlinresult.Result
import com.happycodelucky.ssdp.DescriptionException
import com.happycodelucky.ssdp.DeviceChange
import com.happycodelucky.ssdp.DeviceDescription
import com.happycodelucky.ssdp.DiscoveredDevice
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * @param scope the client's child scope; fetch coroutines and the eviction
 *   collector run here and are cancelled on client close.
 * @param clock "now" for negative-cache expiry; inject a virtual clock in tests.
 * @param httpClient Ktor client; owned and closed by [SsdpClientImpl], passed in.
 * @param registryChanges the registry's change stream — Removed events (byebye,
 *   expiry, AND network reset, which emits Removed(_, NetworkChanged) per device)
 *   evict the matching cache entry through one collector.
 * @param parser injected so tests can supply a fake; defaults to the xmlutil one.
 * @param negativeTtl how long a failed fetch is remembered to avoid hammering a
 *   dead/broken device. Successes never self-expire — they die with the device.
 * @param maxParkedNetworks how many networks' descriptions [switchNetwork] keeps;
 *   the least recently left network is dropped first.
 * @param parkedTtl how long a parked network's descriptions stay restorable. A
 *   network not rejoined within it is refetched from scratch.
 * @param currentLocation returns the registry's currently known `LOCATION` for
 *   a USN (or `null` when unknown). Prevents a caller holding a stale
 *   [DiscoveredDevice] snapshot from displacing a newer `LOCATION`'s in-flight
 *   fetch or cache entry.
 */
internal class DescriptionService(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val httpClient: HttpClient,
    registryChanges: SharedFlow<DeviceChange>,
    private val parser: DescriptionParser = XmlDescriptionParser,
    private val negativeTtl: Duration = 30.seconds,
    private val maxParkedNetworks: Int = DEFAULT_MAX_PARKED_NETWORKS,
    private val parkedTtl: Duration = 24.hours,
    private val currentLocation: (String) -> String? = { null },
) {
    private val mutex = Mutex()
    private val entries = mutableMapOf<String, Entry>() // key = usn
    private val inFlight = mutableMapOf<String, InFlight>() // key = usn
    private var nextFetchToken = 0L

    // Lock-free snapshot of successfully-parsed descriptions (usn -> DeviceDescription),
    // mirrored from [entries] on every mutation while the [mutex] is held. Enables a
    // synchronous, non-suspending cache peek ([cachedDescription]) without locking —
    // the same immutable-snapshot-swapped-atomically pattern the registry uses. Only
    // Success descriptions are mirrored; failures and negative-cache entries are not.
    private val successSnapshot = atomic<Map<String, DeviceDescription>>(emptyMap())

    // Descriptions parked by [switchNetwork], keyed by the network they were
    // fetched on. Insertion-ordered: the first key is the least recently left
    // network, dropped once more than [maxParkedNetworks] are held.
    private val parked = LinkedHashMap<NetworkKey, ParkedNetwork>()

    // The current network's parked descriptions (usn -> entry), restored by
    // [switchNetwork] and waiting for their device to be re-found. Promoted into
    // [entries] only when the device reappears at the same LOCATION, so a device
    // that moved or never returns is never served stale.
    private val warm = mutableMapOf<String, Entry.Success>()

    init {
        // One collector handles ALL eviction — byebye, max-age expiry, network
        // reset (reset() emits Removed(_, NetworkChanged) per device) and clear —
        // and restores warm entries as their devices are re-found.
        scope.launch {
            registryChanges.collect { change ->
                val device = change.device
                when (change) {
                    is DeviceChange.Removed -> evict(device.usn, change.reason)
                    is DeviceChange.Found, is DeviceChange.Updated -> mutex.withLock { promoteWarmLocked(device.usn, device.location) }
                }
            }
        }
    }

    /**
     * Get (or fetch+parse+cache) the description for [device]. Concurrent calls
     * for the same USN share one fetch. Fails with [DescriptionException.NotFound]
     * when the device has no LOCATION; every other failure is a
     * [DescriptionException] too, and only cancellation is thrown.
     *
     * @param refresh when true, bypass a valid cached result and force a fresh
     *   fetch. The refetch still coalesces with any in-flight fetch for this USN
     *   (a concurrent refresh won't cause two HTTP GETs). On success the cache is
     *   replaced; on failure the previous cached success (if
     *   any) is left intact rather than clobbered by a transient error — see
     *   [fetchParseAndStore].
     */
    suspend fun describe(device: DiscoveredDevice, refresh: Boolean = false): Result<DeviceDescription> {
        val location = device.location ?: return Result.failure(DescriptionException.NotFound(device.usn))
        val usn = device.usn

        // If the registry already tracks this USN at a different LOCATION, the
        // caller passed a stale DiscoveredDevice snapshot. Fetch directly
        // without touching the cache or displacing the live LOCATION's in-flight
        // fetch.
        val liveLocation = currentLocation(usn)
        if (liveLocation != null && liveLocation != location) {
            return fetchAndParse(location)
        }

        val deferred =
            mutex.withLock {
                // The eviction collector may not have seen this device's Found
                // yet; restore its parked description here so it's never refetched.
                promoteWarmLocked(usn, location)

                // A valid cache entry short-circuits the fetch — UNLESS refresh is
                // requested, in which case we fall straight through to (join or
                // start) a fetch, leaving the stale entry in place for now so a
                // failed refresh can preserve it.
                if (!refresh) {
                    when (val cached = entries[usn]) {
                        is Entry.Success -> {
                            if (cached.sourceUrl == location) {
                                return Result.success(cached.description) // still the same URL → serve cached success.
                            } else {
                                entries.remove(usn) // device moved (new LOCATION) → stale, drop.
                                successSnapshot.value = successSnapshot.value - usn
                            }
                        }

                        is Entry.Failure -> {
                            if (cached.sourceUrl == location && clock.now() < cached.expiresAt) {
                                return Result.failure(cached.error) // negative cache still valid → don't re-hit.
                            } else {
                                entries.remove(usn)
                            }
                        }

                        null -> {
                            // No cache entry — fall through to start a fetch below.
                        }
                    }
                }

                // Join an in-flight fetch for the same LOCATION, or start a new
                // one (detaching an older LOCATION's fetch without cancelling its
                // awaiters — B-006). `async` is non-suspending so starting it
                // under the lock is safe.
                val existingInFlight = inFlight[usn]
                if (existingInFlight != null && existingInFlight.location == location) {
                    existingInFlight.deferred
                } else {
                    val token = ++nextFetchToken
                    val started = scope.async { fetchParseAndStore(usn, location, refresh, token) }
                    inFlight[usn] = InFlight(token = token, location = location, deferred = started)
                    started
                }
            }

        // await() OUTSIDE the lock — a slow fetch must not block other USNs.
        return deferred.await()
    }

    /**
     * The already-fetched, successfully-parsed description for [usn], or `null`
     * if none is cached (never fetched, fetch failed, or evicted). Synchronous
     * and non-suspending — reads the lock-free [successSnapshot]; never triggers
     * a fetch.
     */
    fun cachedDescription(usn: String): DeviceDescription? = successSnapshot.value[usn]

    /**
     * The active network changed from [previous] to [current]. Parks every
     * successful description (active or still warm) under [previous], clears the
     * cache, and restores [current]'s parked descriptions as warm entries.
     *
     * Called by the client *before* the registry reset, so it never races the
     * `Removed(_, NetworkChanged)` events that reset emits; those then find
     * nothing to evict. In-flight fetches are detached, not cancelled (B-006):
     * their awaiters still get a result, but it isn't cached on the new network.
     *
     * A key with no subnet can't tell two LANs apart, so its descriptions are
     * dropped rather than parked, and nothing is restored for it.
     */
    suspend fun switchNetwork(previous: NetworkKey, current: NetworkKey) {
        mutex.withLock {
            val leaving = warm + entries.mapNotNull { (usn, entry) -> (entry as? Entry.Success)?.let { usn to it } }
            inFlight.clear()
            entries.clear()
            warm.clear()
            successSnapshot.value = emptyMap()

            val now = clock.now()
            if (previous.isIdentifiable && leaving.isNotEmpty()) {
                parked.remove(previous) // re-insert so it becomes the most recently left.
                parked[previous] = ParkedNetwork(leaving, parkedAt = now)
                while (parked.size > maxParkedNetworks) parked.remove(parked.keys.first())
            }
            val returning = parked.remove(current)
            if (returning != null && current.isIdentifiable && now - returning.parkedAt < parkedTtl) {
                warm.putAll(returning.entries)
            }
        }
    }

    /**
     * Must hold [mutex]. Move [usn]'s warm entry into the live cache if its device
     * is back at the same [location]. A different location means the document
     * moved, so the entry is dropped; a `null` location (first seen via byebye)
     * leaves it waiting for a sighting that carries one.
     */
    private fun promoteWarmLocked(usn: String, location: String?) {
        if (location == null) return
        val saved = warm.remove(usn) ?: return
        if (saved.sourceUrl != location || usn in entries) return
        entries[usn] = saved
        successSnapshot.value = successSnapshot.value + (usn to saved.description)
    }

    private suspend fun fetchParseAndStore(usn: String, location: String, refresh: Boolean, token: Long): Result<DeviceDescription> {
        val result = fetchAndParse(location)
        mutex.withLock {
            // Only publish if THIS fetch (matched by monotonic token) is still
            // the one of record — a concurrent evict()/switchNetwork() or a
            // newer LOCATION fetch may have detached our slot and installed a
            // newer fetch under the same USN.
            if (inFlight[usn]?.token == token) {
                inFlight.remove(usn)
                val liveLocation = currentLocation(usn)
                if (liveLocation != null && liveLocation != location) return result
                result.fold(
                    onSuccess = { description ->
                        entries[usn] = Entry.Success(location, description)
                        successSnapshot.value = successSnapshot.value + (usn to description)
                    },
                    onFailure = { error ->
                        // A failed *refresh* for the SAME LOCATION must not
                        // clobber a still-valid cached Success (a transient blip
                        // shouldn't evict good data). If the device moved to a
                        // new LOCATION, drop the stale Success unconditionally.
                        val existing = entries[usn]
                        val keepPriorSuccess = refresh && existing is Entry.Success && existing.sourceUrl == location
                        if (!keepPriorSuccess) {
                            if (existing is Entry.Success && existing.sourceUrl != location) {
                                entries.remove(usn)
                                successSnapshot.value = successSnapshot.value - usn
                            }
                            if (error is DescriptionException) {
                                entries[usn] = Entry.Failure(location, error, clock.now() + negativeTtl)
                            }
                        }
                    },
                )
            }
        }
        return result
    }

    private suspend fun fetchAndParse(location: String): Result<DeviceDescription> {
        // [runCancellable] rethrows CancellationException and routes any other
        // throwable to its onError mapping — so cooperative cancellation always
        // propagates (CLAUDE.md §6) from a single throw site.
        val response =
            runCancellable({ httpClient.get(location) }) { e ->
                return Result.failure(DescriptionException.FetchFailed(statusCode = null, message = e.message ?: "fetch error", cause = e))
            }
        if (!response.status.isSuccess()) {
            return Result.failure(
                DescriptionException.FetchFailed(statusCode = response.status.value, message = response.status.description),
            )
        }
        val body =
            runCancellable({ response.bodyAsText() }) { e ->
                return Result.failure(DescriptionException.FetchFailed(statusCode = null, message = e.message ?: "read error", cause = e))
            }
        // Many LAN devices answer a path-less LOCATION (or a health endpoint) with
        // a 200 that is NOT an XML description — e.g. a plain `status=ok`. Handing
        // that to the XML parser yields a cryptic "1:N - Non-whitespace text..."
        // error. Sniff first: a UPnP description always opens with `<` (a BOM and
        // leading whitespace aside). If it doesn't, report a clear ParseFailed and
        // skip the parse; a genuinely-XML body still flows through, so a real
        // malformed document keeps the parser's line:col detail (useful to debug).
        if (!looksLikeXml(body)) {
            return Result.failure(
                DescriptionException.ParseFailed(message = "response was not an XML document (got: ${snippet(body)})"),
            )
        }
        return runCancellable({ Result.success(parser.parse(body, sourceUrl = location)) }) { e ->
            Result.failure(DescriptionException.ParseFailed(message = e.message ?: "invalid description XML", cause = e))
        }
    }

    /**
     * True if [body]'s first meaningful character is `<` — i.e. it looks like an
     * XML document. Tolerates a leading UTF-8 BOM and any leading whitespace
     * (some devices emit a blank line or BOM before the `<?xml` prolog).
     */
    private fun looksLikeXml(body: String): Boolean =
        body
            .removePrefix(BOM)
            .trimStart()
            .startsWith('<')

    /** A short, single-line excerpt of [body] for an error message. */
    private fun snippet(body: String): String {
        val oneLine = body.removePrefix(BOM).trim().replace(Regex("\\s+"), " ")
        return if (oneLine.length > SNIPPET_MAX) oneLine.take(SNIPPET_MAX) + "…" else oneLine
    }

    /**
     * Run [block], rethrowing [CancellationException] (so cooperative
     * cancellation propagates) and routing any other throwable to [onError].
     * One throw site for the whole fetch/parse path.
     */
    private suspend inline fun <T> runCancellable(block: () -> T, onError: (Throwable) -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onError(e)
        }

    /**
     * Evict a USN: drop its cached entry and detach any in-flight fetch from the
     * cache so its result won't be stored (a later call refetches).
     *
     * A byebye or expiry also drops a warm entry, since the device has left. A
     * network reset or clear doesn't: the warm entries by then belong to the
     * network just joined, not to the devices being removed from the old one.
     *
     * We deliberately do NOT cancel the in-flight `Deferred`: callers already
     * awaiting it would then receive a raw `JobCancellationException` instead of
     * a clean `Result`. Removing the `inFlight` slot is enough —
     * [fetchParseAndStore] checks slot ownership before caching, so an evicted
     * fetch completes for its awaiters but its result is simply not cached. The
     * detached coroutine finishes quickly (the HTTP request is already in flight)
     * and is reaped by the scope on close.
     */
    private suspend fun evict(usn: String, reason: DeviceChange.Removed.Reason) {
        mutex.withLock {
            inFlight.remove(usn)
            entries.remove(usn)
            successSnapshot.value = successSnapshot.value - usn
            if (reason == DeviceChange.Removed.Reason.Byebye || reason == DeviceChange.Removed.Reason.Expired) {
                warm.remove(usn)
            }
        }
    }

    /** One network's parked successful descriptions (usn -> entry). */
    private class ParkedNetwork(val entries: Map<String, Entry.Success>, val parkedAt: Instant)

    private class InFlight(val token: Long, val location: String, val deferred: Deferred<Result<DeviceDescription>>)

    private sealed interface Entry {
        val sourceUrl: String

        data class Success(override val sourceUrl: String, val description: DeviceDescription) : Entry

        data class Failure(override val sourceUrl: String, val error: DescriptionException, val expiresAt: Instant) : Entry
    }

    private companion object {
        /** Networks whose descriptions [switchNetwork] keeps (home, work, a couple more). */
        const val DEFAULT_MAX_PARKED_NETWORKS = 4

        /** Max characters of a non-XML body echoed back in a [DescriptionException.ParseFailed]. */
        const val SNIPPET_MAX = 40

        /** UTF-8 byte-order mark some devices prepend to the description document. */
        const val BOM = "\uFEFF"
    }
}

/** A key without a subnet can't tell two LANs apart, so it's never parked or restored. */
private val NetworkKey.isIdentifiable: Boolean get() = subnet != null
