package com.nezumi_ai.presentation.ui.fragment

import com.nezumi_ai.data.inference.cloud.*  // *ForContext 拡張関数 (shared/androidMain) の解決用

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CardDefaults
import com.nezumi_ai.presentation.ui.composable.SvgSpinner
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Attachment
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.FlowPreview
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.LocalContentColor
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.nezumi_ai.MyApplication
import com.nezumi_ai.data.repository.PresetRepository
import com.nezumi_ai.R
import com.nezumi_ai.data.database.NezumiAiDatabase
import com.nezumi_ai.data.inference.HfAuthManager
import com.nezumi_ai.data.inference.HfOAuthManager
import com.nezumi_ai.data.inference.MemoryObserver
import com.nezumi_ai.data.memory.MemoryTextEmbedder
import com.nezumi_ai.data.inference.ModelDownloadWorker
import com.nezumi_ai.data.inference.TtsModelDownloadWorker
import com.nezumi_ai.data.inference.ModelFileManager
import com.nezumi_ai.data.inference.ModelManager
import com.nezumi_ai.data.inference.ProjectConfig
import com.nezumi_ai.data.inference.RecommendedModelCatalog
import com.nezumi_ai.data.repository.SettingsRepository
import com.nezumi_ai.presentation.ui.helper.SettingsHelper
import com.nezumi_ai.utils.PreferencesHelper
import com.nezumi_ai.presentation.ui.composable.MarkdownLatexText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalUriHandler
import com.nezumi_ai.data.inference.PromptTemplateStore
import com.nezumi_ai.utils.GgufMetadataReader
import com.nezumi_ai.data.inference.MemoryEstimator
import com.nezumi_ai.data.inference.LitertlmMemoryEstimator
import com.nezumi_ai.utils.ImportedModelCapabilities
import com.nezumi_ai.utils.ImportedModelCapabilityStore
import com.nezumi_ai.voicevox.VoicevoxManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthorizationException
import androidx.compose.material3.ExperimentalMaterial3Api
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import org.json.JSONObject
import com.nezumi_ai.sd.SdModelLayout
import com.nezumi_ai.data.inference.cloud.CloudApiKeyStore
import com.nezumi_ai.data.inference.cloud.CloudModelId
import com.nezumi_ai.data.inference.cloud.CloudUserModelRegistry
import com.nezumi_ai.data.inference.cloud.LocalModelListFetcher
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.nezumi_ai.presentation.ui.theme.createNotoSansJpFontFamily
import com.nezumi_ai.presentation.ui.theme.nezumiSwitchColors
import com.nezumi_ai.presentation.ui.theme.createNotoSansJpTypography
import com.nezumi_ai.speech.InstalledTtsModel
import com.nezumi_ai.speech.TtsBackend
import com.nezumi_ai.speech.TtsModelCatalog
import com.nezumi_ai.speech.TtsModelFamily
import com.nezumi_ai.speech.TtsModelStore
import com.nezumi_ai.speech.TtsPreferences

enum class ModelType {
    LLM, IMAGE_GENERATION, TEXT_TO_SPEECH, DOWNLOAD_QUEUE
}

@OptIn(ExperimentalMaterial3Api::class)
open class ModelSettingsFragment : Fragment() {
    private lateinit var settingsRepository: SettingsRepository
    private var authService: AuthorizationService? = null
    internal var preloadMemoryWarningThresholdPercent by mutableStateOf(MemoryObserver.DEFAULT_PRELOAD_MEMORY_WARNING_THRESHOLD_PERCENT)
    private var pendingDownloadPermissionModel: ModelFileManager.LocalModel? = null

    internal var hfLinked by mutableStateOf(false)
    internal var hfSearchQuery by mutableStateOf("")
    internal var hfSearchLoading by mutableStateOf(false)
    internal var hfSearchError by mutableStateOf<String?>(null)
    // Bug fix: 検索前から「検索結果がありません」と出ていた。
    //   未検索 / 検索中 / 0件ヒットを区別するためのフラグ。
    internal var hfHasSearched by mutableStateOf(false)
    internal var hfSearchResults by mutableStateOf<List<ModelFileManager.HfModelSearchResult>>(emptyList())
    internal var hfSearchNextPageUrl by mutableStateOf<String?>(null)
    internal var hfSearchLoadingMore by mutableStateOf(false)
    internal var hfSearchResultsDialogVisible by mutableStateOf(false)
    internal var hfFilePickerModel by mutableStateOf<ModelFileManager.HfModelSearchResult?>(null)
    internal var hfFilePickerLoading by mutableStateOf(false)
    internal var hfFilePickerFiles by mutableStateOf<List<ModelFileManager.HfModelFile>>(emptyList())
    internal var hfMmprojCandidates by mutableStateOf<List<ModelFileManager.HfModelFile>>(emptyList())
    internal var hfReadmeText by mutableStateOf<String?>(null)
    internal var hfReadmeLoading by mutableStateOf(false)
    internal var hfReadmeError by mutableStateOf<String?>(null)
    internal var hfReadmePageVisible by mutableStateOf(false)
    internal var hfReadmePageTitle by mutableStateOf("")
    internal var hfDownloadingFilePath by mutableStateOf<String?>(null)
    internal var hfQueuedDownloads by mutableStateOf<List<HfQueuedDownloadUiState>>(emptyList())
    private val hfSucceededWorkIds = mutableSetOf<java.util.UUID>()
    private val imageModelSucceededWorkIds = mutableSetOf<java.util.UUID>()
    // ダウンロードカードの「未完なのに消える」対策:
    //   WorkInfo からは progress/outputData しか読めず、ENQUEUED 状態やプロセス再起動直後など
    //   setProgress がまだ走っていないタイミングでは modelId/filePath が取れずにカードが消えていた。
    //   一度表示したカードはキーごとにキャッシュし、WorkInfo から読めない期間は最後の既知状態を保持する。
    //   SUCCEEDED/FAILED/CANCELLED になったら削除。
    private val hfDownloadCardCache = mutableMapOf<String, HfQueuedDownloadUiState>()
    private val imageModelDownloadCardCache = mutableMapOf<String, ImageModelDownloadUiState>()
    private var importedTasks by mutableStateOf<List<ModelFileManager.ImportedTaskModel>>(emptyList())
    internal var importedMmprojTasks by mutableStateOf<List<ModelFileManager.ImportedTaskModel>>(emptyList())

 // ローカルインポートモデルの「整理」UI 状態
    //   - 検索欄
    //   - 並び替えキー（名前 / 更新 / サイズ）
    //   - 昇順 / 降順
    //   これらは importedTasks が空かどうかに関係なく常表示し、
    //   importedTasks が 0 件の場合も「検索・ソートの位置」を見えるようにする。
    private var importedSearchQuery by mutableStateOf("")
    private var importedSortKey by mutableStateOf(ImportedSortKey.NAME)
    private var importedSortDescending by mutableStateOf(false)
    private var importedSortMenuExpanded by mutableStateOf(false)

    private enum class ImportedSortKey(val label: String) {
        NAME("名前順"),
        UPDATED("更新順"),
        SIZE("サイズ順")
    }
    internal lateinit var presetRepository: PresetRepository
    private var isImportingModel by mutableStateOf(false)
    internal var modelSettingsDialogModel by mutableStateOf<ModelFileManager.ImportedTaskModel?>(null)
    // GGUF メタデータ全件表示ダイアログ用の状態。
    internal var metadataDialogModel by mutableStateOf<ModelFileManager.ImportedTaskModel?>(null)
    internal var metadataDialogData by mutableStateOf<GgufMetadataReader.FullMetadata?>(null)
    internal var metadataDialogError by mutableStateOf<String?>(null)
    internal var metadataDialogLoading by mutableStateOf(false)
    internal var capabilityDialogImageEnabled by mutableStateOf(false)
    internal var showToolCallingDisableConfirmDialog by mutableStateOf(false)
    internal var toolCallingDisableConfirmModel by mutableStateOf<ModelFileManager.ImportedTaskModel?>(null)
    internal var toolCallingDisableConfirmNewCapabilities by mutableStateOf<ImportedModelCapabilities?>(null)
    internal var toolCallingDisableConfirmTokens by mutableStateOf<List<String>>(emptyList())
    internal var toolCallingDisableConflictCount by mutableStateOf(0)
    internal var capabilityDialogAudioEnabled by mutableStateOf(false)
    internal var capabilityDialogThinkingEnabled by mutableStateOf(false)
    internal var capabilityDialogThinkingDefined by mutableStateOf(false)
    internal var capabilityDialogCachedAutoTemplate by mutableStateOf<String?>(null)
    internal var capabilityDialogToolCallingEnabled by mutableStateOf(false)
    internal var capabilityDialogMmprojPath by mutableStateOf("")
    private var capabilityDialogCurrentCapabilities by mutableStateOf<ImportedModelCapabilities?>(null)
    private var capabilityDialogModelType by mutableStateOf<ModelType>(ModelType.LLM)
    internal var mmprojDropdownExpanded by mutableStateOf(false)
    internal var capabilityDialogRepoMmprojCandidates by mutableStateOf<List<ModelFileManager.HfModelFile>>(emptyList())
    internal var capabilityDialogRepoMmprojLoading by mutableStateOf(false)

    // --- プロンプトテンプレート設定（Issue #31 / #32） ---
    internal var capabilityDialogTemplateMode by mutableStateOf(PromptTemplateStore.MODE_AUTO)
    internal var capabilityDialogTemplateCustom by mutableStateOf("")
    internal var capabilityDialogTemplateError by mutableStateOf<String?>(null)
    internal var capabilityDialogTemplateExpanded by mutableStateOf(false)
    
    internal var imageModelsLoading by mutableStateOf(false)
    internal var imageModelsError by mutableStateOf<String?>(null)
    private var availableImageModels by mutableStateOf<List<com.nezumi_ai.data.inference.ImageModel>>(emptyList())
    private var imageModelsDialogVisible by mutableStateOf(false)
    private var imageModelSearchQuery by mutableStateOf("")
    private var downloadingImageModelIds by mutableStateOf<Set<String>>(emptySet())
    internal var imageModelDownloadStates by mutableStateOf<List<ImageModelDownloadUiState>>(emptyList())
    internal var safetyModelDownloadState by mutableStateOf<ImageModelDownloadUiState?>(null)
    private var voicevoxState by mutableStateOf(VoicevoxModelUiState())
    private var voicevoxInitializing by mutableStateOf(false)
    private var voicevoxDownloadState by mutableStateOf<VoicevoxDownloadUiState?>(null)
    private var voicevoxStyleMenuExpanded by mutableStateOf(false)
    private var voicevoxSearchQuery by mutableStateOf("")
    private var ttsDownloadScreenVisible by mutableStateOf(false)
    private var ttsDownloadTab by mutableStateOf(0)
    private var ttsVoiceQuery by mutableStateOf("")
    private var ttsVoiceShowAll by mutableStateOf(false)
    private var ttsVoiceRevision by mutableStateOf(0)
    // モデル管理画面の右下 FAB メニュの開閉状態。
    // このメニュに「ローカルインポート（モデル本体 + mmproj 共通）/ クラウドモデル追加 / HF 検索」を集約し、
    // 旧レイアウトにあった LocalModelAddCard / HfModelSearchCard / 専用 mmproj 追加ボタンは廃止した。
    private var addFabMenuExpanded by mutableStateOf(false)

    // --- ダウンロード前ライセンス確認ダイアログ ---
    // 画像モデル: ダウンロードボタン押下時に対象モデルを保持し、ライセンス取得中/取得結果を表示する。
    internal var imageLicensePendingModel by mutableStateOf<com.nezumi_ai.data.inference.ImageModel?>(null)
    internal var imageLicenseLoading by mutableStateOf(false)
    internal var imageLicenseInfo by mutableStateOf<com.nezumi_ai.data.inference.ImageModelLicenseInfo?>(null)
    // VOICEVOX: スタイル選択時に確認を挟むための保留状態。
    internal var voicevoxLicensePendingStyleId by mutableStateOf<Int?>(null)

    // SD (画像生成) モデル zip ピッカー。
    // zip 内に unet.mnn / clip*.mnn / vae_decoder*.mnn と、
    // tokenizer.json または pos_emb.bin+token_emb.bin が含まれていればインポート可能。
    // LLM モデル (.task/.litertlm/.gguf) と同様にインポート中はモーダルを表示し、
    // 大きな zip を展開する間の無反応状態でユーザが二重タップしないようにする。
    private val sdZipPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            isImportingModel = true
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        com.nezumi_ai.sd.SdModelImporter.importFromUri(requireContext(), uri)
                    }
                    result.onSuccess { imported ->
                        toast("画像生成モデルを追加しました: ${imported.displayName}")
                        refreshSdModels()
                        PreferencesHelper.setSdModelPath(requireContext(), imported.dir.absolutePath)
                    }.onFailure {
                        toast("画像生成モデルの追加に失敗しました: ${it.message}")
                    }
                } finally {
                    isImportingModel = false
                }
            }
        }

    // mmproj 専用ピッカーは廃止。ローカルインポート (importTaskLauncher) に統合し、
    // インポート時に GGUF メタデータで mmproj かどうかを厳密判定する。
    // .vvm の外部手動追加は仕様上削除されたため、ピッカー Launcher も削除している。
    internal var settingsDialogDisplayName by mutableStateOf("")
    internal var settingsDialogStopTokens by mutableStateOf("")

    // モデル設定ダイアログの自動保存制御: openModelSettingsDialog() 内で値をセットする間は
    // true にし、LaunchedEffect の snapshotFlow が初回ロード値を保存に回すのを防ぐ。
    // Compose で入力値が変わったときのみデバウンス保存することで
    // 「保存ボタンなしでその場で保存される」を実現する。
    @Volatile internal var modelSettingsAutoSaveSuspended: Boolean = true
    internal var modelSettingsAutoSaveJob: kotlinx.coroutines.Job? = null

    private var expandedModelKey by mutableStateOf<String?>(null)

    private var sdModels by mutableStateOf<List<ModelFileManager.ImportedTaskModel>>(emptyList())
    private var sdModelProbePath by mutableStateOf<String?>(null)

    
    private var selectedTab by mutableStateOf(ModelType.LLM)

    internal val modelStates = mutableStateMapOf<ModelFileManager.LocalModel, ModelUiState>()
    /** おすすめ GGUF（RecommendedModelCatalog）の DL 状態。Gemma の modelStates と同じ役割。 */
    internal val recommendedGgufStates = mutableStateMapOf<String, ModelUiState>()
    private val ggufCardMetadataStates = mutableStateMapOf<String, GgufCardMetadataUiState>()
    private val memoryEstimateStates = mutableStateMapOf<String, MemoryEstimateUiState>()

 // 埋め込みモデルダウンロード進捗（DLタブで表示）
    private var embeddingDownloadState by mutableStateOf<EmbeddingDownloadUiState?>(null)

 // ダウンロード中のネットワーク速度表示用（DLタブで表示）
    internal var activeDownloadSpeeds by mutableStateOf<Map<String, DownloadSpeedInfo>>(emptyMap())

 // リポジトリ更新通知: ダウンロード済みモデルのリポジトリが更新された場合に表示する
    private var repoUpdateNotifications by mutableStateOf<List<RepoUpdateNotification>>(emptyList())
    private var repoUpdateCheckInProgress by mutableStateOf(false)

    private val authLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            // Custom Tabs 経由で result.data が null になるケースがあるため、
            //   戻ってきただけでも SharedPreferences のトークン状態を見直す。
            val data = result.data
            if (data == null) {
                renderHfTokenState()
                return@registerForActivityResult
            }
            val authResponse = AuthorizationResponse.fromIntent(data)
            val authError = AuthorizationException.fromIntent(data)
            if (authError != null) {
                toast("OAuth失敗: ${authError.errorDescription}")
                renderHfTokenState()
                return@registerForActivityResult
            }
            if (authResponse == null) {
                toast("OAuthレスポンスが取得できませんでした")
                renderHfTokenState()
                return@registerForActivityResult
            }
            exchangeToken(authResponse)
        }

    private val importTaskLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            isImportingModel = true
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val importedFile = withContext(Dispatchers.IO) {
                        val file = ModelFileManager.importTaskFromUri(requireContext(), uri).getOrThrow()
                        if (file.name.lowercase().endsWith(".gguf")) {
                            runCatching { GgufMetadataReader.readSummary(file) }
                        }
                        ModelFileManager.cacheToolSupportAfterImport(requireContext(), file)
                        file
                    }
                    // インポート時に厳密判定: 拡張子 .mmproj、または GGUF メタデータが mmproj
                    // (general.architecture=clip / general.type=mmproj / clip.*projector* 等)。
                    // ファイル名に "mmproj" が含まれることだけでは判定しない。
                    val isMmproj = withContext(Dispatchers.IO) {
                        GgufMetadataReader.isMmprojFile(importedFile)
                    }
                    if (isMmproj) {
                        toast("mmproj を追加しました: ${importedFile.name}")
                        refreshImportedTasks()
                        capabilityDialogMmprojPath = importedFile.absolutePath
                    } else {
                        val modelPath = importedFile.absolutePath
                        toast("モデルを追加しました: ${importedFile.name}")
                        refreshImportedTasks()
                        // インポート完了後はプリセットを追加しない。孤児参照の掃除だけ行う。
                        presetRepository.ensurePlainPresetsForDownloadedModels()
                        val imported = ModelFileManager.ImportedTaskModel(
                            path = modelPath,
                            fileNameStem = importedFile.nameWithoutExtension,
                            shortDisplayName = importedFile.nameWithoutExtension,
                            hfRepoQualifier = null
                        )
                        openModelSettingsDialog(imported)
                    }
                } catch (e: Exception) {
                    toast("追加失敗: ${e.message}")
                }
                isImportingModel = false
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            pendingDownloadPermissionModel?.let { runModelDownload(it) }
            pendingDownloadPermissionModel = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = NezumiAiDatabase.getInstance(requireContext())
        settingsRepository = SettingsRepository.fromDatabase(db)
        presetRepository = PresetRepository(db.presetDao(), requireContext().applicationContext)
        ModelFileManager.LocalModel.entries.forEach { modelStates[it] = ModelUiState(titleFor(it)) }
        RecommendedModelCatalog.recommended()
            .filter { it.engine == RecommendedModelCatalog.Engine.GGUF }
            .forEach { entry ->
                recommendedGgufStates[entry.id] = ModelUiState(entry.displayName)
            }
    }

    override fun onCreateView(
        inflater: android.view.LayoutInflater,
        container: android.view.ViewGroup?,
        savedInstanceState: Bundle?
    ) = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            NezumiComposeTheme {
                ModelScreen()
            }
        }
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        renderHfTokenState()
        refreshImportedTasks()
        refreshModelStatus()
        refreshRecommendedGgufStatus()
        refreshVoicevoxState()
        observeDownloadWork()
        observeCustomHfDownloadWork()
        observeRecommendedGgufWork()
        observeImageModelDownloadWork()
        observeSafetyModelDownloadWork()
        observeVoicevoxDownloadWork()
        observeVoicevoxReadyState()
        observeEmbeddingDownloadWork()
        observeDownloadSpeeds()
        viewLifecycleOwner.lifecycleScope.launch {
            preloadMemoryWarningThresholdPercent = settingsRepository.getPreloadMemoryWarningThresholdPercent()
        }
        // Deep link から来た HF 検索クエリがあれば、検索画面を開いて即検索する
        com.nezumi_ai.MainActivity.pendingHfSearchQuery?.let { query ->
            com.nezumi_ai.MainActivity.pendingHfSearchQuery = null
            hfSearchQuery = query
            hfSearchResultsDialogVisible = true
            view.post { searchHfModels() }
        }
    }

    override fun onResume() {
        super.onResume()
        renderHfTokenState()
        refreshImportedTasks()
        refreshVoicevoxState()
 // モデルのアップデート通知は削除（ユーザー要望）
        // checkRepositoryUpdates()
    }

    @Composable
    internal fun ModelScreen() {
        if (hfReadmePageVisible) {
            HfReadmePage()
            return
        }
        if (isImportingModel) {
            ImportingDialog()
        }
        hfFilePickerModel?.let { model ->
            HfFilePickerDialog(model)
        }
        modelSettingsDialogModel?.let { model ->
            ImportedModelSettingsDialog(model)
        }
        metadataDialogModel?.let {
            GgufMetadataDialog()
        }
        if (imageLicensePendingModel != null) {
            ImageModelLicenseConfirmDialog()
        }
        voicevoxLicensePendingStyleId?.let {
            VoicevoxLicenseConfirmDialog()
        }
        CloudModelDialogHost()
        if (hfSearchResultsDialogVisible) {
            HfSearchResultsContent()
            return
        }
        if (ttsDownloadScreenVisible) {
            TtsDownloadScreen()
            return
        }
        if (imageModelsDialogVisible) {
            ImageModelsDialogContent()
            return
        }

        val displayedImportedTasks = remember(
            importedTasks, importedSearchQuery, importedSortKey, importedSortDescending
        ) {
            applyImportedModelFilters(importedTasks)
        }
        val cloudModels = remember(cloudModelsRevision) { registeredCloudModels }
        val cloudGroups = remember(cloudModelsRevision) { cloudEndpointGroups() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .background(colorResource(id = R.color.bg_session_list))
        ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { findNavController().navigateUp() }) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_back),
                            contentDescription = stringResource(id = R.string.back),
                            tint = colorResource(id = R.color.text_primary)
                        )
                    }
                    Text(
                        text = stringResource(id = R.string.model_settings),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colorResource(id = R.color.text_primary),
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            item { TabSelector() }

            when (selectedTab) {
                ModelType.LLM -> {
                    item { ClusterManagementEntryCard() }
                    item { HfCard() }
                    item {
                        Text(
                            text = stringResource(id = R.string.model_settings_builtin_models),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
                        )
                    }
                    // Gemma 3n 2B / 4B は組み込みモデルリストから除外する。
                    // enum は既存ダウンロード済みファイルの削除/ミグレーションのために残すが、
                    // ダウンロードカードは新規には提供しない。
                    items(
                        ModelFileManager.LocalModel.entries.filter { m ->
                            m != ModelFileManager.LocalModel.GEMMA3N_2B &&
                                m != ModelFileManager.LocalModel.GEMMA3N_4B
                        }
                    ) { model ->
                        val state = modelStates[model]
                        if (state != null) {
                            val modelKey = "builtin_${model.name}"
                            val isExpanded = expandedModelKey == modelKey
                            val sizeBytes = getModelSizeBytes(model)
                            val resourceCheck = ModelFileManager.checkDownloadResources(requireContext(), sizeBytes, preloadMemoryWarningThresholdPercent, modelIdentifier = ModelFileManager.modelFileName(model))
                            ModelAccordionItem(
                                title = state.title,
                                status = state.status,
                                isExpanded = isExpanded,
                                onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                                onDownload = { onBuiltinDownloadButtonClicked(model) },
                                onDelete = { deleteBuiltinModel(model) },
                                isDownloading = state.isDownloading,
                                isDownloaded = state.isDownloaded,
                                progress = state.progress,
                                progressText = state.progressText,
                                isMemoryLow = state.memoryWarning != null,
                                isStorageLow = resourceCheck.isStorageLow,
                                fileSizeLabel = formatBytes(sizeBytes),
                                speedInfo = activeDownloadSpeeds[model.name],
                                isPaused = state.isPaused,
                                onPause = {
                                    ModelDownloadWorker.pause(requireContext(), model)
                                    toast("一時停止しました。再開時は続きからダウンロードします")
                                }
                            )
                        }
                    }
                    // おすすめ GGUF（Qwen3.5 / LFM2.5 など）。Gemma と同じ ModelAccordionItem + WorkManager 経路。
                    items(
                        RecommendedModelCatalog.recommended().filter {
                            it.engine == RecommendedModelCatalog.Engine.GGUF
                        }
                    ) { entry ->
                        val state = recommendedGgufStates[entry.id] ?: ModelUiState(entry.displayName)
                        val modelKey = "rec_${entry.id}"
                        val isExpanded = expandedModelKey == modelKey
                        val sizeBytes = entry.estimatedSizeBytes
                        val resourceCheck = ModelFileManager.checkDownloadResources(
                            requireContext(), sizeBytes, preloadMemoryWarningThresholdPercent,
                            modelIdentifier = entry.id
                        )
                        val speedKey = "${entry.hfRepo}/${entry.hfFile?.substringAfterLast('/')}"
                        ModelAccordionItem(
                            title = state.title,
                            tagSource = entry.hfFile ?: entry.displayName,
                            status = state.status,
                            isExpanded = isExpanded,
                            onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                            onDownload = { onRecommendedGgufDownloadClicked(entry) },
                            onDelete = {
                                val repo = entry.hfRepo ?: return@ModelAccordionItem
                                val file = entry.hfFile ?: return@ModelAccordionItem
                                val target = ModelFileManager.huggingFaceImportedFile(requireContext(), repo, file)
                                if (target.isFile) target.delete()
                                ModelFileManager.invalidateImportedListCache()
                                refreshRecommendedGgufStatus(entry)
                                refreshImportedTasks()
                                toast(getString(R.string.common_deleted))
                                expandedModelKey = null
                            },
                            isDownloading = state.isDownloading,
                            isDownloaded = state.isDownloaded,
                            progress = state.progress,
                            progressText = state.progressText,
                            isMemoryLow = resourceCheck.isMemoryLow,
                            isStorageLow = resourceCheck.isStorageLow,
                            fileSizeLabel = formatBytes(sizeBytes),
                            speedInfo = activeDownloadSpeeds[speedKey],
                            isPaused = state.isPaused,
                            engineLabel = "llama.cpp",
                            onPause = {
                                val repo = entry.hfRepo ?: return@ModelAccordionItem
                                val file = entry.hfFile ?: return@ModelAccordionItem
                                ModelDownloadWorker.cancelCustomHf(requireContext(), repo, file)
                                toast(getString(R.string.model_download_paused_toast))
                            }
                        )
                    }
                    item { EmbeddingModelsCard() }
                    // 「追加済みモデル」見出しと整理 UI（検索 / 並び替え）
                    item {
                        Text(
                            text = stringResource(id = R.string.model_settings_custom_models),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp, top = 12.dp)
                        )
                    }
                    item { ImportedModelsFilterBar() }

                    // ダウンロード済みのおすすめ LiteRT（Gemma 等）も追加済みリストに出す
                    val allDownloadedBuiltins = ModelFileManager.LocalModel.entries.filter { m ->
                        m != ModelFileManager.LocalModel.GEMMA3N_2B &&
                            m != ModelFileManager.LocalModel.GEMMA3N_4B &&
                            (modelStates[m]?.isDownloaded == true ||
                                ModelFileManager.isDownloaded(requireContext(), m))
                    }
                    // Gemma4 等のダウンロード済み組み込みも「追加済みモデル」の検索対象にする
                    val downloadedBuiltins = allDownloadedBuiltins.filter { matchesImportedSearch(titleFor(it)) }
                    items(downloadedBuiltins) { model ->
                        val state = modelStates[model] ?: return@items
                        val modelKey = "added_builtin_${model.name}"
                        val isExpanded = expandedModelKey == modelKey
                        val sizeBytes = getModelSizeBytes(model)
                        ModelAccordionItem(
                            title = state.title,
                            tagSource = "${state.title} ${model.name}",
                            status = state.status,
                            isExpanded = isExpanded,
                            onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                            onDownload = { onBuiltinDownloadButtonClicked(model) },
                            onDelete = { deleteBuiltinModel(model) },
                            isDownloading = state.isDownloading,
                            isDownloaded = state.isDownloaded,
                            progress = state.progress,
                            progressText = state.progressText,
                            fileSizeLabel = formatBytes(sizeBytes),
                            speedInfo = activeDownloadSpeeds[model.name],
                            isPaused = state.isPaused,
                            engineLabel = "LiteRT-LM",
                            onPause = {
                                ModelDownloadWorker.pause(requireContext(), model)
                                toast(getString(R.string.model_download_paused_toast))
                            }
                        )
                    }
                    
                    // 追加済みローカルモデル + クラウドモデルを同じリストに並べる
                    if (importedTasks.isEmpty() && allDownloadedBuiltins.isEmpty() && cloudModels.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(id = R.string.model_settings_custom_models_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                            )
                        }
                    } else if (displayedImportedTasks.isEmpty() && downloadedBuiltins.isEmpty() && cloudModels.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(id = R.string.model_settings_custom_models_empty_search),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                            )
                        }
                    } else {
                        items(displayedImportedTasks) { model ->
                            val modelKey = "imported_${model.path}"
                            val isExpanded = expandedModelKey == modelKey
                            ImportedModelAccordionItem(
                                model = model,
                                isExpanded = isExpanded,
                                onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                                onDelete = { deleteImportedModel(model) }
                            )
                        }
                    }
                    // クラウドモデルはアクセスポイントごとにまとめる。ローカルはそのまま。
                    items(cloudGroups) { group ->
                        CloudEndpointGroupItem(group)
                    }
                    item { MmprojFilesCard() }
                    // 追加ボタン群は右下の FAB メニュ (ModelAddFabMenu) に集約したためカードは廃止。
                    // 画面末尾に FAB との重なりを避ける余白だけ確保する。
                    item { Spacer(modifier = Modifier.height(88.dp)) }
                }
                ModelType.IMAGE_GENERATION -> {
                    // zip 一括インポートは画像生成モデル (Stable Diffusion / MNN)
                    // 用途に限定した機能なので、このタブ内でのみ表示する。
                    item { SdZipImportCard() }
                    item { SdImageGenFromHfCard() }
                    item { DownloadedImageModelsCard() }
                }
                ModelType.TEXT_TO_SPEECH -> {
                    item { TtsVoiceCard() }
                }
                ModelType.DOWNLOAD_QUEUE -> {
                    item { DownloadQueueCard() }
                    item { TtsDownloadQueueSection() }
                    item { EmbeddingDownloadCard() }
                    // 各カードに通信速度を集約したため、独立した NetworkSpeedCard は削除
 // モデルのアップデート通知は削除（ユーザー要望）
                    // item { RepoUpdateNotificationCard() }
                }
            }
        }
        // 右下に固定された「＋」ボタン。LazyColumn をスクロールしても常に最上層に浮かぶ。
        // LLM タブのときのみ表示（他タブは専用カードがあるため）。
        if (selectedTab == ModelType.LLM) {
            ModelAddFabMenu(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 24.dp)
            )
        }
        }
    }

    @Composable
    private fun ClusterManagementEntryCard() {
        val context = LocalContext.current
        var clusterNodeCount by remember { mutableIntStateOf(0) }
        var modelName by remember { mutableStateOf<String?>(null) }
        var clusterStatusUnavailable by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                val manager = ModelManager.getInstance(context)
                modelName = manager.getCurrentModelName()
                val nodesJson = manager.clusterGgufEngine().getClusterNodes()
                val nodes = JSONObject(nodesJson).optJSONArray("nodes")
                clusterNodeCount = (0 until (nodes?.length() ?: 0)).count { index ->
                    nodes?.optJSONObject(index)?.optBoolean("connected", false) == true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ModelSettingsFragment", "Failed to load cluster status", e)
                clusterStatusUnavailable = true
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        stringResource(R.string.cluster_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        when {
                            clusterStatusUnavailable -> stringResource(R.string.cluster_status_unavailable)
                            clusterNodeCount == 0 -> stringResource(R.string.cluster_not_configured)
                            else -> stringResource(R.string.cluster_node_count, clusterNodeCount)
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    modelName?.let {
                        Text(
                            it.substringAfterLast('/'),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Button(onClick = { findNavController().navigate(R.id.clusterManagementFragment) }) {
                    Text(stringResource(R.string.cluster_set_action))
                }
            }
        }
    }

    /**
     * 右下のフローティングアクションボタンと、そこから展開される追加メニュ。
     * 旧カード (LocalModelAddCard / HfModelSearchCard / MmprojFilesCard の追加ボタン) の
     * 入口をここに全て集約した。
     */
    @Composable
    private fun ModelAddFabMenu(modifier: Modifier = Modifier) {
        Box(modifier = modifier) {
            FloatingActionButton(
                onClick = { addFabMenuExpanded = true },
                containerColor = colorResource(id = R.color.primary),
                contentColor = Color.White
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(id = R.string.model_settings_add_models_title)
                )
            }
            DropdownMenu(
                expanded = addFabMenuExpanded,
                onDismissRequest = { addFabMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(id = R.string.model_settings_local_import_button)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.FileUpload,
                            contentDescription = null
                        )
                    },
                    onClick = {
                        addFabMenuExpanded = false
                        // モデル本体と mmproj を同一ピッカーで受け付ける。
                        // mmproj 判定は importTaskLauncher 内で GGUF メタデータにより行う。
                        importTaskLauncher.launch(arrayOf("*/*"))
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(id = R.string.cloud_models_entry_button)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.CloudQueue,
                            contentDescription = null
                        )
                    },
                    onClick = {
                        addFabMenuExpanded = false
                        cloudDialogState = CloudDialogState()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Hugging Face で検索") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null
                        )
                    },
                    onClick = {
                        addFabMenuExpanded = false
                        // 検索結果ページを直接開く。検索入力欄はそのページの上部にある。
                        hfSearchResultsDialogVisible = true
                    }
                )
            }
        }
    }

    @Composable
    private fun TabSelector() {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.primary_light)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TabButton(
                    text = "LLM",
                    selected = selectedTab == ModelType.LLM,
                    onClick = { selectedTab = ModelType.LLM },
                    modifier = Modifier.weight(1f)
                )
                TabButton(
                    text = "画像生成",
                    selected = selectedTab == ModelType.IMAGE_GENERATION,
                    onClick = { selectedTab = ModelType.IMAGE_GENERATION },
                    modifier = Modifier.weight(1f)
                )
                TabButton(
                    text = "読み上げ",
                    selected = selectedTab == ModelType.TEXT_TO_SPEECH,
                    onClick = { selectedTab = ModelType.TEXT_TO_SPEECH },
                    modifier = Modifier.weight(1f)
                )
                TabButton(
                    text = "DL",
                    selected = selectedTab == ModelType.DOWNLOAD_QUEUE,
                    onClick = { selectedTab = ModelType.DOWNLOAD_QUEUE },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    @Composable
    private fun SdZipImportCard() {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "SD モデル zip をインポート",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        runCatching {
                            sdZipPickerLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        }.onFailure { toast(getString(R.string.model_settings_sd_zip_select_failed, it.message ?: "")) }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(id = R.string.model_settings_sd_zip_select))
                }
                Text(
                    text = stringResource(id = R.string.model_settings_sd_zip_formats),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary),
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }


 // TabSelector は ModelSidebarSelector に置き換えられたため削除。
    //   古い横並びタブはスクロール可能なことに気づきにくかったため、縦型サイドバーに変更した。

 // 埋め込みモデルダウンロード進捗カード（DLタブに表示）
    @Composable
    private fun EmbeddingDownloadCard() {
        val state = embeddingDownloadState ?: return
        // 埋め込みモデルの速度を activeDownloadSpeeds から拾う（キーはファイル名）
        val speedInfo = activeDownloadSpeeds[state.fileName]
            ?: activeDownloadSpeeds.entries.firstOrNull { it.key.contains("embedding", ignoreCase = true) }?.value
        Text(
            text = "埋め込みモデル（メモリ検索用）ダウンロード",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 16.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(text = "static-embedding-japanese: ${state.fileName}", fontWeight = FontWeight.SemiBold)
                if (state.totalBytes > 0L) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        progress = { state.progress },
                        color = colorResource(id = R.color.primary),
                        trackColor = colorResource(id = R.color.context_meter_track)
                    )
                    val percent = (state.progress * 100).toInt()
                    Text(
                        text = "$percent% (${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)})",
                        color = colorResource(id = R.color.text_secondary),
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colorResource(id = R.color.primary),
                        trackColor = colorResource(id = R.color.context_meter_track)
                    )
                    Text(
                        text = "準備中...",
                        color = colorResource(id = R.color.text_secondary),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                // 各カード内に通信速度と残り時間を表示
                speedInfo?.let { info ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = String.format("%.1f MB/s", info.speedMbps),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.primary),
                            fontWeight = FontWeight.Bold
                        )
                        if (info.estimatedRemainingSec > 0) {
                            Text(
                                text = formatRemainingTime(info.estimatedRemainingSec),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorResource(id = R.color.text_secondary)
                            )
                        }
                    }
                }
            }
        }
    }

 // リポジトリ更新通知カード（DLタブに表示）
    @Composable
    private fun RepoUpdateNotificationCard() {
        if (repoUpdateNotifications.isEmpty()) return
        Text(
            text = "リポジトリ更新通知",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 16.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            repoUpdateNotifications.forEach { notif ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = colorResource(id = R.color.surface_card)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = notif.displayName, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "更新あり",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.primary),
                                fontWeight = FontWeight.Bold
                            )
                        }
 // SHA256 ハッシュ比較による更新検知のため、
                        //   ローカルファイルサイズを表示する（リモートサイズは取得していない）
                        Text(
                            text = "ローカルファイル: ${formatBytes(notif.localFileSize)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                        Text(
                            text = "リモートリポジトリのハッシュが変更されています。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
 // 更新ボタン: モデルを削除して再ダウンロード
                                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                                    val model = ModelFileManager.LocalModel.entries.firstOrNull {
                                        it.name == notif.modelKey
                                    }
                                    if (model != null) {
                                        ModelFileManager.deleteModel(requireContext(), model)
                                        // バグ修正: 更新のための削除でも、一瞬でも
                                        // プリセットが削除済みモデルを参照したまま残らないよう
                                        // 孤児プリセットの掃除（model_id クリア）を行う。
                                        presetRepository.ensurePlainPresetsForDownloadedModels()
                                        withContext(Dispatchers.Main) {
                                            refreshModelStatus(model)
                                            requestNotificationPermissionForDownload(model)
                                            toast("${notif.displayName} を更新しています...")
                                        }
                                    }
                                }
                            }) {
                                Text("更新")
                            }
                        }
                    }
                }
            }
        }
    }
    
    private fun WorkInfo.ttsRepository(): String? =
        progress.getString(TtsModelDownloadWorker.KEY_REPOSITORY)
            ?: outputData.getString(TtsModelDownloadWorker.KEY_REPOSITORY)
            ?: tags.firstOrNull { it.startsWith(TtsModelDownloadWorker.TAG_REPOSITORY_PREFIX) }
                ?.removePrefix(TtsModelDownloadWorker.TAG_REPOSITORY_PREFIX)

    private fun WorkInfo.ttsFamilyId(): String? =
        progress.getString(TtsModelDownloadWorker.KEY_FAMILY)
            ?: outputData.getString(TtsModelDownloadWorker.KEY_FAMILY)
            ?: tags.firstOrNull { it.startsWith(TtsModelDownloadWorker.TAG_FAMILY_PREFIX) }
                ?.removePrefix(TtsModelDownloadWorker.TAG_FAMILY_PREFIX)

    @Composable
    private fun TtsVoiceCard() {
        val context = LocalContext.current
        val app = context.applicationContext as MyApplication
        val voicevox = app.getVoicevoxManager()
        var voices by remember { mutableStateOf<List<com.nezumi_ai.speech.TtsVoice>>(emptyList()) }
        var selectedKey by remember { mutableStateOf("") }

        LaunchedEffect(ttsVoiceRevision) {
            while (true) {
                val latest = withContext(Dispatchers.IO) {
                    com.nezumi_ai.speech.TtsVoiceCatalog.installedVoices(context, voicevox)
                }
                if (latest.map { it.key } != voices.map { it.key }) voices = latest
                selectedKey = com.nezumi_ai.speech.TtsVoiceCatalog.selectedKey(context, voicevox)
                delay(1200L)
            }
        }

        val query = ttsVoiceQuery.trim()
        val filtered = voices.filter {
            query.isEmpty() || it.speaker.contains(query, ignoreCase = true) ||
                it.detail.contains(query, ignoreCase = true) || it.group.contains(query, ignoreCase = true)
        }
        val groups = filtered.groupBy { it.group }
        val expandedGroups = remember { mutableStateListOf<String>() }
        val current = voices.firstOrNull { it.key == selectedKey }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = colorResource(id = R.color.surface_card))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "読み上げの声",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorResource(id = R.color.text_primary)
                )
                Text(
                    text = "現在: ${current?.displayName ?: "未選択（ダウンロード済みの声から選んでください）"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorResource(id = R.color.text_primary)
                )
                // 試験的: Sherpa-ONNX ストリーミング
                var sherpaStreaming by remember {
                    mutableStateOf(com.nezumi_ai.speech.TtsPreferences.sherpaStreamingExperimental(context))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Sherpa-ONNX ストリーミング（試験的）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorResource(id = R.color.text_primary)
                        )
                        Text(
                            text = "Kokoro / KittenTTS / Piper でサンプル単位の生成を試みます。不安定な場合はオフにしてください。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                    }
                    Switch(
                        checked = sherpaStreaming,
                        onCheckedChange = { enabled ->
                            sherpaStreaming = enabled
                            com.nezumi_ai.speech.TtsPreferences.setSherpaStreamingExperimental(context, enabled)
                        },
                        colors = nezumiSwitchColors()
                    )
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { ttsDownloadScreenVisible = true }
                ) {
                    Text("声をダウンロード・管理")
                }
                if (voices.isEmpty()) {
                    Text(
                        text = "ダウンロード済みの声がありません。上のボタンから追加してください。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_secondary)
                    )
                } else {
                    OutlinedTextField(
                        value = ttsVoiceQuery,
                        onValueChange = { ttsVoiceQuery = it },
                        label = { Text("声を検索 (${voices.size}件)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    groups.forEach { (groupName, items) ->
                        val expanded = query.isNotEmpty() || groupName in expandedGroups
                        val hasCurrent = items.any { it.key == selectedKey }
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (!expandedGroups.remove(groupName)) expandedGroups.add(groupName)
                            }
                        ) {
                            Text(
                                text = (if (expanded) "▼ " else "▶ ") + groupName + "（${items.size}）" +
                                    (if (hasCurrent) " ✓" else ""),
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Start,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (expanded) items.forEach { voice ->
                            val isCurrent = voice.key == selectedKey
                            TextButton(
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp),
                                onClick = {
                                    com.nezumi_ai.speech.TtsVoiceCatalog.select(
                                        context,
                                        { styleId ->
                                            app.selectVoicevoxStyle(styleId)
                                            refreshVoicevoxState()
                                        },
                                        voice
                                    )
                                    selectedKey = voice.key
                                }
                            ) {
                                Text(
                                    text = (if (isCurrent) "✓ " else "") + voice.itemLabel,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Start,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TtsDownloadScreen() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .background(colorResource(id = R.color.bg_session_list))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    ttsDownloadScreenVisible = false
                    ttsVoiceRevision++
                }) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_back),
                        contentDescription = "戻る",
                        tint = colorResource(id = R.color.text_primary)
                    )
                }
                Text(
                    text = "声のダウンロード",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colorResource(id = R.color.text_primary),
                    fontWeight = FontWeight.Bold
                )
            }
            androidx.compose.material3.TabRow(selectedTabIndex = ttsDownloadTab) {
                listOf("VOICEVOX", "sherpa-onnx").forEachIndexed { index, title ->
                    androidx.compose.material3.Tab(
                        selected = ttsDownloadTab == index,
                        onClick = { ttsDownloadTab = index },
                        text = { Text(title) }
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (ttsDownloadTab == 0 && com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) {
                    VoicevoxCard()
                } else {
                    NeuralTtsCard()
                }
            }
        }
    }

    /** ダウンロードタブ内の音声 (sherpa-onnx / VOICEVOX) 進捗。LLM などと同じ画面で管理する。 */
    @Composable
    private fun TtsDownloadQueueSection() {
        val context = LocalContext.current
        var works by remember { mutableStateOf<List<WorkInfo>>(emptyList()) }
        LaunchedEffect(context) {
            while (true) {
                works = runCatching {
                    withContext(Dispatchers.IO) {
                        WorkManager.getInstance(context)
                            .getWorkInfosByTag(TtsModelDownloadWorker.TAG).get()
                    }.filter {
                        it.state == WorkInfo.State.ENQUEUED ||
                            it.state == WorkInfo.State.RUNNING ||
                            it.state == WorkInfo.State.BLOCKED
                    }
                }.getOrDefault(emptyList())
                delay(800L)
            }
        }
        val vv = voicevoxDownloadState?.takeIf { it.isActive }
        if (works.isEmpty() && vv == null) return

        Text(
            text = "音声モデル ダウンロード中",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            works.forEach { info ->
                val downloaded = info.progress.getLong(TtsModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                val total = info.progress.getLong(TtsModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = colorResource(id = R.color.surface_card))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(info.ttsRepository().orEmpty(), fontWeight = FontWeight.SemiBold)
                        if (total > 0L) {
                            LinearProgressIndicator(
                                progress = { (downloaded.toFloat() / total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                "${formatBytes(downloaded)} / ${formatBytes(total)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorResource(id = R.color.text_secondary)
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = {
                                WorkManager.getInstance(context).cancelWorkById(info.id)
                            }) { Text("キャンセル") }
                        }
                    }
                }
            }
            vv?.let { progress ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = colorResource(id = R.color.surface_card))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(progress.label, fontWeight = FontWeight.SemiBold)
                        if (progress.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { progress.ratio },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            progress.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = {
                                ModelDownloadWorker.cancelVoicevoxModel(context)
                                voicevoxDownloadState = null
                            }) { Text("キャンセル") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun NeuralTtsCard() {
        val context = LocalContext.current
        val app = context.applicationContext as MyApplication
        val coroutineScope = rememberCoroutineScope()
        var installedModels by remember { mutableStateOf<List<InstalledTtsModel>>(emptyList()) }
        var activeDownloads by remember { mutableStateOf<List<WorkInfo>>(emptyList()) }
        var selectedBackend by remember { mutableStateOf(TtsPreferences.backend(context)) }
        var repositoryInput by remember { mutableStateOf("") }
        var selectedFamily by remember { mutableStateOf(TtsModelFamily.KOKORO) }
        var familyMenuExpanded by remember { mutableStateOf(false) }
        var repositoryError by remember { mutableStateOf<String?>(null) }
        var statusError by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(context) {
            while (true) {
                try {
                    val workInfos = withContext(Dispatchers.IO) {
                        WorkManager.getInstance(context)
                            .getWorkInfosByTag(TtsModelDownloadWorker.TAG)
                            .get()
                    }
                    installedModels = withContext(Dispatchers.IO) {
                        TtsModelStore.listInstalled(context)
                    }
                    selectedBackend = TtsPreferences.backend(context)
                    activeDownloads = workInfos.filter {
                        it.state == WorkInfo.State.ENQUEUED ||
                            it.state == WorkInfo.State.RUNNING ||
                            it.state == WorkInfo.State.BLOCKED
                    }
                    repositoryError = workInfos
                        .asSequence()
                        .filter { it.state == WorkInfo.State.FAILED }
                        .firstOrNull {
                            it.ttsRepository() == repositoryInput.trim() &&
                                it.ttsFamilyId() == selectedFamily.id
                        }
                        ?.outputData
                        ?.getString(TtsModelDownloadWorker.KEY_ERROR)
                    statusError = null
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("ModelSettings", "Failed to refresh TTS model downloads", e)
                    statusError = e.message ?: "ダウンロード状態を取得できませんでした"
                    return@LaunchedEffect
                }
                delay(800L)
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = colorResource(id = R.color.surface_card))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Kokoro / KittenTTS / Piper (Sherpa-ONNX)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorResource(id = R.color.text_primary)
                )
                Text(
                    text = "互換性のあるHugging Faceモデルを取得できます。推奨モデル以外は、選択した音声エンジン用のSherpa-ONNX形式である必要があります。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary)
                )

                Text("推奨モデル", fontWeight = FontWeight.SemiBold)
                TtsModelCatalog.recommendations.forEach { recommendation ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(recommendation.label, style = MaterialTheme.typography.bodySmall)
                        Text(
                            recommendation.repository,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = activeDownloads.none {
                                it.ttsRepository() == recommendation.repository
                            },
                            onClick = {
                                selectedFamily = recommendation.family
                                repositoryInput = recommendation.repository
                                repositoryError = null
                                val queued = TtsModelDownloadWorker.enqueue(
                                    context,
                                    recommendation.family,
                                    recommendation.repository
                                )
                                if (!queued) toast("このモデルはインストール済みか、ダウンロード中です")
                            }
                        ) {
                            Text("ダウンロード")
                        }
                    }
                }

                Divider(color = colorResource(id = R.color.border))
                Text("Hugging Faceリポジトリを指定", fontWeight = FontWeight.SemiBold)
                Box {
                    OutlinedButton(onClick = { familyMenuExpanded = true }) {
                        Text(selectedFamily.label)
                    }
                    DropdownMenu(
                        expanded = familyMenuExpanded,
                        onDismissRequest = { familyMenuExpanded = false }
                    ) {
                        TtsModelFamily.entries.forEach { family ->
                            DropdownMenuItem(
                                text = { Text(family.label) },
                                onClick = {
                                    selectedFamily = family
                                    familyMenuExpanded = false
                                    repositoryError = null
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = repositoryInput,
                    onValueChange = {
                        repositoryInput = it
                        repositoryError = null
                    },
                    label = { Text("owner/repository") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                repositoryError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                statusError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val repo = repositoryInput.trim()
                        if (!Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$").matches(repo)) {
                            repositoryError = "owner/repository形式で入力してください"
                        } else {
                            repositoryError = null
                            if (!TtsModelDownloadWorker.enqueue(context, selectedFamily, repo)) {
                                toast("このモデルはインストール済みか、ダウンロード中です")
                            }
                        }
                    }
                ) {
                    Text("指定したモデルをダウンロード")
                }

                if (activeDownloads.isNotEmpty()) {
                    Text(
                        "ダウンロード中: ${activeDownloads.size}件（進捗は「ダウンロード」タブ）",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.primary)
                    )
                }

                Divider(color = colorResource(id = R.color.border))
                Text("インストール済みモデル", fontWeight = FontWeight.SemiBold)
                if (installedModels.isEmpty()) {
                    Text("モデルはまだありません", style = MaterialTheme.typography.bodySmall)
                }
                installedModels.forEach { model ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${model.family.label} · ${model.repository}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                coroutineScope.launch {
                                    val wasSelected = TtsPreferences.selectedRepository(context) == model.repository
                                    val deleted = withContext(Dispatchers.IO) {
                                        app.getNeuralTtsManager().release()
                                        TtsModelStore.delete(context, model)
                                    }
                                    if (deleted) {
                                        if (wasSelected && selectedBackend != TtsBackend.VOICEVOX) {
                                            val remaining = TtsModelStore.listInstalled(context)
                                            if (remaining.isNotEmpty()) {
                                                TtsPreferences.selectModel(context, remaining.first())
                                                TtsPreferences.setSpeakerId(context, 0)
                                            } else if (com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) {
                                                TtsPreferences.setBackend(context, TtsBackend.VOICEVOX)
                                            }
                                            selectedBackend = TtsPreferences.backend(context)
                                        }
                                        installedModels = TtsModelStore.listInstalled(context)
                                        ttsVoiceRevision++
                                        toast("TTSモデルを削除しました")
                                    } else {
                                        toast("TTSモデルを削除できませんでした")
                                    }
                                }
                            }
                        ) {
                            Text("削除")
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun VoicevoxCard() {
        // VOICEVOX 無効時はセクション全体を非表示にする
        if (!com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) return

        val state = voicevoxState
        val progress = voicevoxDownloadState
        val busy = voicevoxInitializing || progress?.isActive == true

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "VOICEVOX 音声読み上げ（検索して複数モデルを管理）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorResource(id = R.color.text_primary)
                )
                Text(
                    text = state.summaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary)
                )

                // ── .vvm 単位のダウンロード / 削除（含まれる話者を表示） ─────────────
                val voicevoxManagerForList = (requireContext().applicationContext as MyApplication)
                    .getVoicevoxManager()
                OutlinedTextField(
                    value = voicevoxSearchQuery,
                    onValueChange = { voicevoxSearchQuery = it },
                    label = { Text("話者を検索") },
                    placeholder = { Text("例: ずんだもん, めたん") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                val q = voicevoxSearchQuery.trim()
                val entries = VoicevoxManager.modelCatalog.filter { entry ->
                    q.isEmpty() || entry.styles.any {
                        it.speakerName.contains(q, ignoreCase = true) ||
                            it.styleName.contains(q, ignoreCase = true)
                    }
                }
                if (entries.isEmpty()) {
                    Text(
                        text = "該当する話者が見つかりません",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_secondary)
                    )
                }
                entries.forEach { entry ->
                    val installed = voicevoxManagerForList.isModelInstalled(entry.fileName)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.speakerNames.joinToString("・"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${entry.category.label} · ${entry.styles.size}スタイル · ${entry.fileName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorResource(id = R.color.text_secondary)
                            )
                        }
                        if (installed) {
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    val deleted = voicevoxManagerForList.deleteModel(entry.fileName)
                                    toast(if (deleted) "${entry.fileName} を削除しました" else "削除に失敗しました")
                                    ttsVoiceRevision++
                                    refreshVoicevoxState()
                                }
                            ) { Text("削除") }
                        } else {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = { voicevoxLicensePendingStyleId = entry.styles.first().styleId }
                            ) { Text("ダウンロード") }
                        }
                    }
                }

                if (busy) {
                    Text(
                        text = if (voicevoxInitializing) "音声エンジンを初期化しています..." else "ダウンロード中（進捗は「ダウンロード」タブ）",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.primary)
                    )
                }

                // ── クレジット表記 ─────────────────────────────
                Divider(color = colorResource(id = R.color.border))
                Text(
                    text = "クレジット表記",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colorResource(id = R.color.text_secondary)
                )
                Text(
                    text = state.creditLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_primary)
                )
                Text(
                    text = "生成した音声を公開・配布する場合は上記クレジットの表記が必要です。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary)
                )
                state.licenseNote?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_primary)
                    )
                }
                TextButton(
                    onClick = {
                        if (!com.nezumi_ai.utils.ExternalLinkOpener.openUrl(
                                requireContext(),
                                state.licenseUrl
                            )
                        ) {
                            toast("利用規約を開けませんでした")
                        }
                    }
                ) {
                    Text("利用規約を開く")
                }
            }
        }
    }


    @Composable
    private fun TabButton(
        text: String,
        selected: Boolean,
        onClick: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        Card(
            modifier = modifier
                .height(40.dp)
                .clickable(onClick = onClick),
            colors = CardDefaults.cardColors(
                containerColor = if (selected) {
                    colorResource(id = R.color.primary)
                } else {
                    colorResource(id = R.color.primary_light)
                }
            ),
            elevation = CardDefaults.cardElevation(
                defaultElevation = if (selected) 4.dp else 0.dp
            )
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = text,
                    color = if (selected) {
                        colorResource(id = R.color.nezumi_on_primary)
                    } else {
                        colorResource(id = R.color.text_secondary)
                    },
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
    
    
    // ─── クラウドモデル管理 (追加/編集/削除をモーダルで行う) ────────────────

    /** 追加/編集モーダルの状態。null のときは非表示。 */
    internal var cloudDialogState by mutableStateOf<CloudDialogState?>(null)

    internal data class CloudDialogState(
        /** 編集対象の modelId。null のときは新規追加。 */
        val editingModelId: String? = null,
        val provider: CloudApiKeyStore.Provider = CloudApiKeyStore.Provider.LM_STUDIO,
        val modelName: String = "",
        val apiKey: String = "",
        val baseUrl: String = "",
        /** ローカル系: サーバーから取得したモデル一覧。 */
        val fetchedModels: List<String> = emptyList(),
        val fetchingModels: Boolean = false,
        val providerDropdownExpanded: Boolean = false,
        val modelDropdownExpanded: Boolean = false,
        val errorMessage: String? = null
    )

    /** 登録済みクラウドモデルの一覧。再読み込みは revision をインクリメントして行う。 */
    internal var cloudModelsRevision by mutableStateOf(0)
    private val registeredCloudModels: List<String>
        get() = CloudUserModelRegistry.listForContext(requireContext())


    @Composable
    private fun BuiltInModelsCard() {
        Text(
            text = "組み込みモデル",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (model in ModelFileManager.LocalModel.entries) {
                if (model == ModelFileManager.LocalModel.GEMMA3N_2B ||
                    model == ModelFileManager.LocalModel.GEMMA3N_4B
                ) continue // Gemma 3n は UI 一覧から除外
                val state = modelStates[model] ?: continue
                val modelKey = "builtin_${model.name}"
                val isExpanded = expandedModelKey == modelKey
                
                // ストレージ判定
                val sizeBytes = getModelSizeBytes(model)
                val resourceCheck = ModelFileManager.checkDownloadResources(requireContext(), sizeBytes, preloadMemoryWarningThresholdPercent, modelIdentifier = ModelFileManager.modelFileName(model))
                
                ModelAccordionItem(
                    title = state.title,
                    status = state.status,
                    isExpanded = isExpanded,
                    onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                    onDownload = { onBuiltinDownloadButtonClicked(model) },
                    onDelete = { deleteBuiltinModel(model) },
                    isDownloading = state.isDownloading,
                    isDownloaded = state.isDownloaded,
                    progress = state.progress,
                    progressText = state.progressText,
                    isMemoryLow = state.memoryWarning != null,
                    isStorageLow = resourceCheck.isStorageLow,
                    fileSizeLabel = formatBytes(sizeBytes),
                    speedInfo = activeDownloadSpeeds[model.name],
                    isPaused = state.isPaused,
                    onPause = {
                        ModelDownloadWorker.pause(requireContext(), model)
                        toast("一時停止しました。再開時は続きからダウンロードします")
                    }
                )
            }
        }
    }
    
    @Composable
    private fun CustomModelsCard() {
        if (importedTasks.isEmpty()) return
        
        Text(
            text = stringResource(id = R.string.model_settings_custom_models),
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 8.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (model in importedTasks) {
                val modelKey = "imported_${model.path}"
                val isExpanded = expandedModelKey == modelKey
                ImportedModelAccordionItem(
                    model = model,
                    isExpanded = isExpanded,
                    onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                    onDelete = { deleteImportedModel(model) }
                )
            }
        }
    }
    
    @Composable
    private fun EmbeddingModelsCard() {
        val ctx = requireContext()
        val entries = remember { MemoryTextEmbedder.listEmbeddingFileEntries(ctx) }
        val totalSize = entries.sumOf { it.sizeBytes }
        val isReady = MemoryTextEmbedder.hasEmbeddingFiles(ctx)

        Text(
            text = "埋め込みモデル（メモリ検索用）",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 8.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "static-embedding-japanese",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
 text = if (isReady) "利用可能"else "未ダウンロード",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isReady) colorResource(id = R.color.primary)
                        else colorResource(id = R.color.text_secondary)
                    )
                }
                if (entries.isEmpty()) {
                    Text(
                        text = "メモリ機能利用時に自動ダウンロードされます",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_secondary)
                    )
                } else {
                    entries.forEach { entry ->
                        Text(
                            text = "${entry.fileName}: ${formatBytes(entry.sizeBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                    }
                    Text(
                        text = "合計: ${formatBytes(totalSize)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colorResource(id = R.color.text_primary)
                    )
                }
            }
        }
    }

    @Composable
    private fun MmprojFilesCard() {
        // mmproj の追加ボタンは右下 FAB メニュ (ModelAddFabMenu) に集約したため、
        // ここでは既に追加されている mmproj ファイルの一覧のみ表示する。
        // 一覧が 0 件のときは見出しもカードも出さず、モデル一覧を余計に伸ばさないようにする。
        if (importedMmprojTasks.isEmpty()) return

        Text(
            text = "mmproj ファイル",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 8.dp)
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mmproj in importedMmprojTasks) {
                val mmprojKey = "mmproj_${mmproj.path}"
                val isExpanded = expandedModelKey == mmprojKey
                MmprojAccordionItem(
                    model = mmproj,
                    isExpanded = isExpanded,
                    onToggle = { expandedModelKey = if (isExpanded) null else mmprojKey },
                    onDelete = {
                        val result = ModelFileManager.deleteImportedTask(requireContext(), mmproj.path)
                        result.onSuccess {
                            toast("mmproj ファイルを削除しました")
                            refreshImportedTasks()
                            expandedModelKey = null
                        }.onFailure {
                            toast("削除に失敗しました: ${it.message}")
                        }
                    }
                )
            }
        }
    }
    
    @Composable
    private fun LocalModelAddCard() {
        Text(
            text = stringResource(id = R.string.model_settings_add_models_title),
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 8.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.primary_light)
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(id = R.string.model_settings_local_import_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary)
                )
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { importTaskLauncher.launch(arrayOf("*/*")) }
                ) {
                    Text(stringResource(id = R.string.model_settings_local_import_button))
                }
                // GGUF インポートと同じカード内にクラウドモデル追加ボタンを配置
                Text(
                    text = stringResource(id = R.string.cloud_models_screen_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary)
                )
                Button(
                    onClick = { cloudDialogState = CloudDialogState() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                ) {
                    Text(stringResource(id = R.string.cloud_models_entry_button), fontSize = 12.sp)
                }
            }
        }
    }
    
    @Composable
    private fun DownloadedImageModelsCard() {
        Text(
            text = "ダウンロード済みモデル",
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(id = R.color.text_secondary),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        
        if (sdModels.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = colorResource(id = R.color.primary_light)
                )
            ) {
                Text(
                    text = "上記の「リポジトリ」カードからダウンロードできます",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary),
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (model in sdModels) {
                    val modelKey = "sd_${model.path}"
                    val isExpanded = expandedModelKey == modelKey
                    ImageModelAccordionItem(
                        model = model,
                        isExpanded = isExpanded,
                        onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                        onDelete = {
                            val dir = File(model.path)
                            val deleted = dir.deleteRecursively()
                            if (deleted) {
                                toast("削除しました")
                                refreshSdModels()
                                expandedModelKey = null
                            } else {
                                toast("削除に失敗しました")
                            }
                        }
                    )
                }
            }
        }
    }

    @Composable
    private fun ImageModelsDialogContent() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colorResource(id = R.color.bg_session_list))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { imageModelsDialogVisible = false }) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_back),
                        contentDescription = "戻る",
                        tint = colorResource(id = R.color.text_primary)
                    )
                }
                Text(
                    text = "画像生成モデル",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colorResource(id = R.color.text_primary),
                    fontWeight = FontWeight.Bold
                )
            }
            
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = imageModelSearchQuery,
                onValueChange = { imageModelSearchQuery = it },
                label = { Text("検索") },
                singleLine = true
            )
            
            if (imageModelsLoading) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SvgSpinner(modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("モデル一覧を取得中...")
                }
            } else {
                val filtered = availableImageModels.filter {
                    imageModelSearchQuery.isBlank() || 
                    it.displayName.contains(imageModelSearchQuery, ignoreCase = true) ||
                    it.name.contains(imageModelSearchQuery, ignoreCase = true)
                }
                
                Text(
                    text = "${filtered.size}件のモデル",
                    color = colorResource(id = R.color.text_secondary),
                    style = MaterialTheme.typography.bodySmall
                )
                
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered, key = { it.id }) { model ->
                        ImageModelCard(model)
                    }
                }
            }
        }
    }
    
    @Composable
    private fun ImageModelCard(model: com.nezumi_ai.data.inference.ImageModel) {
        val isDownloading = downloadingImageModelIds.contains(model.id)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.primary_light)
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(text = model.displayName, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "${formatBytes(model.size)} · ${model.backend.uppercase()}",
                    color = colorResource(id = R.color.text_secondary),
                    style = MaterialTheme.typography.bodySmall
                )
                if (MemoryObserver.isMemoryLowForFileSize(requireContext(), model.size, preloadMemoryWarningThresholdPercent, useAvailable = false)) {
                    Text(
 text = "メモリ不足",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                model.variant?.let { variant ->
                    Text(
                        text = variant,
                        color = colorResource(id = R.color.text_secondary),
                        style = MaterialTheme.typography.bodySmall
                    )

                }
                Button(
                    onClick = { requestImageModelDownload(model) },
                    enabled = !isDownloading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isDownloading) "ダウンロード中..." else "ダウンロード")
                }
            }
        }
    }

    /** ダウンロードボタン押下時のエントリポイント。即ダウンロードせず、まずライセンス確認ダイアログを開く。 */
    private fun requestImageModelDownload(model: com.nezumi_ai.data.inference.ImageModel) {
        imageLicensePendingModel = model
        imageLicenseInfo = null
        imageLicenseLoading = true
        viewLifecycleOwner.lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                com.nezumi_ai.data.inference.ImageModelBrowser.fetchLicenseInfo(requireContext(), model.repo)
            }
            // ダイアログを閉じた後に結果が返ってきた場合は無視する（別モデルに切り替わっている可能性があるため）
            if (imageLicensePendingModel?.id == model.id) {
                imageLicenseInfo = info
                imageLicenseLoading = false
            }
        }
    }

    /** ライセンス確認ダイアログで「同意してダウンロード」が押された時。 */
    internal fun confirmImageModelDownload() {
        val model = imageLicensePendingModel ?: return
        imageLicensePendingModel = null
        imageLicenseInfo = null
        imageLicenseLoading = false
        downloadImageModel(model)
    }

    /** ライセンス確認ダイアログで「キャンセル」が押された時、または閉じた時。 */
    internal fun dismissImageLicenseDialog() {
        imageLicensePendingModel = null
        imageLicenseInfo = null
        imageLicenseLoading = false
    }


    @Composable
    private fun ModelListCard() {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.primary_light)
            )
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = "モデル", fontWeight = FontWeight.Bold)

                // 追加モデル ダウンロード中
                if (hfQueuedDownloads.isNotEmpty()) {
                    Text(
                        text = "追加モデル ダウンロード中",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorResource(id = R.color.text_secondary),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 300.dp)) {
                        items(hfQueuedDownloads, key = { "${it.modelId}/${it.filePath}" }) { item ->
                            val speedKey = "${item.modelId}/${item.filePath.substringAfterLast('/')}"
                            val speedInfo = activeDownloadSpeeds[speedKey]
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = colorResource(id = R.color.surface_card)
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(text = item.modelId, fontWeight = FontWeight.SemiBold)
                                    Text(text = item.filePath, color = colorResource(id = R.color.text_secondary), style = MaterialTheme.typography.bodySmall)
                                    if (item.totalBytes > 0L) {
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth(),
                                            progress = { item.progress },
                                            color = colorResource(id = R.color.primary),
                                            trackColor = colorResource(id = R.color.context_meter_track)
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth(),
                                            color = colorResource(id = R.color.primary),
                                            trackColor = colorResource(id = R.color.context_meter_track)
                                        )
                                    }
                                    Text(text = item.statusText, color = colorResource(id = R.color.text_secondary), style = MaterialTheme.typography.bodySmall)
                                    // 各カードに通信速度と残り時間を表示
                                    speedInfo?.let { info ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = String.format("%.1f MB/s", info.speedMbps),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorResource(id = R.color.primary),
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (info.estimatedRemainingSec > 0) {
                                                Text(
                                                    text = formatRemainingTime(info.estimatedRemainingSec),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colorResource(id = R.color.text_secondary)
                                                )
                                            }
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                        if (item.isActive) {
                                            TextButton(onClick = {
                                                ModelDownloadWorker.pauseCustomHf(
                                                    requireContext(),
                                                    item.modelId,
                                                    item.filePath
                                                )
                                                toast("一時停止しました。再開時は続きからダウンロードします")
                                            }) { Text("一時停止") }
                                        } else if (item.isPaused) {
                                            TextButton(onClick = {
                                                ModelDownloadWorker.enqueueCustomHf(
                                                    requireContext(),
                                                    item.modelId,
                                                    item.filePath
                                                )
                                            }) { Text("再開") }
                                        }
                                        if (item.isActive || item.isPaused) {
                                            TextButton(onClick = {
                                                ModelDownloadWorker.cancelCustomHf(
                                                    requireContext(),
                                                    item.modelId,
                                                    item.filePath
                                                )
                                            }) { Text("キャンセル") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                
                // 画像生成モデル ダウンロード中
                if (imageModelDownloadStates.isNotEmpty()) {
                    Text(
                        text = "画像生成モデル ダウンロード中",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorResource(id = R.color.text_secondary),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 300.dp)) {
                        items(imageModelDownloadStates, key = { it.modelId }) { item ->
                            ModelDownloadProgressCard(
                                item,
                                onPause = {
                                    ModelDownloadWorker.pauseImageModel(requireContext(), item.modelId)
                                    toast("一時停止しました。再開時は続きからダウンロードします")
                                },
                                onCancel = {
                                    ModelDownloadWorker.cancelImageModel(requireContext(), item.modelId)
                                }
                            )
                        }
                    }
                }

                safetyModelDownloadState?.let { item ->
                    Text(
                        text = "セーフティモデル ダウンロード中",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorResource(id = R.color.text_secondary),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    ModelDownloadProgressCard(item)
                }

                // 組み込みモデル
                Text(
                    text = "組み込みモデル",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorResource(id = R.color.text_secondary),
                    modifier = Modifier.padding(top = 4.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (model in ModelFileManager.LocalModel.entries) {
                        if (model == ModelFileManager.LocalModel.GEMMA3N_2B ||
                            model == ModelFileManager.LocalModel.GEMMA3N_4B
                        ) continue // Gemma 3n は UI 一覧から除外
                        val state = modelStates[model] ?: continue
                        val modelKey = "builtin_${model.name}"
                        val isExpanded = expandedModelKey == modelKey
                        val sizeBytes = getModelSizeBytes(model)
                        ModelAccordionItem(
                            title = state.title,
                            status = state.status,
                            isExpanded = isExpanded,
                            onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                            onDownload = { onBuiltinDownloadButtonClicked(model) },
                            onDelete = { deleteBuiltinModel(model) },
                            isDownloading = state.isDownloading,
                            isDownloaded = state.isDownloaded,
                            progress = state.progress,
                            progressText = state.progressText,
                            fileSizeLabel = formatBytes(sizeBytes),
                            speedInfo = activeDownloadSpeeds[model.name],
                            isPaused = state.isPaused,
                            onPause = {
                                ModelDownloadWorker.pause(requireContext(), model)
                                toast("一時停止しました。再開時は続きからダウンロードします")
                            }
                        )
                    }
                }

                // SDモデル
                if (sdModels.isNotEmpty()) {
                    Text(
                        text = "画像生成モデル (MNN)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorResource(id = R.color.text_secondary),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (model in sdModels) {
                            val modelKey = "sd_${model.path}"
                            val isExpanded = expandedModelKey == modelKey
                            ImageModelAccordionItem(
                                model = model,
                                isExpanded = isExpanded,
                                onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                                onDelete = {
                                    val dir = File(model.path)
                                    val deleted = dir.deleteRecursively()
                                    if (deleted) {
                                        toast("削除しました")
                                        refreshSdModels()
                                        expandedModelKey = null
                                    } else {
                                        toast("削除に失敗しました")
                                    }
                                },
                                onProbe = if (com.nezumi_ai.BuildConfig.DEBUG) {
                                    { probeMnnSdIo(model.path) }
                                } else {
                                    null
                                },
                                probeRunning = sdModelProbePath == model.path
                            )
                        }
                    }
                } else {
                    Text(
                        text = stringResource(id = R.string.model_settings_image_generation_section),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorResource(id = R.color.text_secondary),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(
                        text = stringResource(id = R.string.model_settings_image_generation_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_secondary)
                    )
                }

                // インポートされたモデル
                if (importedTasks.isNotEmpty()) {
                    Text(
                        text = stringResource(id = R.string.model_settings_imported_models_section),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorResource(id = R.color.text_secondary),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (model in importedTasks) {
                            val modelKey = "imported_${model.path}"
                            val isExpanded = expandedModelKey == modelKey
                            ImportedModelAccordionItem(
                                model = model,
                                isExpanded = isExpanded,
                                onToggle = { expandedModelKey = if (isExpanded) null else modelKey },
                                onDelete = { deleteImportedModel(model) }
                            )
                        }
                    }
                }

                // mmprojファイル管理
                Text(
                    text = stringResource(id = R.string.model_settings_mmproj_file_management),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorResource(id = R.color.text_secondary),
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "ビジョン・オーディオ処理用の投影ファイル（マルチモーダル）",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(id = R.color.text_secondary),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                
                if (importedMmprojTasks.isEmpty()) {
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { importTaskLauncher.launch(arrayOf("*/*")) }
                    ) {
                        Text("mmproj ファイルを追加")
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (mmproj in importedMmprojTasks) {
                            val mmprojKey = "mmproj_${mmproj.path}"
                            val isExpanded = expandedModelKey == mmprojKey
                            MmprojAccordionItem(
                                model = mmproj,
                                isExpanded = isExpanded,
                                onToggle = { expandedModelKey = if (isExpanded) null else mmprojKey },
                                onDelete = {
                                    val result = ModelFileManager.deleteImportedTask(requireContext(), mmproj.path)
                                    result.onSuccess {
                                        toast("mmproj ファイルを削除しました")
                                        refreshImportedTasks()
                                        expandedModelKey = null
                                    }.onFailure {
                                        toast("削除に失敗しました: ${it.message}")
                                    }
                                }
                            )
                        }
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { importTaskLauncher.launch(arrayOf("*/*")) }
                        ) {
                            Text("+ 追加")
                        }
                    }
                }
            }
        }
    }

    /** おすすめ GGUF を Gemma と同じ enqueueCustomHf + DLタブ経路で開始する。 */
    private fun onRecommendedGgufDownloadClicked(entry: RecommendedModelCatalog.Entry) {
        val repo = entry.hfRepo ?: return
        val file = entry.hfFile ?: return
        val state = recommendedGgufStates[entry.id] ?: return
        if (state.isDownloading) {
            ModelDownloadWorker.cancelCustomHf(requireContext(), repo, file)
            toast(getString(R.string.model_download_paused_toast))
            return
        }
        val enqueued = ModelDownloadWorker.enqueueCustomHf(requireContext(), repo, file)
        if (enqueued) {
            if (hfQueuedDownloads.none { it.modelId == repo && it.filePath == file }) {
                hfQueuedDownloads = hfQueuedDownloads + HfQueuedDownloadUiState(
                    modelId = repo,
                    filePath = file,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    statusText = getString(R.string.model_download_queued),
                    isActive = true
                )
            }
            state.isDownloading = true
            state.isDownloaded = false
            state.status = getString(R.string.setup_downloading_status)
            state.progress = 0f
            toast(getString(R.string.model_download_queued_named, entry.displayName))
        } else {
            toast(getString(R.string.model_download_already_running))
        }
    }

    private fun refreshRecommendedGgufStatus(entry: RecommendedModelCatalog.Entry? = null) {
        val targets = entry?.let { listOf(it) }
            ?: RecommendedModelCatalog.recommended().filter { it.engine == RecommendedModelCatalog.Engine.GGUF }
        targets.forEach { e ->
            val repo = e.hfRepo ?: return@forEach
            val file = e.hfFile ?: return@forEach
            val state = recommendedGgufStates[e.id] ?: return@forEach
            val local = ModelFileManager.huggingFaceImportedFile(requireContext(), repo, file)
            val downloaded = local.isFile && local.canRead() && local.length() > 0L
            state.isDownloaded = downloaded
            if (!state.isDownloading) {
                state.status = if (downloaded) {
                    getString(R.string.setup_ready_status)
                } else {
                    getString(R.string.setup_not_acquired_status)
                }
                state.progress = 0f
                state.progressText = ""
            }
            val partial = java.io.File("${local.absolutePath}.download")
            state.isPaused = !downloaded && !state.isDownloading && partial.exists() && partial.length() > 0L
        }
    }

    /** おすすめ GGUF の WorkManager 進捗をカード状態に反映（DLタブは既存 observeCustomHf が担当）。 */
    private fun observeRecommendedGgufWork() {
        WorkManager.getInstance(requireContext())
            .getWorkInfosByTagLiveData(ModelDownloadWorker.TAG_HF_CUSTOM_DOWNLOAD)
            .observe(viewLifecycleOwner) { infos ->
                RecommendedModelCatalog.recommended()
                    .filter { it.engine == RecommendedModelCatalog.Engine.GGUF }
                    .forEach { entry ->
                        val repo = entry.hfRepo ?: return@forEach
                        val file = entry.hfFile ?: return@forEach
                        val state = recommendedGgufStates[entry.id] ?: return@forEach
                        val workName = ModelDownloadWorker.customWorkName(repo, file)
                        val info = infos.firstOrNull { wi ->
                            // unique work name は直接取れないので progress/output の modelId+path で突合
                            val mid = wi.progress.getString(ModelDownloadWorker.KEY_HF_MODEL_ID)
                                ?: wi.outputData.getString(ModelDownloadWorker.KEY_HF_MODEL_ID)
                            val fp = wi.progress.getString(ModelDownloadWorker.KEY_HF_FILE_PATH)
                                ?: wi.outputData.getString(ModelDownloadWorker.KEY_HF_FILE_PATH)
                            mid == repo && fp == file
                        }
                        if (info == null) {
                            // アクティブな work が無ければファイル有無で再判定
                            if (state.isDownloading) {
                                val local = ModelFileManager.huggingFaceImportedFile(requireContext(), repo, file)
                                if (local.isFile && local.length() > 0L) {
                                    state.isDownloading = false
                                    state.isDownloaded = true
                                    state.status = getString(R.string.setup_ready_status)
                                    state.progress = 1f
                                }
                            }
                            return@forEach
                        }
                        when (info.state) {
                            WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                                state.isDownloading = true
                                state.isDownloaded = false
                                val downloaded = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                                val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                                if (total > 0L) {
                                    state.progress = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    state.progressText = "${(state.progress * 100).toInt()}% (${formatBytes(downloaded)} / ${formatBytes(total)})"
                                    state.status = getString(R.string.setup_downloading_status)
                                } else {
                                    state.status = getString(R.string.setup_downloading_status)
                                }
                            }
                            WorkInfo.State.SUCCEEDED -> {
                                state.isDownloading = false
                                state.isDownloaded = true
                                state.progress = 1f
                                state.progressText = ""
                                state.status = getString(R.string.setup_ready_status)
                                refreshImportedTasks()
                            }
                            WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                                state.isDownloading = false
                                refreshRecommendedGgufStatus(entry)
                            }
                            else -> Unit
                        }
                    }
            }
    }

    @Composable
    private fun ModelAccordionItem(
        title: String,
        status: String,
        isExpanded: Boolean,
        onToggle: () -> Unit,
        onDownload: () -> Unit,
        onDelete: () -> Unit,
        isDownloading: Boolean,
        isDownloaded: Boolean,
        progress: Float = 0f,
        progressText: String = "",
        isMemoryLow: Boolean = false,
        isStorageLow: Boolean = false,
        fileSizeLabel: String? = null,
        speedInfo: DownloadSpeedInfo? = null,
        isPaused: Boolean = false,
        engineLabel: String = "LiteRT-LM",
        onPause: (() -> Unit)? = null,
        tagSource: String = ""
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = title, fontWeight = FontWeight.SemiBold)
                        ModelQuantTags(tagSource.ifBlank { title })
                        fileSizeLabel?.let { size ->
                            Text(
                                text = size,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        // メモリ・ストレージ警告ラベルを名前の下に表示
                        if (isMemoryLow || isStorageLow) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 4.dp)
                            ) {
                                if (isMemoryLow && isStorageLow) {
                                    Text(
                                        text = "${stringResource(id = R.string.setup_memory_low)} / ${stringResource(id = R.string.setup_storage_low)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Bold
                                    )
                                } else if (isMemoryLow) {
                                    Text(
                                        text = stringResource(id = R.string.setup_memory_low),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Bold
                                    )
                                } else if (isStorageLow) {
                                    Text(
                                        text = stringResource(id = R.string.setup_storage_low),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        if (!isExpanded) {
                            Text(
                                text = engineLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.primary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    if (!isExpanded && isDownloaded && !isDownloading) {
                        Text(
                            text = stringResource(id = R.string.setup_ready_status),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    } else if (!isExpanded && isDownloading) {
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    } else if (!isExpanded && !isDownloaded) {
                        Text(
                            text = stringResource(id = R.string.setup_not_acquired_status),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
                if (isExpanded) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = engineLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colorResource(id = R.color.primary),
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(text = status, style = MaterialTheme.typography.bodySmall, color = colorResource(id = R.color.text_secondary))
                    if (isDownloading && progressText.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            progress = { progress },
                            color = colorResource(id = R.color.primary),
                            trackColor = colorResource(id = R.color.context_meter_track)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                        // 各カード内に通信速度と残り時間を表示
                        speedInfo?.let { info ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = String.format("%.1f MB/s", info.speedMbps),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorResource(id = R.color.primary),
                                    fontWeight = FontWeight.Bold
                                )
                                if (info.estimatedRemainingSec > 0) {
                                    Text(
                                        text = formatRemainingTime(info.estimatedRemainingSec),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (!isDownloaded || isDownloading) {
                            Button(
                                onClick = onDownload,
                                modifier = Modifier.weight(1f),
                                enabled = !isStorageLow
                            ) {
                                Text(
                                    if (isStorageLow) "容量不足"
                                    else if (isDownloading) "一時停止"
                                    else if (isPaused) "再開 (続きから)"
                                    else "ダウンロード"
                                )
                            }
                        }
                        // Bug fix: 未ダウンロードのモデルにも削除ボタンが表示されていた。
                        //   削除はダウンロード済み (かつダウンロード中でない) ときだけ出す。
                        if (isDownloaded && !isDownloading) {
                            TextButton(
                                onClick = onDelete,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(id = R.string.delete), fontSize = androidx.compose.material3.LocalTextStyle.current.fontSize * 0.8f)
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ImportedModelAccordionItem(
        model: ModelFileManager.ImportedTaskModel,
        isExpanded: Boolean,
        onToggle: () -> Unit,
        onDelete: () -> Unit,
    ) {
        val isGguf = model.path.lowercase().endsWith(".gguf")
        val isLitertlm = model.path.lowercase().let { it.endsWith(".litertlm") || it.endsWith(".task") }
        val ggufMetadataState = ggufCardMetadataStates[model.path]
        val memoryEstimateState = memoryEstimateStates[model.path]
        LaunchedEffect(isExpanded, model.path) {
            if (isExpanded && isGguf && ggufCardMetadataStates[model.path] == null) {
                ggufCardMetadataStates[model.path] = GgufCardMetadataUiState(loading = true)
                val nextState = withContext(Dispatchers.IO) {
                    runCatching {
                        GgufMetadataReader.readSummary(File(model.path))
                    }.fold(
                        onSuccess = {
                            GgufCardMetadataUiState(
                                architecture = it.architecture,
                                parameterCount = it.parameterCount,
                            )
                        },
                        onFailure = {
                            GgufCardMetadataUiState(
                                errorMessage = it.message ?: "GGUF メタデータを読み取れませんでした"
                            )
                        }
                    )
                }
                ggufCardMetadataStates[model.path] = nextState
            }
            if (isExpanded && (isGguf || isLitertlm) && memoryEstimateStates[model.path] == null) {
                memoryEstimateStates[model.path] = MemoryEstimateUiState(loading = true)
                val nextEstimate = withContext(Dispatchers.IO) {
                    // 現在の推論設定で推定する（n_ctx / GPU layers / batch / KV 型）
                    val nCtx = runCatching {
                        settingsRepository.getContextWindowForModel(model.path)
                    }.getOrDefault(4096)
                    val gpuLayers = runCatching {
                        settingsRepository.getLlamaCppGpuLayers()
                    }.getOrDefault(0)
                    val batchSize = runCatching {
                        settingsRepository.getLlamaCppBatchSize()
                    }.getOrDefault(1024)
                    if (isGguf) {
                        val kvNative = PreferencesHelper.getLlamaCppCacheTypeK(requireContext())
                        val kvType = MemoryEstimator.KvCacheType.entries
                            .firstOrNull { it.nativeValue == kvNative }
                            ?: MemoryEstimator.KvCacheType.F16
                        val params = MemoryEstimator.EstimateParams(
                            nCtx = nCtx,
                            nGpuLayers = gpuLayers,
                            nBatch = batchSize,
                            kvCacheType = kvType,
                        )
                        when (val result = MemoryEstimator.estimate(model.path, params)) {
                            is MemoryEstimator.EstimateResult.Success -> {
                                val e = result.estimate
                                MemoryEstimateUiState(
                                    estimatedRam = MemoryEstimator.formatBytes(e.estimatedRamBytes),
                                    details = "KV: ${MemoryEstimator.formatBytes(e.kvCacheBytes)} / Compute: ${MemoryEstimator.formatBytes(e.computeBufferBytes)} / n_ctx: ${e.contextUsed}"
                                )
                            }
                            is MemoryEstimator.EstimateResult.Failure -> {
                                MemoryEstimateUiState(errorMessage = result.reason)
                            }
                        }
                    } else {
                        val params = LitertlmMemoryEstimator.EstimateParams(
                            maxNumTokens = nCtx,
                            withVisionAudio = false,
                        )
                        when (val result = LitertlmMemoryEstimator.estimate(model.path, params)) {
                            is LitertlmMemoryEstimator.EstimateResult.Success -> {
                                val e = result.estimate
                                val kvText = e.kvCacheBytes?.let { LitertlmMemoryEstimator.formatBytes(it) } ?: "不明"
                                val guessedNote = if (e.archParamsGuessed) " (推測)" else ""
                                MemoryEstimateUiState(
                                    estimatedRam = LitertlmMemoryEstimator.formatBytes(e.estimatedRamBytes),
                                    details = "KV: $kvText$guessedNote / Weights: ${LitertlmMemoryEstimator.formatBytes(e.weightsBytes)} / Arch: ${e.architecture}"
                                )
                            }
                            is LitertlmMemoryEstimator.EstimateResult.Failure -> {
                                MemoryEstimateUiState(errorMessage = result.reason)
                            }
                        }
                    }
                }
                memoryEstimateStates[model.path] = nextEstimate
            }
        }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ImportedModelCapabilityStore.resolveDisplayName(
                                requireContext(), model.path, model.shortDisplayName
                            ),
                            fontWeight = FontWeight.SemiBold
                        )
                        ModelQuantTags(model.path)
                        model.hfRepoQualifier?.let { repo ->
                            Text(
                                text = "HF: $repo",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        val fileSize = java.io.File(model.path).length()
                        if (fileSize > 0L) {
                            Text(
                                text = formatBytes(fileSize),
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        // エンジン情報を表示
                        if (!isExpanded) {
                            Text(
 text = " "+ SettingsHelper.inferenceEngineForModel(model.path),
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.primary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    if (!isExpanded) {
                        Text(
 text = "インポート済み",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
                if (isExpanded) {
                    Spacer(modifier = Modifier.height(8.dp))
                    // エンジン情報と種別を展開時に表示
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colorResource(id = R.color.bg_session_list))
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
 text = " "+ SettingsHelper.inferenceEngineForModel(model.path),
                            style = MaterialTheme.typography.labelMedium,
                            color = colorResource(id = R.color.primary),
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "(" + SettingsHelper.importedModelKindLabel(model.path) + ")",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                    }
                    if (isGguf) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colorResource(id = R.color.bg_session_list))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            when {
                                ggufMetadataState?.loading == true -> {
                                    Text(
                                        text = "GGUF メタデータを読み込み中...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                                ggufMetadataState?.errorMessage != null -> {
                                    Text(
                                        text = "GGUF メタデータ: ${ggufMetadataState.errorMessage}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                                ggufMetadataState != null -> {
                                    Text(
                                        text = "アーキテクチャ: ${ggufMetadataState.architecture ?: "不明"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_primary)
                                    )
                                    Text(
                                        text = "パラメータ数: ${formatParameterCount(ggufMetadataState.parameterCount)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_primary)
                                    )
                                }
                            }
                            // メモリ推定表示（GGUF / LiteRT-LM 共通）
                            when {
                                memoryEstimateState?.loading == true -> {
                                    Text(
                                        text = "メモリ推定を計算中...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                                memoryEstimateState?.errorMessage != null -> {
                                    Text(
                                        text = "メモリ推定: ${memoryEstimateState.errorMessage}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                                memoryEstimateState != null -> {
                                    Text(
                                        text = "推定必要RAM: ${memoryEstimateState.estimatedRam ?: "不明"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_primary)
                                    )
                                    memoryEstimateState.details?.let { details ->
                                        Text(
                                            text = details,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colorResource(id = R.color.text_secondary)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (isLitertlm && !isGguf) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colorResource(id = R.color.bg_session_list))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            when {
                                memoryEstimateState?.loading == true -> {
                                    Text(
                                        text = "メモリ推定を計算中...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                                memoryEstimateState?.errorMessage != null -> {
                                    Text(
                                        text = "メモリ推定: ${memoryEstimateState.errorMessage}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_secondary)
                                    )
                                }
                                memoryEstimateState != null -> {
                                    Text(
                                        text = "推定必要RAM: ${memoryEstimateState.estimatedRam ?: "不明"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorResource(id = R.color.text_primary)
                                    )
                                    memoryEstimateState.details?.let { details ->
                                        Text(
                                            text = details,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colorResource(id = R.color.text_secondary)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(text = "追加済みモデル", style = MaterialTheme.typography.bodySmall, color = colorResource(id = R.color.text_secondary))
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TextButton(
                            onClick = { openModelSettingsDialog(model) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("設定", fontSize = androidx.compose.material3.LocalTextStyle.current.fontSize * 0.9f)
                        }
                        TextButton(
                            onClick = onDelete,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(id = R.string.delete), fontSize = androidx.compose.material3.LocalTextStyle.current.fontSize * 0.9f)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MmprojAccordionItem(
        model: ModelFileManager.ImportedTaskModel,
        isExpanded: Boolean,
        onToggle: () -> Unit,
        onDelete: () -> Unit,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = model.shortDisplayName, fontWeight = FontWeight.SemiBold)
                        model.hfRepoQualifier?.let { repo ->
                            Text(
                                text = "HF: $repo",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        val fileSize = File(model.path).length()
                        if (fileSize > 0L) {
                            Text(
                                text = formatBytes(fileSize),
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    if (!isExpanded) {
                        Text(
 text = "mmproj",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
                if (isExpanded) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colorResource(id = R.color.bg_session_list))
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "mmproj",
                            style = MaterialTheme.typography.labelMedium,
                            color = colorResource(id = R.color.primary),
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "(" + SettingsHelper.importedModelKindLabel(model.path) + ")",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "選択済み mmproj ファイルを表示します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_secondary)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onDelete) {
                            Text(stringResource(id = R.string.delete))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ImageModelAccordionItem(
        model: ModelFileManager.ImportedTaskModel,
        isExpanded: Boolean,
        onToggle: () -> Unit,
        onDelete: () -> Unit,
        onProbe: (() -> Unit)? = null,
        probeRunning: Boolean = false
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = model.shortDisplayName, fontWeight = FontWeight.SemiBold)
                        // ★ パフォーマンス修正: walkTopDown はモデルディレクトリ配下の全ファイルを
                        //   再帰列挙してサイズ合計する重い I/O で、再コンポーズのたびに
                        //   メインスレッドで実行されていた（モデル行数分のファイル走査が
                        //   毎フレーム走り、画面スクロールがカクつく原因になっていた）。
                        //   model.path 単位で remember し、行が再利用される限り再計算しない。
                        val modelDir = remember(model.path) { File(model.path) }
                        val dirSize = remember(model.path) {
                            modelDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        }
                        if (dirSize > 0L) {
                            Text(
                                text = formatBytes(dirSize),
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.text_secondary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        if (!isExpanded) {
                            // ★ パフォーマンス修正: listFiles もディレクトリ I/O なので remember で
                            //   キャッシュする（モデル削除直後など、パスが変わったときだけ再評価）。
                            val hasMnn = remember(model.path) {
                                modelDir.listFiles()?.any { it.name.endsWith(".mnn") } == true
                            }
                            val backend = if (hasMnn) "MNN" else "Unknown"
                            Text(
                                text = backend,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorResource(id = R.color.primary),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    if (!isExpanded) {
                        Text(
 text = "DL済み",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorResource(id = R.color.text_secondary),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
                if (isExpanded) {
                    Spacer(modifier = Modifier.height(8.dp))
                    // ★ パフォーマンス修正: 折りたたみ時と同じく、展開時の backend 判定も
                    //   毎回 File/listFiles を生成せず remember でキャッシュする。
                    val hasMnn = remember(model.path) {
                        File(model.path).listFiles()?.any { it.name.endsWith(".mnn") } == true
                    }
                    val backend = if (hasMnn) "MNN" else "Unknown"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colorResource(id = R.color.bg_session_list))
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = backend,
                            style = MaterialTheme.typography.labelMedium,
                            color = colorResource(id = R.color.primary),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "ダウンロード済み",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorResource(id = R.color.text_secondary)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (onProbe != null && hasMnn) {
                            TextButton(
                                onClick = onProbe,
                                enabled = !probeRunning,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (probeRunning) "プローブ中…" else "MNN I/O プローブ")
                            }
                        }
                        TextButton(
                            onClick = onDelete,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("削除")
                        }
                    }
                }
            }
        }
    }

    private fun renderHfTokenState() {
        val token = HfAuthManager.getToken(requireContext())
        hfLinked = token.isNotBlank()
        // Bug fix (検索すると検索画面が閉じる):
        //   ここで検索結果のクリアや hfSearchResultsDialogVisible = false を
        //   行っていたが、searchHfModels() から検索のたびに呼ばれるため、
        //   ログイン済みで前回結果が残っていると再検索の瞬間に画面ごと閉じていた。
        //   トークン状態 (hfLinked) の更新だけに留め、表示フラグと結果リストは
        //   FAB メニュー・戻るボタン・クリアボタン・検索処理本体だけが制御する。
    }

    internal fun logoutHf() {
        HfAuthManager.clearToken(requireContext())
        renderHfTokenState()
        toast("ログアウトしました")
    }

    /** 追加済みモデルの検索クエリに一致するか。空クエリなら常に true。 */
    private fun matchesImportedSearch(vararg names: String): Boolean {
        val q = importedSearchQuery.trim()
        return q.isEmpty() || names.any { it.contains(q, ignoreCase = true) }
    }

    private fun deleteBuiltinModel(model: ModelFileManager.LocalModel) {
        val ok = ModelFileManager.deleteModel(requireContext(), model)
        toast(if (ok) getString(R.string.common_deleted) else getString(R.string.common_delete_failed))
        refreshModelStatus(model)
        expandedModelKey = null
        if (ok) {
            // モデル削除 = プリセットの孤児掃除。
            // - 既存の plain プリセット（旧仕様で自動生成・ロック済み）は DB から除去。
            // - ユーザーが作成した通常のプリセットは削除せず、
            //   削除済みモデルを指していた model_id を未選択状態にクリアする。
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                presetRepository.ensurePlainPresetsForDownloadedModels()
            }
        }
    }

    private fun deleteImportedModel(model: ModelFileManager.ImportedTaskModel) {
        val result = ModelFileManager.deleteImportedTask(requireContext(), model.path)
        result.onSuccess {
            ImportedModelCapabilityStore.clear(requireContext(), model.path)
            PromptTemplateStore.clear(requireContext(), model.path)
            toast(getString(R.string.common_deleted))
            refreshImportedTasks()
            expandedModelKey = null
            // モデル削除 = プリセットの孤児掃除。
            // - 既存の plain プリセット（旧仕様で自動生成・ロック済み）は DB から除去。
            // - ユーザーが作成した通常のプリセットは削除せず、
            //   削除済みモデルを指していた model_id を未選択状態にクリアする。
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                presetRepository.ensurePlainPresetsForDownloadedModels()
            }
        }.onFailure {
            toast(getString(R.string.common_delete_failed) + ": ${it.message}")
        }
    }

    internal fun refreshImportedTasks() {
        Log.d("ModelSettings", "refreshImportedTasks: called")
        importedTasks = ModelFileManager.listImportedTaskModels(requireContext())
        importedMmprojTasks = ModelFileManager.listImportedMmprojModels(requireContext())
        val validImportedPaths = importedTasks.mapTo(mutableSetOf()) { it.path }
        ggufCardMetadataStates.keys
            .toList()
            .filter { it !in validImportedPaths }
            .forEach { ggufCardMetadataStates.remove(it) }
        refreshSdModels()
        Log.d("ModelSettings", "refreshImportedTasks: completed, sdModels.size=${sdModels.size}")
    }

    internal fun loadImageModels() {
        imageModelsLoading = true
        imageModelsError = null
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.nezumi_ai.data.inference.ImageModelBrowser.fetchAvailableModels(requireContext())
            }
            result.onSuccess { models ->
                if (models.isEmpty() && com.nezumi_ai.data.inference.ImageModelBrowser.hasAuthError()) {
                    // トークンが失効/無効な場合、リポジトリ取得が全滅して 0 件になり得る。
                    // 「0件のモデル」という紛らわしい表示ではなく、再ログインを促す。
                    imageModelsError = "HuggingFaceの認証が切れているため、モデル一覧を取得できませんでした。設定からHuggingFaceに再ログインしてください。"
                    renderHfTokenState()
                } else {
                    availableImageModels = models
                    imageModelsDialogVisible = true
                }
            }.onFailure { e ->
                imageModelsError = "取得失敗: ${e.message}"
            }
            imageModelsLoading = false
        }
    }

    private fun probeMnnSdIo(modelPath: String) {
        sdModelProbePath = modelPath
        viewLifecycleOwner.lifecycleScope.launch {
            val module = com.nezumi_ai.sd.MnnSdModule(requireContext())
            try {
                if (!module.isNativeAvailable()) {
                    toast("mnn_sd_jni が未ロードです。scripts/build_mnn_android.ps1 を実行してください")
                    return@launch
                }
                val result = module.probeModelDirectory(modelPath)
                Log.i("MnnSdModule", result.summary())
                val reportFile = File(requireContext().filesDir, "mnn_sd_probe_last.txt")
                withContext(Dispatchers.IO) {
                    reportFile.writeText(result.summary())
                }
                if (result.ok) {
                    toast("プローブ完了 (${result.logs.size} files)。logcat / ${reportFile.name} を確認")
                } else {
                    toast("プローブ失敗: ${result.errors.firstOrNull() ?: "unknown"}")
                }
            } finally {
                sdModelProbePath = null
                module.cleanup()
            }
        }
    }
    
    private fun downloadImageModel(model: com.nezumi_ai.data.inference.ImageModel) {
        val workName = "image_model_download_${model.id}"
        Log.d("ModelSettings", "downloadImageModel: id=${model.id}, name=${model.name}, displayName=${model.displayName}, url=${model.downloadUrl}")
        val enqueued = ModelDownloadWorker.enqueueImageModel(requireContext(), model.id, model.downloadUrl, model.fileName, model.id)
        if (enqueued) {
            downloadingImageModelIds = downloadingImageModelIds + model.id
            ModelDownloadWorker.enqueueSafetyModel(requireContext())
            toast("ダウンロードを開始しました")
        } else {
            ModelDownloadWorker.enqueueSafetyModel(requireContext())
            toast("すでにダウンロード中です")
        }
    }
    
    private fun refreshSdModels() {
        val models = mutableListOf<ModelFileManager.ImportedTaskModel>()
        val sdModelsDir = File(requireContext().filesDir, "sd_models")
        Log.d("ModelSettings", "refreshSdModels: sdModelsDir=${sdModelsDir.absolutePath}, exists=${sdModelsDir.exists()}")
        if (sdModelsDir.exists() && sdModelsDir.isDirectory) {
            val dirs = sdModelsDir.listFiles()
            Log.d("ModelSettings", "refreshSdModels: found ${dirs?.size ?: 0} items")
            dirs?.forEach { modelDir ->
                Log.d("ModelSettings", "refreshSdModels: checking ${modelDir.name}, isDir=${modelDir.isDirectory}")
                if (!modelDir.isDirectory) return@forEach

                val resolvedDir = SdModelLayout.findUsableModelDir(modelDir)
                val validation = SdModelLayout.validate(modelDir)
                Log.d(
                    "ModelSettings",
                    "refreshSdModels: ${modelDir.name} usable=${validation.isUsable}, reason=${validation.reason}, resolved=${resolvedDir?.absolutePath}"
                )
                if (resolvedDir != null) {
                    models.add(ModelFileManager.ImportedTaskModel(
                        path = resolvedDir.absolutePath,
                        fileNameStem = modelDir.name,
                        shortDisplayName = modelDir.name,
                        hfRepoQualifier = null
                    ))
                    Log.d("ModelSettings", "refreshSdModels: added ${modelDir.name} (path=${resolvedDir.absolutePath})")
                }
            }
        }
        Log.d("ModelSettings", "refreshSdModels: total models found = ${models.size}")
        sdModels = models
    }

    internal fun searchHfModels() {
        val query = hfSearchQuery.trim()
        if (query.isBlank()) {
            hfSearchError = "検索ワードを入力してください"
            hfSearchResults = emptyList()
            return
        }
        // 検索前に最新のトークン状態を確認
        renderHfTokenState()
        
        hfSearchLoading = true
        hfHasSearched = true
        hfSearchError = null
        hfSearchNextPageUrl = null
        viewLifecycleOwner.lifecycleScope.launch {
            val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
            val url = "https://huggingface.co/api/models?search=$encodedQuery&sort=downloads&direction=-1&limit=20&full=true"
            val result = withContext(Dispatchers.IO) {
                ModelFileManager.searchHuggingFaceModelsNextPage(requireContext(), url)
            }
            result.onSuccess { (list, nextUrl) ->
                hfSearchResults = list
                hfSearchNextPageUrl = nextUrl
                hfSearchError = if (list.isEmpty()) "検索結果がありませんでした" else null
                // Bug fix (検索ボタンを押すと検索画面が閉じる):
                //   旧実装はカード内検索だったため結果が出た瞬間に結果ページへ
                //   遷移 (hfSearchResultsDialogVisible = true) させていたが、
                //   現在はこのページ自体が検索画面なので、0件ヒットや失敗時に
                //   false を代入すると画面ごと閉じてしまう。表示フラグは
                //   FAB メニューと戻るボタンだけが制御し、ここでは触らない。
            }.onFailure {
                hfSearchResults = emptyList()
                hfSearchNextPageUrl = null
                hfSearchError = "検索失敗: ${it.message}"
            }
            hfSearchLoading = false
        }
    }

    internal fun loadMoreHfResults(nextUrl: String) {
        if (hfSearchLoadingMore) return
        hfSearchLoadingMore = true
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ModelFileManager.searchHuggingFaceModelsNextPage(requireContext(), nextUrl)
            }
            result.onSuccess { (list, newNextUrl) ->
                hfSearchResults = hfSearchResults + list
                hfSearchNextPageUrl = newNextUrl
            }.onFailure {
                // 追加読み込み失敗は静かに無視（次回スクロール時に再試行可能）
                hfSearchNextPageUrl = null
            }
            hfSearchLoadingMore = false
        }
    }

    internal fun openHfFilePicker(result: ModelFileManager.HfModelSearchResult) {
        hfFilePickerModel = result
        hfFilePickerLoading = true
        hfFilePickerFiles = emptyList()
        hfMmprojCandidates = emptyList()
        hfReadmeText = null
        hfReadmeError = null
        hfReadmeLoading = false
        viewLifecycleOwner.lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) {
                ModelFileManager.listHuggingFaceDownloadableFiles(requireContext(), result.id)
            }
            files.onSuccess { all ->
                // mmproj ファイルとメインモデルを分離
                val mmprojFiles = all.filter { f ->
                    val lower = f.path.lowercase()
                    lower.contains("mmproj") && (lower.endsWith(".gguf") || lower.endsWith(".mmproj"))
                }
                val mainFiles = all.filter { f ->
                    val lower = f.path.lowercase()
                    !lower.contains("mmproj")
                }
                hfFilePickerFiles = mainFiles
                hfMmprojCandidates = mmprojFiles
            }.onFailure {
                hfFilePickerFiles = emptyList()
                hfMmprojCandidates = emptyList()
                toast("ファイル一覧取得に失敗: ${it.message}")
            }
            hfFilePickerLoading = false
        }
        fetchHfReadme(result.id)
    }

    internal fun fetchHfReadme(modelId: String) {
        hfReadmeText = null
        hfReadmeError = null
        hfReadmeLoading = true
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ModelFileManager.fetchHuggingFaceReadme(requireContext(), modelId)
            }
            result.onSuccess {
                hfReadmeText = it.ifBlank { "README は空です" }
            }.onFailure {
                hfReadmeError = "README 取得失敗: ${it.message}"
            }
            hfReadmeLoading = false
        }
    }

    internal fun dialogTemplateDeclaresThinking(): Boolean {
        val template = when (capabilityDialogTemplateMode) {
            PromptTemplateStore.MODE_CUSTOM -> capabilityDialogTemplateCustom
            else -> capabilityDialogCachedAutoTemplate
        }
        return com.nezumi_ai.data.inference.prompt.ModelNameHeuristics
            .templateDeclaresThinking(template.orEmpty())
    }

    private fun openModelSettingsDialog(model: ModelFileManager.ImportedTaskModel) {
        // 初期値ロード中は自動保存を流さない (state の初期化自体で保存されるのを防ぐ)。
        modelSettingsAutoSaveSuspended = true
        modelSettingsAutoSaveJob?.cancel()
        modelSettingsAutoSaveJob = null

        val caps = ImportedModelCapabilityStore.get(requireContext(), model.path)
        capabilityDialogImageEnabled = caps.imageEnabled
        capabilityDialogAudioEnabled = caps.audioEnabled
        capabilityDialogThinkingDefined = false
        capabilityDialogCachedAutoTemplate = null
        capabilityDialogToolCallingEnabled = caps.toolCallingEnabled
        capabilityDialogMmprojPath = caps.mmprojPath ?: ""
        capabilityDialogCurrentCapabilities = caps
        settingsDialogDisplayName = caps.displayName ?: model.shortDisplayName
        modelSettingsDialogModel = model
        capabilityDialogRepoMmprojCandidates = emptyList()
        // プロンプトテンプレート選択をロード
        val tplSel = PromptTemplateStore.editableSelection(
            PromptTemplateStore.getSelection(requireContext(), model.path)
        )
        capabilityDialogTemplateMode = tplSel.mode
        capabilityDialogTemplateCustom = tplSel.customTemplate
        capabilityDialogTemplateError = null
        capabilityDialogTemplateExpanded = tplSel.mode != PromptTemplateStore.MODE_AUTO
        viewLifecycleOwner.lifecycleScope.launch {
            val autoTemplate = withContext(Dispatchers.IO) {
                if (model.path.endsWith(".gguf", ignoreCase = true)) {
                    runCatching {
                        GgufMetadataReader.readChatTemplate(File(model.path))
                    }.onFailure { Log.w("ModelSettings", "Failed to read GGUF chat template", it) }
                        .getOrNull()
                } else {
                    null
                }
            }
            if (modelSettingsDialogModel != model) return@launch
            capabilityDialogCachedAutoTemplate = autoTemplate
            val thinkingDefined = dialogTemplateDeclaresThinking()
            capabilityDialogThinkingDefined = thinkingDefined
            capabilityDialogThinkingEnabled = when {
                !thinkingDefined -> false
                ImportedModelCapabilityStore.hasThinkingSetting(requireContext(), model.path) ->
                    caps.thinkingEnabled
                else -> true
            }
            settingsDialogStopTokens = withContext(Dispatchers.IO) {
                if (model.path.lowercase().endsWith(".gguf")) {
                    settingsRepository.getStopTokensForModel(model.path).joinToString(", ")
                } else {
                    ""
                }
            }
            val repoQualifier = model.hfRepoQualifier
            if (repoQualifier != null && model.path.lowercase().endsWith(".gguf")) {
                capabilityDialogRepoMmprojLoading = true
                val hfModelId = withContext(Dispatchers.IO) {
                    ModelFileManager.hfModelIdFromRepoQualifier(repoQualifier)
                }
                if (hfModelId != null) {
                    val result = withContext(Dispatchers.IO) {
                        ModelFileManager.findMmprojCandidates(requireContext(), hfModelId)
                    }
                    capabilityDialogRepoMmprojCandidates = result.getOrNull() ?: emptyList()
                }
                capabilityDialogRepoMmprojLoading = false
            }
            // 初期値ロード完了後にのみ自動保存を解除する。以降のユーザ入力に対して
            // のみ Composable 内の LaunchedEffect が保存をトリガする。
            modelSettingsAutoSaveSuspended = false
        }
    }

    /**
     * 自動保存用。バリデーション失敗時は trace レベルのログのみでサイレントにスキップ。
     * 保存ボタン介しと違い UI フィードバックを出さない (Toast もなし)。
     */
    internal suspend fun autoPersistModelSettingsFromDialog() {
        val model = modelSettingsDialogModel ?: return
        val displayName = settingsDialogDisplayName
        val invalidChars = Regex("[\\\\/:*?\"<>|]")
        if (invalidChars.containsMatchIn(displayName)) return
        if (capabilityDialogTemplateMode == PromptTemplateStore.MODE_CUSTOM) {
            val err = PromptTemplateStore.lintJinjaTemplate(capabilityDialogTemplateCustom)
            if (err != null) {
                capabilityDialogTemplateError = err
                return
            }
        }
        val isGguf = model.path.lowercase().endsWith(".gguf")
        val tokens = settingsDialogStopTokens
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val newCapabilities = ImportedModelCapabilities(
            imageEnabled = capabilityDialogImageEnabled,
            audioEnabled = capabilityDialogAudioEnabled,
            mmprojPath = capabilityDialogMmprojPath.ifBlank { null },
            thinkingEnabled = capabilityDialogThinkingDefined && capabilityDialogThinkingEnabled,
            displayName = displayName.trim().ifBlank { null },
            toolCallingEnabled = capabilityDialogToolCallingEnabled
        )
        // ツール呼び出しの OFF は影響範囲が広いため、確認ダイアログを経由する。
        val requiresConfirmation = capabilityDialogCurrentCapabilities?.toolCallingEnabled == true &&
            !newCapabilities.toolCallingEnabled
        if (requiresConfirmation) {
            val affectedCount = withContext(Dispatchers.IO) {
                presetRepository.countPresetsUsingModelWithToolCallingEnabled(model.path)
            }
            if (affectedCount > 0) {
                toolCallingDisableConfirmModel = model
                toolCallingDisableConfirmNewCapabilities = newCapabilities
                toolCallingDisableConfirmTokens = tokens
                toolCallingDisableConflictCount = affectedCount
                showToolCallingDisableConfirmDialog = true
                return
            }
        }
        try {
            withContext(Dispatchers.IO) {
                ImportedModelCapabilityStore.set(
                    requireContext(),
                    model.path,
                    newCapabilities,
                    persistThinking = capabilityDialogThinkingDefined,
                    persistToolCalling = model.path.endsWith(".task", ignoreCase = true)
                )
                if (isGguf) {
                    settingsRepository.updateStopTokensForModel(model.path, tokens)
                }
                PromptTemplateStore.setSelection(
                    requireContext(),
                    model.path,
                    PromptTemplateStore.TemplateSelection(
                        mode = capabilityDialogTemplateMode,
                        customTemplate = capabilityDialogTemplateCustom
                    )
                )
            }
            capabilityDialogCurrentCapabilities = newCapabilities
        } catch (t: Throwable) {
            Log.w("ModelSettings", "autoPersistModelSettingsFromDialog failed: ${t.message}")
        }
    }

    internal suspend fun persistModelSettings(
        model: ModelFileManager.ImportedTaskModel,
        newCapabilities: ImportedModelCapabilities,
        isGguf: Boolean,
        stopTokens: List<String>
    ) {
        val templateSelection = PromptTemplateStore.TemplateSelection(
            mode = capabilityDialogTemplateMode,
            customTemplate = capabilityDialogTemplateCustom
        )
        withContext(Dispatchers.IO) {
            ImportedModelCapabilityStore.set(
                requireContext(),
                model.path,
                newCapabilities,
                persistThinking = capabilityDialogThinkingDefined
            )
            if (isGguf) {
                settingsRepository.updateStopTokensForModel(model.path, stopTokens)
            }
            // プロンプトテンプレート選択を保存（GGUF 以外でも設定可能）
            PromptTemplateStore.setSelection(
                requireContext(),
                model.path,
                templateSelection
            )
        }
        modelSettingsDialogModel = null
        refreshImportedTasks()
        toast("設定を保存しました")
    }

    internal fun downloadHfModelFile(modelId: String, filePath: String) {
        hfDownloadingFilePath = filePath
        val enqueued = ModelDownloadWorker.enqueueCustomHf(requireContext(), modelId, filePath)
        if (enqueued) {
            if (hfQueuedDownloads.none { it.modelId == modelId && it.filePath == filePath }) {
                hfQueuedDownloads = hfQueuedDownloads + HfQueuedDownloadUiState(
                    modelId = modelId,
                    filePath = filePath,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    statusText = "待機中",
                    isActive = true
                )
            }
            // mmproj 候補があれば最も小さいものを自動でDLキューに追加（ローカル既存はスキップ）
            val mmprojToDownload = hfMmprojCandidates
                .filter { it.sizeBytes != null }
                .minByOrNull { it.sizeBytes!! }
                ?: hfMmprojCandidates.firstOrNull()
            if (mmprojToDownload != null) {
                val mmprojLocal = ModelFileManager.huggingFaceImportedFile(
                    requireContext(), modelId, mmprojToDownload.path
                )
                if (mmprojLocal.isFile && mmprojLocal.canRead() && mmprojLocal.length() > 0L) {
                    toast("ダウンロードキューに追加しました（mmproj は既に存在します）")
                } else {
                    val mmprojEnqueued = ModelDownloadWorker.enqueueCustomHf(
                        requireContext(), modelId, mmprojToDownload.path
                    )
                    if (mmprojEnqueued &&
                        hfQueuedDownloads.none { it.modelId == modelId && it.filePath == mmprojToDownload.path }) {
                        hfQueuedDownloads = hfQueuedDownloads + HfQueuedDownloadUiState(
                            modelId = modelId,
                            filePath = mmprojToDownload.path,
                            downloadedBytes = 0L,
                            totalBytes = 0L,
                            statusText = "待機中",
                            isActive = true
                        )
                    }
                    toast("モデルと mmproj をダウンロードキューに追加しました")
                }
            } else {
                toast("ダウンロードキューに追加しました")
            }
            hfFilePickerModel = null
        } else {
            toast("すでにダウンロード中です")
        }
        hfDownloadingFilePath = null
    }

    /** mmproj ファイルを単独でダウンロードする（メインモデルDL時の自動DLとは別に、後から個別追加する用途） */
    internal fun downloadHfMmprojFile(modelId: String, filePath: String) {
        hfDownloadingFilePath = filePath
        val enqueued = ModelDownloadWorker.enqueueCustomHf(requireContext(), modelId, filePath)
        if (enqueued) {
            if (hfQueuedDownloads.none { it.modelId == modelId && it.filePath == filePath }) {
                hfQueuedDownloads = hfQueuedDownloads + HfQueuedDownloadUiState(
                    modelId = modelId,
                    filePath = filePath,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    statusText = "待機中",
                    isActive = true
                )
            }
            toast("mmproj をダウンロードキューに追加しました")
        } else {
            toast("すでにダウンロード中です")
        }
        hfDownloadingFilePath = null
    }

    private fun observeCustomHfDownloadWork() {
        WorkManager.getInstance(requireContext())
            .getWorkInfosByTagLiveData(ModelDownloadWorker.TAG_HF_CUSTOM_DOWNLOAD)
            .observe(viewLifecycleOwner) { infos ->
                val context = requireContext()
                fun workValue(info: WorkInfo, key: String): String? =
                    info.progress.getString(key)
                        ?: info.outputData.getString(key)

                infos.forEach { info ->
                    if (info.state != WorkInfo.State.SUCCEEDED) return@forEach
                    if (!hfSucceededWorkIds.add(info.id)) return@forEach
                    val outPath = info.outputData.getString(ModelDownloadWorker.KEY_HF_OUTPUT_ABS_PATH)
                        ?: return@forEach
                    val lower = outPath.lowercase()
                    if (!lower.endsWith(".gguf") && !lower.endsWith(".safetensors")) return@forEach
                    val modelId = info.outputData.getString(ModelDownloadWorker.KEY_HF_MODEL_ID) ?: return@forEach
                    val filePath = info.outputData.getString(ModelDownloadWorker.KEY_HF_FILE_PATH) ?: return@forEach
                    val ctx = requireContext()

                    // mmproj ファイルのDL完了: 同じリポジトリのメインモデルにのみ自動紐付け
                    if (lower.contains("mmproj")) {
                        val parentDir = File(outPath).parentFile
                        if (parentDir != null) {
                            // ファイル名プレフィックス（__ より左 = repoQualifier）で同リポジトリ判定
                            val mmprojRepoQualifier = File(outPath).nameWithoutExtension.substringBefore("__")
                            val mainModels = parentDir.listFiles { f ->
                                val n = f.name.lowercase()
                                n.endsWith(".gguf") && !n.contains("mmproj") &&
                                    f.nameWithoutExtension.substringBefore("__") == mmprojRepoQualifier
                            } ?: emptyArray()
                            for (mainModel in mainModels) {
                                val existing = ImportedModelCapabilityStore.get(ctx, mainModel.absolutePath)
                                if (existing.mmprojPath == null || !File(existing.mmprojPath).exists()) {
                                    ImportedModelCapabilityStore.set(
                                        ctx, mainModel.absolutePath,
                                        existing.copy(imageEnabled = true, mmprojPath = outPath),
                                        persistThinking = ImportedModelCapabilityStore
                                            .hasThinkingSetting(ctx, mainModel.absolutePath)
                                    )
                                }
                            }
                        }
                        return@forEach
                    }

                    if (!ModelFileManager.isProbableStableDiffusionWeights(modelId, filePath)) return@forEach
                    if (PreferencesHelper.getSdModelPath(ctx).isBlank()) {
                        PreferencesHelper.setSdModelPath(ctx, outPath)
                        toast(ctx.getString(R.string.model_sd_hf_toast_set_as_image_gen))
                    } else {
                        toast(ctx.getString(R.string.model_sd_hf_toast_downloaded, File(outPath).name))
                    }
                }
                // 一時停止では WorkManager 上は CANCELLED になるが、部分ファイルが残る。
                // その場合はカードをキャッシュに残し、一覧から続きへ再開できるようにする。
                val terminalKeys = infos.filter {
                    it.state == WorkInfo.State.SUCCEEDED ||
                        it.state == WorkInfo.State.FAILED ||
                        it.state == WorkInfo.State.CANCELLED
                }.mapNotNull { info ->
                    val mid = workValue(info, ModelDownloadWorker.KEY_HF_MODEL_ID)
                    val fp = workValue(info, ModelDownloadWorker.KEY_HF_FILE_PATH)
                    if (mid == null || fp == null) return@mapNotNull null
                    val key = "$mid|$fp"
                    val partial = File(
                        "${ModelFileManager.huggingFaceImportedFile(context, mid, fp).absolutePath}.download"
                    )
                    if (info.state != WorkInfo.State.SUCCEEDED && partial.isFile && partial.length() > 0L) {
                        val cached = hfDownloadCardCache[key]
                        val downloaded = maxOf(cached?.downloadedBytes ?: 0L, partial.length())
                        hfDownloadCardCache[key] = HfQueuedDownloadUiState(
                            modelId = mid,
                            filePath = fp,
                            downloadedBytes = downloaded,
                            totalBytes = cached?.totalBytes ?: 0L,
                            statusText = "一時停止中 (${formatBytes(downloaded)} 保存済み)",
                            isActive = false,
                            isPaused = true
                        )
                        null
                    } else {
                        key
                    }
                }.toSet()
                terminalKeys.forEach { hfDownloadCardCache.remove(it) }

                // WorkInfo から読めた情報でキャッシュを更新 (読めない期間は既存カードを温存)
                infos.forEach { info ->
                    if (info.state == WorkInfo.State.SUCCEEDED ||
                        info.state == WorkInfo.State.FAILED ||
                        info.state == WorkInfo.State.CANCELLED
                    ) return@forEach
                    val kind = info.progress.getString(ModelDownloadWorker.KEY_DOWNLOAD_KIND)
                        ?: info.outputData.getString(ModelDownloadWorker.KEY_DOWNLOAD_KIND)
                        ?: ModelDownloadWorker.DOWNLOAD_KIND_HF_CUSTOM
                    if (kind != ModelDownloadWorker.DOWNLOAD_KIND_HF_CUSTOM) return@forEach
                    val modelId = workValue(info, ModelDownloadWorker.KEY_HF_MODEL_ID)
                    val filePath = workValue(info, ModelDownloadWorker.KEY_HF_FILE_PATH)
                    if (modelId == null || filePath == null) return@forEach
                    val key = "$modelId|$filePath"
                    val downloaded = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: info.outputData.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: hfDownloadCardCache[key]?.downloadedBytes ?: 0L
                    val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: info.outputData.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: hfDownloadCardCache[key]?.totalBytes ?: 0L
                    val status = when (info.state) {
                        WorkInfo.State.ENQUEUED -> "待機中"
                        WorkInfo.State.RUNNING -> if (total > 0L) {
                            val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            "ダウンロード中 $percent% (${formatBytes(downloaded)} / ${formatBytes(total)})"
                        } else "ダウンロード中"
                        WorkInfo.State.BLOCKED -> "待機中"
                        else -> hfDownloadCardCache[key]?.statusText ?: "待機中"
                    }
                    hfDownloadCardCache[key] = HfQueuedDownloadUiState(
                        modelId = modelId, filePath = filePath,
                        downloadedBytes = downloaded, totalBytes = total,
                        statusText = status,
                        isActive = info.state == WorkInfo.State.ENQUEUED ||
                            info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.BLOCKED,
                        isPaused = false
                    )
                }

                hfQueuedDownloads = hfDownloadCardCache.values
                    .sortedWith(compareBy<HfQueuedDownloadUiState> { it.modelId }.thenBy { it.filePath })

                if (infos.any { it.state == WorkInfo.State.SUCCEEDED }) {
                    refreshImportedTasks()
                }
            }
    }
    
    private fun observeImageModelDownloadWork() {
        WorkManager.getInstance(requireContext())
            .getWorkInfosByTagLiveData(ModelDownloadWorker.TAG_IMAGE_MODEL_DOWNLOAD)
            .observe(viewLifecycleOwner) { infos ->
                Log.d("ModelSettings", "observeImageModelDownloadWork: ${infos.size} work infos")
                infos.forEach { info ->
                    Log.d("ModelSettings", "  work ${info.id}: state=${info.state}")
                    
                    // Track succeeded works and refresh models
                    if (info.state == WorkInfo.State.SUCCEEDED) {
                        if (imageModelSucceededWorkIds.add(info.id)) {
                            Log.d("ModelSettings", "  work ${info.id}: NEW SUCCESS, calling refreshSdModels()")
                            refreshSdModels()
                        } else {
                            Log.d("ModelSettings", "  work ${info.id}: already processed")
                        }
                    }
                }
                
                val activeIds = infos.filter { info ->
                    info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.ENQUEUED
                }.mapNotNull { info ->
                    info.progress.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_ID)
                        ?: info.outputData.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_ID)
                }.toSet()
                
                Log.d("ModelSettings", "observeImageModelDownloadWork: activeIds=$activeIds")
                downloadingImageModelIds = activeIds
                
                // Build download states list (キャッシュ方式: WorkInfo から読めない期間は既存カードを温存)
                // 終端状態に入ったカードはキャッシュから削除
                val terminalImageKeys = infos.filter {
                    it.state == WorkInfo.State.SUCCEEDED ||
                        it.state == WorkInfo.State.FAILED ||
                        it.state == WorkInfo.State.CANCELLED
                }.mapNotNull { info ->
                    info.progress.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_ID)
                        ?: info.outputData.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_ID)
                }.toSet()
                terminalImageKeys.forEach { imageModelDownloadCardCache.remove(it) }

                infos.forEach { info ->
                    if (info.state == WorkInfo.State.SUCCEEDED ||
                        info.state == WorkInfo.State.FAILED ||
                        info.state == WorkInfo.State.CANCELLED
                    ) return@forEach
                    val modelId = info.progress.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_ID)
                        ?: info.outputData.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_ID)
                        ?: return@forEach
                    val modelName = info.progress.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_NAME)
                        ?: info.outputData.getString(ModelDownloadWorker.KEY_IMAGE_MODEL_NAME)
                        ?: modelId
                    val downloaded = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: info.outputData.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: imageModelDownloadCardCache[modelId]?.downloadedBytes ?: 0L
                    val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: info.outputData.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                        .takeIf { it > 0L }
                        ?: imageModelDownloadCardCache[modelId]?.totalBytes ?: 0L
                    // zip 展開フェーズ: DL 完了後にバイト数が進まない間 (GB 級モデルでは数十秒)
                    // 「ダウンロード中 100%」のまま止まって見え、モデルがいつまでも追加されない
                    // 不安を与えるため、ワーカーが立てるフラグで明示的に「展開中」と表示する。
                    val isExtracting = info.progress.getBoolean(
                        ModelDownloadWorker.KEY_IMAGE_MODEL_IS_EXTRACTING, false
                    )

                    val status = when {
                        info.state == WorkInfo.State.RUNNING && isExtracting ->
                            "展開中（しばらくお待ちください）"
                        info.state == WorkInfo.State.ENQUEUED -> "待機中"
                        info.state == WorkInfo.State.RUNNING -> if (total > 0L) {
                            val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            "ダウンロード中 $percent% (${formatBytes(downloaded)} / ${formatBytes(total)})"
                        } else "ダウンロード中"
                        info.state == WorkInfo.State.BLOCKED -> "待機中"
                        else -> imageModelDownloadCardCache[modelId]?.statusText ?: "待機中"
                    }

                    imageModelDownloadCardCache[modelId] = ImageModelDownloadUiState(
                        modelId = modelId,
                        modelName = modelName,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        statusText = status,
                        isActive = info.state == WorkInfo.State.ENQUEUED ||
                            info.state == WorkInfo.State.RUNNING ||
                            info.state == WorkInfo.State.BLOCKED,
                        isExtracting = isExtracting
                    )
                }

                imageModelDownloadStates = imageModelDownloadCardCache.values.sortedBy { it.modelId }
            }
    }

    private fun observeSafetyModelDownloadWork() {
        WorkManager.getInstance(requireContext())
            .getWorkInfosForUniqueWorkLiveData(ModelDownloadWorker.SAFETY_MODEL_WORK_NAME)
            .observe(viewLifecycleOwner) { infos ->
                val info = infos.firstOrNull()
                if (info == null) {
                    safetyModelDownloadState = null
                    return@observe
                }
                if (info.state == WorkInfo.State.SUCCEEDED &&
                    ModelDownloadWorker.isSafetyModelReady(requireContext())) {
                    safetyModelDownloadState = null
                    return@observe
                }
                if (info.state == WorkInfo.State.FAILED || info.state == WorkInfo.State.CANCELLED) {
                    safetyModelDownloadState = null
                    return@observe
                }
                if (info.state != WorkInfo.State.ENQUEUED &&
                    info.state != WorkInfo.State.RUNNING &&
                    info.state != WorkInfo.State.BLOCKED) {
                    safetyModelDownloadState = null
                    return@observe
                }
                val downloaded = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                val status = when (info.state) {
                    WorkInfo.State.ENQUEUED -> "待機中"
                    WorkInfo.State.RUNNING -> if (total > 0L) {
                        val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        "ダウンロード中 $percent% (${formatBytes(downloaded)} / ${formatBytes(total)})"
                    } else {
                        "ダウンロード中"
                    }
                    WorkInfo.State.BLOCKED -> "待機中"
                    else -> "ダウンロード中"
                }
                safetyModelDownloadState = ImageModelDownloadUiState(
                    modelId = ModelDownloadWorker.SAFETY_MODEL_WORK_NAME,
                    modelName = "セーフティモデル (NSFW検出)",
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    statusText = status,
                    isActive = true
                )
            }
    }

 // 埋め込みモデルダウンロード進捗を観測（MemoryTextEmbedder の StateFlow を直接使用）
    //   ChatViewModel に依存せず、MemoryTextEmbedder が公開する StateFlow を直接 observe する。
    private fun observeEmbeddingDownloadWork() {
        viewLifecycleOwner.lifecycleScope.launch {
            MemoryTextEmbedder.downloadInProgress.collect { downloading ->
                if (!downloading) {
                    embeddingDownloadState = null
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            MemoryTextEmbedder.downloadProgress.collect { progress ->
                if (progress != null) {
                    embeddingDownloadState = EmbeddingDownloadUiState(
                        fileName = progress.fileName,
                        downloadedBytes = progress.downloaded,
                        totalBytes = progress.total,
                        isActive = true
                    )
                }
            }
        }
    }

 // 組み込みモデル + HFカスタム + 画像モデルのダウンロード速度を観測
    internal fun observeDownloadSpeeds() {
        val speedMap = mutableMapOf<String, DownloadSpeedInfo>()
        // 組み込みモデル
        ModelFileManager.LocalModel.entries.forEach { model ->
            WorkManager.getInstance(requireContext())
                .getWorkInfosForUniqueWorkLiveData(ModelDownloadWorker.modelWorkName(model))
                .observe(viewLifecycleOwner) { infos ->
                    val info = infos.maxByOrNull { it.runAttemptCount } ?: return@observe
                    if (info.state != WorkInfo.State.RUNNING) {
                        speedMap.remove(model.name)
                    } else {
                        val speed = info.progress.getDouble(ModelDownloadWorker.KEY_SPEED_MBPS, 0.0)
                        val eta = info.progress.getDouble(ModelDownloadWorker.KEY_ESTIMATED_REMAINING_SEC, 0.0)
                        val dl = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                        val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                        speedMap[model.name] = DownloadSpeedInfo(speed, eta, dl, total)
                    }
                    activeDownloadSpeeds = speedMap.toMap()
                }
        }
        // HFカスタムモデル
        WorkManager.getInstance(requireContext())
            .getWorkInfosByTagLiveData(ModelDownloadWorker.TAG_HF_CUSTOM_DOWNLOAD)
            .observe(viewLifecycleOwner) { infos ->
                infos.forEach { info ->
                    if (info.state != WorkInfo.State.RUNNING) return@forEach
                    val modelId = info.progress.getString(ModelDownloadWorker.KEY_HF_MODEL_ID) ?: return@forEach
                    val filePath = info.progress.getString(ModelDownloadWorker.KEY_HF_FILE_PATH) ?: return@forEach
                    val label = "${modelId}/${filePath.substringAfterLast("/")}"
                    val speed = info.progress.getDouble(ModelDownloadWorker.KEY_SPEED_MBPS, 0.0)
                    val eta = info.progress.getDouble(ModelDownloadWorker.KEY_ESTIMATED_REMAINING_SEC, 0.0)
                    val dl = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                    val total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                    speedMap[label] = DownloadSpeedInfo(speed, eta, dl, total)
                }
                // 完了したものをクリーンアップ
                val activeKeys = infos.filter { it.state == WorkInfo.State.RUNNING }
                    .mapNotNull { it.progress.getString(ModelDownloadWorker.KEY_HF_MODEL_ID) + "/" + (it.progress.getString(ModelDownloadWorker.KEY_HF_FILE_PATH)?.substringAfterLast("/")) }
                    .toSet()
                speedMap.keys.filter { it.contains("/") }.forEach { key ->
                    if (key !in activeKeys) speedMap.remove(key)
                }
                activeDownloadSpeeds = speedMap.toMap()
            }
    }

 // リポジトリ更新チェック: SHA256 ハッシュでローカルとリモートを比較
    //   HuggingFace の HEAD レスポンスの ETag / X-Linked-Etag に SHA256 が入っているため、
    //   ローカルファイルの SHA256 と比較することで確実に更新を検知できる。
    //   ファイルサイズ比較は HuggingFace とローカルで必ず差が出るため使えない。
    //   SHA256 計算はコストが高いため、ModelFileManager.getCachedLocalSha256() で
    //   ファイルの lastModified + length が変わらなければキャッシュを再利用する。
    private fun checkRepositoryUpdates() {
        if (repoUpdateCheckInProgress) return
        repoUpdateCheckInProgress = true
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val notifications = mutableListOf<RepoUpdateNotification>()
            val token = HfAuthManager.getToken(requireContext())
            // 組み込みモデルでダウンロード済みのものをチェック
            ModelFileManager.LocalModel.entries.forEach { model ->
                if (!ModelFileManager.isDownloaded(requireContext(), model)) return@forEach
                if (model == ModelFileManager.LocalModel.GEMMA3N_2B ||
                    model == ModelFileManager.LocalModel.GEMMA3N_4B) return@forEach
                val localFile = ModelFileManager.modelFile(requireContext(), model)
                if (localFile == null || !localFile.exists()) return@forEach
                val localSize = localFile.length()
                val displayName = titleFor(model)
                val url = ModelFileManager.remoteUrlForModel(model) ?: return@forEach
                // 1. リモートの SHA256 を HEAD リクエストで取得（ETag から抽出）
                val remoteSha256 = ModelFileManager.getRemoteSha256(url, token)
                if (remoteSha256 == null) {
                    Log.w("ModelSettings", "Could not get remote SHA256 for ${model.name}")
                    return@forEach
                }
                // 2. ローカルファイルの SHA256 を計算（キャッシュ付き）
                val localSha256 = ModelFileManager.getCachedLocalSha256(localFile)
                if (localSha256 == null) {
                    Log.w("ModelSettings", "Could not compute local SHA256 for ${model.name}")
                    return@forEach
                }
                // 3. ハッシュが異なれば更新あり
                if (localSha256 != remoteSha256) {
                    notifications.add(RepoUpdateNotification(
                        modelKey = model.name,
                        displayName = displayName,
                        lastModifiedRemote = null,
                        localFileSize = localSize,
                        remoteFileSize = null
                    ))
                    Log.i("ModelSettings", "Repository update detected for ${model.name}: local=$localSha256 remote=$remoteSha256")
                }
            }
            withContext(Dispatchers.Main) {
                repoUpdateNotifications = notifications
                repoUpdateCheckInProgress = false
            }
        }
    }

    /**
     * VoicevoxManager.isReady を購読して、自動初期化の進行中・完了を
     * UI の voicevoxInitializing に反映させる。
     * これにより、ダウンロード完了 → 自動初期化 の間も
     * 「busy」としてドロップダウンをロックできる。
     */
    private fun observeVoicevoxReadyState() {
        if (!com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) return
        val manager = (requireContext().applicationContext as MyApplication).getVoicevoxManager()
        viewLifecycleOwner.lifecycleScope.launch {
            manager.isReady.collect { ready ->
                if (!isAdded) return@collect
                // ダウンロード中は progress 側で例外なく busy になるので、
                // ここでは「初期化は未完了だがファイルは揃っている」間を拾う。
                voicevoxInitializing = !ready && manager.isModelFileReady() && manager.isDictionaryReady()
                refreshVoicevoxState()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            manager.installedModelFileName.collect {
                if (!isAdded) return@collect
                refreshVoicevoxState()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            manager.selectedStyleIdFlow.collect {
                if (!isAdded) return@collect
                refreshVoicevoxState()
            }
        }
    }

    /** VOICEVOX ダウンロードワーカーの進捗を購読する。 */
    private fun observeVoicevoxDownloadWork() {
        if (!com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) return
        WorkManager.getInstance(requireContext())
            .getWorkInfosByTagLiveData(ModelDownloadWorker.TAG_VOICEVOX_DOWNLOAD)
            .observe(viewLifecycleOwner) { infos ->
                val info = infos?.maxByOrNull { it.state.ordinal }
                    ?: infos?.firstOrNull()
                    ?: return@observe
                val app = requireContext().applicationContext as MyApplication
                when (info.state) {
                    WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED -> {
                        val data = info.progress
                        voicevoxDownloadState = VoicevoxDownloadUiState(
                            fileName = data.getString(ModelDownloadWorker.KEY_VOICEVOX_FILE_NAME)
                                ?: app.getVoicevoxManager().getSelectedModelFileName(),
                            phase = data.getString(ModelDownloadWorker.KEY_VOICEVOX_PHASE)
                                ?: ModelDownloadWorker.VOICEVOX_PHASE_MODEL,
                            downloadedBytes = data.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L),
                            totalBytes = data.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, -1L),
                            isActive = true
                        )
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        if (voicevoxDownloadState != null) {
                            voicevoxDownloadState = null
                            voicevoxStyleMenuExpanded = false
                            refreshVoicevoxState()
                            toast("音声モデルの準備が完了しました")
                        } else {
                            voicevoxDownloadState = null
                        }
                    }
                    WorkInfo.State.FAILED -> {
                        val message = info.outputData
                            .getString(ModelDownloadWorker.KEY_ERROR_MESSAGE)
                            ?: "音声モデルのダウンロードに失敗しました"
                        if (voicevoxDownloadState != null) toast(message)
                        voicevoxDownloadState = null
                        refreshVoicevoxState()
                    }
                    WorkInfo.State.CANCELLED -> {
                        voicevoxDownloadState = null
                        refreshVoicevoxState()
                    }
                    else -> Unit
                }
            }
    }

    internal fun refreshVoicevoxState() {
        if (!com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) return
        if (!isAdded) return
        val manager = (requireContext().applicationContext as MyApplication).getVoicevoxManager()

        val modelExists: Boolean = manager.isModelFileReady()
        val dictionaryExists: Boolean = manager.isDictionaryReady()
        val savedStyleId: Int = manager.getSavedStyleId()
        val selectedModelFileName: String = manager.getSelectedModelFileName()
        val entry: VoicevoxManager.VoiceModelCatalogEntry? =
            VoicevoxManager.catalogEntryFor(selectedModelFileName)
        val installedCount = manager.listInstalledModelFileNames().size

        val catalogStyle: VoicevoxManager.VoiceStyle? = VoicevoxManager.modelCatalog
            .flatMap { it.styles }
            .firstOrNull { it.styleId == savedStyleId }
        val license = catalogStyle?.license

        val summary: String = when {
            modelExists && dictionaryExists ->
                "準備完了 · $selectedModelFileName (${formatBytes(manager.modelFilePath().length())}) · インストール済み $installedCount 件"
            modelExists -> "OpenJTalk辞書を準備しています..."
            else -> "話者を検索して選択するとダウンロードし初期化します"
        }

        val entryCreditLine: String? = entry?.creditLine
            ?.takeIf { it.isNotBlank() }
        val creditLineText: String = catalogStyle?.credit
            ?: entryCreditLine
            ?: com.nezumi_ai.voicevox.VoicevoxLicense.VOICEVOX_CREDIT

        val licenseTermsUrl: String? = license?.termsUrl?.takeIf { it.isNotBlank() }
        val licenseUrlText: String = licenseTermsUrl
            ?: com.nezumi_ai.voicevox.VoicevoxLicense.VOICEVOX_TERMS_URL

        val licenseNoteText: String? = license?.let { lic ->
            val parts: List<String> = listOfNotNull(lic.commercialLabel, lic.note)
            if (parts.isEmpty()) null else parts.joinToString(separator = " / ")
        }

        voicevoxState = VoicevoxModelUiState(
            modelExists = modelExists,
            dictionaryExists = dictionaryExists,
            selectedModelFileName = selectedModelFileName,
            modelPath = manager.modelFilePath().absolutePath,
            summaryLine = summary,
            selectedStyleLabel = catalogStyle?.detailName ?: "styleId: $savedStyleId",
            creditLine = creditLineText,
            licenseUrl = licenseUrlText,
            licenseNote = licenseNoteText
        )
    }

    // 16KB ページサイズ互換の判定・表示は削除。
    // VOICEVOX ランタイム (libvoicevox_onnxruntime.so) は 16KB アライン対応済みで、
    // Android 15+ の 16KB ページサイズ端末でも読み込めるため、UI で警告する必要がなくなった。

    private fun requestNotificationPermissionForDownload(model: ModelFileManager.LocalModel) {
        // ダウンロード前にメモリチェックして警告を設定
        val sizeBytes = getModelSizeBytes(model)
        val modelId = ModelFileManager.modelFileName(model)
        val isMemoryLow = MemoryObserver.isMemoryLowForFileSize(
            requireContext(),
            sizeBytes,
            preloadMemoryWarningThresholdPercent,
            useAvailable = false,
            modelIdentifier = modelId
        )

        if (isMemoryLow) {
            val sysMemInfo = MemoryObserver.getSystemMemoryInfoSync(requireContext())
            val warning = "このモデルは現在のデバイス総メモリ (${sysMemInfo.totalMemoryMB / 1024}GB) では動作が不安定になる可能性があります。ダウンロード後の使用時にクラッシュやフリーズが発生する場合があります。"
            modelStates[model]?.memoryWarning = warning
        } else {
            modelStates[model]?.memoryWarning = null
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingDownloadPermissionModel = model
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        runModelDownload(model)
    }

    private fun runModelDownload(model: ModelFileManager.LocalModel) {
        val enqueued = ModelDownloadWorker.enqueue(requireContext(), model)
        if (!enqueued) toast("すでにダウンロード中です")
    }

    /**
     * 組み込みモデルカードの DL ボタンの状態遷移:
     *   未ダウンロード → [ダウンロード] → ダウンロード中 → [一時停止] → 一時停止中 → [再開]
     */
    private fun onBuiltinDownloadButtonClicked(model: ModelFileManager.LocalModel) {
        val state = modelStates[model]
        when {
            state?.isDownloading == true -> {
                ModelDownloadWorker.pause(requireContext(), model)
                toast("一時停止しました。再開時は続きからダウンロードします")
            }
            else -> requestNotificationPermissionForDownload(model)
        }
    }

    private fun updatePausedState(model: ModelFileManager.LocalModel) {
        val state = modelStates[model] ?: return
        if (state.isDownloading || state.isDownloaded) {
            state.isPaused = false
            return
        }
        val partial = java.io.File("${ModelFileManager.modelFile(requireContext(), model).absolutePath}.download")
        state.isPaused = partial.exists() && partial.length() > 0L
    }

    private fun refreshModelStatus(model: ModelFileManager.LocalModel? = null) {
        val targets = model?.let { listOf(it) } ?: ModelFileManager.LocalModel.entries
        targets.forEach {
            val downloaded = ModelFileManager.isDownloaded(requireContext(), it)
            val state = modelStates[it] ?: return@forEach
            state.isDownloaded = downloaded
            val tmpFile = java.io.File("${ModelFileManager.modelFile(requireContext(), it).absolutePath}.download")
            state.isPaused = !downloaded && !state.isDownloading && tmpFile.exists() && tmpFile.length() > 0L
            state.status = when {
                downloaded -> getString(R.string.setup_ready_status)
                state.isPaused -> getString(R.string.model_download_paused_toast)
                else -> getString(R.string.setup_not_acquired_status)
            }
            if (!state.isDownloading) {
                state.progressText = ""
                state.progress = 0f
                state.showAccessButton = false
            }
            
            // メモリチェックを実行して警告を設定
            val sizeBytes = getModelSizeBytes(it)
            val modelId = ModelFileManager.modelFileName(it)
            val isMemoryLow = MemoryObserver.isMemoryLowForFileSize(
                requireContext(),
                sizeBytes,
                preloadMemoryWarningThresholdPercent,
                useAvailable = false,
                modelIdentifier = modelId
            )

            if (isMemoryLow) {
                val sysMemInfo = MemoryObserver.getSystemMemoryInfoSync(requireContext())
                state.memoryWarning = "このモデルは現在のデバイス総メモリ (${sysMemInfo.totalMemoryMB / 1024}GB) では動作が不安定になる可能性があります。" + 
                    if (downloaded) "使用時にクラッシュやフリーズが発生する場合があります。" 
                    else "ダウンロード後の使用時にクラッシュやフリーズが発生する場合があります。"
            } else {
                state.memoryWarning = null
            }
        }
    }

    private fun observeDownloadWork() {
        ModelFileManager.LocalModel.entries.forEach { model ->
            WorkManager.getInstance(requireContext())
                .getWorkInfosForUniqueWorkLiveData(ModelDownloadWorker.modelWorkName(model))
                .observe(viewLifecycleOwner) { infos ->
                    val info = infos.maxByOrNull { it.runAttemptCount }
                    renderDownloadState(model, info)
                }
        }
    }

    private fun renderDownloadState(model: ModelFileManager.LocalModel, workInfo: WorkInfo?) {
        val state = modelStates[model] ?: return
        if (workInfo == null) {
            state.isDownloading = false
            refreshModelStatus(model)
            return
        }
        when (workInfo.state) {
            WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                state.isDownloading = true
                state.isPaused = false
                val downloaded = workInfo.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L)
                val total = workInfo.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, 0L)
                if (total > 0L) {
                    val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                    state.progress = percent / 100f
                    state.progressText = "$percent% (${formatGb(downloaded)} / ${formatGb(total)})"
                    state.status = "ダウンロード中"
                } else {
                    state.progressText = "準備中..."
                    state.status = "ダウンロード待機中"
                }
            }
            WorkInfo.State.SUCCEEDED -> {
                state.isDownloading = false
                state.progress = 1f
                state.progressText = ""
                state.showAccessButton = false
                state.isDownloaded = true
                
                // ダウンロード完了後にメモリチェック
                val sizeBytes = getModelSizeBytes(model)
                val modelId = ModelFileManager.modelFileName(model)
                val isMemoryLow = MemoryObserver.isMemoryLowForFileSize(
                    requireContext(),
                    sizeBytes,
                    preloadMemoryWarningThresholdPercent,
                    useAvailable = false,
                    modelIdentifier = modelId
                )

                if (isMemoryLow) {
                    val sysMemInfo = MemoryObserver.getSystemMemoryInfoSync(requireContext())
                    state.memoryWarning = "このモデルは現在のデバイス総メモリ (${sysMemInfo.totalMemoryMB / 1024}GB) では動作が不安定になる可能性があります。使用時にクラッシュやフリーズが発生する場合があります。"
                } else {
                    state.memoryWarning = null
                }
                
                refreshModelStatus(model)
            }
            WorkInfo.State.FAILED -> {
                state.isDownloading = false
                state.progressText = ""
                val error = workInfo.outputData.getString(ModelDownloadWorker.KEY_ERROR_MESSAGE) ?: "ダウンロード失敗"
                if (error.contains("中断") || error.contains("paused", ignoreCase = true)) {
                    state.status = "一時停止中"
                    state.isPaused = true
                } else {
                    state.status = "失敗: $error"
                }
                state.showAccessButton = error.contains("HTTP 403", ignoreCase = true)
                state.memoryWarning = null
            }
            WorkInfo.State.CANCELLED -> {
                state.isDownloading = false
                state.progressText = ""
                state.memoryWarning = null
                refreshModelStatus(model)
                updatePausedState(model)
                if (state.isPaused) {
                    state.status = "一時停止中 (続きから再開できます)"
                }
            }
        }
    }

    internal fun startOAuthLogin() {
        if (hfLinked) {
            toast("すでに連携済みです。切り替える場合は先にログアウトしてください")
            return
        }
        if (ProjectConfig.HF_CLIENT_ID == "REPLACE_WITH_HF_CLIENT_ID") {
            toast("ProjectConfig.HF_CLIENT_ID を設定してください")
            return
        }
        val request = HfOAuthManager.buildAuthorizationRequest()
        val intent = requireAuthService().getAuthorizationRequestIntent(request)
        authLauncher.launch(intent)
    }

    private fun exchangeToken(response: AuthorizationResponse) {
        val tokenRequest = HfOAuthManager.buildTokenRequest(response)
        val service = requireAuthService()
        HfOAuthManager.performTokenRequest(service, tokenRequest) { accessToken, error ->
            // Fragment が detach 済みの場合もトークンは必ず保存する。
            //   UI 反映は isAdded チェック後に行うことでクラッシュを避ける。
            val ctx = context?.applicationContext
            if (!accessToken.isNullOrBlank() && ctx != null) {
                HfAuthManager.setToken(ctx, accessToken)
            }
            if (!isAdded) return@performTokenRequest
            requireActivity().runOnUiThread {
                if (!isAdded) return@runOnUiThread
                if (accessToken.isNullOrBlank()) {
                    toast("トークン取得失敗: $error")
                    renderHfTokenState()
                    return@runOnUiThread
                }
                // トークンはすでに保存済み。UI 状態を強制的に更新。
                hfLinked = true
                renderHfTokenState()
                toast("OAuthログイン成功")
            }
        }
    }

    private fun requireAuthService(): net.openid.appauth.AuthorizationService {
        // AppAuth のコンストラクタは https を扱える全アプリを列挙する。
        // モデル管理画面を開いただけで走らせないよう、HF ログイン時だけ作る。
        return authService ?: AuthorizationService(requireContext()).also { authService = it }
    }

    private fun openHfModelAccessPage(model: ModelFileManager.LocalModel) {
        val url = ModelFileManager.previewTreeUrl(model)
        if (!com.nezumi_ai.utils.ExternalLinkOpener.openUrl(requireContext(), url)) {
            toast("ブラウザを起動できませんでした")
        }
    }

    internal fun toast(message: String) {
        if (!isAdded) return
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }

    private fun formatGb(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return String.format("%.2fGB", gb)
    }

    internal fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    private fun formatParameterCount(parameterCount: Long?): String {
        val count = parameterCount ?: return "不明"
        if (count <= 0L) return "不明"
        val (divisor, suffix) = when {
            count >= 1_000_000_000_000L -> 1_000_000_000_000.0 to "T"
            count >= 1_000_000_000L -> 1_000_000_000.0 to "B"
            count >= 1_000_000L -> 1_000_000.0 to "M"
            count >= 1_000L -> 1_000.0 to "K"
            else -> 1.0 to ""
        }
        return if (suffix.isEmpty()) {
            String.format(Locale.US, "%,d", count)
        } else {
            String.format(Locale.US, "%.2f%s (%,d)", count / divisor, suffix, count)
        }
    }

    private fun titleFor(model: ModelFileManager.LocalModel): String {
        return when (model) {
            ModelFileManager.LocalModel.GEMMA3N_2B -> "Gemma 3n E2B"
            ModelFileManager.LocalModel.GEMMA3N_4B -> "Gemma 3n E4B"
            ModelFileManager.LocalModel.GEMMA4_2B -> "Gemma 4 2B"
            ModelFileManager.LocalModel.GEMMA4_4B -> "Gemma 4 4B"
        }
    }

    private fun getModelSizeBytes(model: ModelFileManager.LocalModel): Long {
 // 実際のダウンロード済みファイルサイズを優先して返す。
        //   未ダウンロードの場合のみフォールバック値（概算）を使用する。
        //   従来はハードコード値を返していたため、Gemma4 2B/4B の表示サイズが
        //   実際のファイルサイズと一致しない問題があった。
        val localFile = ModelFileManager.modelFile(requireContext(), model)
        if (localFile.exists() && localFile.length() > 0L) {
            return localFile.length()
        }
        // フォールバック: 未ダウンロード時の概算値
        return when (model) {
            ModelFileManager.LocalModel.GEMMA4_2B -> 2_400_000_000L  // 約 2.4GB
            ModelFileManager.LocalModel.GEMMA4_4B -> 3_410_000_000L  // 配布ファイルは約 3.41GB
            ModelFileManager.LocalModel.GEMMA3N_2B -> 2_000_000_000L  // 約 2GB
            ModelFileManager.LocalModel.GEMMA3N_4B -> 4_000_000_000L  // 約 4GB
        }
    }

    override fun onDestroyView() {
        authService?.dispose()
        authService = null
        super.onDestroyView()
    }

    private data class GgufCardMetadataUiState(
        val loading: Boolean = false,
        val architecture: String? = null,
        val parameterCount: Long? = null,
        val errorMessage: String? = null,
    )

    private data class MemoryEstimateUiState(
        val loading: Boolean = false,
        val estimatedRam: String? = null,
        val details: String? = null,
        val errorMessage: String? = null,
    )

    internal class ModelUiState(val title: String) {
        var status by mutableStateOf("未ダウンロード")
        var progress by mutableFloatStateOf(0f)
        var progressText by mutableStateOf("")
        var isDownloading by mutableStateOf(false)
        var showAccessButton by mutableStateOf(false)
        var isDownloaded by mutableStateOf(false)
        var memoryWarning by mutableStateOf<String?>(null)
        /** 一時停止中 (部分ファイルが残っていて続きから再開可能) */
        var isPaused by mutableStateOf(false)
    }

    internal data class HfQueuedDownloadUiState(
        val modelId: String,
        val filePath: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val statusText: String,
        val isActive: Boolean,
        val isPaused: Boolean = false
    ) {
        val progress: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }
    
    @Composable
    internal fun ModelDownloadProgressCard(
        item: ImageModelDownloadUiState,
        onPause: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null
    ) {
        // 画像モデルの速度キーは modelName または modelId で登録される可能性があるため内包フォールバックする。
        val speedInfo = activeDownloadSpeeds[item.modelName]
            ?: activeDownloadSpeeds[item.modelId]
            ?: activeDownloadSpeeds.entries.firstOrNull { it.key.contains(item.modelId) }?.value
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = colorResource(id = R.color.surface_card)
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(text = item.modelName, fontWeight = FontWeight.SemiBold)
                if (item.isExtracting) {
                    // zip 展開中は DL バイト数が 100% で止まるため、進捗バーは不定 (indeterminate) にして
                    // 「処理が動き続けている」ことを視覚的に伝える。
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colorResource(id = R.color.primary),
                        trackColor = colorResource(id = R.color.context_meter_track)
                    )
                } else if (item.totalBytes > 0L) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        progress = { item.progress },
                        color = colorResource(id = R.color.primary),
                        trackColor = colorResource(id = R.color.context_meter_track)
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colorResource(id = R.color.primary),
                        trackColor = colorResource(id = R.color.context_meter_track)
                    )
                }
                Text(
                    text = item.statusText,
                    color = colorResource(id = R.color.text_secondary),
                    style = MaterialTheme.typography.bodySmall
                )
                // 各カードに通信速度と残り時間を表示 (展開中は通信していないので表示しない)
                if (!item.isExtracting) speedInfo?.let { info ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = String.format("%.1f MB/s", info.speedMbps),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorResource(id = R.color.primary),
                            fontWeight = FontWeight.Bold
                        )
                        if (info.estimatedRemainingSec > 0) {
                            Text(
                                text = formatRemainingTime(info.estimatedRemainingSec),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorResource(id = R.color.text_secondary)
                            )
                        }
                    }
                }
                if (item.isActive && (onPause != null || onCancel != null)) {
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        onPause?.let { pauseAction ->
                            TextButton(onClick = pauseAction) { Text("一時停止") }
                        }
                        onCancel?.let { cancelAction ->
                            TextButton(onClick = cancelAction) { Text("キャンセル") }
                        }
                    }
                }
            }
        }
    }

    internal data class ImageModelDownloadUiState(
        val modelId: String,
        val modelName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val statusText: String,
        val isActive: Boolean,
        val isExtracting: Boolean = false
    ) {
        val progress: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    private data class VoicevoxModelUiState(
        val modelExists: Boolean = false,
        val dictionaryExists: Boolean = false,
        val selectedModelFileName: String = "",
        val modelPath: String = "",
        val summaryLine: String = "確認中...",
        val styles: List<VoicevoxManager.VoiceStyle> = emptyList(),
        val selectedStyleLabel: String = "未選択",
        val creditLine: String = com.nezumi_ai.voicevox.VoicevoxLicense.VOICEVOX_CREDIT,
        val licenseUrl: String = com.nezumi_ai.voicevox.VoicevoxLicense.VOICEVOX_TERMS_URL,
        val licenseNote: String? = null
    )

    /** VOICEVOX ダウンロードの進捗 UI 状態。 */
    private data class VoicevoxDownloadUiState(
        val fileName: String,
        val phase: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val isActive: Boolean
    ) {
        val ratio: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }

        val label: String
            get() = when (phase) {
                ModelDownloadWorker.VOICEVOX_PHASE_DICTIONARY ->
                    "ステップ 2/2: OpenJTalk 辞書を取得中"
                else ->
                    "ステップ 1/2: $fileName をダウンロード中"
            }

        /**
         * 進捗下部の詳細行。
         * サイズ未判明のときも、現在の受信バイト数を必ず見せる。
         * 以前は「サイズ計測中...」だけだったため進んでいるのかどうか分からなかった。
         */
        val detail: String
            get() {
                val downloadedText = formatBytesStandalone(downloadedBytes)
                return if (totalBytes > 0L) {
                    val percent = (ratio * 100).toInt()
                    val totalText = formatBytesStandalone(totalBytes)
                    "$percent% · $downloadedText / $totalText"
                } else if (downloadedBytes > 0L) {
                    "$downloadedText 受信中 · サイズ計測中"
                } else {
                    "接続中..."
                }
            }

        companion object {
            private fun formatBytesStandalone(bytes: Long): String {
                if (bytes <= 0L) return "0 B"
                val kb = 1024.0
                return when {
                    bytes < kb -> "$bytes B"
                    bytes < kb * kb -> String.format("%.1f KB", bytes / kb)
                    bytes < kb * kb * kb -> String.format("%.1f MB", bytes / (kb * kb))
                    else -> String.format("%.2f GB", bytes / (kb * kb * kb))
                }
            }
        }
    }

 // 埋め込みモデルダウンロード進捗用 UI 状態
    private data class EmbeddingDownloadUiState(
        val fileName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val isActive: Boolean
    ) {
        val progress: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

 // ネットワーク速度表示用
    internal data class DownloadSpeedInfo(
        val speedMbps: Double,
        val estimatedRemainingSec: Double,
        val downloadedBytes: Long,
        val totalBytes: Long
    )

    /** 残り時間を0.1秒精度で表示する。例: "残り 2分15.3秒" / "残り 45.7秒" */
    private fun formatRemainingTime(estimatedRemainingSec: Double): String {
        if (estimatedRemainingSec <= 0.0) return ""
        val minutes = (estimatedRemainingSec / 60.0).toInt()
        val seconds = estimatedRemainingSec % 60.0
        return if (minutes > 0) {
            "残り ${minutes}分${String.format("%.1f", seconds)}秒"
        } else {
            "残り ${String.format("%.1f", seconds)}秒"
        }
    }

 // リポジトリ更新通知用
    private data class RepoUpdateNotification(
        val modelKey: String,
        val displayName: String,
        val lastModifiedRemote: String?,
        val localFileSize: Long,
        val remoteFileSize: Long?
    )

    @Composable
    private fun NezumiComposeTheme(content: @Composable () -> Unit) {
        val bg = colorResource(id = R.color.bg_session_list)
        val primary = colorResource(id = R.color.primary)
        val onPrimary = colorResource(id = R.color.nezumi_on_primary)
        val primaryContainer = colorResource(id = R.color.nezumi_primary_container)
        val onPrimaryContainer = colorResource(id = R.color.nezumi_on_primary_container)
        val surface = colorResource(id = R.color.surface_card)
        val onSurface = colorResource(id = R.color.text_primary)
        val onSurfaceVariant = colorResource(id = R.color.text_secondary)

        val colorScheme = if (isSystemInDarkTheme()) {
            darkColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = primary,
                onSecondary = onPrimary,
                secondaryContainer = primaryContainer,
                onSecondaryContainer = onPrimaryContainer,
                tertiary = primary,
                onTertiary = onPrimary,
                tertiaryContainer = primaryContainer,
                onTertiaryContainer = onPrimaryContainer,
                background = bg,
                onBackground = onSurface,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surface,
                onSurfaceVariant = onSurfaceVariant
            )
        } else {
            lightColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = primary,
                onSecondary = onPrimary,
                secondaryContainer = primaryContainer,
                onSecondaryContainer = onPrimaryContainer,
                tertiary = primary,
                onTertiary = onPrimary,
                tertiaryContainer = primaryContainer,
                onTertiaryContainer = onPrimaryContainer,
                background = bg,
                onBackground = onSurface,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surface,
                onSurfaceVariant = onSurfaceVariant
            )
        }

        val assetContext = LocalContext.current

        val notoFamily = remember(assetContext.assets) {

            createNotoSansJpFontFamily(assetContext.assets)

        }

        val notoTypography = remember(notoFamily) {

            createNotoSansJpTypography(notoFamily)

        }

        MaterialTheme(

            colorScheme = colorScheme,

            typography = notoTypography,

            content = content

        )
    }


    /**
 * ローカルインポートモデルの「検索＋並び替え」バー。
     *
     * importedTasks が 0 件のときも表示されるように、表示条件不要で常設。
     */
    @Composable
    private fun ImportedModelsFilterBar() {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = importedSearchQuery,
                onValueChange = { importedSearchQuery = it },
                label = { Text(stringResource(id = R.string.model_settings_search_added_models)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    if (importedSearchQuery.isNotEmpty()) {
                        IconButton(onClick = { importedSearchQuery = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "クリア")
                        }
                    }
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        // 名前順 → 更新順 → サイズ順 をトグル循環
                        importedSortKey = when (importedSortKey) {
                            ImportedSortKey.NAME -> ImportedSortKey.UPDATED
                            ImportedSortKey.UPDATED -> ImportedSortKey.SIZE
                            ImportedSortKey.SIZE -> ImportedSortKey.NAME
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("並び替え: ${importedSortKey.label}")
                }
                OutlinedButton(
                    onClick = { importedSortDescending = !importedSortDescending }
                ) {
                    Text(if (importedSortDescending) "降順" else "昇順")
                }
            }
        }
    }

    /**
 * importedTasks に「検索クエリ」と「並び替え」を適用して返す。
     *
     * - 検索: shortDisplayName / fileNameStem / hfRepoQualifier に部分一致（大文字小文字無視）
     * - 並び替え: NAME / UPDATED (lastModified) / SIZE (length) × 昇順 / 降順
     */
    private fun applyImportedModelFilters(
        tasks: List<ModelFileManager.ImportedTaskModel>
    ): List<ModelFileManager.ImportedTaskModel> {
        val q = importedSearchQuery.trim()
        val filtered = if (q.isEmpty()) {
            tasks
        } else {
            tasks.filter { m ->
                m.shortDisplayName.contains(q, ignoreCase = true) ||
                    m.fileNameStem.contains(q, ignoreCase = true) ||
                    (m.hfRepoQualifier?.contains(q, ignoreCase = true) == true)
            }
        }
        val comparator: Comparator<ModelFileManager.ImportedTaskModel> = when (importedSortKey) {
            ImportedSortKey.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.shortDisplayName }
            ImportedSortKey.UPDATED -> compareBy { runCatching { java.io.File(it.path).lastModified() }.getOrDefault(0L) }
            ImportedSortKey.SIZE -> compareBy { runCatching { java.io.File(it.path).length() }.getOrDefault(0L) }
        }
        val sorted = filtered.sortedWith(comparator)
        return if (importedSortDescending) sorted.reversed() else sorted
    }
}
