package dev.javiyt.blockgridrivals.app.duel.lan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.CertificateException
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The verified pairing of docs/DUELS.md on real localhost sockets:
 * the certificate exchange, the in-person gate (confirm, reject,
 * timeout), the TLS upgrade pinned by the confirmed fingerprint and
 * the channel that carries the duel protocol. These tests run the
 * real platform JSSE — the same stack the phones use — so a green run
 * here is the strongest evidence available without two physical
 * phones (AC-1 records the physical case as pending).
 */
class RoomPairingTest {

    @Test
    fun confirmedPairingYieldsAWorkingTlsChannel() {
        val serverCert = RoomCertificate.generate(SecureRandom())
        val clientCert = RoomCertificate.generate(SecureRandom())
        val (serverSocket, clientSocket) = socketPair()

        val serverReady = CountDownLatch(1)
        val clientReady = CountDownLatch(1)
        val serverSelf = AtomicReference<String>()
        val serverPeer = AtomicReference<String>()
        val clientSelf = AtomicReference<String>()
        val clientPeer = AtomicReference<String>()
        val serverGate = PairingGate()
        val clientGate = PairingGate()

        val serverResult = AtomicReference<RoomPairing.Result>()
        val clientResult = AtomicReference<RoomPairing.Result>()
        val serverThread = thread {
            serverResult.set(
                RoomPairing(serverSocket, isServer = true, certificate = serverCert).run(serverGate) { self, peer ->
                    serverSelf.set(self)
                    serverPeer.set(peer)
                    serverReady.countDown()
                },
            )
        }
        val clientThread = thread {
            clientResult.set(
                RoomPairing(clientSocket, isServer = false, certificate = clientCert).run(clientGate) { self, peer ->
                    clientSelf.set(self)
                    clientPeer.set(peer)
                    clientReady.countDown()
                },
            )
        }

        assertTrue("The server must reach the verification step", serverReady.await(15, TimeUnit.SECONDS))
        assertTrue("The client must reach the verification step", clientReady.await(15, TimeUnit.SECONDS))

        // The in-person comparison: each side sees the peer's fingerprint.
        assertEquals(serverCert.fingerprint, serverSelf.get())
        assertEquals(clientCert.fingerprint, serverPeer.get())
        assertEquals(clientCert.fingerprint, clientSelf.get())
        assertEquals(serverCert.fingerprint, clientPeer.get())

        // Both seats confirm in person.
        serverGate.confirm()
        clientGate.confirm()
        serverThread.join(15_000)
        clientThread.join(15_000)

        val server = serverResult.get()
        val client = clientResult.get()
        assertNotNull("The server pairing must succeed", server?.channel)
        assertNull("The server pairing must not fail", server?.failureReason)
        assertNotNull("The client pairing must succeed", client?.channel)
        assertNull("The client pairing must not fail", client?.failureReason)

        // The TLS channel carries the protocol in both directions.
        val serverChannel = server!!.channel!!
        val clientChannel = client!!.channel!!
        val payload = "L01 proposal over TLS".toByteArray()
        serverChannel.write(payload)
        assertArrayEquals(payload, awaitRead(clientChannel))
        val reply = "READY over TLS".toByteArray()
        clientChannel.write(reply)
        assertArrayEquals(reply, awaitRead(serverChannel))

        serverChannel.close()
        clientChannel.close()
        runCatching { serverSocket.close() }
        runCatching { clientSocket.close() }
    }

    @Test
    fun rejectionFailsBothSidesRecoverably() {
        // AC-2: rejecting the pairing is a recoverable error, never a
        // dead end — both sides report the reason and the room winds down.
        val serverCert = RoomCertificate.generate(SecureRandom())
        val clientCert = RoomCertificate.generate(SecureRandom())
        val (serverSocket, clientSocket) = socketPair()

        val serverGate = PairingGate()
        val clientGate = PairingGate()
        val serverResult = AtomicReference<RoomPairing.Result>()
        val clientResult = AtomicReference<RoomPairing.Result>()
        val clientDone = CountDownLatch(1)
        val serverThread = thread {
            // The server seat gets a short gate bound: after the client
            // rejects, the server writes its own (timed-out) gate byte
            // and reads the client's rejection byte — recoverable at
            // once, never a hang.
            serverResult.set(
                RoomPairing(serverSocket, isServer = true, certificate = serverCert, timeoutMillis = 700)
                    .run(serverGate) { _, _ -> },
            )
        }
        val clientThread = thread {
            clientResult.set(
                RoomPairing(clientSocket, isServer = false, certificate = clientCert).run(clientGate) { _, _ -> },
            )
            clientDone.countDown()
        }
        // The client seat rejects in person.
        clientGate.reject()
        assertTrue(clientDone.await(15, TimeUnit.SECONDS))
        // The rejecting side leaves the socket: closing it is what the
        // transport's cleanup does. The server side still reads the
        // client's rejection byte (TCP delivers it before the FIN),
        // so both sides fail recoverably — no hang, no dead end.
        runCatching { clientSocket.close() }
        clientThread.join(5_000)
        serverThread.join(15_000)

        assertEquals(RoomPairing.REASON_PAIRING_REJECTED, clientResult.get()?.failureReason)
        assertEquals(
            "The server side must also fail recoverably, not hang",
            RoomPairing.REASON_PAIRING_REJECTED,
            serverResult.get()?.failureReason,
        )
        runCatching { serverSocket.close() }
    }

    @Test
    fun unansweredPairingTimesOutRecoverably() {
        // The handshake is bounded (docs/tasks/T33.md point 3): nobody
        // answers the fingerprints and both sides report the timeout.
        val serverCert = RoomCertificate.generate(SecureRandom())
        val clientCert = RoomCertificate.generate(SecureRandom())
        val (serverSocket, clientSocket) = socketPair()

        val serverResult = AtomicReference<RoomPairing.Result>()
        val clientResult = AtomicReference<RoomPairing.Result>()
        val serverThread = thread {
            serverResult.set(
                RoomPairing(serverSocket, isServer = true, certificate = serverCert, timeoutMillis = 700)
                    .run(PairingGate()) { _, _ -> },
            )
        }
        val clientThread = thread {
            clientResult.set(
                RoomPairing(clientSocket, isServer = false, certificate = clientCert, timeoutMillis = 700)
                    .run(PairingGate()) { _, _ -> },
            )
        }
        serverThread.join(15_000)
        clientThread.join(15_000)

        assertEquals(RoomPairing.REASON_PAIRING_TIMEOUT, clientResult.get()?.failureReason)
        assertEquals(RoomPairing.REASON_PAIRING_TIMEOUT, serverResult.get()?.failureReason)
        runCatching { serverSocket.close() }
        runCatching { clientSocket.close() }
    }

    @Test
    fun pinnedTrustManagerValidatesTheFingerprint() {
        // The pinning IS the validation (docs/DUELS.md: never disable
        // global validation): only the confirmed fingerprint passes.
        val certificate = RoomCertificate.generate(SecureRandom())
        val presented = certificate.toX509Certificate()
        val trustManager = PinnedFingerprintTrustManager(certificate.fingerprint)

        trustManager.checkServerTrusted(arrayOf(presented), "RSA") // the confirmed peer passes

        // A different certificate (the MITM case) fails the pin.
        val other = RoomCertificate.generate(SecureRandom()).toX509Certificate()
        try {
            trustManager.checkServerTrusted(arrayOf(other), "RSA")
            fail("A fingerprint mismatch must be rejected")
        } catch (_: CertificateException) {
            // Expected.
        }

        // No certificate at all: rejected.
        try {
            trustManager.checkServerTrusted(null, "RSA")
            fail("A missing peer certificate must be rejected")
        } catch (_: CertificateException) {
            // Expected.
        }

        // Duel rooms never authenticate clients with certificates.
        try {
            trustManager.checkClientTrusted(arrayOf(presented), "RSA")
            fail("Client certificates must not be accepted")
        } catch (_: CertificateException) {
            // Expected.
        }
        assertTrue(trustManager.acceptedIssuers.isEmpty())
    }

    @Test
    fun malformedCertificateBlobIsRejected() {
        // The exchange is bounded and parsed before trusting: a zero
        // or excess size is a failed pairing, never game data.
        val serverSocket = ServerSocket(0)
        val client = Socket()
        val serverThread = thread {
            val accepted = serverSocket.accept()
            // Drain the peer's certificate before answering: closing a
            // socket with unread data resets the connection, and a slow
            // client (keygen on a loaded runner) would then fail with a
            // transport error before ever seeing the size declaration.
            // That is a harness artifact; the real peers write before
            // reading and never close early.
            val serverInput = java.io.DataInputStream(accepted.inputStream)
            val peerDeclared = serverInput.readInt()
            if (peerDeclared in 1..RoomPairing.MAX_CERTIFICATE_BYTES) {
                serverInput.readFully(ByteArray(peerDeclared))
            }
            // The server sends an excess-size declaration: the client
            // must reject it instead of allocating without bounds.
            val output = java.io.DataOutputStream(accepted.outputStream)
            output.writeInt(RoomPairing.MAX_CERTIFICATE_BYTES + 1)
            output.flush()
            accepted.close()
        }
        val clientResult = AtomicReference<RoomPairing.Result>()
        val clientThread = thread {
            client.connect(InetSocketAddress("127.0.0.1", serverSocket.localPort), 5_000)
            clientResult.set(
                RoomPairing(client, isServer = false, certificate = RoomCertificate.generate(SecureRandom()))
                    .run(PairingGate()) { _, _ -> },
            )
        }
        serverThread.join(10_000)
        clientThread.join(10_000)
        assertNotNull("the pairing thread must finish within the joins", clientResult.get())
        assertEquals(
            "An excess-size certificate blob must fail the pairing",
            RoomPairing.REASON_CERTIFICATE_MISMATCH,
            clientResult.get().failureReason,
        )
        runCatching { serverSocket.close() }
    }

    // ----------------------------------------------------------------

    /** A connected localhost socket pair over a loopback ServerSocket. */
    private fun socketPair(): Pair<Socket, Socket> {
        val server = ServerSocket(0)
        val accepted = CountDownLatch(1)
        val holder = AtomicReference<Socket>()
        val acceptThread = thread {
            holder.set(server.accept())
            accepted.countDown()
        }
        val client = Socket()
        client.connect(InetSocketAddress("127.0.0.1", server.localPort), 5_000)
        assertTrue(accepted.await(5, TimeUnit.SECONDS))
        acceptThread.join(5_000)
        val serverSocket = holder.get() ?: throw IllegalStateException("the accept failed")
        return serverSocket to client
    }

    private fun awaitRead(channel: LanDuelChannel, maxBytes: Int = 4096): ByteArray {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val data = channel.read(maxBytes)
            if (data != null && data.isNotEmpty()) return data
            Thread.sleep(5)
        }
        fail("no data arrived within the timeout")
        return ByteArray(0)
    }

    private fun thread(body: () -> Unit): Thread = Thread(body).apply { isDaemon = true; start() }
}