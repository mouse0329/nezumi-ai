package com.nezumi_ai.data.inference.cluster

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import com.nezumi_ai.data.inference.LlamaBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/**
 * Runs on :gguf. RPC is carried over pinned TLS and an app-owned local socketpair;
 * the upstream unauthenticated TCP listener is deliberately unavailable in this build.
 */
internal class ClusterRpcWorkerManager(private val context: Context) : Closeable {
    private data class HostNode(
        val endpoint: Int,
        val tunnel: TlsRpcTunnel,
        val transport: String,
        val address: String,
        val deviceCount: Int,
        val freeBytes: Long,
        val totalBytes: Long,
        val latencyMs: Long,
    )

    private data class WorkerNode(
        val tunnel: TlsRpcTunnel,
        val nativeSocket: ParcelFileDescriptor,
        val server: Future<Boolean>,
    )

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "cluster-rpc-worker").apply { isDaemon = true }
    }
    private val hostNodes = ConcurrentHashMap<Int, HostNode>()
    private var pairing: PairingTransport? = null
    private var pairingTransport = TRANSPORT_WIFI
    @Volatile
    private var workerNode: WorkerNode? = null

    @Synchronized
    fun startPairing(transport: String): String {
        check(ClusterNetworkPermission.isGranted(context)) {
            "Allow local network access in Android settings before pairing"
        }
        check(LlamaBridge.ensureLoaded()) { "GGUF native engine is unavailable" }
        val normalizedTransport = transport.uppercase()
        require(normalizedTransport == TRANSPORT_WIFI || normalizedTransport == TRANSPORT_USB) {
            "Unsupported cluster transport"
        }
        pairing?.close()
        val localAddress = findLanAddress(normalizedTransport)
            ?: throw IllegalStateException(
                if (normalizedTransport == TRANSPORT_USB) {
                    "Enable USB tethering on both devices before pairing"
                } else {
                    "Connect this device to a Wi-Fi network before pairing"
                }
            )
        val identity = AndroidPairingIdentity.loadOrCreate()
        val transport = PairingTransport.listen(
            context = identity.context,
            certificate = identity.certificate,
            bindAddress = InetAddress.getByName("0.0.0.0"),
            advertisedHost = localAddress.hostAddress
                ?: throw IllegalStateException("Unable to determine this device's Wi-Fi address"),
            validityMillis = INVITATION_VALIDITY_MS,
        )
        pairing = transport
        pairingTransport = normalizedTransport
        val invitation = transport.invitation
        return JSONObject()
            .put("host", invitation.host)
            .put("port", invitation.port)
            .put("transport", normalizedTransport)
            .put("certificateSha256", invitation.certificateSha256)
            .put("secret", invitation.secret)
            .put("expiresInMs", INVITATION_VALIDITY_MS)
            .toString()
    }

    suspend fun acceptPairing(): String {
        val (transport, selectedTransport) = synchronized(this) {
            Pair(
                pairing ?: throw IllegalStateException("Create a new pairing invitation first"),
                pairingTransport,
            )
        }
        val tls = withContext(Dispatchers.IO) { transport.accept() }
        synchronized(this) {
            if (pairing === transport) pairing = null
            transport.close()
        }
        try {
            return addHostNode(tls, selectedTransport)
        } catch (e: Exception) {
            try {
                tls.close()
            } catch (closeError: Exception) {
                e.addSuppressed(closeError)
            }
            throw e
        }
    }

    suspend fun join(invitationJson: String): String {
        check(workerNode == null) { "This device is already serving a cluster" }
        check(ClusterNetworkPermission.isGranted(context)) {
            "Allow local network access in Android settings before joining a cluster"
        }
        check(LlamaBridge.ensureLoaded()) { "GGUF native engine is unavailable" }
        val invitation = parseInvitation(invitationJson)
        val tls = withContext(Dispatchers.IO) { PairingTransport.connect(invitation) }
        val sockets = try {
            ParcelFileDescriptor.createSocketPair()
        } catch (e: Exception) {
            try {
                tls.close()
            } catch (closeError: Exception) {
                e.addSuppressed(closeError)
            }
            throw e
        }
        var tunnel: TlsRpcTunnel? = null
        try {
            val activeTunnel = TlsRpcTunnel.start(tls, sockets[0])
            tunnel = activeTunnel
            val serving = executor.submit<Boolean> {
                try {
                    LlamaBridge.nativeRpcServeFd(sockets[1].fd, THREADS_PER_WORKER)
                } finally {
                    runCatching { sockets[1].close() }
                }
            }
            workerNode = WorkerNode(activeTunnel, sockets[1], serving)
            serving.whenCompleteFailure { failure ->
                if (workerNode?.server === serving) {
                    Log.w(TAG, "Cluster worker RPC connection ended", failure)
                    workerNode = null
                runCatching { activeTunnel.close() }
                }
            }
            return JSONObject()
                .put("state", "serving")
                .put("workerThreads", THREADS_PER_WORKER)
                .toString()
        } catch (e: Exception) {
            tunnel?.let { activeTunnel ->
                try {
                    activeTunnel.close()
                } catch (closeError: Exception) {
                    e.addSuppressed(closeError)
                }
            } ?: runCatching { tls.close() }
            sockets.forEach { descriptor -> runCatching { descriptor.close() } }
            throw e
        }
    }

    fun getNodesJson(): String {
        val nodes = JSONArray()
        hostNodes.values.sortedBy { it.endpoint }.forEach { node ->
            nodes.put(
                JSONObject()
                    .put("endpoint", node.endpoint)
                    .put("transport", node.transport)
                    .put("address", node.address)
                    .put("deviceCount", node.deviceCount)
                    .put("freeMemoryBytes", node.freeBytes)
                    .put("totalMemoryBytes", node.totalBytes)
                    .put("latencyMs", node.latencyMs)
                    .put("connected", !node.tunnel.completion.toCompletableFuture().isDone)
            )
        }
        return JSONObject()
            .put("nodes", nodes)
            .put("workerServing", workerNode != null)
            .toString()
    }

    @Synchronized
    override fun close() {
        pairing?.close()
        pairing = null
        hostNodes.values.forEach { node ->
            runCatching { node.tunnel.close() }
        }
        hostNodes.clear()
        workerNode?.let { node ->
            runCatching { node.tunnel.close() }
            runCatching { node.nativeSocket.close() }
            node.server.cancel(true)
        }
        workerNode = null
        executor.shutdownNow()
    }

    fun setPlacement(endpoints: IntArray, splitWeights: FloatArray): String {
        require(endpoints.isNotEmpty()) { "Select at least one connected worker" }
        require(endpoints.distinct().size == endpoints.size) { "Duplicate worker endpoint" }
        require(endpoints.all(hostNodes::containsKey)) { "A selected worker is not connected" }
        require(splitWeights.size == endpoints.size + 1) {
            "Expected one split weight per worker and one for the host"
        }
        require(splitWeights.all { it.isFinite() && it >= 0f } && splitWeights.sum() > 0f) {
            "Split weights must be finite, non-negative, and not all zero"
        }
        check(LlamaBridge.nativeSetClusterPlacement(endpoints, splitWeights)) {
            "Native cluster placement was rejected"
        }
        return JSONObject()
            .put("state", "configured")
            .put("endpoints", JSONArray(endpoints.toList()))
            .put("splitWeights", JSONArray(splitWeights.toList()))
            .toString()
    }

    private suspend fun addHostNode(tls: SSLSocket, transport: String): String {
        val endpoint = nextEndpoint()
        val sockets = ParcelFileDescriptor.createSocketPair()
        var tunnel: TlsRpcTunnel? = null
        try {
            tunnel = TlsRpcTunnel.start(tls, sockets[0])
            check(LlamaBridge.nativeRpcRegisterFd(endpoint, sockets[1].fd)) {
                "Unable to register authenticated RPC connection"
            }
            sockets[1].close()
            val startedAt = System.nanoTime()
            val deviceCount = withContext(Dispatchers.IO) {
                LlamaBridge.nativeRpcAddServer(endpoint)
            }
            check(deviceCount > 0) { "Remote worker did not expose a compute device" }
            val memory = LlamaBridge.nativeRpcDeviceMemory(endpoint)
                ?: throw IllegalStateException("Unable to read remote worker memory")
            check(memory.size >= 2 && memory[0] >= 0 && memory[1] > 0) {
                "Remote worker did not report usable memory"
            }
            val node = HostNode(
                endpoint = endpoint,
                tunnel = tunnel,
                transport = transport,
                address = tls.inetAddress.hostAddress.orEmpty(),
                deviceCount = deviceCount,
                freeBytes = memory[0],
                totalBytes = memory[1],
                latencyMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(1),
            )
            hostNodes[endpoint] = node
            return JSONObject()
                .put("state", "connected")
                .put("endpoint", endpoint)
                .put("transport", transport)
                .put("address", node.address)
                .put("deviceCount", deviceCount)
                .put("freeMemoryBytes", memory[0])
                .put("totalMemoryBytes", memory[1])
                .put("latencyMs", node.latencyMs)
                .toString()
        } catch (e: Exception) {
            LlamaBridge.nativeRpcCancelFd(endpoint)
            tunnel?.close()
            sockets.forEach { descriptor -> runCatching { descriptor.close() } }
            throw e
        }
    }

    private fun parseInvitation(json: String): PairingInvitation {
        val value = JSONObject(json)
        val host = value.getString("host")
        val port = value.getInt("port")
        val certificateSha256 = value.getString("certificateSha256")
        val secret = value.getString("secret")
        return PairingInvitation(host, port, certificateSha256, secret)
    }

    private fun findLanAddress(transport: String): Inet4Address? =
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.asSequence()
            ?.filter {
                if (!it.isUp || it.isLoopback || it.isVirtual) {
                    false
                } else if (transport == TRANSPORT_USB) {
                    it.name.startsWith("rndis", ignoreCase = true) ||
                        it.name.startsWith("usb", ignoreCase = true)
                } else {
                    it.name.startsWith("wlan", ignoreCase = true) ||
                        it.name.startsWith("wifi", ignoreCase = true)
                }
            }
            ?.flatMap { it.inetAddresses.toList().asSequence() }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { it.isSiteLocalAddress && !it.isLoopbackAddress }

    private fun nextEndpoint(): Int {
        val endpoint = nextPort.getAndIncrement()
        check(endpoint <= MAX_ENDPOINT) { "Too many cluster worker connections in this process" }
        return endpoint
    }

    private fun Future<Boolean>.whenCompleteFailure(onFailure: (Throwable) -> Unit) {
        executor.execute {
            try {
                if (!get()) onFailure(IllegalStateException("Native RPC worker stopped"))
            } catch (e: Exception) {
                onFailure(e)
            }
        }
    }

    companion object {
        private const val TAG = "ClusterRpcWorker"
        private const val INVITATION_VALIDITY_MS = 120_000L
        private const val THREADS_PER_WORKER = 4
        private const val TRANSPORT_WIFI = "WIFI"
        private const val TRANSPORT_USB = "USB"
        private const val MAX_ENDPOINT = 65_535
        private val nextPort = AtomicInteger(32_000)
    }
}
