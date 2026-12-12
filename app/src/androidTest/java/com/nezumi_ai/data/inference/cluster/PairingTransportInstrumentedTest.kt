package com.nezumi_ai.data.inference.cluster

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PairingTransportInstrumentedTest {
    @Test
    fun androidKeystoreIdentityEstablishesPinnedTlsConnection() {
        val identity = AndroidPairingIdentity.loadOrCreate()
        assertArrayEquals(identity.certificate.encoded, AndroidPairingIdentity.loadOrCreate().certificate.encoded)
        val server = PairingTransport.listen(
            identity.context,
            identity.certificate,
            InetAddress.getByName("127.0.0.1"),
            "127.0.0.1",
            30_000,
        )
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit<Int> {
                server.accept().use { socket ->
                    val received = socket.inputStream.read()
                    socket.outputStream.write(received + 1)
                    socket.outputStream.flush()
                    received
                }
            }
            try {
                PairingTransport.connect(server.invitation).use { client ->
                    client.outputStream.write(41)
                    client.outputStream.flush()
                    assertEquals(42, client.inputStream.read())
                }
            } catch (e: Exception) {
                try {
                    result.get(10, TimeUnit.SECONDS)
                } catch (serverError: Exception) {
                    e.addSuppressed(serverError)
                }
                throw e
            }
            assertEquals(41, result.get(10, TimeUnit.SECONDS))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }
}
