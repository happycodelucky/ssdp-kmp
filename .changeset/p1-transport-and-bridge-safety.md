---
title: Harden platform UDP transports and emulator bridge daemon
change: minor
description: Hardens Apple POSIX socket teardown/recvfrom/send safety, fixes Android/JVM receive busy-spin and MulticastLock error mapping, and secures the JVM bridge daemon to loopback by default with a configurable bindHost.
---

- **Apple POSIX transport (`AppleUdpSocket`):** Replaces direct `close(fd)` teardown with a self-pipe `poll()` wakeup and refcounted descriptor release so neither `recvfrom` nor `sendto` can hit a recycled POSIX descriptor; ignores valid 0-byte UDP datagrams, retries on `EINTR`, moves `send()` onto `Dispatchers.IO`, hoists `sockaddr_in` allocation out of the receive loop, and formats diagnostic `source` as `ip:port`.
- **Android & JVM transports:** Moves `send()` onto `Dispatchers.IO`, sets `reuseAddress` before binding port 1900, adds backoff on persistent receive errors to prevent 100% CPU busy-spin, and on Android wraps `WifiManager.MulticastLock.acquire()` failures as `SsdpError.MulticastJoinFailed` without leaking the lock on bind errors.
- **Emulator bridge (`BridgeDaemon`, `BridgeMulticastSocket`, `TcpConnection`):** Defaults `runSsdpBridgeDaemon` to `DEFAULT_BRIDGE_BIND_HOST` (`"127.0.0.1"`) and adds an optional `bindHost` parameter (plus CLI override) for Genymotion/remote setups; isolates per-client open/relay failures under `supervisorScope` while propagating `CancellationException`; resets `BridgeMulticastSocket` backoff after a valid frame or a sustained healthy connection; and passes `Dispatchers.IO` to ktor's TCP `SelectorManager` with leak-safe cleanup.
