---
title: JVM
---

# JVM

On desktop and server JVMs (macOS, Linux, Windows), `ssdp-kmp` uses `java.net.MulticastSocket` / `DatagramSocket` with Ktor's CIO engine for `description()`.

## Interface selection

By default, `SsdpClient()` listens and searches across every up, multicast-capable IPv4 interface (skipping loopback and VPN tunnels). On multi-homed hosts, pass `SsdpClientOptions(bindInterface = ...)` with an interface name (such as `"en0"` or `"eth0"`) or an IPv4 address:

```kotlin
import com.happycodelucky.ssdp.SsdpClient
import com.happycodelucky.ssdp.SsdpClientOptions

val client = SsdpClient(SsdpClientOptions(bindInterface = "en0"))
```

## SLF4J logging in CLI/server apps

Ktor's JVM engine depends on `slf4j-api` without shipping an SLF4J provider. `:ssdp` itself stays headless and uses Kermit, so if your JVM application prints `"No SLF4J providers were found"` on stderr, add an SLF4J provider such as `org.slf4j:slf4j-simple` (or `slf4j-nop`) to your app's `runtimeOnly` dependencies.

## Requirements

- **Minimum JVM:** Java 21 (bytecode target `21`)
