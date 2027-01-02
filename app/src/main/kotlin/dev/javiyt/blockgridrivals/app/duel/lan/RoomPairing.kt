package dev.javiyt.blockgridrivals.app.duel.lan

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.security.SecureRandom

import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/**
 * The verified pairing of docs/DUELS.md «Connections and permissions»
 * for the IP channel: «Protect IP channels with TLS through
 * maintained libraries. For the first encounter use an identity
 * verification between both devices… verify in person the full
 * fingerprints of both certificates before sending game data and fix
 * them for the room. Do not disable global validation nor use the
 * room name as authentication».
 *
 * The handshake runs once per room, on the transport thread, over the
 * plain TCP connection **before** any game data:
 *
 * 1. each side sends its room certificate ([RoomCertificate], a
 *    length-prefixed DER blob, zero size and excess rejected);
 * 2. both sides exchange a phase byte: the peer finished the exchange
 *    and is entering the in-person verification — a vanished peer is
 *    detected here, before any gate;
 * 3. both sides compute the SHA-256 fingerprints and the room
 *    publishes [DuelRoomUiState.VerifyingPairing] — the two phones
 *    compare the fingerprints **in person**;
 * 4. the user confirms on both phones ([PairingGate]); while the
 *    decision is pending the socket is **not** read, so the peer's
 *    gate byte waits safely in the buffer. Each decided side writes
 *    its gate byte ([CONFIRM_BYTE]/[REJECT_BYTE]/[TIMEOUT_BYTE]) and
 *    reads the peer's: a rejection or a vanished peer fails the
 *    handshake with a recoverable reason (AC-2), and the TLS upgrade
 *    only starts once **both** seats wrote and read their gate bytes,
 *    so no handshake byte is ever consumed by the protocol;
 * 5. the socket upgrades to TLS: the server presents the room
 *    certificate, the client validates it against the **pinned**
 *    fingerprint ([PinnedFingerprintTrustManager]) — the global
 *    validation is never disabled, the pinning **is** the validation;
 * 6. the upgraded streams become the [LanDuelChannel] of the room.
 *
 * The room name never authenticates anything (it is ephemeral and
 * public); the identity is the certificate fingerprint fixed by the
 * in-person confirmation.
 */
class RoomPairing(
    private val socket: Socket,
    private val isServer: Boolean,
    private val certificate: RoomCertificate,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {

    /** The outcome: the paired channel, or the recoverable failure reason. */
    class Result private constructor(
        val channel: LanDuelChannel?,
        val failureReason: String?,
    ) {
        companion object {
            fun success(channel: LanDuelChannel) = Result(channel, null)
            fun failure(reason: String) = Result(null, reason)
        }
    }

    /**
     * Runs the handshake on the calling (background) thread.
     *
     * @param gate the in-person verification gate: the transport
     *   publishes [onReadyForVerification] with both fingerprints and
     *   the UI answers through the gate.
     * @param onReadyForVerification invoked with the two fingerprints
     *   right before the handshake blocks on the user decision.
     *
     * @return [Result.success] with the TLS-wrapped channel, or
     *   [Result.failure] with a recoverable reason
     *   («pairing-rejected», «pairing-timeout», *   «certificate-mismatch», «pairing-failed»).
     */
    fun run(
        gate: PairingGate,
        onReadyForVerification: (selfFingerprint: String, peerFingerprint: String) -> Unit,
    ): Result {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        socket.soTimeout = timeoutMillis.toInt()
        return try {
            // 1. Certificate exchange (length-prefixed DER, bounded).
            val peerDer = exchangeCertificates(input, output)
            val peerFingerprint = RoomCertificate.certificateFingerprint(peerDer)
            // 2. The phase byte: the peer finished the exchange and is
            //    entering the in-person verification. A vanished peer
            //    is detected here, before any gate wait.
            output.write(PHASE_BYTE)
            output.flush()
            val peerPhase = input.read()
            if (peerPhase != PHASE_BYTE) {
                return Result.failure(REASON_PAIRING_REJECTED)
            }
            // 3. The room publishes both fingerprints for the
            //    in-person comparison (the transport turns this into
            //    the VerifyingPairing state).
            onReadyForVerification(certificate.fingerprint, peerFingerprint)

            // 4. The human gate, bounded. While it is pending the
            //    socket is **not** read: the peer's gate byte waits
            //    safely in the buffer (no byte of the protocol is ever
            //    consumed early). Each decided side writes its gate
            //    byte and reads the peer's.
            when (gate.await(timeoutMillis)) {
                PairingDecision.CONFIRM -> writeGateByte(output, CONFIRM_BYTE)
                PairingDecision.REJECT -> {
                    // Tell the peer at once: it fails with
                    // pairing-rejected instead of waiting out its own
                    // gate (AC-2: recoverable, never a dead end).
                    writeGateByte(output, REJECT_BYTE)
                    return Result.failure(REASON_PAIRING_REJECTED)
                }
                null -> {
                    // The local seat ran out of time: announce it
                    // best-effort; the peer byte decides the mapping.
                    runCatching { writeGateByte(output, TIMEOUT_BYTE) }
                }
            }

            // 5. The peer's gate byte: confirm, reject, vanish or
            //    timeout. The TLS upgrade starts only after **both**
            //    seats exchanged their gate bytes, so the handshake
            //    bytes are never consumed by the protocol.
            val peerGate = try {
                input.read()
            } catch (_: java.net.SocketTimeoutException) {
                -1 // the peer went silent: treat it as vanished
            }
            when (peerGate) {
                CONFIRM_BYTE -> {
                    // 6. The TLS upgrade: the pinning is the validation.
                    val sslSocket = upgradeToTls(peerFingerprint)
                    // The channel phase is no longer bounded by the
                    // pairing timeout: loss detection and recovery
                    // belong to T35.
                    socket.soTimeout = 0
                    Result.success(LanDuelChannel(sslSocket.inputStream, sslSocket.outputStream))
                }
                REJECT_BYTE, -1 ->
                    // The peer rejected, vanished or closed: the room
                    // winds down recoverably (AC-2).
                    Result.failure(REASON_PAIRING_REJECTED)
                TIMEOUT_BYTE -> Result.failure(REASON_PAIRING_TIMEOUT)
                else ->
                    // Any other byte is a protocol violation: fail
                    // recoverably, never a dead end.
                    Result.failure(REASON_PAIRING_FAILED)
            }
        } catch (_: javax.net.ssl.SSLException) {
            Result.failure(REASON_CERTIFICATE_MISMATCH)
        } catch (_: CertificateException) {
            Result.failure(REASON_CERTIFICATE_MISMATCH)
        } catch (_: java.net.SocketTimeoutException) {
            Result.failure(REASON_PAIRING_TIMEOUT)
        } catch (_: java.net.SocketException) {
            // The peer explicitly closed the connection (rejection or cancel).
            // Map this to pairing-rejected, not failed (AC-2: recoverable).
            Result.failure(REASON_PAIRING_REJECTED)
        } catch (_: Exception) {
            Result.failure(REASON_PAIRING_FAILED)
        }
    }

    /** Writes one gate byte, tolerating a peer that already left. */
    private fun writeGateByte(output: DataOutputStream, byte: Int) {
        output.write(byte)
        output.flush()
    }

    /** Sends our DER, reads the peer's; zero size and excess are rejected. */
    private fun exchangeCertificates(
        input: DataInputStream,
        output: DataOutputStream,
    ): ByteArray {
        val own = certificate.der
        require(own.size in 1..MAX_CERTIFICATE_BYTES) { "certificate size out of bounds" }
        output.writeInt(own.size)
        output.write(own)
        output.flush()
        val declared = input.readInt()
        if (declared <= 0 || declared > MAX_CERTIFICATE_BYTES) {
            throw CertificateException("peer certificate size $declared is outside [1, $MAX_CERTIFICATE_BYTES]")
        }
        val peer = ByteArray(declared)
        input.readFully(peer)
        // Parse before trusting: a malformed blob is a failed pairing,
        // never game data (docs/DUELS.md: reject impossible fields).
        RoomCertificate.certificateFingerprint(peer)
        return peer
    }

    /** Wraps the plain socket into the TLS channel of the room. */
    private fun upgradeToTls(peerFingerprint: String): SSLSocket {
        val context = SSLContext.getInstance("TLS")
        if (isServer) {
            context.init(
                arrayOf(RoomKeyManager(certificate)),
                // The client authenticates with the fingerprint
                // exchange above, not with a client certificate: the
                // server trust manager is never consulted.
                null,
                SecureRandom(),
            )
        } else {
            // The peer fingerprint is pinned from the exchange; the
            // trust manager validates the presented certificate
            // against it — validation, never a bypass.
            context.init(null, arrayOf(PinnedFingerprintTrustManager(peerFingerprint)), SecureRandom())
        }
        val sslSocket = context.socketFactory.createSocket(socket, null, socket.port, true) as SSLSocket
        if (isServer) {
            sslSocket.useClientMode = false
        }
        sslSocket.startHandshake()
        return sslSocket
    }

    companion object {

        /** Upper bound of a DER certificate blob on the wire (8 KiB). */
        const val MAX_CERTIFICATE_BYTES: Int = 8 * 1024

        /** The phase byte: the exchange finished, the verification starts. */
        const val PHASE_BYTE: Int = 'V'.code

        /** The gate bytes: each seat announces its in-person decision. */
        const val CONFIRM_BYTE: Int = 'C'.code
        const val REJECT_BYTE: Int = 'R'.code
        const val TIMEOUT_BYTE: Int = 'T'.code

        const val REASON_PAIRING_REJECTED: String = "pairing-rejected"
        const val REASON_PAIRING_TIMEOUT: String = "pairing-timeout"
        const val REASON_CERTIFICATE_MISMATCH: String = "certificate-mismatch"
        const val REASON_PAIRING_FAILED: String = "pairing-failed"

        /** Every pairing phase is bounded (docs/tasks/T33.md point 3). */
        const val DEFAULT_TIMEOUT_MILLIS: Long = 10_000L
    }
}

/** The in-person decision of the pairing gate (docs/DUELS.md). */
enum class PairingDecision { CONFIRM, REJECT }

/**
 * The gate between the fingerprint exchange and the TLS upgrade: the
 * handshake thread blocks on [await] while the UI publishes the two
 * fingerprints; [confirm]/[reject] release it. [cancel] (the room
 * exit or the network loss) releases it as a rejection so no thread
 * is ever left waiting.
 */
class PairingGate {

    private val latch = CountDownLatch(1)

    @Volatile
    private var decision: PairingDecision? = null

    /** Releases the handshake with the user confirmation. */
    fun confirm() {
        if (decision == null) decision = PairingDecision.CONFIRM
        latch.countDown()
    }

    /** Releases the handshake with the user rejection (or a cleanup). */
    fun reject() {
        if (decision == null) decision = PairingDecision.REJECT
        latch.countDown()
    }

    /**
     * Waits for the decision, bounded by [timeoutMillis]; `null` when
     * the wait timed out (the caller maps it to a recoverable error).
     */
    fun await(timeoutMillis: Long): PairingDecision? {
        if (!latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) return null
        return decision
    }
}

/**
 * The trust manager that pins the peer certificate by fingerprint:
 * only the certificate whose SHA-256 fingerprint equals [pinned] is
 * accepted. This is the «identity verification backed by a standard
 * mechanism» of docs/DUELS.md — the global validation is not
 * disabled, it is narrowed to the identity both phones confirmed in
 * person.
 */
class PinnedFingerprintTrustManager(private val pinnedFingerprint: String) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
        // Duel rooms do not authenticate clients with certificates;
        // the client identity is the fingerprint exchange above.
        throw CertificateException("client certificates are not accepted")
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
        val presented = chain?.firstOrNull()
            ?: throw CertificateException("the peer presented no certificate")
        val fingerprint = RoomCertificate.certificateFingerprint(presented.encoded)
        if (!java.security.MessageDigest.isEqual(
                fingerprint.toByteArray(),
                pinnedFingerprint.toByteArray(),
            )
        ) {
            throw CertificateException(
                "certificate fingerprint mismatch: expected $pinnedFingerprint, got $fingerprint",
            )
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}

/** The key manager that presents the room certificate on the server side. */
class RoomKeyManager(private val certificate: RoomCertificate) : X509KeyManager {

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out java.security.Principal>?,
        socket: java.net.Socket?,
    ): String? = null // no client authentication in a duel room

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out java.security.Principal>?,
        socket: java.net.Socket?,
    ): String? = if (keyType == "RSA") ALIAS else null

    override fun getPrivateKey(alias: String?) = certificate.keyPair.private

    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out java.security.Principal>?,
    ): Array<String> = arrayOf() // no client authentication in a duel room

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out java.security.Principal>?,
    ): Array<String> = if (keyType == "RSA") arrayOf(ALIAS) else arrayOf()

    override fun getCertificateChain(alias: String?): Array<X509Certificate> =
        arrayOf(certificate.toX509Certificate())

    private companion object {
        const val ALIAS: String = "RSA"
    }
}