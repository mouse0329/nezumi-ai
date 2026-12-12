package com.nezumi_ai.data.inference.cluster

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezumi_ai.data.inference.LlamaBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NativeRpcTransportInstrumentedTest {
    @Test
    fun nativeRpcUsesOnlyLocalSocketPairs() {
        System.loadLibrary("llama_bridge")
        val pair = ParcelFileDescriptor.createSocketPair()
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
                Socket("127.0.0.1", listener.localPort).use { client ->
                    listener.accept().use {
                        ParcelFileDescriptor.fromSocket(client).use { tcp ->
                            assertFalse(LlamaBridge.nativeRpcRegisterFd(30001, tcp.fd))
                        }
                    }

                }
            }
            val worker = executor.submit<Boolean> { LlamaBridge.nativeRpcServeFd(pair[0].fd, 2) }
            assertTrue(LlamaBridge.nativeRpcRegisterFd(30001, pair[1].fd))
            assertEquals(1, LlamaBridge.nativeRpcAddServer(30001))
            Os.shutdown(pair[1].fileDescriptor, OsConstants.SHUT_RDWR)
            assertTrue(worker.get(10, TimeUnit.SECONDS))
        } finally {
            LlamaBridge.nativeRpcCancelFd(30001)
            pair.forEach { it.close() }
            executor.shutdownNow()
        }
    }

    @Test
    fun nativeRpcHandshakeTraversesAuthenticatedTls() {
        System.loadLibrary("llama_bridge")
        val identity = AndroidPairingIdentity.loadOrCreate()
        val server = PairingTransport.listen(
            identity.context,
            identity.certificate,
            InetAddress.getByName("127.0.0.1"),
            "127.0.0.1",
            30_000,
        )
        val executor = Executors.newCachedThreadPool()
        val hostPair = ParcelFileDescriptor.createSocketPair()
        val workerPair = ParcelFileDescriptor.createSocketPair()
        var hostTunnel: TlsRpcTunnel? = null
        var workerTunnel: TlsRpcTunnel? = null
        try {
            val accepted = executor.submit<javax.net.ssl.SSLSocket> { server.accept() }
            val client = PairingTransport.connect(server.invitation)
            hostTunnel = TlsRpcTunnel.start(client, hostPair[0])
            workerTunnel = TlsRpcTunnel.start(accepted.get(10, TimeUnit.SECONDS), workerPair[0])
            val worker = executor.submit<Boolean> { LlamaBridge.nativeRpcServeFd(workerPair[1].fd, 2) }
            assertTrue(LlamaBridge.nativeRpcRegisterFd(30002, hostPair[1].fd))
            assertEquals(1, LlamaBridge.nativeRpcAddServer(30002))
            hostTunnel.close()
            assertTrue(worker.get(10, TimeUnit.SECONDS))
        } finally {
            LlamaBridge.nativeRpcCancelFd(30002)
            hostTunnel?.close()
            workerTunnel?.close()
            hostPair.forEach { it.close() }
            workerPair.forEach { it.close() }
            server.close()
            executor.shutdownNow()
        }
    }
}
