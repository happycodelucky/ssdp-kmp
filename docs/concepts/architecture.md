---
title: Architecture
---

# Architecture

`ssdp-kmp` is a headless Kotlin Multiplatform client: wire parsing, retransmit scheduling, the device registry, description fetching/caching, and network-change resets all live in `commonMain`. Platform code is limited to opening UDP multicast sockets, reading the local IPv4 subnet key, and acquiring Android's `WifiManager.MulticastLock`.

## Two-socket design

Every client opens an `SsdpSocketPair` of two UDP sockets:

1. **NOTIFY socket** — bound to UDP port `1900` (`SO_REUSEADDR` / `SO_REUSEPORT`) and joined to multicast group `239.255.255.250` on every eligible up IPv4 interface (skipping loopback and VPN tunnels). Receives passive `ssdp:alive`, `ssdp:byebye`, and `ssdp:update` advertisements.
2. **Search socket** — bound to an ephemeral port and **not** joined to the multicast group. Sends `M-SEARCH` datagrams so devices' unicast HTTP-over-UDP replies arrive exclusively at this client rather than leaking across other listeners on port `1900`.

On Apple platforms (iOS and macOS), both sockets use POSIX BSD sockets (`platform.posix` / `platform.darwin`) via `appleMain`, with a self-pipe `poll()` loop for race-free teardown. On Android and the JVM, they use `java.net.MulticastSocket` / `DatagramSocket` (plus a TCP bridge option for Android emulators).

## Device registry lifecycle

`DeviceRegistry` tracks every discovered device keyed by its `USN`:

- **Found:** first `M-SEARCH` response or `ssdp:alive` for a `USN`.
- **Updated:** metadata change (such as a new `LOCATION`, `SERVER`, or header value). Pure TTL refreshes extend expiry silently without re-emitting `Updated`.
- **Removed:** emitted with a structured `DeviceChange.Removed.Reason`:
  - `Byebye` — the device sent `ssdp:byebye`.
  - `Expired` — `CACHE-CONTROL: max-age` elapsed with no refresh.
  - `NetworkChanged` — the host switched LANs.

## Per-network reset and parked descriptions

`ssdp-kmp` observes `com.happycodelucky.reachable:reachable` for connectivity transitions and computes a network key from the host's local IPv4 subnet (requiring no Wi-Fi SSID entitlement). When the subnet key changes:

1. The transport rebinds its sockets on the new interfaces.
2. The description cache **parks** the previous network's cached descriptions under the old network key and restores any descriptions previously cached for the new network.
3. The registry clears devices from the previous network (`Reason.NetworkChanged`).
4. Active `SearchSession`s fire an immediate `M-SEARCH` on the new network.
