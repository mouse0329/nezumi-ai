package com.nezumi_ai.data.inference.cluster

import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.security.auth.x500.X500Principal

class PairingTransportTest {
    private val identity by lazy { createIdentity() }

    @Test
    fun pinnedConnectionTransfersDataAndInvitationIsSingleUse() {
        listen().use { server ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val accepted = executor.submit<Int> {
                    server.accept().use { socket ->
                        val value = socket.inputStream.read()
                        socket.outputStream.write(value + 1)
                        socket.outputStream.flush()
                        value
                    }
                }
                PairingTransport.connect(server.invitation).use { client ->
                    client.outputStream.write(41)
                    client.outputStream.flush()
                    assertEquals(42, client.inputStream.read())
                }
                assertEquals(41, accepted.get(10, TimeUnit.SECONDS))
                assertThrows(IllegalStateException::class.java) { server.accept() }
                assertFalse(server.invitation.toString().contains(server.invitation.secret))
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun rejectsIncorrectInvitationSecret() {
        listen().use { server ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val accepted = executor.submit { server.accept().close() }
                val wrongSecret = server.invitation.copy(secret = "A".repeat(43))
                assertThrows(IOException::class.java) { PairingTransport.connect(wrongSecret) }
                assertThrows(ExecutionException::class.java) { accepted.get(10, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun rejectsCertificateThatDoesNotMatchTheInvitation() {
        listen().use { server ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val accepted = executor.submit { server.accept().close() }
                val wrongFingerprint = server.invitation.copy(certificateSha256 = "A".repeat(43))
                assertThrows(SSLException::class.java) { PairingTransport.connect(wrongFingerprint) }
                assertThrows(ExecutionException::class.java) { accepted.get(10, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun rejectsMalformedInvitationsBeforeConnecting() {
        listen().use { server ->
            assertThrows(IllegalArgumentException::class.java) {
                PairingTransport.connect(server.invitation.copy(secret = "invalid"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                PairingTransport.connect(server.invitation.copy(port = 0))
            }
        }
    }

    @Test
    fun locksInvitationAfterRepeatedIncorrectSecrets() {
        listen().use { server ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                repeat(5) {
                    val accepted = executor.submit { server.accept().close() }
                    assertThrows(IOException::class.java) {
                        PairingTransport.connect(server.invitation.copy(secret = "A".repeat(43)))
                    }
                    assertThrows(ExecutionException::class.java) { accepted.get(10, TimeUnit.SECONDS) }
                }
                assertThrows(IllegalStateException::class.java) { server.accept() }
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun closeInterruptsPendingHandshake() {
        val server = listen()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val accepted = executor.submit { server.accept().close() }
            Socket(server.invitation.host, server.invitation.port).use {
                server.close()
                assertThrows(ExecutionException::class.java) { accepted.get(5, TimeUnit.SECONDS) }
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    private fun listen(): PairingTransport = PairingTransport.listen(
        context = identity.first,
        certificate = identity.second,
        bindAddress = InetAddress.getByName("127.0.0.1"),
        advertisedHost = "127.0.0.1",
        validityMillis = 30_000,
    )

    private fun createIdentity(): Pair<SSLContext, X509Certificate> {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Principal("CN=Nezumi test")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.ONE,
            Date(now - 60_000),
            Date(now + 60_000),
            subject,
            pair.public,
        )
        val certificate = JcaX509CertificateConverter().getCertificate(
            builder.build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private))
        )
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry("test", pair.private, charArrayOf(), arrayOf(certificate))
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(store, charArrayOf())
        }
        val context = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        return context to certificate
    }
}
