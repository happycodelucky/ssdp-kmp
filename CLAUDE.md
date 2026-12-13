# CLAUDE.md — ssdp-kmp Project Guide

Kotlin Multiplatform SSDP (UPnP discovery) **client** library for iOS, macOS,
Android, and JVM. Sibling to `/reachable` and `/backgrounder`; this file is the
contract a contributor (human or agent) reads first. Start here, then
`gradle/libs.versions.toml`, then `.claude/lessons/LESSONS.md`.

## 1. Scope

- **Shared (in `:ssdp`):** SSDP wire parsing, multicast send/receive, M-SEARCH
  with retransmit, NOTIFY (alive/byebye/update) handling, a live device
  registry, and a lazy, cached description-XML fetch/parse
  (`SsdpClient.description`). Headless — no UI dependencies.
- **Not shared:** UI. Each platform app has its own native UI and consumes the
  library's `StateFlow`/`SharedFlow`.
- **Client only.** No SSDP *server*/responder. We discover; we don't advertise.
- **Behavioral source of truth:** the Swift client at `/Users/paulbates/Developer/swift-ssdp`.
  ssdp-kmp ports its parser, retransmit cadence, and lifecycle, and goes
  *further* with a built-in device registry and per-network reset.

## 2. Decisions (load-bearing — see `.claude/lessons/LESSONS.md` D-001..D-004, D-014)

1. **Core + registry + lazy description.** Discovery + retransmit + NOTIFY + a
   device registry (`StateFlow<Map<USN, DiscoveredDevice>>` + `SharedFlow<DeviceChange>`)
   with byebye + `max-age` expiry. Description XML is fetched only when asked
   (`description()`), cached by USN, and evicted with the device (D-004).
2. **Apple socket = POSIX BSD sockets** (`platform.posix`/`platform.darwin`),
   shared 1:1 by iOS+macOS. NOT Network.framework (`NWConnectionGroup` isn't in
   K/N cinterop). See `MulticastSocket.apple.kt`.
3. **Multi-target, additive search.** `search(targets: Set<SearchTarget>)`
   fans out one M-SEARCH per target over the shared socket and merges results.
   Searches are additive: each call returns a `SearchSession` that contributes
   its targets until it ends, and the client searches for the union, with one
   reference-counted retransmit loop per distinct target (LESSONS D-016).
5. **Two sockets per client.** NOTIFY is heard on a socket bound to 1900 and
   joined to the group; M-SEARCH goes out on a second, unjoined socket on an
   ephemeral port, so the devices' unicast replies reach only that client
   (`SsdpSocketPair`, LESSONS B-014). Every platform actual returns the pair.
4. **Per-network reset via reachable + subnet.** Depend on
   `com.happycodelucky.reachable` for the change *signal*; derive the *key* from
   the local IPv4 subnet (no SSID entitlement). The registry resets when the key
   changes (`NetworkMonitor`); the description cache parks the old network's
   descriptions and restores them on return (D-014).

## 3. Versions

Latest stable only — no EAP/RC/Beta on `main`. K2 only. Single source of truth:
`gradle/libs.versions.toml`. **Before bumping anything, web-search the latest
stable** (training data goes stale). The Kotlin pin is bounded above by SKIE —
do not bump Kotlin past SKIE's supported range; bump SKIE first. JVM bytecode
target 21 (the catalog's `jvm-target`, set explicitly on the android + jvm
targets — never inherited from the build JDK, LESSONS N-007); build JDK 21.
Every other version — Kotlin, AGP, SKIE, Gradle — is whatever the catalog says,
so read it there rather than trusting a number quoted in prose. mise pins the
non-Gradle tools and `gradle/wrapper/gradle-wrapper.properties` pins the Gradle
distribution; all three must agree.
**`reachable = "0.14.0"` is a hard floor** — first release with a `jvm` slice,
which our `jvm()` target needs (D-003).

## 4. Targets & module layout

- Targets: `iosArm64`, `iosSimulatorArm64`, `macosArm64`, Android (arm64-v8a),
  and **`jvm()`** (the one target the ARM-only rule doesn't touch — serves
  desktop/server/Linux/Windows). No x86, no Intel Macs, no watchOS/tvOS.
- Source sets come from Kotlin's **default hierarchy template**, applied
  implicitly (no `applyDefaultHierarchyTemplate { }` block): commonMain →
  nativeMain → `appleMain` → `iosMain` / `macosMain`, plus `androidMain` and
  `jvmMain`. The shared POSIX socket lives in `appleMain` (must compile on both
  iOS and macOS); iOS-only code goes in `iosMain`. Don't hand-roll source-set
  wiring — any manual `dependsOn()` edge disables the template (LESSONS N-008).
- Module shape lives in the `ssdp.kmp-library` convention plugin
  (`gradle/plugins/`). The only delta from reachable's plugin is the `jvm()`
  block. Adding a module = apply `ssdp.kmp-library` + `ssdp.publish`.
- `expect`/`actual` is intentionally tiny: `openMulticastSocket()`,
  `SsdpClient()`, and `localSubnetKey()`. Everything else is common.
- Modules: `:ssdp` (the library) and `:ssdp-testing` (`FakeSsdpClient` +
  `withFakeSsdpClient`).

## 5. Libraries — Kotlin-first

Ktor for HTTP (the description fetch), kotlinx.* family (coroutines, atomicfu,
io), KotlinResult for results (`api` — it's in the public API, §7), Kermit for
logging (`implementation` in `:ssdp`, never `api` and never injected by the
convention plugin — a library mustn't force a logger onto its
consumers' classpath), `kotlin.time` for `Duration`/`Instant`/`Clock` (NOT
`java.time` in common — and `kotlin.time.Instant`/`Clock` are stable since
2.3.x, no opt-in needed). Testing: `kotlin.test` + Turbine + `kotlinx-coroutines-test` +
Kotest (property tests). Library code uses **constructor injection only** — no
Koin/service locator inside `:ssdp`.

## 6. Concurrency

- `kotlinx.coroutines` only. No `GlobalScope`.
- `Flow`/`StateFlow`/`SharedFlow` over callbacks. The one callback surface is
  `SsdpDeviceListener` (`addListener`/`removeListener`) — a deliberate additive
  exception (see §12); it's a thin fan-out over `changes`, not a new emission
  path, and the Flow API stays primary. Don't add other callback APIs.
- Shared mutable state across suspend boundaries → `kotlinx.coroutines.sync.Mutex`
  (the registry's map). Non-suspending critical sections →
  `kotlinx.atomicfu.locks.synchronized`. Never `kotlin.synchronized`,
  `@Synchronized`, `java.util.concurrent.locks.*`, `volatile`.
- **Inject `Clock` + `CoroutineScope`** into time-driven code (the registry,
  retransmit). Never read wall-clock in timer logic — it breaks `runTest`
  virtual time (LESSONS N-002).
- The client owns a `SupervisorJob` *child* of the scope it's given; `close()`
  cancels only that child, never the caller's scope (LESSONS B-003).

## 7. Swift interop

SKIE mandatory (convention plugin configures it; `produceDistributableFramework()`
in `:ssdp`). `Flow`/`StateFlow` → `AsyncSequence`. Sealed types
(`SearchTarget`, `Notification`, `DeviceChange`, `SsdpError`,
`DescriptionException`) → exhaustive Swift enums. **`@Throws` on an `expect` must
be replicated verbatim on every `actual`**, and a `@Throws` on a `suspend fun`
must list `CancellationException` (LESSONS B-001/B-002). Apple casing everywhere
(`iOS`, `macOS`) except JetBrains spellings (`iosArm64`, `withMacos()`).

**Results: KotlinResult's `Result<T>` + a sealed exception** (LESSONS D-015,
shared with wake-kmp). A fallible public API that returns a value returns
`com.happycodelucky.kotlinresult.Result<T>` (`api(libs.kotlinresult)`) and fails
with a project `sealed class …Exception` — `description()` →
`Result<DeviceDescription>` / `DescriptionException`. Kotlin gets the
`kotlin.Result` API; Swift gets `KotlinResult<T>` with `try r.get()` /
`r.result(as:)`, which throws the Kotlin exception itself. Never `kotlin.Result<T>`
in a Swift-visible signature (a value class, erased to `Any?`); internals may use
it and convert with `toResult()`. Build failures from the specific exceptions you
handle and let everything else — cancellation included — propagate: no catch-all
(`runCatching`, `catch (e: Throwable)`) around a suspending call without
rethrowing `CancellationException`. Every framework that links KotlinResult must
`export(libs.kotlinresult)` and run SKIE with Swift bundling on, or its Swift
helpers don't compile in (`ssdp/` and `ssdp-testing/build.gradle.kts`).

**Hand-written Swift** goes in `ssdp/src/<sourceSet>/swift/`. SKIE Swift bundling
is off by default: the Swift reaches only this module's own framework. Enabling
it (per module) ships the Swift to KMP consumers too — but then every framework
that links the module must `export` it (LESSONS D-012).

**Android consumers** compile against at least `android-min-compile-sdk` (the
AAR's `minCompileSdk`, LESSONS B-012) — not our `compileSdk`.

## 8. Distribution

Two channels, copied from reachable: Maven Central (Android AAR + jvm jar + KMP
metadata + klibs) via `ssdp.publish`/vanniktech; GitHub Releases (SKIE-enhanced
`SsdpKit.xcframework` for SPM) via KMMBridge in `ssdp/build.gradle.kts`. Don't
redeclare `XCFramework("SsdpKit")` — KMMBridge auto-creates it. The framework /
Swift module is always `<Name>Kit` (`import SsdpKit`), derived from the module
name in the convention plugin and `ssdp/build.gradle.kts`, so it never shares a
name with a public type — `object Ssdp` in module `Ssdp` made SKIE rename it
`Ssdp_` (LESSONS D-010). `mise run publish:local` installs the next
`X.Y.Z-SNAPSHOT` to `~/.m2` (never the released version, which would shadow
Central's). The released `Package.swift` lives only on each `vX.Y.Z` tag; `main`
keeps the local-dev form. Every published jar and the AAR carry `llms.txt` +
`llms-full.txt` (the module's public API with KDoc, for AI tools) under
`META-INF/com.happycodelucky.ssdp/<artifactId>/`, generated from Dokka by any
publishing build (LESSONS D-013); `mise run llms:generate` previews them and
`mise run llms:check` verifies a local publish.

**Releases are changeset-driven** (`.changeset/README.md`,
`.github/PUBLISHING.md`; LESSONS D-011, N-012, N-013). Every PR that reaches
consumers adds a changeset (`mise run changeset`: `title`, `change:
major|minor|patch`, `description`, then the full note in place of its Unfilled
callout); the Changeset PR check enforces it for any PR that changes a file in
release scope — `include`/`exclude` globs in `.changeset/config.toml` (label
`no-changeset` to opt out).
A changeset's `change` is the source of truth for the version — the author's
call, which neither the PR nor tooling overrides. Merges to `main` keep one
rolling **Release vX.Y.Z** PR up to date — it bumps `version=` in
`gradle.properties` (the single source of the version), rewrites every
`x-release-version`-marked copy, and writes `CHANGELOG.md`. Merging it runs
`.github/workflows/release.yml`, which publishes exactly that version. While 0.x
a `major` change bumps the minor; `version: X.Y.Z` in a changeset pins the
version (the way to 1.0.0). Never edit `version=` by hand. Pre-releases and
retries: dispatch `release.yml` with a `version` (e.g. `0.7.0-rc.1`), or
`mise run publish:maven` by hand.

## 9. Platform notes

- **iOS — multicast:** joining `239.255.255.250` needs the
  `com.apple.developer.networking.multicast` entitlement (Apple gates it behind
  a request form). Without it, `IP_ADD_MEMBERSHIP` fails → `MulticastJoinFailed`.
- **iOS/macOS — description fetch & App Transport Security:** UPnP
  `LOCATION` URLs are plain `http://` to a LAN IP. iOS/macOS ATS blocks
  arbitrary plain-HTTP by default, so `description()` will fail with
  `FetchFailed` unless the **host app** adds to its `Info.plist`:
  `NSAppTransportSecurity` → `NSAllowsLocalNetworking = true` (App-Store-friendly,
  scoped to RFC-1918 / `.local`, no arbitrary-loads). The library cannot set
  this — it's enforced in the consuming app's plist. Switching Ktor engines
  doesn't help; ATS applies regardless. Document this in the iOS host-app setup
  guide next to the multicast entitlement.
- **Android:** needs a `WifiManager.MulticastLock` (held by the transport) or
  inbound multicast is dropped. `SsdpClient()` reads `AppContext.contextOrNull`
  (`com.happycodelucky.appcontext:appcontext`); when `AppContext` is not
  initialized it opens lock-less and warns, and either `AppContext.install(context)`
  or `SsdpClient(context)` is the fix.
  Emulators get no inbound multicast at all: `SsdpClient.bridgeAware()` bridges
  there. The type-named factories are the only way to build a client (LESSONS
  D-017). The library manifest contributes
  `INTERNET`/`ACCESS_WIFI_STATE`/`CHANGE_WIFI_MULTICAST_STATE`.
- **macOS — App Sandbox:** a sandboxed macOS app needs BOTH
  `com.apple.security.network.client` (outbound: the description fetch + sending
  M-SEARCH) AND `com.apple.security.network.server` (the sandbox treats `bind()`
  as a server op, and SSDP binds UDP 1900 for NOTIFY plus an ephemeral port for
  M-SEARCH replies). With
  only `network.client`, `bind()` fails `EPERM` at launch (LESSONS B-008).
  Entitlements only apply to a *signed* app. No multicast-specific entitlement is
  needed on macOS (only iOS needs the multicast entitlement).
- **Every platform — interfaces:** the transport joins the group and sends each
  M-SEARCH on every up, multicast-capable interface with an IPv4 address,
  skipping loopback and point-to-point (VPN) tunnels; `SsdpClientOptions(bindInterface = ...)` narrows it
  to one (`LocalInterface.kt`, LESSONS B-015). IPv4 only: SSDP over IPv6
  (`ff02::c`) isn't implemented, and no TV-class device seen so far answers it.
- **JVM:** plain `MulticastSocket`.
- Android compile task is `:ssdp:compileAndroidMain` (LESSONS N-001).

## 10. Testing

All shared logic gets `commonTest` coverage with `runTest` virtual time (never
`Thread.sleep`). Turbine for Flow assertions; Kotest for parser property tests
(use multiplatform arbs only — `Arb.stringPattern` is JVM-only and breaks the
native test compile, LESSONS B-007). A `TestClock`/`TestTimeSource` reading the
test scheduler keeps `now` and `delay` in lockstep. Parser fixtures are real
device captures (eero, Sonos). Tasks (mise): `mise run test:jvm` (fast loop),
`mise run check` (full gate, all targets + ktlint + detekt), `mise run cli`
(live LAN discovery harness). The full `:ssdp:check`/`:ssdp-testing:check` —
which compiles *test* sources for every target and runs detekt — is the real
done gate; a JVM-only run hides native-test-compile and detekt failures
(LESSONS B-007).

## 11. Task workflow

1. Read this file, then `gradle/libs.versions.toml`, then `.claude/lessons/LESSONS.md`.
2. Adding a dependency? Web-search the latest stable; add to the catalog only.
3. Platform-specific? Keep the `expect`/`actual` seam tiny; push logic to common.
4. Public API crossing to Swift? Apply §7 at design time.
5. Add a changeset (`mise run changeset`, §8) when the change reaches
   consumers, and replace its Unfilled callout with the release note. Its
   `change` level is the version decision. The usual reading — removed/renamed
   public API is `major` (even while 0.x), new API `minor`, a fix `patch` — is a
   default, not a rule: a different level is the author's call (say why in the
   body). Docs/CI/test/sample-only PRs are out of release scope and need none
   (`mise run changeset:scope`); label an in-scope PR that still reaches no
   consumer `no-changeset`.
6. Done when `./gradlew :ssdp:check :ssdp-testing:check` passes AND
   `:ssdp:compileKotlinMacosArm64` / `compileKotlinIosArm64` /
   `compileAndroidMain` build clean (common-code bugs often only surface on
   Native — the JVM compile is not a sufficient gate, LESSONS B-004).
   `check` never builds the sample apps — `mise run build:samples` does (CI's
   fast leg runs it); it's what catches AndroidX compileSdk floors (LESSONS N-009).
7. Learned something non-obvious? Add it to `.claude/lessons/LESSONS.md` (terse).
8. Opening a PR or filing an issue? GitHub applies the templates only in its web
   UI — `gh … create --body` skips them — so build the body from them yourself
   and pass it with `--body-file` (LESSONS N-015):
   - **PR:** start from `.github/PULL_REQUEST_TEMPLATE.md`. Follow each
     `<!-- AI: … -->` comment, replace every `Unfilled` callout (none may
     remain), prune each choice list to the lines that apply, and tick a
     done-gate box only for what you actually ran or checked. Keep "AI-authored"
     under AI assistance, name the tool + model, and open with `--draft` — a
     human marking it ready is the review sign-off (LESSONS N-016).
   - **Issue:** read the matching form in `.github/ISSUE_TEMPLATE/`. Write each
     field's `label` as a `### ` heading in form order, with `_No response_`
     under a skipped optional field — the exact shape the web form produces.
     Use its `title:` prefix and `labels:` (drop any the repo lacks — `gh`
     rejects them). Tick a required checkbox only if it's true (e.g. search
     with `gh issue list --search` first).

## 12. Hard rules

No Compose Multiplatform. No CocoaPods. No Network.framework on Apple (POSIX
only). No x86/Intel Macs/watchOS/tvOS. No `GlobalScope`, no `!!` in production,
no `java.time` in common, no `kotlin.synchronized`/`@Synchronized`/`volatile`.
No callback-based public APIs — **except** the one sanctioned `SsdpDeviceListener`
(additive fan-out over `changes`; the Flow API stays primary — see §6 and LESSONS
D-008); don't add others. No `kotlin.Result<T>` at the Swift boundary (return KotlinResult's `Result<T>`). No
SSDP server. No EAP/RC/Beta on `main`. `reachable` ≥ 0.14.0.
