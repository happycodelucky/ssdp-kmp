/*
 * ssdp-kmp — JVM local-subnet probe via java.net.NetworkInterface.
 */
package com.happycodelucky.ssdp.internal

import java.net.Inet4Address
import java.net.NetworkInterface

internal actual fun localSubnetKey(): String? = jvmLocalSubnetKey()

/**
 * Shared JVM/Android implementation: find the first up, non-loopback,
 * multicast-capable interface with an IPv4 address and return its subnet in
 * `network/prefix` form (e.g. "192.168.1.0/24"). Best-effort; returns `null` if
 * nothing suitable is found.
 */
internal fun jvmLocalSubnetKey(): String? =
    runCatching {
        NetworkInterface
            .getNetworkInterfaces()
            ?.toList()
            .orEmpty()
            .asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast() }
            .flatMap { nif -> nif.interfaceAddresses.asSequence() }
            .mapNotNull { ia ->
                val addr = ia.address as? Inet4Address ?: return@mapNotNull null
                formatIpv4Subnet(addr.address, ia.networkPrefixLength.toInt())
            }.firstOrNull()
    }.getOrNull()
