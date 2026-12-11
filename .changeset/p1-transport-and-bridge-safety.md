---
title: Harden platform UDP transports and emulator bridge daemon
change: patch
description: Hardens Apple POSIX socket teardown/recvfrom/send safety, fixes Android/JVM receive busy-spin and MulticastLock error mapping, and secures the JVM bridge daemon to loopback with per-client error isolation.
---

- **Apple POSIX transport (`AppleUdpSocket`):** Ignores valid 0-byte UDP datagrams and retries on `EINTR` instead of killing the receive loop; moves `send()` onto `Dispatchers.IO` and guards `fd` across `send()`/`close()` with `shutdown(fd, SHUT_RDWR)` under `sendLock` to prevent POSIX FD-reuse hazards; hoists `sockaddr_in` allocation out of the receive loop and formats diagnostic `source` as `ip:port`.
- **Android & JVM transports:** Moves `send()` onto `Dispatchers.IO`, sets `reuseAddress` before binding port 1900, adds backoff on persistent receive errors to prevent 100% CPU busy-spin, and on Android wraps `WifiManager.MulticastLock.acquire()` failures as `SsdpError.MulticastJoinFailed` without leaking the lock on bind errors.
- **Emulator bridge (`BridgeDaemon`, `BridgeMulticastSocket`, `TcpConnection`):** Binds `runSsdpBridgeDaemon` to `127.0.0.1` instead of `0.0.0.0`, isolates per-client open/relay failures under `supervisorScope` while propagating `CancellationException`, resets `BridgeMulticastSocket` backoff only after reading a valid frame, and moves ktor's TCP `SelectorManager` onto `Dispatchers.IO` with leak-safe cleanup.
