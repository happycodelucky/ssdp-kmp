/*
 * ssdp-kmp — Android local-subnet probe via java.net.NetworkInterface.
 *
 * Same mechanism as the JVM probe (Android runs the same java.net APIs). Kept as
 * a separate actual because androidMain and jvmMain are sibling source sets with
 * no shared intermediate; the logic is small enough that duplication is cheaper
 * than introducing a shared module.
 */
package com.happycodelucky.ssdp.internal

import java.net.Inet4Address
import java.net.NetworkInterface

internal actual fun localSubnetKey(): String? =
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
