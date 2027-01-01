package dev.javiyt.blockgridrivals.app.duel.lan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SignatureException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.SecureRandom

/**
 * The per-room certificate of docs/DUELS.md (issue #33): a self-signed
 * X.509 whose SHA-256 fingerprint is what the two seats confirm
 * in-person. The DER must be parseable by the platform's
 * CertificateFactory (the TLS stack consumes it), the self-signature
 * must verify against the public key and any tampering must break
 * verification — the certificate is the trust anchor of the room.
 */
class RoomCertificateTest {

    @Test
    fun derIsParseableAndSelfSigned() {
        val certificate = RoomCertificate.generate(SecureRandom())
        val parsed = parse(certificate)
        assertEquals(
            "The certificate must be self-signed",
            parsed.subjectX500Principal,
            parsed.issuerX500Principal,
        )
        assertEquals("RSA", parsed.publicKey.algorithm)
        assertTrue(parsed.sigAlgName.startsWith("SHA256withRSA"))
    }

    @Test
    fun validityWindowIsOpen() {
        val parsed = parse(RoomCertificate.generate(SecureRandom()))
        // One hour of clock skew behind, five years ahead: the room
        // certificate is never born expired nor born not-yet-valid
        // (checkValidity throws CertificateExpiredException /
        // CertificateNotYetValidException otherwise).
        parsed.checkValidity()
    }

    @Test
    fun platformVerificationAcceptsTheSelfSignature() {
        val certificate = RoomCertificate.generate(SecureRandom())
        val parsed = parse(certificate)
        // Throws SignatureException when the DER or the signature is broken:
        // this is exactly what the TLS stack does before pinning.
        parsed.verify(certificate.keyPair.public)
    }

    @Test
    fun tamperedSignatureIsRejected() {
        val certificate = RoomCertificate.generate(SecureRandom())
        val tampered = certificate.der.copyOf().apply {
            // Flip a bit inside the trailing signature value: the ASN.1
            // structure stays parseable but the signature no longer verifies.
            val last = size - 1
            this[last] = (this[last].toInt() xor 0x01).toByte()
        }
        val parsed = parse(RoomCertificate(certificate.keyPair, tampered))
        try {
            parsed.verify(certificate.keyPair.public)
            throw AssertionError("A tampered signature must not verify")
        } catch (_: SignatureException) {
            // Expected: the pinning trust manager would reject this peer.
        }
    }

    @Test
    fun fingerprintIsSha256HexOfTheDer() {
        val certificate = RoomCertificate.generate(SecureRandom())
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest(certificate.der)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, certificate.fingerprint)
        assertEquals(64, certificate.fingerprint.length)
        assertTrue(certificate.fingerprint.all { it in "0123456789abcdef" })
    }

    @Test
    fun everyRoomHasItsOwnCertificate() {
        val a = RoomCertificate.generate(SecureRandom())
        val b = RoomCertificate.generate(SecureRandom())
        assertNotEquals(a.fingerprint, b.fingerprint)
        assertEquals(64, a.fingerprint.length)
    }

    @Test
    fun certificateCarriesTheKeyPair() {
        val certificate = RoomCertificate.generate(SecureRandom())
        assertArrayEquals(
            certificate.keyPair.public.encoded,
            parse(certificate).publicKey.encoded,
        )
    }

    @Test
    fun commonNameIsEphemeralNotPersonal() {
        // DUELS: announcements never publish personal names. The CN is
        // an ephemeral duel-<hex> name; the parse must not expose one.
        val parsed = parse(RoomCertificate.generate(SecureRandom()))
        val dn = parsed.subjectX500Principal.name
        assertTrue("Subject DN must not be empty", dn.isNotEmpty())
        assertFalse("Subject DN must not carry a personal name", dn.contains("Javi"))
    }

    private fun parse(certificate: RoomCertificate): X509Certificate =
        try {
            java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(certificate.der.inputStream()) as X509Certificate
        } catch (e: CertificateException) {
            throw AssertionError("The DER must be parseable", e)
        }
}