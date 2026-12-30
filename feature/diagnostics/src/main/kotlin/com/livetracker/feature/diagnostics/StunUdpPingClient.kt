package com.livetracker.feature.diagnostics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom

/**
 * Minimal RFC 5389 STUN Binding Request UDP RTT probe (controller-side monotonic clock only).
 * Zero paid servers, zero background polling, zero per-second logging.
 */
object StunUdpPingClient {
    private const val STUN_HOST = "stun.l.google.com"
    private const val STUN_PORT = 19302
    private const val TIMEOUT_MS = 2_000
    private const val REQUEST_SIZE = 20
    private const val RESPONSE_BUFFER_SIZE = 128
    private const val NANOS_PER_MS = 1_000_000L

    private val random = SecureRandom()

    suspend fun measureRttMs(
        host: String = STUN_HOST,
        port: Int = STUN_PORT,
        timeoutMs: Int = TIMEOUT_MS,
    ): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = ByteArray(REQUEST_SIZE)
                // Message Type: Binding Request (0x0001)
                request[0] = 0x00
                request[1] = 0x01
                // Message Length: 0 (0x0000)
                request[2] = 0x00
                request[3] = 0x00
                // Magic Cookie: 0x2112A442
                request[4] = 0x21
                request[5] = 0x12
                request[6] = 0xA4.toByte()
                request[7] = 0x42
                // Transaction ID: 12 random bytes
                val txId = ByteArray(12)
                random.nextBytes(txId)
                System.arraycopy(txId, 0, request, 8, 12)

                val address = InetAddress.getByName(host)
                DatagramSocket().use { socket ->
                    socket.soTimeout = timeoutMs
                    val sendPacket = DatagramPacket(request, request.size, address, port)
                    val recvBuf = ByteArray(RESPONSE_BUFFER_SIZE)
                    val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
                    val startNs = System.nanoTime()
                    socket.send(sendPacket)
                    socket.receive(recvPacket)
                    val elapsedMs = ((System.nanoTime() - startNs) / NANOS_PER_MS).coerceAtLeast(1L)
                    // Verify Binding Success Response (0x0101)
                    if (recvPacket.length < REQUEST_SIZE || recvBuf[0] != 0x01.toByte() || recvBuf[1] != 0x01.toByte()) {
                        error("Unexpected STUN response header")
                    }
                    elapsedMs
                }
            }
        }
}
