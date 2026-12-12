package com.nezumi_ai.data.inference.cluster

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

internal data class PairingInvitation(
    val host: String,
    val port: Int,
    val certificateSha256: String,
    val secret: String,
) {
    override fun toString(): String =
        "PairingInvitation(host=$host, port=$port, certificateSha256=$certificateSha256, secret=[redacted])"
}

/**
 * A single-use QR invitation. The returned TLS connection is owned by the caller.
 * Numeric-code pairing requires a separate password-authenticated protocol.
 */
internal class PairingTransport private constructor(
    private val listener: SSLServerSocket,
    private val secret: ByteArray,
    private val deadlineNanos: Long,
    val invitation: PairingInvitation,
) : Closeable {
    private val stateLock = Any()
    private var consumed = false
    private var failures = 0
    private var closed = false
    private var pendingSocket: SSLSocket? = null

    @Synchronized
    @Throws(IOException::class)
    fun accept(): SSLSocket {
        synchronized(stateLock) {
            check(!closed) { "Invitation closed" }
            check(!consumed) { "Invitation already used" }
            check(failures < MAX_ATTEMPTS) { "Invitation locked" }
            check(System.nanoTime() - deadlineNanos < 0) { "Invitation expired" }
        }

        val remainingMillis = ((deadlineNanos - System.nanoTime()) / 1_000_000L)
            .coerceIn(1, Int.MAX_VALUE.toLong())
        listener.soTimeout = remainingMillis.toInt()
        val socket = listener.accept() as SSLSocket
        try {
            synchronized(stateLock) {
                check(!closed) { "Invitation closed" }
                pendingSocket = socket
            }
            socket.useClientMode = false
            socket.soTimeout = HANDSHAKE_TIMEOUT_MILLIS
            socket.startHandshake()
            val offered = ByteArray(SECRET_LENGTH)
            val accepted = try {
                DataInputStream(socket.inputStream).readFully(offered)
                synchronized(stateLock) {
                    val valid = !closed && System.nanoTime() - deadlineNanos < 0 &&
                        MessageDigest.isEqual(secret, offered)
                    if (valid) consumed = true else failures++
                    valid
                }
            } finally {
                offered.fill(0)
            }
            socket.outputStream.write(if (accepted) 1 else 0)
            socket.outputStream.flush()
            if (!accepted) throw IOException("Pairing invitation rejected")
            socket.soTimeout = 0
            synchronized(stateLock) {
                check(!closed) { "Invitation closed" }
                pendingSocket = null
            }
            return socket
        } catch (e: Exception) {
            synchronized(stateLock) { pendingSocket = null }
            try {
                socket.close()
            } catch (closeError: IOException) {
                e.addSuppressed(closeError)
            }
            throw e
        }
    }

    override fun close() {
        val pending = synchronized(stateLock) {
            closed = true
            secret.fill(0)
            pendingSocket.also { pendingSocket = null }
        }
        try {
            listener.close()
        } finally {
            pending?.close()
        }
    }

    companion object {
        private const val SECRET_LENGTH = 32
        private const val MAX_ATTEMPTS = 5
        private const val HANDSHAKE_TIMEOUT_MILLIS = 10_000
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private val base64 = Base64.getUrlEncoder().withoutPadding()
        private val decoder = Base64.getUrlDecoder()

        fun listen(
            context: SSLContext,
            certificate: X509Certificate,
            bindAddress: InetAddress,
            advertisedHost: String,
            validityMillis: Long,
            random: SecureRandom = SecureRandom(),
        ): PairingTransport {
            require(advertisedHost.isNotBlank()) { "An advertised host is required" }
            require(validityMillis in 1..300_000) { "Invalid invitation lifetime" }
            val secret = ByteArray(SECRET_LENGTH).also(random::nextBytes)
            val listener = context.serverSocketFactory.createServerSocket() as SSLServerSocket
            try {
                listener.enabledProtocols = listener.supportedProtocols.filter {
                    it == "TLSv1.3" || it == "TLSv1.2"
                }.toTypedArray()
                listener.bind(InetSocketAddress(bindAddress, 0), 1)
                val invitation = PairingInvitation(
                    advertisedHost,
                    listener.localPort,
                    base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(certificate.encoded)),
                    base64.encodeToString(secret),
                )
                return PairingTransport(
                    listener,
                    secret,
                    System.nanoTime() + validityMillis * 1_000_000L,
                    invitation,
                )
            } catch (e: Exception) {
                secret.fill(0)
                try {
                    listener.close()
                } catch (closeError: IOException) {
                    e.addSuppressed(closeError)
                }
                throw e
            }
        }

        @Throws(IOException::class)
        fun connect(invitation: PairingInvitation): SSLSocket {
            require(invitation.host.isNotBlank() && invitation.port in 1..65535) {
                "Invalid pairing endpoint"
            }
            val fingerprint = decodeFixed(invitation.certificateSha256)
            val secret = decodeFixed(invitation.secret)
            val trustManager = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                    throw java.security.cert.CertificateException("Client certificates are not accepted")
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                    if (chain.isEmpty()) throw java.security.cert.CertificateException("Missing server certificate")
                    chain[0].checkValidity()
                    val actual = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                    if (!MessageDigest.isEqual(fingerprint, actual)) {
                        throw java.security.cert.CertificateException("Server certificate does not match invitation")
                    }
                }
            }
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            val socket = context.socketFactory.createSocket() as SSLSocket
            try {
                socket.useClientMode = true
                socket.enabledProtocols = socket.supportedProtocols.filter {
                    it == "TLSv1.3" || it == "TLSv1.2"
                }.toTypedArray()
                socket.connect(InetSocketAddress(invitation.host, invitation.port), CONNECT_TIMEOUT_MILLIS)
                socket.soTimeout = HANDSHAKE_TIMEOUT_MILLIS
                socket.startHandshake()
                socket.outputStream.write(secret)
                socket.outputStream.flush()
                if (socket.inputStream.read() != 1) throw IOException("Pairing invitation rejected")
                socket.soTimeout = 0
                return socket
            } catch (e: Exception) {
                try {
                    socket.close()
                } catch (closeError: IOException) {
                    e.addSuppressed(closeError)
                }
                throw e
            } finally {
                secret.fill(0)
            }
        }

        private fun decodeFixed(value: String): ByteArray {
            require(value.length == 43) { "Invalid pairing invitation" }
            val bytes = try {
                decoder.decode(value)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid pairing invitation", e)
            }
            require(bytes.size == SECRET_LENGTH) { "Invalid pairing invitation" }
            return bytes
        }
    }
}
