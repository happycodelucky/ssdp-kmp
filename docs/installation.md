---
title: Installation
---

# Installation

`ssdp-kmp` ships through **Maven Central** for Gradle / KMP / Android / JVM consumers and through **GitHub Releases** as a prebuilt `SsdpKit.xcframework` for pure-Swift Swift Package Manager consumers.

## Gradle (KMP / Android / JVM)

Add `:ssdp` (and `:ssdp-testing` for tests) to your version catalog (`gradle/libs.versions.toml`):

```toml
[versions]
ssdp = "{{ version }}"

[libraries]
ssdp = { module = "com.happycodelucky.ssdp:ssdp", version.ref = "ssdp" }
ssdp-testing = { module = "com.happycodelucky.ssdp:ssdp-testing", version.ref = "ssdp" }
```

Then wire them in `build.gradle.kts`:

```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.ssdp)
        }
        commonTest.dependencies {
            implementation(libs.ssdp.testing)
        }
    }
}
```

### Linking from a KMP Apple framework

`ssdp` exposes [KotlinResult](https://github.com/happycodelucky/kotlinresult-kmp) (`com.happycodelucky.kotlinresult:kotlinresult`) as an `api` dependency because `description()` returns its `Result`. If your KMP app or library links `ssdp` into your **own** Apple framework with SKIE, `export` KotlinResult into that framework and enable SKIE Swift bundling so its Swift helpers compile in:

```kotlin
kotlin {
    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.withType<org.jetbrains.kotlin.gradle.plugin.mpp.Framework>().configureEach {
            export("com.happycodelucky.kotlinresult:kotlinresult:1.1.1")
        }
    }
}

skie {
    swiftBundling {
        enabled.set(true)
    }
}
```

Pure-Swift SPM consumers of `SsdpKit` need nothing extra — `SsdpKit` already exports `KotlinResult`.

## Swift Package Manager

Add this repository as a package dependency pinned to a release tag and link the `SsdpKit` product:

```swift
dependencies: [
    .package(url: "https://github.com/happycodelucky/ssdp-kmp.git", from: "{{ version }}")
]
```

The tagged `Package.swift` references the prebuilt `SsdpKit.xcframework` GitHub Release asset by URL and SHA-256 checksum — no Gradle installation or authentication required.

## Platform requirements (entitlements, permissions, & emulators)

Multicast discovery has strict OS-level prerequisites on mobile and desktop — configure these right after installing so your first scan doesn't fail silently:

- **iOS:**
  - **Multicast entitlement (physical devices):** Joining `239.255.255.250` requires Apple's `com.apple.developer.networking.multicast` entitlement ([request form](https://developer.apple.com/contact/request/networking-multicast)). Without it, `IP_ADD_MEMBERSHIP` fails with `SsdpError.MulticastJoinFailed`.
  - **`Info.plist`:** Add `NSLocalNetworkUsageDescription`, plus `NSAppTransportSecurity` → `NSAllowsLocalNetworking = true` so plain-`http://` UPnP `description()` fetches aren't blocked by ATS.
  - **iOS Simulator:** Shares the host macOS network stack and does not enforce the multicast entitlement — always verify entitlements and the Local Network prompt on a real device.
  - Full details: [iOS platform guide](platforms/ios.md).
- **macOS:**
  - **App Sandbox:** Sandboxed apps need **both** `com.apple.security.network.client` and `com.apple.security.network.server` (the sandbox treats UDP `bind()` as a server op), plus `NSAllowsLocalNetworking = true`.
  - Full details: [macOS platform guide](platforms/macos.md).
- **Android:**
  - **Permissions & `MulticastLock`:** The library manifest merges `INTERNET`, `ACCESS_WIFI_STATE`, and `CHANGE_WIFI_MULTICAST_STATE`, and `SsdpClient()` holds a `WifiManager.MulticastLock` via `AppContext` (or pass `SsdpClient(context)` if `androidx.startup` is disabled). Apps targeting Android 13+ should also declare `NEARBY_WIFI_DEVICES`.
  - **Android emulators:** Emulators run behind user-mode NAT and **never receive inbound UDP multicast**, so a plain `SsdpClient()` hears nothing there. Start the host bridge daemon (`mise run app:bridge`) and construct `SsdpClient.bridgeAware()`, or test on a physical device.
  - Full details: [Android platform guide](platforms/android.md).

