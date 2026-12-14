---
title: macOS
---

# macOS

## App Sandbox entitlements

A sandboxed, signed macOS app requires **both** network entitlements:

- `com.apple.security.network.client` — outbound `M-SEARCH` datagrams and HTTP `description()` fetches.
- `com.apple.security.network.server` — macOS App Sandbox treats `bind()` as a server operation, and SSDP binds UDP port `1900` for passive NOTIFY listening plus an ephemeral port for `M-SEARCH` replies. With only `network.client`, `bind()` fails with `EPERM`.

macOS does **not** require the iOS `com.apple.developer.networking.multicast` entitlement.

## App Transport Security

Just like iOS, `description()` fetches plain `http://` UPnP XML from LAN IPs. Add `NSAllowsLocalNetworking` under `NSAppTransportSecurity` in your host app's `Info.plist`:

```xml
<key>NSAppTransportSecurity</key>
<dict>
    <key>NSAllowsLocalNetworking</key>
    <true/>
</dict>
```

## Requirements

- **Minimum deployment target:** macOS 15.0 (`macosArm64` — Apple Silicon)
- **Distribution:** Swift Package Manager (`SsdpKit.xcframework`) or Maven Central KMP klibs
