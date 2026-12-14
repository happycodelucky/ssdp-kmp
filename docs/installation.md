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
