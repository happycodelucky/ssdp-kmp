---
title: Adopt appcontext for Android application Context capture
change: major
description: Replace SsdpInitializer with com.happycodelucky.appcontext:appcontext while preserving SsdpClient(context)
---

`:ssdp` now reads the shared Android application `Context` from `com.happycodelucky.appcontext:appcontext` (`AppContext.contextOrNull`) instead of shipping its own `androidx.startup` `SsdpInitializer`.

- **Removed `SsdpInitializer` and `androidx.startup` `api` dependency:** Consumers that previously referenced `SsdpInitializer` directly (e.g. in `AppInitializer.initializeComponent(...)`) should use `AppContextInitializer` or `AppContext.install(context)` from `com.happycodelucky.appcontext:appcontext` instead.
- **Explicit factory preserved:** `SsdpClient(context: Context, bindInterface: String? = null)` remains available unchanged for callers that want to pass a custom `Context`.
- **Context-free factories unchanged:** `SsdpClient()` and `SsdpClient.bridgeAware()` continue to acquire a `WifiManager.MulticastLock` automatically via `AppContext`.
