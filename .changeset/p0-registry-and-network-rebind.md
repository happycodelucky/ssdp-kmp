---
title: Fix device updates, max-age expiry, description cache races, and network rebinding
change: patch
description: Fixes StateFlow update conflation and post-refresh expiry in DeviceRegistry, prevents stale description fetches from overwriting newer cache entries, and rebinds multicast sockets on network switches.
---

- **`DiscoveredDevice` & `DeviceRegistry`:** Changed `DiscoveredDevice.equals`/`hashCode` to compare all fields so `SsdpClient.devices` emits when a device's `location`, `bootId`, `configId`, or headers change, and refreshed devices properly expire at their updated `max-age` deadline (including refreshes that omit `CACHE-CONTROL`). Switched `changes` to `BufferOverflow.DROP_OLDEST` emitted inside the registry lock so deltas stay ordered with `devices` and never stall ingest on slow collectors or large resets.
- **Network-change socket rebinding:** `SsdpClient` now re-opens its multicast socket pair and re-probes active search sessions when the active LAN changes, and `localSubnetKey()` filters out down, loopback, non-multicast, and point-to-point (VPN) interfaces consistently across Apple, Android, and JVM.
- **`DescriptionService` race fixes:** Tracked in-flight fetches by monotonic token and `LOCATION` so detached fetches cannot steal a newer fetch's cache slot, new `LOCATION`s do not coalesce onto old-`LOCATION` fetches, and a failed `refresh = true` at a new `LOCATION` drops stale old-`LOCATION` entries.
- **Resource & testing parity:** Cancels internal coroutines and closes the owned `HttpClient` if initial socket construction fails; `FakeSsdpClient` now evicts cached descriptions on `emitRemoved`/`clearDevices` and isolates throwing listeners.
