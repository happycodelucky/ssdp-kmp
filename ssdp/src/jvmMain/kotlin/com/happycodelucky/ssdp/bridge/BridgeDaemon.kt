/*
 * ssdp-kmp — the host-side bridge daemon (JVM only).
 *
 * Emulators can't receive inbound UDP multicast (CLAUDE.md §9). This daemon runs
 * on the developer's host machine (Mac/Linux), does the REAL SSDP multicast on
 * the host LAN, and relays it to one or more emulator clients over TCP. The
 * emulator app connects with `SsdpClient.bridged(host = "10.0.2.2", port = …)`.
 *
 * It is a DUMB PIPE: per connected client it opens a raw transport via
 * [openMulticastSocket] (the same NOTIFY + ephemeral-port M-SEARCH socket pair the
 * JVM `SsdpClient` uses — no registry, no retransmit), so each emulator client's
 * M-SEARCH replies come back to its own socket, and relays bytes both ways:
 *   client → daemon: DATAGRAM_OUT frames → re-multicast verbatim on the LAN.
 *   daemon → client: every datagram the real socket saw → DATAGRAM_IN frames.
 * The app keeps owning retransmit and the registry, so its `SsdpClient` behaves
 * identically to a physical device — only the wire hop differs.
 *
 * The pipe logic ([runBridgePipe]) is split from the TCP server so it can be
 * unit-tested in `:ssdp` jvmTest with an in-memory duplex + a fake transport,
 * with no real TCP and no real multicast (the gated check covers it). The server
 * shell ([runSsdpBridgeDaemon]) is exercised only by the live end-to-end run.
 */
package com.happycodelucky.ssdp.bridge

import com.happycodelucky.ssdp.internal.MulticastSocket
import com.happycodelucky.ssdp.internal.bridge.BridgeFrameCodec
import com.happycodelucky.ssdp.internal.bridge.DuplexConnection
import com.happycodelucky.ssdp.internal.openMulticastSocket
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.readByteArray
import io.ktor.utils.io.writeByteArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlin.coroutines.cancellation.CancellationException

/** Default TCP port the bridge daemon listens on (1900 is SSDP itself). */
public const val DEFAULT_BRIDGE_PORT: Int = 1901

/**
 * Default host address the bridge daemon binds to (`127.0.0.1`).
 *
 * The Android emulator reaches host `127.0.0.1` via `10.0.2.2` without exposing
 * a multicast relay to the LAN. Pass `"0.0.0.0"` (or a specific host LAN
 * address) as `bindHost` when bridging to Genymotion (`10.0.3.2`), a physical
 * device, or another host.
 */
public const val DEFAULT_BRIDGE_BIND_HOST: String = "127.0.0.1"

/**
 * Start the bridge daemon and block forever, accepting bridge clients on
 * [bindHost]:[port]. One supervised coroutine per client; each gets its own
 * real multicast socket so a disconnect or open failure tears down only that
 * client.
 *
 * @param port TCP port to listen on (default [DEFAULT_BRIDGE_PORT]).
 * @param bindInterface optional host interface hint for the real multicast
 *   socket (multi-homed hosts) — forwarded to [openMulticastSocket].
 * @param bindHost host address to bind the TCP server to (default
 *   [DEFAULT_BRIDGE_BIND_HOST], loopback-only). Pass `"0.0.0.0"` or a specific
 *   LAN interface address when bridging to Genymotion or remote devices.
 */
public fun runSsdpBridgeDaemon(
    port: Int = DEFAULT_BRIDGE_PORT,
    bindInterface: String? = null,
    bindHost: String = DEFAULT_BRIDGE_BIND_HOST,
): Unit =
    runBlocking {
        val selector = SelectorManager(Dispatchers.IO)
        val server = aSocket(selector).tcp().bind(hostname = bindHost, port = port)
        println("ssdp-bridge: listening on $bindHost:$port (multicast iface: ${bindInterface ?: "default"})")
        try {
            supervisorScope {
                while (true) {
                    val client = server.accept()
                    val remote = client.remoteAddress
                    println("ssdp-bridge: client connected — $remote")
                    launch {
                        try {
                            handleBridgeClient(
                                conn = client.asDuplexConnection(),
                                openTransport = { openMulticastSocket(bindInterface) },
                            )
                        } finally {
                            runCatching { client.close() }
                            println("ssdp-bridge: client disconnected — $remote")
                        }
                    }
                }
            }
        } finally {
            runCatching { server.close() }
            runCatching { selector.close() }
        }
    }

/**
 * Open a transport for one accepted bridge client and relay both ways, always
 * closing [transport] and [conn] without letting a single client's non-cancel
 * error propagate and tear down sibling clients.
 */
internal suspend fun handleBridgeClient(conn: DuplexConnection, openTransport: () -> MulticastSocket) {
    var transport: MulticastSocket? = null
    try {
        transport = openTransport()
        runBridgePipe(conn, transport)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Client dropped or transport open/relay failed — clean up only this client.
    } finally {
        runCatching { transport?.close() }
        runCatching { conn.close() }
    }
}

/**
 * Relay one client connection both ways against [transport] until either side
 * ends. Runs the reader (client → multicast) and forwarder (multicast → client)
 * concurrently; when one ends, `coroutineScope` cancels the other.
 *
 * Pulled out of [runSsdpBridgeDaemon] so it is unit-testable with an in-memory
 * [DuplexConnection] and a fake [MulticastSocket].
 */
internal suspend fun runBridgePipe(conn: DuplexConnection, transport: MulticastSocket): Unit =
    coroutineScope {
        // multicast → client: frame every datagram the real socket received.
        val forwarder =
            launch {
                transport.incoming.collect { datagram ->
                    conn.write(BridgeFrameCodec.encodeIn(datagram.source, datagram.text))
                }
            }
        // client → multicast: re-multicast each DATAGRAM_OUT verbatim.
        launch {
            try {
                while (true) {
                    val frame = BridgeFrameCodec.decode(conn)
                    if (frame.type == BridgeFrameCodec.DATAGRAM_OUT) {
                        transport.send(frame.payload)
                    }
                }
            } finally {
                // Client read ended (EOF/close) → stop forwarding and let the
                // scope complete so the caller recycles the connection.
                forwarder.cancel()
            }
        }
    }

/**
 * Adapt an accepted ktor [io.ktor.network.sockets.Socket] to the shared
 * [DuplexConnection] seam, so the daemon pipe speaks the same interface the
 * emulator-side socket and the tests use.
 */
private fun io.ktor.network.sockets.Socket.asDuplexConnection(): DuplexConnection {
    val read = openReadChannel()
    val write = openWriteChannel(autoFlush = true)
    val socket = this
    return object : DuplexConnection {
        override suspend fun readFully(count: Int): ByteArray = read.readByteArray(count)

        override suspend fun write(bytes: ByteArray) {
            write.writeByteArray(bytes)
            write.flush()
        }

        override fun close() {
            socket.close()
        }
    }
}
