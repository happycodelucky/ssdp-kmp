---
title: Getting started
---

# Getting started

Create an `SsdpClient`, start a search, and observe the live registry:

=== "Kotlin"

    ```kotlin
    import com.happycodelucky.kotlinresult.Result // not kotlin.Result
    import com.happycodelucky.ssdp.DescriptionException
    import com.happycodelucky.ssdp.DeviceChange
    import com.happycodelucky.ssdp.SearchTarget
    import com.happycodelucky.ssdp.SsdpClient
    import kotlin.time.Duration.Companion.seconds

    val client: SsdpClient = SsdpClient()

    // Search all SSDP targets for 6 seconds; passive NOTIFY listening and
    // discovered devices stay active after the timeout.
    val search = client.search(setOf(SearchTarget.All), timeout = 6.seconds)

    // Always-current device map, keyed by USN.
    client.devices.collect { byUsn ->
        byUsn.values.forEach { device ->
            println("${device.usn} @ ${device.location}")
        }
    }
    ```

=== "Swift"

    ```swift
    import SsdpKit

    let client = try SsdpClient()
    let search = try await client.search(
        targets: [SearchTargetAll.shared],
        maxWaitSeconds: 1,
        timeout: nil
    )
    defer { search.close() }

    for await byUsn in client.devices {
        for device in byUsn.values {
            print("\(device.usn) @ \(device.location)")
        }
    }
    ```

## Observing deltas

Collect `changes` when you want discrete events rather than full snapshots:

=== "Kotlin"

    ```kotlin
    client.changes.collect { change ->
        when (change) {
            is DeviceChange.Found -> add(change.device)
            is DeviceChange.Updated -> update(change.device)
            is DeviceChange.Removed -> remove(change.device, change.reason)
        }
    }
    ```

=== "Swift"

    ```swift
    for await change in client.changes {
        switch onEnum(of: change) {
        case .found(let f): add(f.device)
        case .updated(let u): update(u.device)
        case .removed(let r): remove(r.device, r.reason)
        }
    }
    ```

Prefer a registered callback over a flow loop? Implement `SsdpDeviceListener` and call `client.addListener(listener)` / `client.removeListener(listener)` — it is a thin fan-out over `changes`.

## Next steps

- [Fetch UPnP device descriptions](recipes/descriptions.md) with `client.description(device)`.
- [Share one client across features](recipes/additive-search.md) with additive `SearchSession`s.
- [Test without a network](recipes/testing.md) using `:ssdp-testing` (`FakeSsdpClient` and `withFakeSsdpClient`).
- Review platform permissions and entitlements: [Android](platforms/android.md) · [iOS](platforms/ios.md) · [macOS](platforms/macos.md) · [JVM](platforms/jvm.md).
