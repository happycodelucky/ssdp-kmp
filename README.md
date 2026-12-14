# ssdp-kmp

![iOS 18+](https://img.shields.io/badge/iOS-18%2B-blue.svg?style=for-the-badge&logo=apple)
![macOS 15+](https://img.shields.io/badge/macOS-15%2B-blue.svg?style=for-the-badge&logo=apple)
![Android 11+](https://img.shields.io/badge/Android-11%2B-3DDC84.svg?style=for-the-badge&logo=android&logoColor=white)
![JVM 21+](https://img.shields.io/badge/JVM-21%2B-orange.svg?style=for-the-badge&logo=openjdk&logoColor=white)
![Kotlin 2.3](https://img.shields.io/badge/Kotlin-2.3-7F52FF.svg?style=for-the-badge&logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=for-the-badge)

A Kotlin Multiplatform **SSDP / UPnP discovery client** for iOS, macOS,
Android, and the JVM:

## Features

- Sends multiple multicast on a stepped cadence (1s → 3s → 10s → 60s) to solve the UDP packets loss over unreliable Wi-Fi
- Listens passively for **NOTIFY** advertisements (`ssdp:alive`,
  `ssdp:byebye`, `ssdp:update`), for devices that announce themselves.
- Discovered **Device Registry** - devices appear, update, and leave
  (via `byebye`, `CACHE-CONTROL: max-age` expiry, or a network change)
- Lazily fetches and caches each device's **UPnP description document** (the
  XML at its `LOCATION`), parsed into a friendly-name / manufacturer / model / services / icons tree.
  Descriptions are remembered per network, so returning to a network restores
  them without refetching.

## Modules

Published to Maven Central:

| Module | Coordinate | Description |
| ------ | ---------- | ---------- |
| <code>:ssdp</code> | <code>com.happycodelucky.ssdp:ssdp</code> | Client library |
| <code>:ssdp&#8209;testing</code> | <code>com.happycodelucky.ssdp:ssdp&#8209;testing</code> | `FakeSsdpClient` + `withFakeSsdpClient { }` for tests |

Not published — repo tools and samples (excluded from the publish/check gate):

| Module | What it is |
|--------|------------|
| <code>:ssdp&#8209;bridge</code> | Host-side daemon that relays SSDP to an Android emulator over TCP (see [Emulator bridge](#android-emulators)). Run with `mise run app:bridge`. |
| <code>:cli</code> | Command-line discovery harness — scans the LAN and prints devices + descriptions. Run with `mise run cli` |
| <code>:androidApp</code> | The Android Compose sample scanner (see [apps/](apps/)) |

## Install

### Gradle (KMP / Android / JVM)

<!-- x-release-version-start -->
```toml
# gradle/libs.versions.toml
[libraries]
ssdp = { module = "com.happycodelucky.ssdp:ssdp", version = "0.10.0" }
ssdp-testing = { module = "com.happycodelucky.ssdp:ssdp-testing", version = "0.10.0" }
```
<!-- x-release-version-end -->

```kotlin
// build.gradle.kts
commonMain.dependencies { implementation(libs.ssdp) }
commonTest.dependencies { implementation(libs.ssdp.testing) }
```

`ssdp` brings [KotlinResult](https://github.com/happycodelucky/kotlinresult-kmp)
(`com.happycodelucky.kotlinresult:kotlinresult`) with it: `description()`
returns its `Result`. If you link `ssdp` into your **own** Apple framework (a KMP
app or library with SKIE), `export` KotlinResult into that framework, or its link
fails with "cannot find type 'KotlinResult' in scope". See
[KotlinResult's setup notes](https://github.com/happycodelucky/kotlinresult-kmp#using-it-from-a-kmp-library-required-setup).
SPM consumers of `SsdpKit` need nothing; it already exports it.

### Swift (SPM)

Add this repository as a package dependency, pinned to a release tag, and
depend on the `SsdpKit` product (`Ssdp` before 0.7.0). The XCFramework ships as
a GitHub Release asset (see [`.github/PUBLISHING.md`](.github/PUBLISHING.md)).

<!-- x-release-version-start -->
```swift
.package(url: "https://github.com/happycodelucky/ssdp-kmp.git", from: "0.10.0")
```
<!-- x-release-version-end -->

### Platform requirements (before your first scan)

- **iOS (entitlements & `Info.plist`):** Physical devices **require** the `com.apple.developer.networking.multicast` entitlement ([Apple request form](https://developer.apple.com/contact/request/networking-multicast)) — without it, `IP_ADD_MEMBERSHIP` fails with `SsdpError.MulticastJoinFailed`. Also add `NSLocalNetworkUsageDescription` and ATS `NSAppTransportSecurity` → `NSAllowsLocalNetworking = true` in `Info.plist` so plain-`http://` UPnP `description()` fetches succeed. *(The iOS Simulator shares the macOS network stack and skips the multicast entitlement check, so always verify entitlements on a physical device.)*
- **macOS (App Sandbox):** Sandboxed apps need **both** `com.apple.security.network.client` and `com.apple.security.network.server` (the sandbox treats UDP `bind()` as a server op), plus `NSAllowsLocalNetworking = true` for `description()`.
- **Android (permissions & emulators):** The library manifest contributes `INTERNET`, `ACCESS_WIFI_STATE`, and `CHANGE_WIFI_MULTICAST_STATE` and acquires a `WifiManager.MulticastLock` via `AppContext` (apps on Android 13+ should also declare `NEARBY_WIFI_DEVICES`). **Android emulators sit behind user-mode NAT and never receive inbound UDP multicast** — use `SsdpClient.bridgeAware()` with the host bridge daemon (`mise run app:bridge`) on emulators, or test on a physical device. See [Platforms & permissions](#platforms--permissions) for full details.

## Quick examples

### Kotlin

```kotlin
// One factory for all platforms. On Android the library captures the application
// Context at startup, so no argument is needed (emulators: see "Android emulators").
val client: SsdpClient = SsdpClient()

// Search every SSDP target; stop broadcasting after 6s (passive listening and
// the discovered devices persist). Omit `timeout` to broadcast until you close
// the returned session.
val search: SearchSession = client.search(setOf(SearchTarget.All), timeout = 6.seconds)

// The always-current device set, keyed by USN.
client.devices.collect { byUsn ->
    byUsn.values.forEach { device -> println("${device.usn} @ ${device.location}") }
}

// Or react to deltas.
client.changes.collect { change ->
    when (change) {
        is DeviceChange.Found -> add(change.device)
        is DeviceChange.Updated -> update(change.device)
        is DeviceChange.Removed -> remove(change.device) // reason: Byebye / Expired / NetworkChanged
    }
}

// Fetch a device's description on demand (cached; concurrent calls share one
// fetch). A KotlinResult `Result` — the standard kotlin.Result API — failing with
// a sealed DescriptionException.
import com.happycodelucky.kotlinresult.Result // not kotlin.Result

client.description(device)
    .onSuccess { show(it.device.friendlyName) }
    .onFailure { e ->
        when (e as? DescriptionException) {
            is DescriptionException.NotFound -> showUnknown()
            is DescriptionException.FetchFailed -> retryLater(e.statusCode)
            is DescriptionException.ParseFailed -> log(e.message)
            null -> throw e
        }
    }

search.close() // optional here: the 6s timeout ends it anyway
client.close()
```

Search for several specific targets in one session — fanned out over the shared
socket, merged into the one registry:

```kotlin
client.search(
    setOf(
        SearchTarget.DeviceType("schemas-upnp-org", "MediaServer", 1),
        SearchTarget.DeviceType("schemas-upnp-org", "MediaRenderer", 1),
    ),
)
```

### Sharing one client: searches are additive

`search()` adds to the searches already running rather than replacing them. It
returns a `SearchSession` that contributes its targets until it ends: when you
`close()` it, its `timeout` elapses, `stopSearch()` runs, or the client closes. The
client M-SEARCHes for the union of every active session's targets, so independent
parts of an app can share one client (one NOTIFY listener, one socket pair) without
cancelling each other:

```kotlin
val roku = SearchTarget.Custom("roku:ecp")
val renderers = SearchTarget.DeviceType("schemas-upnp-org", "MediaRenderer", 1)

val tvScan = client.search(setOf(roku, renderers))
val rokuScan = client.search(setOf(roku), timeout = 10.seconds)

tvScan.close() // MediaRenderer stops; roku:ecp keeps its cadence for rokuScan
```

- A target in several active sessions has **one** retransmit loop, kept until the
  last of them ends. Each M-SEARCH advertises the largest `maxWaitSeconds` among them.
- A new session never restarts the cadence of targets already being searched. A
  target new to the client starts at the 1s step; a target that is already being
  searched gets one extra M-SEARCH right away and then keeps its shared cadence.
- `search(emptySet())` returns an inactive session and leaves the others alone.
  `stopSearch()` ends every session.
- A session with no `timeout` keeps searching until you close it, so keep the
  handle (`use { }` works: it's `AutoCloseable`).

### Swift

The same flows bridge to `AsyncSequence` and the sealed types to exhaustive Swift
enums via SKIE:

```swift
import SsdpKit

let client = try SsdpClient()
let search = try await client.search(targets: [SearchTargetAll.shared], maxWaitSeconds: 1, timeout: nil)
defer { search.close() } // a SearchSession; ends only this search

for await byUsn in client.devices {
    render(Array(byUsn.values))
}

// `description(device:)` returns a `KotlinResult<DeviceDescription>`; `get()` throws
// the Kotlin DescriptionException itself (or use `result(as:)` for a Swift.Result).
do {
    let description: DeviceDescription = try await client.description(device: device).get()
    show(description.device.friendlyName)
} catch let e as DescriptionException {
    switch onEnum(of: e) {
    case .notFound: showUnknown()
    case .fetchFailed(let f): retryLater(f.statusCode)
    case .parseFailed(let p): log(p.message)
    }
}
```

> `onEnum(of:)` is how you switch a Kotlin sealed type in Swift — it's SKIE's
> intended API, not a workaround. SKIE already generates an exhaustive Swift enum
> for every sealed type (`DeviceChange`, `SearchTarget`, `Notification`,
> `DescriptionException`); a Kotlin sealed value arrives as a class instance, and
> `onEnum(of:)` maps it to that enum so the `switch` is exhaustive with no
> `default`. There's no SKIE setting that removes the call.

### Listener callback (alternative to observing `changes`)

Prefer a registered callback over a `for await` loop? Implement `SsdpDeviceListener`
and register it — a thin fan-out over the same `changes` stream (the flows stay
available and unchanged):

```swift
final class Listener: SsdpDeviceListener {
    func onFound(device: DiscoveredDevice) { add(device) }
    func onUpdated(device: DiscoveredDevice) { update(device) }
    func onRemoved(device: DiscoveredDevice, reason: DeviceChangeRemovedReason) { remove(device) }
}
let listener = Listener()
client.addListener(listener)
// … later
client.removeListener(listener)   // all listeners are also dropped on close()
```

```kotlin
val listener = object : SsdpDeviceListener {
    override fun onFound(device: DiscoveredDevice) { add(device) }
    override fun onUpdated(device: DiscoveredDevice) { update(device) }
    override fun onRemoved(device: DiscoveredDevice, reason: DeviceChange.Removed.Reason) { remove(device) }
}
client.addListener(listener)
```

## Platforms & permissions

### iOS

joining `239.255.255.250` requires the `com.apple.developer.networking.multicast` entitlement (Apple grants it via a [request form](https://developer.apple.com/contact/request/networking-multicast)). Plain-`http://` description fetches to LAN IPs need ATS `NSAllowsLocalNetworking` and an `NSLocalNetworkUsageDescription`.

### macOS

A sandboxed app needs **both** `com.apple.security.network.client` (outbound) **and** `com.apple.security.network.server` (the sandbox treats `bind()` as a server op: the client binds port 1900 for NOTIFY and an ephemeral port for M-SEARCH replies). No multicast entitlement needed.

### Android

The library manifest contributes `INTERNET` / `ACCESS_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE`. Use `SsdpClient()` — it reads the shared application `Context` from `com.happycodelucky.appcontext:appcontext` (`AppContext`) and holds a `WifiManager.MulticastLock` for you, so no `Context` argument is needed. Without the lock Android drops inbound multicast. If your app disables androidx.startup's `InitializationProvider`, call `AppContext.install(context)` once in `Application.onCreate()` or use `SsdpClient(context)` directly (a plain `SsdpClient()` without an initialized `AppContext` opens without the lock and logs a warning). Apps on Android 13+ also declare `NEARBY_WIFI_DEVICES`.

#### Android emulators

Emulators sit behind a user-mode NAT and **never receive inbound UDP multicast**, so normal discovery hears nothing there. Run the bridge daemon on your host (`mise run app:bridge`) and build the client with `SsdpClient.bridgeAware()` — its `useBridge` defaults to `isSsdpBridgeNeeded()`, so on an emulator it tunnels SSDP over TCP to the daemon (which does the real multicast on the host LAN) and on a device it's a normal multicast client. The client is otherwise identical (same registry, retransmit, `search`/`description`). The library never silently swaps transport on a plain `SsdpClient()` — but `bridgeAware()` opts into the auto-decision, pass `useBridge = false`/`true` to override, and every multicast client (`SsdpClient()`, `SsdpClient(context)`, `bridgeAware(useBridge = false)`) logs a warning on a likely emulator.

```kotlin
// Android: one line, zero args — bridge on an emulator, multicast on a device.
val client = SsdpClient.bridgeAware()
```

Start the host daemon first (it does the real multicast on your LAN; binds to
`127.0.0.1` by default, which the Android emulator reaches via `10.0.2.2`):

```sh
mise run app:bridge                                 # listen on 127.0.0.1:1901
mise run app:bridge -- 1901                         # explicit port
./gradlew :ssdp-bridge:run --args="1901 - 0.0.0.0"  # override bind host (Genymotion / remote)
```

`SsdpClient.bridgeAware(useBridge = isSsdpBridgeNeeded(), host = "10.0.2.2", port = 1901)`
is the full signature; `useBridge` and the host/port all default, so the common
call takes no arguments. The lower-level `SsdpClient.bridged(host, port)` is the
always-bridge form, for when you've made the call yourself.

The daemon is a **dumb pipe**: the app keeps owning retransmit and the registry,
so the emulator path is byte-identical to a physical device — only the wire hop
differs. It connects over TCP, frames each M-SEARCH to the daemon, and the daemon
streams every reply/NOTIFY it sees back.

### JVM

Plain `MulticastSocket`. Like every platform, the client listens and searches on
each up, multicast-capable IPv4 interface (Wi-Fi, Ethernet, a VM bridge), skipping
loopback and VPN tunnels. Pass `SsdpClientOptions(bindInterface = "en0")` (or
an IPv4 address) to limit discovery to one.



## Testing support

`:ssdp-testing` ships a scriptable fake — no real socket, usable from
`commonTest` on every target:

```kotlin
withFakeSsdpClient { fake ->
    fake.emitFound(sampleDevice)
    fake.stubDescription(sampleDevice.usn, Result.success(sampleDescription))
    val vm = DeviceListViewModel(fake)   // takes an SsdpClient
    assertEquals(1, vm.devices.value.size)
}
```

## Sample apps

[`apps/`](apps/) has four scanners — see [apps/README.md](apps/README.md):

| App | Run |
|-----|-----|
| JVM CLI | `mise run cli` |
| SSDP bridge daemon (for Android emulators; `ssdp-bridge` at the repo root) | `mise run app:bridge` |
| Android | `mise run open:android` |
| iOS | `mise run open:ios` |
| macOS | `mise run open:macos` |

The CLI prints discovered devices and their fetched descriptions against your
real network; the GUI apps show a scanner → detail flow (devices grouped by UDN,
tap to fetch the description).

## Build and test

Toolchain is pinned via [mise](https://mise.jdx.dev) (`mise install`). Common
tasks:

```sh
mise run check      # ktlint + detekt + all unit tests (iOS sim, macOS, Android host, JVM)
mise run test:jvm   # JVM-only — the fast inner loop
mise run cli        # live LAN discovery harness
mise run build:xcframework  # assemble the release SsdpKit.xcframework
mise run open:macos # generate + open the macOS sample in Xcode
```

Or directly: `./gradlew :ssdp:check :ssdp-testing:check`.

Every PR that reaches consumers adds a changeset (`mise run changeset`); merges
keep a rolling **Release vX.Y.Z** PR open, and merging it publishes — see
[`.changeset/README.md`](.changeset/README.md) and
[`.github/PUBLISHING.md`](.github/PUBLISHING.md).

## Repository conventions

[`CLAUDE.md`](CLAUDE.md) is the contract: ARM-only native targets, Kotlin-first
libraries, the Swift-interop rules (SKIE, sealed result types, `@Throws`), and
the four product decisions behind the design. `.claude/lessons/LESSONS.md`
records bugs hit and decisions made. Versions live only in
[`gradle/libs.versions.toml`](gradle/libs.versions.toml).

## License

Released under the [MIT License](LICENSE).
