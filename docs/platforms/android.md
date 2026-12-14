---
title: Android
---

# Android

## Permissions & `MulticastLock`

The library manifest merges `INTERNET`, `ACCESS_WIFI_STATE`, and `CHANGE_WIFI_MULTICAST_STATE` into your app automatically. Apps targeting Android 13+ should also declare `NEARBY_WIFI_DEVICES`.

Android drops inbound UDP multicast unless a `WifiManager.MulticastLock` is held. `SsdpClient()` acquires and releases the lock automatically using the shared application `Context` from `com.happycodelucky.appcontext:appcontext` (`AppContext`).

If your app disables `androidx.startup`'s `InitializationProvider`, either:

- call `AppContext.install(context)` once in `Application.onCreate()`, or
- pass a `Context` explicitly with `SsdpClient(context)`.

(Calling `SsdpClient()` without an initialized `AppContext` opens without a multicast lock and logs a warning.)

## Android emulators (host bridge)

Android emulators sit behind user-mode NAT and **never receive inbound UDP multicast**. For local emulator testing, start the host-side bridge daemon (`:ssdp-bridge`) on your development machine and construct the client with `SsdpClient.bridgeAware()`:

```sh
mise run app:bridge                                 # listens on 127.0.0.1:1901
./gradlew :ssdp-bridge:run --args="1901 - 0.0.0.0"  # override bind host if needed
```

```kotlin
// Automatically tunnels via the host bridge on emulators and uses native multicast on physical devices.
val client = SsdpClient.bridgeAware()
```

`SsdpClient.bridgeAware(useBridge = isSsdpBridgeNeeded(), host = EMULATOR_HOST_LOOPBACK, port = 1901)` defaults to `10.0.2.2:1901` (the emulator's alias for host `127.0.0.1`). Use `SsdpClient.bridged(host, port)` to always tunnel over TCP.

## Requirements

- **Minimum SDK:** API 30 (Android 11), `arm64-v8a`
- **Minimum `compileSdk`:** API 34 (`aarMetadata.minCompileSdk = 34`)
- **JVM bytecode target:** 21
