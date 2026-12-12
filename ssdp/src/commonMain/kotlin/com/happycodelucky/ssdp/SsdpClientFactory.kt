/*
 * ssdp-kmp — the public platform factory for SsdpClient.
 *
 * Each platform's `actual` opens the platform multicast socket, builds the
 * shared SsdpClientImpl with a SupervisorJob scope and the system clock, and
 * (task #5) wires the reachable-driven network-change trigger into the registry
 * reset. The expect/actual seam is intentionally one function (CLAUDE.md §4).
 *
 * Apple:   `SsdpClient()` / `SsdpClient(options)` — self-contained.
 * Android: `SsdpClient()` / `SsdpClient(options)` — takes the WifiManager
 *          MulticastLock from `AppContext.contextOrNull`; androidMain adds
 *          `SsdpClient(context, options)`, `SsdpClient.bridgeAware()`, and
 *          `SsdpClient.bridged()`.
 * JVM:     `SsdpClient()` / `SsdpClient(options)` — self-contained.
 */
package com.happycodelucky.ssdp

/**
 * Create an [SsdpClient] for the current platform with default [SsdpClientOptions].
 *
 * Passive NOTIFY listening starts immediately; call [SsdpClient.search] to begin
 * active discovery. On Android it holds a `WifiManager.MulticastLock` from
 * `AppContext` (`com.happycodelucky.appcontext:appcontext`); Android also
 * provides `SsdpClient(context)` for an explicit `Context`, and
 * `SsdpClient.bridgeAware()` for emulators.
 *
 * @throws SsdpError if the multicast group cannot be joined on any interface.
 */
@Throws(SsdpError::class)
public fun SsdpClient(): SsdpClient = SsdpClient(SsdpClientOptions())

/**
 * Create an [SsdpClient] for the current platform with explicit [options].
 *
 * Passive NOTIFY listening starts immediately; call [SsdpClient.search] to begin
 * active discovery.
 *
 * @param options client configuration, including optional
 *   [SsdpClientOptions.bindInterface].
 * @throws SsdpError if the multicast group cannot be joined on any interface, or
 *   [SsdpClientOptions.bindInterface] names no local IPv4 interface.
 */
@Throws(SsdpError::class)
public expect fun SsdpClient(options: SsdpClientOptions): SsdpClient
