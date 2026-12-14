---
title: Sharing one client with additive searches
---

# Sharing one client with additive searches

`SsdpClient.search()` is **additive**: each call returns a `SearchSession` handle that contributes its targets until it ends (`close()`, `timeout`, `stopSearch()`, or `client.close()`). Independent screens or features can share a single `SsdpClient` (and its single UDP socket pair) without cancelling each other's searches.

```kotlin
import com.happycodelucky.ssdp.SearchTarget
import com.happycodelucky.ssdp.SsdpClient
import kotlin.time.Duration.Companion.seconds

val roku = SearchTarget.Custom("roku:ecp")
val renderers = SearchTarget.DeviceType("schemas-upnp-org", "MediaRenderer", 1)

val tvScan = client.search(setOf(roku, renderers))
val rokuScan = client.search(setOf(roku), timeout = 10.seconds)

// Ends MediaRenderer; roku:ecp keeps running for rokuScan without restarting its cadence.
tvScan.close()
```

Key behaviors:

- **One retransmit loop per distinct target:** a target present in multiple active sessions shares one stepped cadence (1 s → 3 s → 10 s → 60 s) and advertises the largest `maxWaitSeconds` across those sessions.
- **Immediate kick for existing targets:** adding a new session for an already-searched target sends one immediate `M-SEARCH` without resetting its stepped backoff.
- **Session handles are `AutoCloseable`:** use `use { }` or pass a finite `timeout` so searches don't broadcast indefinitely.
- **`stopSearch()`** ends every active session at once while leaving passive NOTIFY listening running.
