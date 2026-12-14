---
title: SSDP
---

# SSDP

A Kotlin Multiplatform **SSDP / UPnP discovery client** for iOS, macOS, Android, and the JVM.

SSDP discovers UPnP devices on the local network over UDP multicast (`239.255.255.250:1900`), keeps a live registry of devices as they come and go, and lazily fetches and caches their UPnP description XML.

## What it gives you

- **Stepped M-SEARCH retransmit** (1 s → 3 s → 10 s → 60 s) so devices on lossy Wi-Fi or dozing in power save are still found.
- **Passive NOTIFY listening** (`ssdp:alive`, `ssdp:byebye`, `ssdp:update`) alongside active searches.
- **Additive searches** — `search()` returns a `SearchSession` so independent features can share one client and one socket pair without cancelling each other.
- **Live device registry** — `devices` (`StateFlow`) and `changes` (`SharedFlow` of `Found` / `Updated` / `Removed`) with `byebye` handling, `CACHE-CONTROL: max-age` expiry, and automatic reset on network change.
- **Lazy, cached UPnP descriptions** — `description()` fetches and parses the device XML on demand, coalesces concurrent requests, and parks entries per network so returning to a LAN restores them without refetching.
- **Native Swift ergonomics** — SKIE bridges `StateFlow`/`SharedFlow` to `AsyncSequence`, sealed types to exhaustive Swift enums via `onEnum(of:)`, and `description()` to `KotlinResult<DeviceDescription>` (`try await client.description(device: device).get()`).

## Where next

- [Getting started](getting-started.md) — discover devices in ten lines of Kotlin or Swift.
- [Installation](installation.md) — Gradle (Maven Central) and Swift Package Manager (`SsdpKit`).
- [Architecture](concepts/architecture.md) — two-socket design, registry lifecycle, and per-network reset.
- Platform setup: [Android](platforms/android.md) · [iOS](platforms/ios.md) · [macOS](platforms/macos.md) · [JVM](platforms/jvm.md).
- [API reference](reference.md) — full public surface and Dokka reference.
