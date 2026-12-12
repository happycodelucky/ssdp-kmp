/*
 * ssdp-kmp — configuration options for an SsdpClient.
 */
package com.happycodelucky.ssdp

/**
 * Configuration for an [SsdpClient].
 *
 * ```kotlin
 * // Pin discovery to one interface on a multi-homed host.
 * val client = SsdpClient(SsdpClientOptions(bindInterface = "en0"))
 * ```
 */
public class SsdpClientOptions(
    /**
     * Limits discovery to one local interface, by name (`en0`) or IPv4 address.
     * `null` (the default) listens and searches on every interface that is up,
     * multicast-capable, and has an IPv4 address, skipping loopback and
     * point-to-point tunnels such as VPNs.
     */
    public val bindInterface: String? = null,
) {
    override fun equals(other: Any?): Boolean = this === other || (other is SsdpClientOptions && bindInterface == other.bindInterface)

    override fun hashCode(): Int = bindInterface?.hashCode() ?: 0

    override fun toString(): String = "SsdpClientOptions(bindInterface=$bindInterface)"
}
