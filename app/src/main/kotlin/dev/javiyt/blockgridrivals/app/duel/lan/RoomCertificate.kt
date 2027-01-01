package dev.javiyt.blockgridrivals.app.duel.lan

import java.io.ByteArrayOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The per-room identity of docs/DUELS.md «Connections and permissions»:
 * every room generates one self-signed X.509 certificate; the two
 * phones exchange the full certificates, verify their SHA-256
 * fingerprints in person and fix them for the room before any game
 * data flows («One option is to verify in person the full
 * fingerprints of both certificates before sending game data and fix
 * them for the room»). The certificate then backs the TLS upgrade of
 * [RoomPairing]: the channel is never plain text and the global
 * validation is never disabled — the peer certificate is validated
 * against the pinned fingerprint.
 *
 * Why a hand-rolled DER encoder: the task plan's first option was the
 * BouncyCastle provider «already included in Android», but the SDK
 * review disproved it — `android.jar` exposes **no**
 * `org.bouncycastle` classes (verified against platforms/android-34),
 * so the certificate-building API is not compilable from `:app`
 * without adding a library. Adding BouncyCastle is allowed by the
 * plan but unnecessary: the certificate is a minimal self-signed leaf
 * (no extensions needed — TLS pinning is by fingerprint, not by
 * chain or hostname), the signature is the platform
 * `SHA256withRSA`, and the encoding is the plain DER of the RFC 5280
 * grammar, ~150 lines of pure JDK code that runs identically on the
 * JVM tests and on Android. No dependency is added (AGENTS.md: no
 * external services, SDKs or telemetry; DUELS: TLS through maintained
 * libraries — the TLS itself is the platform JSSE/Conscrypt).
 */
class RoomCertificate(
    /** The key pair whose public half is carried by [der]. */
    val keyPair: KeyPair,
    /** The DER encoding of the self-signed X.509 certificate. */
    val der: ByteArray,
) {

    /**
     * The SHA-256 fingerprint of [der], 64 lowercase hex characters —
     * the same rendering convention as the challenge fingerprint of
     * docs/DUELS.md «Canonical challenge bytes». This is the value
     * the two phones compare in person.
     */
    val fingerprint: String = certificateFingerprint(der)

    /** The parsed certificate (public view; tests verify the signature). */
    fun toX509Certificate(): X509Certificate =
        CERTIFICATE_FACTORY.generateCertificate(java.io.ByteArrayInputStream(der)) as X509Certificate

    companion object {

        private val CERTIFICATE_FACTORY = java.security.cert.CertificateFactory.getInstance("X.509")

        /** The SHA-256 fingerprint of certificate DER bytes. */
        fun certificateFingerprint(der: ByteArray): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(der)
            return digest.joinToString("") { "%02x".format(it) }
        }

        /**
         * Generates a fresh self-signed certificate for one room:
         * RSA-2048, `SHA256withRSA`, subject = issuer, validity from
         * one hour ago (clock skew) to five years ahead. The subject
         * carries an ephemeral common name — never a personal name,
         * token or permanent address (DUELS: «Do not publish personal
         * names, tokens, permanent addresses or solutions in
         * announcements or logs»).
         */
        fun generate(random: SecureRandom = SecureRandom()): RoomCertificate {
            val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, random) }
                .generateKeyPair()
            val serial = (random.nextLong() and Long.MAX_VALUE).let { if (it == 0L) 1L else it }
            val now = System.currentTimeMillis()
            val notBefore = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(now - 3_600_000L))
            val notAfter = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(now + 5L * 365 * 24 * 3_600_000L))
            val commonName = "duel-" + java.lang.Long.toHexString(random.nextLong()).takeLast(8)

            val tbs = derSequence(
                derExplicitTag0(derInteger(2)) +
                    derInteger(serial) +
                    derAlgorithmIdentifier() +
                    derName(commonName) +
                    derSequence(
                        derUtcTime(notBefore) + derUtcTime(notAfter),
                    ) +
                    derName(commonName) +
                    keyPair.public.encoded, // SubjectPublicKeyInfo DER, as returned by the JDK
            )
            val signature = Signature.getInstance("SHA256withRSA").apply {
                initSign(keyPair.private)
                update(tbs)
            }.sign()
            val der = derSequence(
                tbs + derAlgorithmIdentifier() + derBitString(signature),
            )
            return RoomCertificate(keyPair, der)
        }

        // ----------------------------------------------------------------
        // Minimal DER writer (RFC 5280 grammar, unsigned-integer safe).
        // ----------------------------------------------------------------

        private fun derSequence(content: ByteArray): ByteArray = derEncode(0x30, content)

        private fun derSet(content: ByteArray): ByteArray = derEncode(0x31, content)

        private fun derExplicitTag0(content: ByteArray): ByteArray = derEncode(0xA0, content)

        private fun derInteger(value: Long): ByteArray {
            // Positive serial: big-endian magnitude, prepend 0x00 only
            // when the high bit would make the value read as negative.
            if (value == 0L) return derEncode(0x02, byteArrayOf(0))
            val magnitude = ByteArray(8)
            var filled = 8
            var v = value
            while (v != 0L) {
                magnitude[--filled] = (v and 0xFF).toByte()
                v = v shr 8
            }
            var content = magnitude.copyOfRange(filled, 8)
            if (content.first().toInt() and 0x80 != 0) {
                content = byteArrayOf(0) + content
            }
            return derEncode(0x02, content)
        }

        /** `algorithmIdentifier` for `sha256WithRSAEncryption` (OID + NULL). */
        private fun derAlgorithmIdentifier(): ByteArray = derSequence(
            derOid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)) +
                derEncode(0x05, ByteArray(0)),
        )

        /** A one-RDN distinguished name with a PrintableString commonName. */
        private fun derName(commonName: String): ByteArray = derSequence(
            derSet(
                derSequence(
                    // OID 2.5.4.3 (commonName) + the value.
                    derOid(byteArrayOf(0x55, 0x04, 0x03)) + derEncode(0x13, commonName.toByteArray(Charsets.US_ASCII)),
                ),
            ),
        )

        private fun derOid(content: ByteArray): ByteArray = derEncode(0x06, content)

        private fun derBitString(content: ByteArray): ByteArray =
            derEncode(0x03, byteArrayOf(0) + content) // one unused-bits byte prefix

        private fun derUtcTime(text: String): ByteArray =
            derEncode(0x17, text.toByteArray(Charsets.US_ASCII))

        /** TLV: tag, definite length (short or long form) and content. */
        private fun derEncode(tag: Int, content: ByteArray): ByteArray {
            val length = content.size
            val out = ByteArrayOutputStream()
            out.write(tag)
            when {
                length < 0x80 -> out.write(length)
                length <= 0xFF -> {
                    out.write(0x81)
                    out.write(length)
                }
                else -> {
                    out.write(0x82)
                    out.write(length shr 8)
                    out.write(length and 0xFF)
                }
            }
            out.write(content)
            return out.toByteArray()
        }
    }
}