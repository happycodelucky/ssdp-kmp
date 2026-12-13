---
title: Adopt appcontext and move bindInterface into SsdpClientOptions
change: major
description: Replace SsdpInitializer with appcontext and move bindInterface out of the SsdpClient factory into SsdpClientOptions
---

Two Android/factory API cleanups for `:ssdp`:

- **Shared Android `AppContext`:** `:ssdp` now reads `AppContext.contextOrNull` from `com.happycodelucky.appcontext:appcontext` instead of shipping `SsdpInitializer` and an `api` dependency on `androidx.startup`. Consumers that previously initialized `SsdpInitializer` directly should use `AppContextInitializer` or `AppContext.install(context)`. The explicit `SsdpClient(context: Context, options: SsdpClientOptions = SsdpClientOptions())` factory is preserved for custom `Context` wiring.
- **`bindInterface` moved to `SsdpClientOptions`:** Removed the top-level `bindInterface` parameter from `SsdpClient(...)` and `SsdpClient(context, ...)` in favor of `SsdpClientOptions(bindInterface = ...)`. Both Kotlin and Swift callers now get a clean zero-arg `SsdpClient()` alongside `SsdpClient(options)`.
