package com.nezumi_ai.presentation.ui.fragment

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.nezumi_ai.R
import com.nezumi_ai.data.inference.ModelManager
import com.nezumi_ai.data.inference.cluster.ClusterNetworkPermission
import com.nezumi_ai.data.inference.cluster.LlamaLayerSplit
import com.nezumi_ai.data.inference.remote.RemoteGgufInferenceEngine
import com.nezumi_ai.presentation.ui.theme.NezumiComposeTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class ClusterManagementFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            NezumiComposeTheme {
                ClusterManagementScreen(
                    onBack = { runCatching { findNavController().popBackStack() } },
                )
            }
        }
    }
}

private data class ClusterNodeRow(
    val endpoint: Int,
    val transport: String,
    val address: String,
    val deviceCount: Int,
    val freeMemoryBytes: Long,
    val totalMemoryBytes: Long,
    val latencyMs: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClusterManagementScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var modelManager by remember { mutableStateOf<ModelManager?>(null) }
    var engine by remember { mutableStateOf<RemoteGgufInferenceEngine?>(null) }
    var operation by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var invitation by remember { mutableStateOf("") }
    var invitationToJoin by remember { mutableStateOf("") }
    var pairingTransport by remember { mutableStateOf("WIFI") }
    var nodesJson by remember { mutableStateOf("""{"nodes":[]}""") }
    var totalBlocks by remember { mutableStateOf("") }
    var loadedModel by remember { mutableStateOf<String?>(null) }
    var hostBlocks by remember { mutableStateOf("0") }
    val selectedEndpoints = remember { mutableStateListOf<Int>() }
    val blocksByEndpoint = remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var permissionGranted by remember { mutableStateOf(ClusterNetworkPermission.isGranted(context)) }
    val scannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { invitationToJoin = it }
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scannerLauncher.launch(qrScanOptions(context))
        } else {
            error = context.getString(R.string.cluster_camera_permission_denied)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        if (!granted) error = context.getString(R.string.cluster_permission_denied)
    }

    LaunchedEffect(Unit) {
        try {
            val manager = ModelManager.getInstance(context)
            modelManager = manager
            engine = manager.clusterGgufEngine()
            nodesJson = engine?.getClusterNodes() ?: nodesJson
            manager.getCurrentModelName()
                ?.takeIf { it.endsWith(".gguf", ignoreCase = true) }
                ?.let { path ->
                    loadedModel = path
                    totalBlocks = engine?.getTransformerBlockCount(path)?.toString().orEmpty()
                }
        } catch (e: Exception) {
            error = e.message ?: context.getString(R.string.cluster_service_unavailable)
        }
    }

    val nodes = remember(nodesJson) { parseClusterNodes(nodesJson) }
    val workerServing = remember(nodesJson) {
        runCatching { JSONObject(nodesJson).optBoolean("workerServing") }.getOrDefault(false)
    }
    val selectedNodes = nodes.filter { it.endpoint in selectedEndpoints }

    fun withOperation(label: String, block: suspend (RemoteGgufInferenceEngine) -> String) {
        val activeEngine = engine ?: run {
            error = context.getString(R.string.cluster_service_unavailable)
            return
        }
        scope.launch {
            operation = label
            error = null
            status = null
            try {
                val result = block(activeEngine)
                if (label == context.getString(R.string.cluster_refresh)) {
                    nodesJson = result
                } else {
                    status = context.getString(R.string.cluster_operation_succeeded)
                    nodesJson = activeEngine.getClusterNodes()
                }
            } catch (e: Exception) {
                error = e.message ?: context.getString(R.string.cluster_operation_failed)
            } finally {
                operation = null
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.cluster_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = {
                        withOperation(context.getString(R.string.cluster_refresh)) {
                            it.getClusterNodes()
                        }
                    }) {
                        Text(stringResource(R.string.cluster_refresh))
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.cluster_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (Build.VERSION.SDK_INT >= 37 && !permissionGranted) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(stringResource(R.string.cluster_permission_required))
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    permissionLauncher.launch(ClusterNetworkPermission.ACCESS_LOCAL_NETWORK)
                                }
                            ) { Text(stringResource(R.string.cluster_grant_permission)) }
                        }
                    }
                }
            }
            item {
                Card {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.cluster_host_section), style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = pairingTransport == "WIFI",
                                onClick = { pairingTransport = "WIFI" },
                                label = { Text(stringResource(R.string.cluster_transport_wifi)) },
                            )
                            FilterChip(
                                selected = pairingTransport == "USB",
                                onClick = { pairingTransport = "USB" },
                                label = { Text(stringResource(R.string.cluster_transport_usb)) },
                            )
                        }
                        Text(
                            stringResource(
                                if (pairingTransport == "USB") R.string.cluster_usb_tethering_hint
                                else R.string.cluster_wifi_hint
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = operation == null && permissionGranted,
                                onClick = {
                                    val activeEngine = engine
                                    if (activeEngine == null) {
                                        error = context.getString(R.string.cluster_service_unavailable)
                                    } else {
                                        scope.launch {
                                            operation = context.getString(R.string.cluster_invite_create)
                                            error = null
                                            try {
                                                invitation = activeEngine.startClusterPairing(pairingTransport)
                                            } catch (e: Exception) {
                                                error = e.message ?: context.getString(R.string.cluster_operation_failed)
                                            } finally {
                                                operation = null
                                            }
                                        }
                                    }
                                }
                            ) { Text(stringResource(R.string.cluster_invite_create)) }
                            OutlinedButton(
                                enabled = operation == null && permissionGranted,
                                onClick = {
                                    withOperation(context.getString(R.string.cluster_waiting)) {
                                        it.acceptClusterPairing()
                                    }
                                }
                            ) { Text(stringResource(R.string.cluster_waiting)) }
                        }
                        if (invitation.isNotBlank()) {
                            Text(stringResource(R.string.cluster_invitation_label))
                            InvitationQrCode(invitation)
                            SelectionContainer {
                                Text(invitation, style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(onClick = { copyToClipboard(context, invitation) }) {
                                Text(stringResource(R.string.cluster_copy_invitation))
                            }
                        }
                    }
                }
            }
            item {
                Card {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.cluster_join_section), style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = invitationToJoin,
                            onValueChange = { invitationToJoin = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.cluster_join_invitation)) },
                            minLines = 2,
                        )
                        OutlinedButton(
                            enabled = operation == null,
                            onClick = {
                                if (context.checkSelfPermission(Manifest.permission.CAMERA) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    scannerLauncher.launch(qrScanOptions(context))
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                        ) { Text(stringResource(R.string.cluster_scan_qr)) }
                        Button(
                            enabled = operation == null && permissionGranted && invitationToJoin.isNotBlank(),
                            onClick = {
                                withOperation(context.getString(R.string.cluster_join_action)) {
                                    it.joinCluster(invitationToJoin)
                                }
                            }
                        ) { Text(stringResource(R.string.cluster_join_action)) }
                    }
                }
            }
            item {
                Text(stringResource(R.string.cluster_nodes), style = MaterialTheme.typography.titleLarge)
            }
            if (workerServing) {
                item {
                    Text(
                        stringResource(R.string.cluster_worker_serving),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (nodes.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.cluster_no_nodes),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(nodes, key = { it.endpoint }) { node ->
                val selected = node.endpoint in selectedEndpoints
                Card(
                    onClick = {
                        if (selected) selectedEndpoints.remove(node.endpoint)
                        else selectedEndpoints.add(node.endpoint)
                    },
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.cluster_node_summary,
                                node.deviceCount,
                                node.endpoint,
                            ) + " · ${node.transport} · ${node.address}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(
                                R.string.cluster_memory_summary,
                                formatBytes(node.freeMemoryBytes),
                                formatBytes(node.totalMemoryBytes),
                                node.latencyMs,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (selected) {
                            OutlinedTextField(
                                value = blocksByEndpoint.value[node.endpoint] ?: "",
                                onValueChange = { value ->
                                    blocksByEndpoint.value = blocksByEndpoint.value + (node.endpoint to value)
                                },
                                label = { Text(stringResource(R.string.cluster_node_layers, node.endpoint)) },
                                singleLine = true,
                            )
                        }
                    }
                }
            }
            if (nodes.isNotEmpty()) {
                item {
                    Card {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.cluster_layer_split), style = MaterialTheme.typography.titleMedium)
                            Text(
                                loadedModel?.let { stringResource(R.string.cluster_loaded_model, it) }
                                    ?: stringResource(R.string.cluster_no_gguf_loaded),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                stringResource(R.string.cluster_layer_split_help),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = totalBlocks,
                                onValueChange = { totalBlocks = it },
                                label = { Text(stringResource(R.string.cluster_total_blocks)) },
                                singleLine = true,
                            )
                            OutlinedTextField(
                                value = hostBlocks,
                                onValueChange = { hostBlocks = it },
                                label = { Text(stringResource(R.string.cluster_host_layers)) },
                                singleLine = true,
                            )
                            Button(
                                enabled = operation == null && selectedNodes.isNotEmpty() &&
                                    modelManager != null && loadedModel != null,
                                onClick = {
                                    val parsed = runCatching {
                                        val counts = listOf(hostBlocks.toInt()) + selectedNodes.map {
                                            requireNotNull(blocksByEndpoint.value[it.endpoint]?.toIntOrNull()) {
                                                context.getString(R.string.cluster_layer_count_invalid)
                                            }
                                        }
                                        val params = LlamaLayerSplit.fromBlockCounts(
                                            totalBlocks.toInt(),
                                            counts,
                                        )
                                        params
                                    }
                                    if (parsed.isFailure) {
                                        error = parsed.exceptionOrNull()?.message
                                            ?: context.getString(R.string.cluster_layer_count_invalid)
                                    } else {
                                        val split = parsed.getOrThrow()
                                        val manager = modelManager
                                        if (manager == null) {
                                            error = context.getString(R.string.cluster_service_unavailable)
                                        } else {
                                            scope.launch {
                                                operation = context.getString(R.string.cluster_apply_layers)
                                                error = null
                                                status = null
                                                try {
                                                    manager.applyClusterPlacement(
                                                        selectedNodes.map(ClusterNodeRow::endpoint).toIntArray(),
                                                        split.tensorSplit.toFloatArray(),
                                                    ).getOrThrow()
                                                    status = context.getString(
                                                        R.string.cluster_layers_applied,
                                                        split.gpuLayers,
                                                    )
                                                    nodesJson = engine?.getClusterNodes() ?: nodesJson
                                                } catch (e: Exception) {
                                                    error = e.message
                                                        ?: context.getString(R.string.cluster_operation_failed)
                                                } finally {
                                                    operation = null
                                                }
                                            }
                                        }
                                    }
                                }
                            ) { Text(stringResource(R.string.cluster_apply_layers)) }
                            if (loadedModel != null) {
                                Text(
                                    stringResource(R.string.cluster_reload_notice),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
            error?.let { message ->
                item {
                    Text(message, color = MaterialTheme.colorScheme.error)
                }
            }
            status?.let { message ->
                item {
                    Text(message, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (operation != null) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(operation.orEmpty(), Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}

private fun parseClusterNodes(json: String): List<ClusterNodeRow> = runCatching {
    val values = JSONObject(json).getJSONArray("nodes")
    (0 until values.length()).mapNotNull { index ->
        val value = values.getJSONObject(index)
        if (!value.optBoolean("connected", false)) return@mapNotNull null
        ClusterNodeRow(
            endpoint = value.getInt("endpoint"),
            transport = value.optString("transport", "WIFI"),
            address = value.optString("address"),
            deviceCount = value.optInt("deviceCount"),
            freeMemoryBytes = value.optLong("freeMemoryBytes"),
            totalMemoryBytes = value.optLong("totalMemoryBytes"),
            latencyMs = value.optLong("latencyMs"),
        )
    }
}.getOrDefault(emptyList())

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Nezumi cluster invitation", text))
    Toast.makeText(context, R.string.cluster_copied, Toast.LENGTH_SHORT).show()
}

@Composable
private fun InvitationQrCode(invitation: String) {
    val bitmap by androidx.compose.runtime.produceState<Bitmap?>(null, invitation) {
        value = withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val matrix = QRCodeWriter().encode(invitation, BarcodeFormat.QR_CODE, 640, 640)
                Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).apply {
                    for (y in 0 until matrix.height) {
                        for (x in 0 until matrix.width) {
                            setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
                        }
                    }
                }
            }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = stringResource(R.string.cluster_invitation_qr),
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .background(ComposeColor.White)
                .padding(12.dp),
        )
    }
}

private fun qrScanOptions(context: Context): ScanOptions =
    ScanOptions().apply {
        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        setPrompt(context.getString(R.string.cluster_scan_prompt))
        setBeepEnabled(false)
        setOrientationLocked(false)
    }

private fun formatBytes(bytes: Long): String {
    val gib = bytes / (1024.0 * 1024.0 * 1024.0)
    return String.format(java.util.Locale.getDefault(), "%.1f GiB", gib)
}
