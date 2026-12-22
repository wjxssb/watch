package com.limelight.binding.crypto

import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.StringWriter
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale

/**
 * The certificate the watch pairs with a PC's game streaming is written by this app itself now. BouncyCastle, which
 * wrote it up to 1.6.18, is here to say that nothing about it has changed: an already paired watch stays paired, and a
 * new one is accepted as before.
 */
class SelfSignedTest {
    @get:Rule val dir = TemporaryFolder()

    private val bc = BouncyCastleProvider()
    private val pair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val name = "NVIDIA GameStream Client"

    private fun before(serial: BigInteger, from: Date, to: Date): X509Certificate {
        val n = X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, name).build()
        val b = X509v3CertificateBuilder(n, serial, from, to, Locale.ENGLISH, n, SubjectPublicKeyInfo.getInstance(pair.public.encoded))
        return JcaX509CertificateConverter().setProvider(bc).getCertificate(b.build(JcaContentSignerBuilder("SHA256withRSA").setProvider(bc).build(pair.private)))
    }

    private fun pemBefore(cert: X509Certificate) = StringWriter().also { w -> JcaPEMWriter(w).use { it.writeObject(cert) } }.toString().replace("\r", "")

    @Test fun byteForByteWhatBouncyCastleWrote() {
        val from = Date(1_792_000_000_000L)
        // Short and long serial numbers, one whose first bit is set (it needs a leading zero), and years on both sides of 2050.
        for (serial in listOf("1", "127", "128", "9223372036854775807", "1234567890123456789")) for (years in listOf(1, 20, 40)) {
            val to = Date(from.time + years * 365L * 86_400_000L)
            val der = SelfSigned.certificate(pair, name, BigInteger(serial), from, to)
            assertArrayEquals("serial $serial, $years years", before(BigInteger(serial), from, to).encoded, der)
            assertEquals(pemBefore(before(BigInteger(serial), from, to)), SelfSigned.pem(der))
        }
    }

    @Test fun itIsAGoodCertificate() {
        val now = Date()
        val der = SelfSigned.certificate(pair, name, BigInteger("42"), now, Date(now.time + 86_400_000L))
        val c = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        c.verify(pair.public)
        c.checkValidity()
        assertEquals("CN=$name", c.subjectX500Principal.name)
        assertEquals(c.subjectX500Principal, c.issuerX500Principal)
        assertEquals(3, c.version)
        assertEquals("SHA256withRSA", c.sigAlgName)
    }

    @Test fun aWatchPairedBeforeStaysPaired() {
        val cert = before(BigInteger("77"), Date(), Date(System.currentTimeMillis() + 86_400_000L))
        dir.root.resolve("client.crt").writeText(pemBefore(cert))
        dir.root.resolve("client.key").writeBytes(pair.private.encoded)
        val p = AndroidCryptoProvider(dir.root)
        assertArrayEquals(cert.encoded, p.clientCertificate.encoded)
        assertArrayEquals(cert.signature, p.clientCertificate.signature)
        assertArrayEquals(pair.private.encoded, p.clientPrivateKey.encoded)
        assertEquals(pemBefore(cert), String(p.pemEncodedClientCertificate))
    }

    @Test fun aNewWatchMakesItsOwnAndKeepsIt() {
        val p = AndroidCryptoProvider(dir.root)
        val made = p.clientCertificate
        made.verify(made.publicKey)
        assertTrue(made.notAfter.time - made.notBefore.time > 19L * 365 * 86_400_000)
        // Started again: the same one, and BouncyCastle (the version before) reads it as well.
        val again = AndroidCryptoProvider(dir.root)
        assertArrayEquals(made.encoded, again.clientCertificate.encoded)
        assertArrayEquals(p.clientPrivateKey.encoded, again.clientPrivateKey.encoded)
        val old = CertificateFactory.getInstance("X.509", bc).generateCertificate(ByteArrayInputStream(again.pemEncodedClientCertificate))
        assertArrayEquals(made.encoded, old.encoded)
        assertEquals(pemBefore(made), String(again.pemEncodedClientCertificate))
    }
}
