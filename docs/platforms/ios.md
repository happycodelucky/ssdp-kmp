---
title: iOS
---

# iOS

## Required entitlements & `Info.plist`

1. **Multicast entitlement:** Joining `239.255.255.250` on iOS requires the `com.apple.developer.networking.multicast` entitlement, which Apple gates behind a [request form](https://developer.apple.com/contact/request/networking-multicast). Without it, `IP_ADD_MEMBERSHIP` fails with `SsdpError.MulticastJoinFailed`.
2. **Local Network permission:** Add `NSLocalNetworkUsageDescription` to your app's `Info.plist` explaining why your app discovers local devices.
3. **App Transport Security (for `description()`):** UPnP `LOCATION` URLs are plain `http://` to LAN IPs, which ATS blocks by default. Add `NSAllowsLocalNetworking` to your host app's `Info.plist` (App-Store-friendly; scoped to local networks):

```xml
<key>NSAppTransportSecurity</key>
<dict>
    <key>NSAllowsLocalNetworking</key>
    <true/>
</dict>
```

## Swift usage

Import `SsdpKit` (via SPM or a KMP framework that exports `KotlinResult`):

```swift
import SsdpKit

let client = try SsdpClient()
defer { client.close() }

let search = try await client.search(
    targets: [SearchTargetAll.shared],
    maxWaitSeconds: 1,
    timeout: nil
)
defer { search.close() }

for await byUsn in client.devices {
    for device in byUsn.values {
        if let description: DeviceDescription = try? await client.description(device: device).get() {
            print(description.device.friendlyName)
        }
    }
}
```

## iOS Simulator vs. physical devices

The iOS Simulator shares the host macOS network stack and does **not** enforce the `com.apple.developer.networking.multicast` entitlement or show the Local Network permission prompt. Discovery can succeed on the Simulator and still fail with `SsdpError.MulticastJoinFailed` on a real device if the entitlement is missing — always test on a physical iOS device before shipping.

## Requirements

- **Minimum deployment target:** iOS 18.0 (`iosArm64`, `iosSimulatorArm64`)
- **Distribution:** Swift Package Manager (`SsdpKit.xcframework`) or Maven Central KMP klibs
