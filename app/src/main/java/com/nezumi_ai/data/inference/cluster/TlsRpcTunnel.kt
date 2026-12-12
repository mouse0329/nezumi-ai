package com.nezumi_ai.data.inference.cluster

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

/**
 * Forwards an authenticated TLS connection to one end of an app-owned socket pair.
 * The native RPC backend receives the other end; it never listens on TCP.
 */
internal class TlsRpcTunnel private constructor(
    private val tls: SSLSocket,
    private val local: ParcelFileDescriptor,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val finished = CompletableFuture<Unit>()
    val completion: CompletionStage<Unit> get() = finished

    override fun close() {
        finish(null)
    }

    private fun finish(failure: IOException?) {
        if (!closed.compareAndSet(false, true)) return
        var error = failure
        fun record(e: IOException) {
            if (error == null) error = e else error?.addSuppressed(e)
        }
        try {
            Os.shutdown(local.fileDescriptor, OsConstants.SHUT_RDWR)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ENOTCONN) record(IOException("RPC socket shutdown failed", e))
        }
        try {
            tls.close()
        } catch (e: IOException) {
            record(e)
        }
        try {
            local.close()
        } catch (e: IOException) {
            record(e)
        }
        if (error == null) finished.complete(Unit) else finished.completeExceptionally(error)
    }

    companion object {
        fun start(tls: SSLSocket, local: ParcelFileDescriptor): TlsRpcTunnel {
            val input = ParcelFileDescriptor.AutoCloseInputStream(
                ParcelFileDescriptor.dup(local.fileDescriptor)
            )
            val output = try {
                ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(local.fileDescriptor))
            } catch (e: IOException) {
                try {
                    input.close()
                } catch (closeError: IOException) {
                    e.addSuppressed(closeError)
                }
                throw e
            }
            val tunnel = TlsRpcTunnel(tls, local)
            Thread({
                try {
                    input.use { it.copyTo(tls.outputStream, 64 * 1024) }
                    tunnel.finish(IOException("Local RPC socket closed"))
                } catch (e: Exception) {
                    tunnel.finish(if (e is IOException) e else IOException("RPC tunnel failed", e))
                }
            }, "cluster-rpc-to-tls").apply { isDaemon = true; start() }
            Thread({
                try {
                    output.use { tls.inputStream.copyTo(it, 64 * 1024) }
                    tunnel.finish(IOException("Remote RPC connection closed"))
                } catch (e: Exception) {
                    tunnel.finish(if (e is IOException) e else IOException("RPC tunnel failed", e))
                }
            }, "cluster-tls-to-rpc").apply { isDaemon = true; start() }
            return tunnel
        }
    }
}
