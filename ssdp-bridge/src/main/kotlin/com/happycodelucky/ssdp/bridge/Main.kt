/*
 * ssdp-kmp — SSDP bridge daemon entry point.
 *
 * Thin shell: all logic lives in :ssdp's jvmMain (runSsdpBridgeDaemon), where the
 * relay pipe is unit-tested. Run on the host so an Android emulator can discover
 * real LAN devices:
 *
 *   mise run app:bridge                                 # listen on 127.0.0.1:1901
 *   mise run app:bridge -- 1901                         # explicit port
 *   ./gradlew :ssdp-bridge:run --args="1901 en0"        # port + multicast iface
 *   ./gradlew :ssdp-bridge:run --args="1901 - 0.0.0.0"  # listen on all interfaces (Genymotion/remote)
 *
 * The emulator app then connects with `SsdpClient.bridged()` (default 10.0.2.2:1901).
 */
package com.happycodelucky.ssdp.bridge

fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toIntOrNull() ?: DEFAULT_BRIDGE_PORT
    val bindInterface = args.getOrNull(1)?.takeIf { it.isNotBlank() && it != "-" }
    val bindHost = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: DEFAULT_BRIDGE_BIND_HOST
    runSsdpBridgeDaemon(port = port, bindInterface = bindInterface, bindHost = bindHost)
}
