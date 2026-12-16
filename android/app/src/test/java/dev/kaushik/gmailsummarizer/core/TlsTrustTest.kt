package dev.kaushik.gmailsummarizer.core

import dev.kaushik.gmailsummarizer.core.llm.messagesHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.*

/** Verify the real Messages client rejects untrusted peers and still verifies hostnames. */
class TlsTrustTest {
    private data class Fixture(val serverContext: SSLContext, val certificate: X509Certificate)
    private fun fixture(): Fixture {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val name = X500Name("CN=localhost")
        val now = System.currentTimeMillis()
        val cert = JcaX509CertificateConverter().getCertificate(
            JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(now - 60_000), Date(now + 3_600_000), name, pair.public)
                .addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.dNSName, "localhost")))
                .build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
        )
        val password = "synthetic-test-only".toCharArray()
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null); setKeyEntry("server", pair.private, password, arrayOf(cert))
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
        val context = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        return Fixture(context, cert)
    }
    @Test fun productionClientRejectsAnUntrustedSelfSignedCertificate() {
        val fixture = fixture()
        MockWebServer().use { server ->
            server.useHttps(fixture.serverContext.socketFactory, false)
            server.enqueue(MockResponse().setBody("must not be read"))
            server.start()
            val request = Request.Builder().url(server.url("/")).build()
            assertThrows(SSLHandshakeException::class.java) {
                messagesHttpClient().newCall(request).execute().use { error("An untrusted server must not be accepted") }
            }
        }
    }
    @Test fun productionHostnameVerifierRejectsAMismatchedCertificate() {
        val fixture = fixture()
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null); setCertificateEntry("synthetic-root", fixture.certificate)
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
        val trust = managers.trustManagers.filterIsInstance<X509TrustManager>().single()
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        // Trust this fixture only in the test. Retain the production hostname verifier.
        val client = messagesHttpClient().newBuilder().sslSocketFactory(context.socketFactory, trust).build()
        MockWebServer().use { server ->
            server.useHttps(fixture.serverContext.socketFactory, false)
            server.enqueue(MockResponse().setBody("must not be read"))
            server.start()
            val request = Request.Builder().url(server.url("/").newBuilder().host("127.0.0.1").build()).build()
            assertThrows(SSLPeerUnverifiedException::class.java) {
                client.newCall(request).execute().use { error("A mismatched hostname must not be accepted") }
            }
        }
    }
}
