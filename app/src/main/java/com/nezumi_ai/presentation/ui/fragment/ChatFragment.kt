@file:Suppress("unused")

package com.nezumi_ai.presentation.ui.fragment

import com.nezumi_ai.data.inference.cloud.*

import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.provider.MediaStore
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
// pointerInput: ロードオーバーレイのタップ消費用
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.material3.LinearProgressIndicator
import com.nezumi_ai.presentation.ui.composable.SvgSpinner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.nezumi_ai.presentation.ui.composable.ErrorModalDialog
import com.nezumi_ai.presentation.ui.composable.ErrorModalDialogContent
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.nezumi_ai.BuildConfig
import com.nezumi_ai.R
import com.nezumi_ai.presentation.ui.widget.ClipboardAwareEditText
import com.nezumi_ai.presentation.ui.screen.ChatScreen
import com.nezumi_ai.presentation.ui.screen.ChatMentionOption
import com.nezumi_ai.presentation.navigation.AppRoute
import com.nezumi_ai.data.database.NezumiAiDatabase
import com.nezumi_ai.data.inference.ModelFileManager
import com.nezumi_ai.data.inference.NezumiTool
import com.nezumi_ai.data.inference.ToolPreferences
import com.nezumi_ai.data.inference.McpToolPromptBuilder
import com.nezumi_ai.data.inference.stripGemmaTokens
import com.nezumi_ai.data.inference.stripTxtFileBlocks
import com.nezumi_ai.data.inference.stripVideoBlocks
import com.nezumi_ai.data.media.VideoAttachmentEncoding
import com.nezumi_ai.data.media.TextFileAttachmentEncoding
import com.nezumi_ai.data.repository.ChatSessionRepository
import com.nezumi_ai.data.repository.MemoryRepository
import com.nezumi_ai.data.repository.MessageRepository
import com.nezumi_ai.data.repository.PresetRepository
import com.nezumi_ai.data.repository.SettingsRepository
import com.nezumi_ai.presentation.viewmodel.ChatViewModel
import com.nezumi_ai.presentation.viewmodel.ChatViewModelFactory
import com.nezumi_ai.presentation.viewmodel.ImageGenConfirmationRequest
import com.nezumi_ai.presentation.ui.adapter.MessageAdapter
import com.nezumi_ai.data.inference.ToolCallState
import com.nezumi_ai.data.inference.remote.EngineLoadLogHub
import com.nezumi_ai.presentation.ui.composable.ToolCallProgressBar
import com.nezumi_ai.presentation.ui.composable.MediaPreviewBar
import com.nezumi_ai.utils.ImportedModelCapabilityStore
import com.nezumi_ai.utils.PreferencesHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlin.math.max
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import com.nezumi_ai.presentation.ui.theme.createNotoSansJpFontFamily
import com.nezumi_ai.presentation.ui.theme.nezumiSwitchColors
import com.nezumi_ai.presentation.ui.theme.createNotoSansJpTypography

class ChatFragment : Fragment() {

    companion object {
        private const val TAG = "ChatFragment"
        /** ドロップダウン・ヘッダーで長いラベルを省略するときの先頭文字数 */
        private const val MODEL_NAME_DISPLAY_CHARS = 16
        /** 画像のマルチセレクト上限。 LiteRtLmEngine.MAX_VISION_IMAGES と揃える。 */
        private const val MAX_SELECTABLE_IMAGES = 5

        /**
         * プレーンテキストとして扱えるファイル拡張子。
         * md / js / ts / cs / log / txt / py をはじめ、ソースコード・設定・データ交換系を広く含む。
         */
        private val TEXT_FILE_EXTENSIONS = setOf(
            "txt", "md", "markdown", "log", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx",
            "cs", "java", "kt", "kts", "c", "h", "cpp", "cc", "hpp", "go", "rs", "rb",
            "php", "swift", "sh", "bash", "zsh", "bat", "ps1", "json", "yaml", "yml",
            "xml", "html", "htm", "css", "scss", "less", "sql", "ini", "cfg", "conf",
            "toml", "csv", "tsv", "gradle", "properties", "env", "gitignore", "lua", "r"
        )
    }

    private suspend fun buildMentionOptions(
        context: android.content.Context,
        toolCallingEnabled: Boolean
    ): List<ChatMentionOption> {
        if (!toolCallingEnabled) return emptyList()
        val skills = viewModel.mentionableSkillsForCurrentPreset().map { skill ->
            ChatMentionOption(
                kind = "スキル",
                displayName = skill.name,
                promptText = "skill ${skill.name}",
                searchText = skill.name
            )
        }
        val enabledTools = ToolPreferences(context).getEnabledTools()
        val builtInTools = enabledTools.filter { tool ->
            when (tool) {
                NezumiTool.LIST_ALARMS ->
                    NezumiTool.SET_ALARM in enabledTools || NezumiTool.DISMISS_ALARM in enabledTools
                NezumiTool.LIST_TIMERS ->
                    NezumiTool.START_TIMER in enabledTools || NezumiTool.STOP_TIMER in enabledTools
                else -> true
            }
        }.map { tool ->
            val toolName = when (tool) {
                NezumiTool.GET_TIME -> "getCurrentTime"
                NezumiTool.GET_BATTERY -> "getBatteryLevel"
                NezumiTool.SET_ALARM -> "setAlarm"
                NezumiTool.DISMISS_ALARM -> "dismissAlarm"
                NezumiTool.LIST_ALARMS -> "listAlarms"
                NezumiTool.FLASHLIGHT -> "setFlashlight"
                NezumiTool.START_TIMER -> "startTimer"
                NezumiTool.STOP_TIMER -> "stopTimer"
                NezumiTool.LIST_TIMERS -> "listTimers"
                NezumiTool.GENERATE_IMAGE -> "generateImage"
                NezumiTool.SEARCH_MEMORY -> "searchMemory"
                NezumiTool.SAVE_MEMORY -> "saveMemory"
                NezumiTool.WEB_SEARCH -> "webSearch"
                NezumiTool.WEB_FETCH -> "webFetch"
                NezumiTool.CONVERT_MD_TO_DOCUMENT -> "convertMdToDocument"
            }
            ChatMentionOption(
                kind = "ツール",
                displayName = tool.displayName,
                promptText = "Tool $toolName",
                searchText = "$toolName ${tool.displayName}"
            )
        }
        val imageModelTool = if (NezumiTool.GENERATE_IMAGE in enabledTools) {
            listOf(
                ChatMentionOption(
                    kind = "ツール",
                    displayName = "画像モデル一覧",
                    promptText = "Tool listSdModels",
                    searchText = "listSdModels 画像モデル一覧"
                )
            )
        } else {
            emptyList()
        }
        val mcpTools = McpToolPromptBuilder.resolveTools(context).map { tool ->
            val displayName = "${tool.serverName}: ${tool.name}"
            ChatMentionOption(
                kind = "ツール",
                displayName = displayName,
                promptText = "Tool ${tool.qualifiedName}",
                searchText = "${tool.qualifiedName} ${tool.name} ${tool.serverName}",
                aliases = listOf(tool.qualifiedName, tool.name, displayName)
            )
        }
        return skills + builtInTools + imageModelTool + mcpTools
    }

    private fun modelDisplaySuffix(label: String): String =
        if (label.length <= MODEL_NAME_DISPLAY_CHARS) label
        else label.take(MODEL_NAME_DISPLAY_CHARS).trimEnd() + "…"

    private fun isImageGenerationToolState(state: ToolCallState?): Boolean =
        when (state) {
            is ToolCallState.Executing -> state.toolName.equals("generate_image", ignoreCase = true)
            else -> false
        }

    // XML レイアウト (fragment_chat.xml) を廃止し Compose 化。スクロール制御は
    // 複雑な RecyclerView 追従ロジックを温存するため、一覧のみ AndroidView でホストし、
    // その参照をここに保持する。テキスト入力も IME 画像コミット対応のため
    // ClipboardAwareEditText を AndroidView でホストして参照を保持する。
    private var messagesRv: RecyclerView? = null
    private var messageInputView: ClipboardAwareEditText? = null
    private var isViewCreated = false
    private var defaultInputHint: CharSequence? = null
    // ヘッダー表示用の Compose State (旧 binding.chatTitle / binding.modelName)
    private var chatTitleText by mutableStateOf("")
    private var chatTitleContentDesc by mutableStateOf<String?>(null)
    private var modelNameText by mutableStateOf("")
    private var headerColorArgb by mutableStateOf<Int?>(null)
    private var inputEnabledState by mutableStateOf(true)
    private var inputHintState by mutableStateOf("")
    private var sendEnabledState by mutableStateOf(false)
    private var mediaMenuEnabledState by mutableStateOf(true)
    private var micVisibleState by mutableStateOf(true)
    private var isRecordingState by mutableStateOf(false)
    private var recordingElapsedTextState by mutableStateOf("0:00")
    private var recordingWaveHeightsState by mutableStateOf(listOf(11, 19, 15, 11, 15, 19, 11, 15))
    private var showMessagesLoadingState by mutableStateOf(false)
    private var showEmptyStateFlag by mutableStateOf(false)
    private var toolProgressVisible by mutableStateOf(false)
    private var chatMentionOptions by mutableStateOf(emptyList<ChatMentionOption>())
    // 画像生成の確認ダイアログは ViewModel 初期化後にだけ Compose する。
    // setContent は onCreateView で登録されるが、viewModel 代入は onViewCreated なので、
    // このフラグが立つまで ImageGenConfirmationDialog を合成しない。
    private var imageGenConfirmHostReady by mutableStateOf(false)

    private lateinit var viewModel: ChatViewModel
    private lateinit var adapter: MessageAdapter
    private val navigationSessionId: Long
        get() = arguments?.getLong(AppRoute.Arguments.SESSION_ID, -1L) ?: -1L
    private val navigationIsIncognito: Boolean
        get() = arguments?.getBoolean(AppRoute.Arguments.IS_INCOGNITO, false) ?: false
    private var modelOptions: List<ModelOption> = emptyList()
    private var responseTypingAnimationJob: Job? = null
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var presetRepository: PresetRepository
    private var isGenerating = false
    private var isModelLoadingNow = false
    private var isEmbeddingDownloading = false
    // 入力欄 enabled は複数 StateFlow が個別に上書きすると競合する。
    //   isChatReady / isModelLoading / 録音中 を合成して再計算する。
    private var isChatReadyNow = false

    /**
     * 入力欄の有効状態を単一の式で再計算する。
     * 以前は isChatReady / isModelLoading / embeddingDownload の各 collect が
     * inputEnabledState を個別に上書きしており、後から来た false のイベントや
     * embedding 完了の true がロード中に再有効化するなど、起動直後や
     * モデル切替直後に入力不能/操作不能になる原因になっていた。
     */
    private fun recomputeInputEnabled() {
        inputEnabledState = isChatReadyNow && !isModelLoadingNow && !isRecordingAudio
    }

    // 入力欄のテキスト変化を監視して送信ボタンの有効/無効 (青/グレー) を即時反映する。
    // Bug fix (何も入力されていないのに送信ボタンが青い):
    //   旧実装はテキストの有無を監視していなかったため、空欄でも有効 (青) のままだった。
    private val inputTextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            renderSendButtonState()
        }
    }
    private var currentBackendType = "CPU"
    private var currentModelKey = "E2B"

 // セッション切り替え最適化: navigateToChatSession がフラグメントを再生成する代わりに、
    //   このメソッドを呼んでセッションIDだけ切り替えることでページ遷移の重さを軽減する。
    //   MainActivity.navigateToChatSession から呼ばれる。
    fun switchSession(sessionId: Long) {
        if (!isViewCreated || !isAdded) return
        contextMeterText = getString(R.string.context_meter_format, 0, 0)
        contextMeterToolFraction = 0f
        contextMeterSystemFraction = 0f
        contextMeterChatFraction = 0f
        contextMeterMediaFraction = 0f
        contextMeterModelLoaded = false
        contextMeterMediaTokens = 0
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                settingsRepository.saveCurrentSessionId(sessionId)
                val prefs = requireContext().getSharedPreferences("nezumi_ai_prefs", android.content.Context.MODE_PRIVATE)
                prefs.edit().putLong("current_session_id", sessionId).apply()
                viewModel.setCurrentSession(sessionId)
                withContext(Dispatchers.Main) {
                    pendingInitialScrollToBottom = true
                    userScrolledAwayDuringGeneration = false
                    // セッション切替時は変換キャッシュをクリアする (id は DB 採番で
                    // セッション間で一意だが、メモリ節約のため明示的に捨てる)。
                    sanitizedContentCache.clear()
                    // ドロワーの履歴リストは「セッション更新」をきっかけにしか
                    // ハイライトを再評価しない。switchSession 経由の切り替えでは
                    // 履歴の並びが変わらないため通知が来ず、前のセッションの
                    // ハイライトが残り続けるバグがあったので、ここで明示的に
                    // ハイライトだけ最新のセッションへ追随させる。
                    (activity as? com.nezumi_ai.MainActivity)?.refreshDrawerSessionHighlight()
                }
            } catch (e: Exception) {
                Log.e(TAG, "switchSession failed", e)
            }
        }
    }
    private var responseTypingVisible by mutableStateOf(false)
    private var responseTypingText by mutableStateOf("")
    private var modelLoadingOverlayVisible by mutableStateOf(false)
    private var modelLoadingText by mutableStateOf("")
    private var engineLoadLogText by mutableStateOf("")
    private var showEngineLoadLog by mutableStateOf(false)
    private var contextMeterText by mutableStateOf("")
    private var contextMeterToolFraction by mutableStateOf(0f)
    private var contextMeterSystemFraction by mutableStateOf(0f)
    private var contextMeterChatFraction by mutableStateOf(0f)
    private var contextMeterMediaFraction by mutableStateOf(0f)
    private var contextMeterModelLoaded by mutableStateOf(false)
    private var contextMeterAwaitingSend by mutableStateOf(true)
    private var contextMeterTotalOnly by mutableStateOf(false)
    // コンテキストメーター正確化: 実測トークンのうち画像・音声由来のトークン数 (詳細表示用)
    private var contextMeterMediaTokens by mutableStateOf(0)
 // 新: コンテキストメーターの表示可否。全般タブで切り替えられる。既定は表示しない。
    private var contextMeterVisible by mutableStateOf(false)
    // クラウドモデル選択中はコンテキストメーターを表示しない。
    //   (ローカル推定文字数は API 側の実コンテキスト消費と一致しないため非表示方針)
    private var isCloudModelSelected by mutableStateOf(false)
    // メーターをタップしたときに表示する raw コンテキストモーダルの可視フラグと中身。

    // Bug fix(#43): t/s ・ TTFT トグルの値をフラグメント側でも保持し、onResume で変化を検知して
    // MessageAdapter に強制リバインドを依頼する。これにより、設定タブでトグルした直後に
    // チャット画面に戻ってきたとき、既存 ViewHolder でも即座に反映される。
    private var showTpsIndicator: Boolean = false
    private var showTtftIndicator: Boolean = false
    private var scrollToBottomVisible by mutableStateOf(false)
    private var thinkingToggleVisible by mutableStateOf(false)
    private var thinkingToggleEnabled by mutableStateOf(false)
    private var thinkingToggleChecked by mutableStateOf(false)
    private var thinkingToggleText by mutableStateOf("")
    // 常時 Thinking テンプレートではトグルを出すが OFF にできない (ロック)。
    private var thinkingToggleSwitchable by mutableStateOf(true)
    // 添付シートのエフォートセグメント (low / medium / high)。PreferencesHelper に永続化。
    private var thinkingEffort by mutableStateOf(PreferencesHelper.THINKING_EFFORT_LOW)
    // 要望: 思考強度 UI はテンプレートが reasoning_effort を解釈するモデルのみ表示。
    // 初期値 true は未評価時のちらつき防止で、updateThinkingToggleVisibility() が即時補正する。
    private var thinkingEffortVisible by mutableStateOf(true)
    // 添付シートの思考強度。GGUF の chat_template 読みは重いので、メニューを開く
    // メインスレッドでは読まず、モデル選択時に IO で解決した値だけを使う。
    private var attachmentEffortLevels by mutableStateOf<List<String>>(emptyList())
    private var currentToolCallState by mutableStateOf<ToolCallState?>(null)
    private var currentImageGenProgress by mutableStateOf<Pair<Int, Int>?>(null)
    private var messagesIsEmpty by mutableStateOf(true)
    private var isUserAtBottom = true
    private var wasImeVisible = false
    private var autoScrollPosted = false
    // ★ パフォーマンス修正 (#streaming-scroll-jank): トークン emit のたびに
    //   48ms 間隔で最大 autoFollowMaxFrames フレームの postOnAnimation 連鎖が走り、
    //   長いセッションではユーザーのスクロール操作と競合してカクついていた。
    //   96ms に緩和しても追従の視覚的遅延はほぼ知覚されず、スクロール負荷は半減する。
    private val autoScrollDebounceMs = 96L

    // ストリーミング高速化 (#streaming-scroll-jank): 生成中は _messages Flow が
    // トークン単位で再emitされ、毎回全メッセージに stripGemmaTokens 等の文字列変換を
    // 掛けていたため、履歴が長いセッションほど生成中のスクロールがカクついていた。
    // 変換は冪等なので message.id -> (元content, 変換後content) でキャッシュし、
    // 差分（通常はストリーミング中の末尾メッセージ）だけを変換する。
    private val sanitizedContentCache = HashMap<Long, Pair<String, String>>()
    private val autoFollowMaxFrames = 18
    private val immediateScrollMaxFrames = 10
    private val autoFollowBottomThresholdPx = 120
    private var lastKnownScrollRange = 0
    private var lastObservedPresetId: String? = null
    // バグ修正: モデル削除でプリセットが未選択状態になった際のダイアログが
    // onResume のたびに重複して出ないようにするためのガード。
    private var presetModelUnselectedDialogShownForPresetId: String? = null
    private var pendingInitialScrollToBottom = true
    // 生成中にユーザーが意図的に上スクロールしたときだけ true。
    // 最下部に戻るか送信するとリセット。
    private var userScrolledAwayDuringGeneration = false
    // ユーザーが RecyclerView を直接ドラッグしている間だけ true。
    // プログラム側の scrollBy / postOnAnimation で auto-follow を誤停止しないために分離して扱う。
    private var userIsDraggingMessages = false
    // 自動追従中は、テーブル列追加などの大きな再レイアウトで底判定が一瞬外れても維持する。
    // ユーザーが明示的に上へドラッグした時だけ false にする。
    private var autoFollowBottomLocked = true
    // 生成完了直後の後処理フェーズ (TPS 表示 / 再生成・読み上げボタン / Markdown 再レイアウト等が
    // 遅延登場する短時間) では、shouldAutoFollowBottom() が false でも末尾追従を強制するためのフラグ。
    // これが true の間は下矢印ボタンも表示しない（自動で下に着地するため）。
    private var postGenerationSettleActive = false

    /**
 * 再生成タップ後、AI メッセージの animateContentSize 完了コールバックを受けたときにだけ
     *   生成物の下端までスクロールさせるワンショットフラグ。
     *   生成中 (isGenerating=true) の普段は既存の shouldAutoFollowBottom() 経路で追従するので
     *   ここでは生成完了後の一回のジャンプだけを担当する。
     */
    private var scrollToBottomOnNextAiLayout = false

    private data class ScrollAnchor(val position: Int, val offset: Int)

    private val autoScrollRunnable = Runnable {
        autoScrollPosted = false
        followBottomAfterLayout()
    }

    // Phase 11: 複数画像対応（Compose State管理で UI 再構成を自動化）
    private var selectedImageUrisList by mutableStateOf<List<String>>(emptyList())
    private var selectedAudioUri by mutableStateOf<String?>(null)  // State管理化
    /**
     * 選択された元動画 URI とメタ情報。DB スキーマを変えない方針でメモリ内のみ保持。
     * ビュワーとプレビューでの "動画を見せる" 用と、送信時に Gemma 4 向けプロンプトに
     * <video> ブロック (音声メタ / フレーム一覧) を差し込むための情報源として使う。
     */
    private var selectedVideoUri by mutableStateOf<String?>(null)
    private var selectedVideoDurationMs: Long = 0L
    private var selectedVideoFrameCount: Int = 0
    /**
     * テキストファイル添付の一覧。内容は送信時に `<txtfile>` ブロックとして
     * プロンプトへ挿入され、UI にはファイル名の一覧だけを表示する
     * (タップすると TextFileViewerDialog で中身を開ける)。
     */
    private var selectedTextFiles by mutableStateOf<List<com.nezumi_ai.data.media.TextFileAttachmentEncoding.TextFileEntry>>(emptyList())
    /** 動画選択後、フレーム/音声抽出が完了するまで true。抽出中は送信不可にする。 */
    private var isExtractingVideo by mutableStateOf(false)
    /**
     * ドキュメント添付 (PDF/Word/Excel等) の Markdown 変換が進行中かどうか。
     * 動画のフレーム抽出 (isExtractingVideo) と同じ思想で、変換完了までは
     * 送信ボタンを無効化し、プレビューバーにスピナーチップを表示する。
     */
    private var isConvertingDocument by mutableStateOf(false)
    /** 現在変換中のドキュメント名 (複数同時添付は逐次処理。表示用) */
    private var convertingDocumentName by mutableStateOf<String?>(null)
    private var cameraImageUri: Uri? = null
    private var imageInputEnabled = true
    private var audioInputEnabled = true

    // 音声録音関連
    // NOTE: 上限は 30 秒。VoiceVox / whisper 系の後段処理と体験（ダイアログ表示時間）の
    // バランスに基づく上限で、UI と MediaRecorder.setMaxDuration の両方でこの値を参照する。
    private val MAX_RECORDING_DURATION_MS = 30_000
    private var mediaRecorder: MediaRecorder? = null
    private var isRecordingAudio = false
    private var recordingAnimationJob: Job? = null
    private var recordingFile: java.io.File? = null
    private var recordingDialog: androidx.appcompat.app.AlertDialog? = null
    // インライン録音バー専用のキャンセルフラグ。
    // cancelAudioRecording() から stopAudioRecording() を呼んだときだけ true になり、
    // 録音ファイルを selectedAudioUri に搭載せずに破棄する。
    private var discardRecordingOnStop = false
    private var embeddingDownloadDialog: androidx.appcompat.app.AlertDialog? = null
    private var embeddingDownloadProgressTextView: TextView? = null
    private var embeddingDownloadProgressBar: ProgressBar? = null


    // Phase 11: 複数画像選択
    //   PickMultipleVisualMedia(maxItems=5) を使って、ピッカーの段階で 6 枚以上選べないようにする
    //   (GetMultipleContents だと picker 側で選択枚数を制限できず、後段の take(5) で無音カットになっていた)
    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_SELECTABLE_IMAGES)
    ) { uris ->
        if (!imageInputEnabled) {
            Toast.makeText(requireContext(), getString(R.string.multimodal_image_disabled), Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        if (uris.isNotEmpty()) {
            // 保険で二重にキャップする
            val remaining = (MAX_SELECTABLE_IMAGES - selectedImageUrisList.size).coerceAtLeast(0)
            if (remaining <= 0) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.multimodal_image_max_reached, MAX_SELECTABLE_IMAGES),
                    Toast.LENGTH_SHORT
                ).show()
                return@registerForActivityResult
            }
            val newUris = uris.take(remaining).map { it.toString() }
            selectedImageUrisList = (selectedImageUrisList + newUris).take(MAX_SELECTABLE_IMAGES)
            Toast.makeText(
                requireContext(),
                getString(R.string.multimodal_image_selected, newUris.size, selectedImageUrisList.size, MAX_SELECTABLE_IMAGES),
                Toast.LENGTH_SHORT
            ).show()
            updateMediaPreview()
        }
    }

    /**
     * 動画ピッカー (1本まで)。 30 秒 / 1fps でフレーム抽出し、音声トラックがあれば同時に取り出して
     * 既存の画像 + 音声パイプラインに流し込む。 Gemma 4 (LiteRT-LM 0.13.x Kotlin API) の
     * Content は Text/ImageBytes/ImageFile/AudioBytes/AudioFile のみで VideoBytes 相当はなく、
     * モデルカードも "process videos as frames" となっているため、
     * この展開によって間接的に "動画対応" させる。
     */
    private val videoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        if (!imageInputEnabled) {
            Toast.makeText(requireContext(), getString(R.string.multimodal_video_image_disabled), Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        processPickedVideo(uri)
    }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            // #10 fix: full-size image captured via EXTRA_OUTPUT is already saved to cameraImageUri
            val savedUri = cameraImageUri
            if (savedUri != null) {
                if (selectedImageUrisList.size < 5) {
                    selectedImageUrisList = selectedImageUrisList + savedUri.toString()
                    Log.d("ChatFragment", "Camera image added (full size): $savedUri")
                    Toast.makeText(requireContext(), "Photo captured (${selectedImageUrisList.size}/5)", Toast.LENGTH_SHORT).show()
                    updateMediaPreview()
                } else {
                    Toast.makeText(requireContext(), "Max 5 images allowed", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(requireContext(), getString(R.string.multimodal_image_fetch_failed), Toast.LENGTH_SHORT).show()
            }
        } else {
            Log.d("ChatFragment", "Camera cancelled by user")
        }
    }

    private val audioPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (!audioInputEnabled) {
            Toast.makeText(requireContext(), getString(R.string.multimodal_audio_disabled), Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        if (uri != null) {
            selectedAudioUri = uri.toString()
            Toast.makeText(requireContext(), getString(R.string.multimodal_audio_selected), Toast.LENGTH_SHORT).show()
            updateMediaPreview()
        }
    }

    // アクションシート「ファイル」から呼ばれる汎用ファイルピッカー。
    //   - image  : 画像として selectedImageUrisList に追加
    //   - video  : Gemma 系のみ processPickedVideo() でフレーム抽出
    //   - audio  : selectedAudioUri に採用
    //   - その他 : 拡張子で最終判定。それでも判別できなければ Toast で通知
    // SAF を経由するので Google ドライブ等の外部プロバイダーからでも選択可能。
    // NOTE: Kotlin のブロックコメントはネスト可能なので、KDoc 内に `image/*` のような
    // `/*` を含む文字列を書くと新しいブロックコメント開始と見なされて
    // ファイル末尾までコメントになってしまう。ここは 行コメントにすること。
    // ドキュメント作成カード (convert_md_to_document) の「保存」ボタン用。
    //   ツール実行時点では実体ファイルは無く、カードの payload に載っている
    //   Markdown 本文だけがある。保存ボタンが押されたら pendingDocumentSaveRequest に
    //   Markdown/形式/ファイル名を保持して SAF の保存ダイアログを開き、
    //   保存先が決まった時点で初めて Markdown からの docx/pdf/xlsx 作成を行う。
    //   カード側のスピナーは onComplete コールバックで止める。
    private data class PendingDocumentSave(
        val markdown: String,
        val format: String,
        val fileName: String,
        val onComplete: (Boolean) -> Unit
    )
    private var pendingDocumentSaveRequest: PendingDocumentSave? = null

    private val documentSaverLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        val request = pendingDocumentSaveRequest
        pendingDocumentSaveRequest = null
        if (request == null) return@registerForActivityResult
        if (destUri == null) {
            // ユーザーが保存ダイアログをキャンセルした。スピナーだけ止める。
            request.onComplete(false)
            return@registerForActivityResult
        }
        val ctx = requireContext().applicationContext
        val format = when (request.format) {
            "docx" -> com.nezumi_ai.data.document.DocumentConversionManager.TargetFormat.DOCX
            "pdf" -> com.nezumi_ai.data.document.DocumentConversionManager.TargetFormat.PDF
            "xlsx" -> com.nezumi_ai.data.document.DocumentConversionManager.TargetFormat.XLSX
            else -> null
        }
        if (format == null) {
            request.onComplete(false)
            return@registerForActivityResult
        }
        // 変換 (Apache POI / PDFBox) は IO スレッドで行う。
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val result = com.nezumi_ai.data.document.DocumentConversionManager
                    .generateFromMarkdown(
                        context = ctx,
                        markdown = request.markdown,
                        format = format,
                        baseName = request.fileName.substringBeforeLast('.')
                    )
                if (!result.success || result.filePath.isNullOrBlank()) {
                    throw java.io.IOException(result.errorMessage ?: "conversion failed")
                }
                java.io.File(result.filePath).inputStream().use { input ->
                    ctx.contentResolver.openOutputStream(destUri)?.use { output ->
                        input.copyTo(output)
                    } ?: throw java.io.IOException("openOutputStream returned null")
                }
            }.onFailure { e ->
                Log.e(TAG, "Failed to convert/save generated document: ${request.fileName}", e)
            }.isSuccess
            withContext(Dispatchers.Main) {
                request.onComplete(ok)
                context?.let {
                    Toast.makeText(
                        it,
                        getString(
                            if (ok) R.string.docgen_saved_toast else R.string.docgen_save_failed_toast
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private val genericFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            requireContext().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Throwable) { /* 一部プロバイダは permission grant 不能 */ }
        handlePickedGenericFile(uri)
    }

    // 権限リクエストランチャー
    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted) {
            launchCameraInternal()
        } else {
            Toast.makeText(requireContext(), getString(R.string.perm_camera_required), Toast.LENGTH_SHORT).show()
        }
    }

    private val recordPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted) {
            startAudioRecording()
        } else {
            Toast.makeText(requireContext(), getString(R.string.perm_microphone_required), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * ピッカーで選ばれた動画 URI をバックグラウンドで [VideoFrameExtractor] にかけ、
     *   - 先頭から 30 秒分を 1fps でフレーム化 (最大 30 枚)
     *   - 音声トラックがあれば mono PCM WAV へ変換
     * して、既存の selectedImageUrisList / selectedAudioUri に搭載する。
     * 注意: このフレーム列は画像 5 枚制限 (MAX_SELECTABLE_IMAGES) とは別建てで
     * カウントしているため、後段の take() を漏れないよう selectedImageUrisList には
     * クリア後に一括代入する。
     */
    private fun processPickedVideo(uri: android.net.Uri) {
        val ctx = requireContext().applicationContext
        isExtractingVideo = true
        renderSendButtonState()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val extracted = withContext(Dispatchers.IO) {
                    com.nezumi_ai.data.media.VideoFrameExtractor.extract(ctx, uri)
                }
                if (extracted == null || extracted.frames.isEmpty()) {
                    // コルーチン完了時にビューが破棄済みだと requireContext() が落ちるため
                    // context?.let でガードする (NPE クラッシュの修正)。
                    context?.let {
                        Toast.makeText(
                            it,
                            getString(R.string.multimodal_video_frame_extract_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }
                // フレームを PNG としてキャッシュに書き出し、 file:// URI にする
                val frameUris = withContext(Dispatchers.IO) {
                    val dir = java.io.File(ctx.cacheDir, "video_frames").apply { mkdirs() }
                    val runId = java.util.UUID.randomUUID().toString().take(8)
                    extracted.frames.mapIndexedNotNull { i, bmp ->
                        try {
                            val f = java.io.File(dir, "vf_${runId}_${i}.png")
                            java.io.FileOutputStream(f).use { out ->
                                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                            }
                            android.net.Uri.fromFile(f).toString()
                        } catch (t: Throwable) {
                            Log.w("ChatFragment", "Failed to persist frame #$i", t)
                            null
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }
                if (frameUris.isEmpty()) {
                    context?.let {
                        Toast.makeText(
                            it,
                            getString(R.string.multimodal_video_frame_save_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }
                // 既存の手動選択画像はクリアして、動画のフレームに入れ替える
                //   (画像 5 枚制限と 30 フレームの両方を一列に並べると 5 枚で切られてしまうため)
                selectedImageUrisList = frameUris
                selectedVideoUri = uri.toString()
                selectedVideoDurationMs = extracted.effectiveDurationMs
                selectedVideoFrameCount = frameUris.size
                if (audioInputEnabled) {
                    extracted.audioUriString?.let { selectedAudioUri = it }
                }
                updateMediaPreview()
            } finally {
                // 成功・失敗・早期returnのいずれでも必ずスピナーを止め、送信を再度可能にする。
                isExtractingVideo = false
                renderSendButtonState()
            }
        }
    }

    /**
     * ピッカーで選ばれたドキュメント (PDF/Word/Excel/PowerPoint) を、送信を待たず
     * この時点で Markdown に変換する。動画のフレーム抽出 (processPickedVideo) と
     * 同じ思想で、変換が完了するまで送信ボタンを無効化し、プレビューバーには
     * 変換中スピナーを表示する。
     *
     * 変換に成功すると、変換後の .md を message_media に保存した URI を持つ
     * TextFileEntry (isConvertedDocument=true) として添付一覧に載せる。
     * こうすることで、
     *   - 送信時のプロンプト埋め込みは既存の <txtfile> 経路 (buildTxtFilePromptBlocks)
     *     がそのまま .md を読むだけで済む
     *   - 添付チップ / 送信後カードのタップでビュワーから内容を確認できる
     * 変換に失敗した場合は添付せずトーストで通知する。
     */
    private fun processPickedDocument(uri: Uri, displayName: String) {
        val ctx = requireContext().applicationContext
        isConvertingDocument = true
        convertingDocumentName = displayName
        renderSendButtonState()
        updateMediaPreview()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.nezumi_ai.data.document.DocumentConversionManager
                        .extractMarkdownText(ctx, uri.toString())
                }
                if (!result.success || result.markdown.isNullOrBlank()) {
                    Log.w(
                        TAG,
                        "Document conversion failed for $displayName: " +
                            "${result.errorCode} / ${result.errorMessage}"
                    )
                    context?.let {
                        Toast.makeText(
                            it,
                            getString(R.string.docfile_convert_failed_toast, displayName),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    return@launch
                }
                // 変換結果を .md として永続化し、ビュワー表示と <txtfile> 埋め込みの
                // 両方で再利用できるようにする。name には元のファイル名 (拡張子付き) を
                // 残し、isConvertedDocument=true で「中身は .md」であることを示す。
                val mdUri = withContext(Dispatchers.IO) {
                    com.nezumi_ai.data.media.MessageMediaStore.persistTextContent(
                        ctx, result.markdown, displayName
                    )
                }
                if (mdUri == null) {
                    context?.let {
                        Toast.makeText(
                            it,
                            getString(R.string.docfile_convert_failed_toast, displayName),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    return@launch
                }
                val entry = com.nezumi_ai.data.media.TextFileAttachmentEncoding.TextFileEntry(
                    name = displayName,
                    uri = mdUri,
                    isConvertedDocument = true
                )
                if (selectedTextFiles.any { it.uri == entry.uri }) {
                    context?.let {
                        Toast.makeText(it, getString(R.string.attachment_already_added), Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                selectedTextFiles = selectedTextFiles + entry
                context?.let {
                    Toast.makeText(
                        it,
                        getString(R.string.txtfile_added_toast, displayName),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                // 成功・失敗・早期returnのいずれでも必ずスピナーを止め、送信を再度可能にする。
                isConvertingDocument = false
                convertingDocumentName = null
                renderSendButtonState()
                updateMediaPreview()
            }
        }
    }

    /**
     * Gemma 4 (LiteRT-LM) 向けのプロンプト整形。
     * 動画を送信するときだけ、ユーザー本文の先頭に英語の <video> ブロックとして
     *   <video>
     *   Audio track (0s to Ns) is attached directly to the model.
     *   Video frames sampled at 1 fps, M frames in total:
     *   img_<uuid>.jpg: 0s
     *   img_<uuid>.jpg: 1s
     *   ...
     *   </video>
     * を差し込む。
     *
     * フレームの識別子は、モデルに実際に添付される画像の basename
     * (MessageMediaStoreに persist 済みの img_<uuid>.jpg) をそのまま使う。
     * モデルが内部で参照するファイル名とプロンプト内の識別子を同一化することで、
     * 「img_c16a2de9-...の2枚目と img_8f...の3枚目の違いは…」のようなクエリも
     * 不自然なマッピングなしに成立する。
     */
    private fun buildVideoAwarePrompt(
        userText: String,
        frameUris: List<String>,
        durationMs: Long,
        hasAudio: Boolean
    ): String {
        // 動画メタ情報は <video>...</video> で囲んでモデルに渡す。
        //   - 日本語ヘッダ (【音声…】【動画フレーム一覧…】) だと Gemma 4 が日本語説明文に
        //     引っ張られて英語質問への回答も日本語化しがちだったため、英語の記述に変更。
        //   - UI の吹き出し・セッションタイトルには出さない
        //     (stripVideoBlocks で除去 / buildSessionTitle 側でも除外)。
        val frameCount = frameUris.size
        val sec = (durationMs / 1000L).coerceAtLeast(1L)
        val sb = StringBuilder()
        sb.append("<video>")
        if (hasAudio) {
            sb.append("Audio track (0s to ${sec}s) is attached directly to the model.\n")
        }
        sb.append("Video frames sampled at 1 fps, ${frameCount} frames in total:\n")
        for (i in 0 until frameCount) {
            val name = extractDisplayName(frameUris[i], fallback = "frame_${i + 1}")
            sb.append("$name: ${i}s\n")
        }
        sb.append("</video>\n")
        sb.append(userText)
        return sb.toString()
    }

    /**
     * URI 文字列からモデルに見せるファイル名 (basename) を取り出す。
     * - content:// の場合は ContentResolver の OpenableColumns.DISPLAY_NAME を優先
     * - file:// やパス付き URI なら lastPathSegment
     * - どちらも失敗したら fallback
     */
    private fun extractDisplayName(uriString: String, fallback: String): String {
        return try {
            val uri = android.net.Uri.parse(uriString)
            if (uri.scheme == "content") {
                val ctx = requireContext()
                ctx.contentResolver.query(
                    uri,
                    arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() } else null
                    } else null
                } ?: run {
                    // DISPLAY_NAME を返さないプロバイダ向けのフォールバック。
                    //   lastPathSegment は URL エンコードされた "primary:Download/cat.md"
                    //   のような形をしていることがあるので、デコードして basename を推定する。
                    uri.lastPathSegment
                        ?.let { runCatching { java.net.URLDecoder.decode(it, Charsets.UTF_8.name()) }.getOrNull() ?: it }
                        ?.substringAfterLast('/')
                        ?.substringAfterLast(':')
                        ?.takeIf { it.isNotBlank() }
                        ?: fallback
                }
            } else {
                uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: fallback
            }
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun updateMediaPreview() {
        // Phase 11: 複数画像対応
        if (selectedImageUrisList.isEmpty() && selectedAudioUri.isNullOrEmpty() &&
            selectedVideoUri.isNullOrEmpty() && selectedTextFiles.isEmpty()) {
            viewModel.clearPendingMediaPreview()
            return
        }

        // チャット欄への空メッセージ表示は不要（MediaPreviewBar で十分）
        // 画像と音声のプレビューは MediaPreviewBar（Compose）で入力欄上に直接表示
    }

    // createMediaPreviewItem メソッドは削除されました（プレビュー機能廃止）

    // removeMedia メソッドは削除されました（プレビュー機能廃止）


    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        isViewCreated = true
        imageGenConfirmHostReady = false
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                this@ChatFragment.NezumiComposeTheme {
                    ChatScreen(
                        headerColor = headerColorArgb?.let { Color(it) }
                            ?: colorResource(R.color.surface_card),
                        chatTitle = chatTitleText,
                        chatTitleContentDescription = chatTitleContentDesc,
                        modelName = modelNameText,
                        onBackClick = { (activity as? com.nezumi_ai.MainActivity)?.openDrawer() },
                        onChatTitleClick = {
                            findNavController().navigate(R.id.presetSettingsFragment)
                        },
                        headerActions = { HeaderActionsSection() },
                        contextMeter = { ContextMeterSection() },
                        messagesRecyclerFactory = { ctx ->
                            RecyclerView(ctx)
                        },
                        onMessagesRecyclerReady = { rv -> setupMessagesRecyclerView(rv) },
                        emptyState = { EmptyStateScreen() },
                        showEmptyState = showEmptyStateFlag,
                        showMessagesLoading = showMessagesLoadingState,
                        responseTyping = { ResponseTypingIndicator() },
                        toolCallProgress = { if (toolProgressVisible) ToolCallProgressSection() },
                        scrollToBottomButton = { ScrollToBottomSection() },
                        mediaPreviewBarColor = headerColorArgb?.let { Color(it) }
                            ?: colorResource(R.color.surface_card),
                        hasImage = selectedImageUrisList.isNotEmpty(),
                        hasAudio = selectedAudioUri != null,
                        imageUris = selectedImageUrisList,
                        onClearImage = { selectedImageUrisList = emptyList() },
                        onRemoveImage = { index ->
                            if (index in selectedImageUrisList.indices) {
                                selectedImageUrisList = selectedImageUrisList.filterIndexed { i, _ -> i != index }
                            }
                        },
                        audioUri = selectedAudioUri,
                        onClearAudio = { selectedAudioUri = null },
                        textFiles = selectedTextFiles,
                        onRemoveTextFile = { index ->
                            if (index in selectedTextFiles.indices) {
                                selectedTextFiles = selectedTextFiles.filterIndexed { i, _ -> i != index }
                            }
                        },
                        onOpenTextFile = { entry ->
                            com.nezumi_ai.presentation.ui.component.TextFileViewerDialog.show(
                                requireContext(), entry
                            )
                        },
                        videoUri = selectedVideoUri,
                        onClearVideo = {
                            selectedVideoUri = null
                            selectedVideoDurationMs = 0L
                            selectedVideoFrameCount = 0
                            selectedImageUrisList = emptyList()
                            selectedAudioUri = null
                        },
                        isExtractingVideo = isExtractingVideo,
                        isConvertingDocument = isConvertingDocument,
                        convertingDocumentName = convertingDocumentName,
                        onOpenViewer = { selectedKey -> openMediaViewerForPreview(selectedKey) },
                        inputBarColor = headerColorArgb?.let { Color(it) }
                            ?: colorResource(R.color.surface_card),
                        isGenerating = isGenerating,
                        sendEnabled = sendEnabledState,
                        inputEnabled = inputEnabledState,
                        inputHint = inputHintState.ifEmpty { getString(R.string.enter_message) },
                        mediaMenuEnabled = mediaMenuEnabledState,
                        micVisible = micVisibleState,
                        micEnabled = true,
                        isRecording = isRecordingState,
                        recordingElapsedText = recordingElapsedTextState,
                        recordingWaveHeights = recordingWaveHeightsState,
                        mentionOptions = chatMentionOptions,
                        onSendClick = { onSendClicked() },
                        onMediaMenuClick = { onMediaMenuClicked() },
                        onMicClick = { onMicClicked() },
                        onRecordCancel = { cancelAudioRecording() },
                        onClipboardImagePaste = { uri -> pasteFromClipboard(uri) },
                        onInputViewReady = { view ->
                            // AndroidView は再構成で EditText を作り直すことがあるため、
                            // 旧ビューからウォッチャーを外してから付け直す。
                            messageInputView?.removeTextChangedListener(inputTextWatcher)
                            messageInputView = view
                            view.addTextChangedListener(inputTextWatcher)
                        },
                        modelLoadingOverlay = { ModelLoadingOverlay() }
                    )
                    // ツール経由の generate_image は confirmationRequest を立てて承認を待つ。
                    // この Composable を合成しないとダイアログが出ず、了承できず生成が始まらない。
                    if (imageGenConfirmHostReady) {
                        ImageGenConfirmationDialog()
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyStatusBarInset()
        responseTypingText = getString(R.string.response_generating)
        modelLoadingText = getString(R.string.model_loading)
        contextMeterText = getString(R.string.context_meter_format, 0, 0)
 // 初期値として全般タブのコンテキストメーター表示フラグを反映。
        contextMeterVisible = PreferencesHelper.isShowContextMeter(requireContext())
        thinkingToggleText = getString(R.string.chat_thinking_follow_settings)
        // 旧 setupComposeIndicators() は廃止。各 Compose セクションは ChatScreen に直接渡す。

        // ViewModel初期化: DBアクセスをIOスレッドで実行してメインスレッドのブロックを防ぐ
        val appContext = requireContext().applicationContext
        val database = NezumiAiDatabase.getInstance(appContext)
        settingsRepository = SettingsRepository.fromDatabase(database)
        val sessionRepository = ChatSessionRepository(database.chatSessionDao(), settingsRepository)
        val messageRepository = MessageRepository(database.messageDao())
        presetRepository = PresetRepository(database.presetDao(), appContext)
        val memoryRepository = MemoryRepository(database.memoryDao())
 // 起動直後フリーズ対策: SharedPreferences の初回読み込みはディスク I/O を
        //   ブロックするため、UI スレッドではなく IO スレッドに逃がす。
        //   lastObservedPresetId は onResume() でのプリセット変更検知に使われるが、
        //   起動直後は変更検知が発火しないため null 初期値でも支障なく、
        //   IO で読み終わり次第 UI スレッドに書き戻す。
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val presetId = presetSelectionKey(appContext)
            withContext(Dispatchers.Main) {
                if (lastObservedPresetId == null) {
                    lastObservedPresetId = presetId
                }
            }
        }
        val factory = ChatViewModelFactory(
            appContext,
            sessionRepository,
            messageRepository,
            settingsRepository,
            presetRepository,
            memoryRepository
        )
        viewModel = ViewModelProvider(requireActivity(), factory).get(ChatViewModel::class.java)
        imageGenConfirmHostReady = true
        // エフォートは永続化値を復元し、ViewModel 側の Flow にも同期する。
        //   viewModel 代入より前に呼ぶと lateinit 未初期化でクラッシュするため、
        //   必ずこの直後に置くこと (Fix: UninitializedPropertyAccessException)。
        thinkingEffort = PreferencesHelper.getThinkingEffort(requireContext())
        viewModel.setChatSessionThinkingEffort(thinkingEffort)

        // デフォルトプリセットのモデルが未指定、または指定モデルが未ダウンロードのとき、
        // ユーザーにモデルを指定してもらう。
        // 未指定なら一般の「モデルを選択してください」導線を使い、
        // 特定モデル名が残っていて未ダウンロードの場合だけ従来の案内を出す。
        viewLifecycleOwner.lifecycleScope.launch {
            val current = withContext(Dispatchers.IO) { presetRepository.getCurrentPreset() }
            val isDefault = current?.id == com.nezumi_ai.data.repository.PresetRepository.DEFAULT_NEZUMI_AI_ID
            if (isDefault) {
                val available = withContext(Dispatchers.IO) {
                    presetRepository.isDefaultPresetModelAvailable()
                }
                if (!available) {
                    val unselected = withContext(Dispatchers.IO) {
                        presetRepository.isPresetModelUnselected(
                            com.nezumi_ai.data.repository.PresetRepository.DEFAULT_NEZUMI_AI_ID
                        )
                    }
                    if (unselected) {
                        checkAndShowPresetModelUnselectedDialog()
                    } else {
                        val first = withContext(Dispatchers.IO) {
                            com.nezumi_ai.data.preset.PresetModelCatalog
                                .downloadedModels(appContext)
                                .firstOrNull()
                        }
                        showDefaultModelMissingDialog(first?.label)
                    }
                } else {
                    checkAndShowPresetModelUnselectedDialog()
                }
            } else {
                checkAndShowPresetModelUnselectedDialog()
            }
        }

        // ヘッダータイトルのタップは Compose 側 (onChatTitleClick) で presetSettingsFragment へ遷移する。
        setupModelDisplay()

        // 保存しておいたデフォルトの入力ヒントを保持（null で上書きしないようにするため）
        // 入力欄は AndroidView(ClipboardAwareEditText) で、factory 時に enter_message が入る。
        defaultInputHint = getString(R.string.enter_message)
        inputHintState = getString(R.string.enter_message)

        // RecyclerView設定（adapterの初期化をStateFlowのcollect前に移動）
        adapter = MessageAdapter(
            // Bug fix(#Edit-Instead-Of-Revoke): 元は「取り消し」(対象メッセージ以降を
            //   削除するだけ)だったが、ペンアイコンに変更したのに合わせて「編集」に
            //   した。編集の中身は次の3ステップ:
            //     1) メッセージのテキスト本文 (内部タグ除去済み) を入力欄に戻す
            //     2) 画像/動画/音声/テキストファイル添付も、送信前と同じプレビュー
            //        state (selectedImageUrisList など) に復元する
            //     3) 対象メッセージ以降を DB から削除する (revokePromptFromMessage を流用)
            //   ステップの順序が重要: 削除は非同期 (IO スレッド) なので、UI 側の
            //   state 復元を先に同期的に済ませてから削除を投げる。
            onUserPromptEdit = { message ->
                val (videoMeta, imageUrisRaw) = VideoAttachmentEncoding.split(message.imageUri)
                val textFiles = TextFileAttachmentEncoding.extract(message.imageUri)
                val imageUris = imageUrisRaw.filter { !TextFileAttachmentEncoding.isMarker(it) }

                messageInputView?.setText(
                    message.content.stripTxtFileBlocks().stripVideoBlocks()
                )
                messageInputView?.setSelection(messageInputView?.text?.length ?: 0)

                selectedImageUrisList = imageUris
                selectedTextFiles = textFiles
                selectedVideoUri = videoMeta?.originalVideoUri
                selectedVideoDurationMs = videoMeta?.durationMs ?: 0L
                // フレーム数は動画メタに保持していないため、復元した imageUris の件数を
                // そのまま使う（動画由来でなければ 0 のまま）。
                selectedVideoFrameCount = if (videoMeta != null) imageUris.size else 0
                selectedAudioUri = videoMeta?.audioUri ?: message.audioUri

                messageInputView?.requestFocus()
                context?.let { ctx ->
                    val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager
                    messageInputView?.let { v ->
                        imm?.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    }
                }

                viewModel.revokePromptFromMessage(message.id, isEditing = true)
            },
            onAiMessageLayoutChanged = {
                if (shouldAutoFollowBottom()) {
                    scheduleAutoScrollToBottom()
                }
 // 再生成後の animateContentSize 完了を拾って一回だけ下端までジャンプする。
                if (scrollToBottomOnNextAiLayout) {
                    scrollToBottomOnNextAiLayout = false
                    autoFollowBottomLocked = true
                    scrollToBottomImmediate()
                }
            },
            onAiMessageSpeak = { message, generatedText ->
                viewModel.synthesizeText(message.id, generatedText)
            },
            onAiMessageRegenerate = { message ->
 // 再生成タップの直後は必ず末尾追従をリセットしておく。
                userScrolledAwayDuringGeneration = false
                autoFollowBottomLocked = true
                postGenerationSettleActive = false
 // animateContentSize の完了コールバックで下端までジャンプさせるフラグを立てる。
                scrollToBottomOnNextAiLayout = true
                viewModel.regenerateLastResponse(message.id)
            },
            onAiVariantSelect = { parentId, newIndex ->
                viewModel.selectAssistantVariant(parentId, newIndex)
            },
            lifecycleOwner = viewLifecycleOwner,
            viewModelStoreOwner = this,
            // 生成ドキュメント (docx/pdf/xlsx) の「保存」ボタン。
            //   カード側からファイル名と内部 URI を受け取り、SAF の保存ダイアログを開く。
            //   ランチャーの結果コールバックに対象 URI を引き渡すため pending に保持する
            //   (複数カードがあっても「最後に押されたカード」のファイルだけが対象になる)。
            onSaveGeneratedDocument = { markdown, format, fileName, onComplete ->
                pendingDocumentSaveRequest = PendingDocumentSave(markdown, format, fileName, onComplete)
                runCatching {
                    documentSaverLauncher.launch(fileName)
                }.onFailure { e ->
                    Log.e(TAG, "Error launching document saver", e)
                    pendingDocumentSaveRequest = null
                    onComplete(false)
                    context?.let {
                        Toast.makeText(
                            it,
                            getString(R.string.docgen_save_failed_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            },
            onContinueAfterToolLimit = {
                viewModel.sendMessage(getString(R.string.tool_round_limit_continue))
            }
        )
        // RecyclerView の layoutManager / adapter / スクロール監視は
        // setupMessagesRecyclerView() に移設 (AndroidView の factory で呼ばれる)。

        // スクロール監視ロジックは setupMessagesRecyclerView() に移設した。
        // AdapterDataObserverを一度だけ登録（毎回登録するとメモリリーク）
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            private fun maybeScrollToBottom() {
                if (shouldAutoFollowBottom()) {
                    scheduleAutoScrollToBottom()
                }
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = maybeScrollToBottom()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = maybeScrollToBottom()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) = maybeScrollToBottom()
        })

        // 見た目（紫バー・ヘッダ色）は「現在のセッションがシークレットか」だけで決める。
        // nav args や Activity 側のモードフラグには依存しない（セッション駆動）。
        // setCurrentSession() がセッション切替のたびに isCurrentSessionIncognito を更新する。
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isCurrentSessionIncognito.collect { isIncognito ->
                applyIncognitoModeSettings(isIncognito)
            }
        }


        viewLifecycleOwner.lifecycleScope.launch {
            settingsRepository.getSettings().collect { settings ->
                // Thinking 表示はアダプタ側で「常時表示」に固定済み。
                //   そのため adapter.setThinkingVisible(true) の呼び出しは不要になり、完全に廃止された。
                updateThinkingToggleVisibility()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.ollamaThinkingRevision.collect {
                updateThinkingToggleVisibility()
                updateMediaAvailability(currentModelKey)
            }
        }

        // セッションID取得（Navigation argsから、またはSettingsから）
        val sessionId = navigationSessionId
        if (sessionId <= 0) {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val savedSessionId = settingsRepository.loadCurrentSessionId()
                    if (savedSessionId > 0) {
                        val savedSession = sessionRepository.getSessionById(savedSessionId)
                        if (savedSession != null && !savedSession.isIncognito) {
                            Log.d("ChatFragment", "Restoring previous session: $savedSessionId")
                            val prefs = requireContext().getSharedPreferences("nezumi_ai_prefs", android.content.Context.MODE_PRIVATE)
                            prefs.edit().putLong("current_session_id", savedSessionId).apply()
 // setCurrentSession は suspend 関数に変更されたため、直接 await する
                            viewModel.setCurrentSession(savedSessionId)
                        } else {
                            Log.d("ChatFragment", "Saved session is unavailable or incognito. Creating new session.")
                            val newSessionId = sessionRepository.createSession(getString(R.string.chat_new_session_title))
                            settingsRepository.saveCurrentSessionId(newSessionId)
                            val prefs = requireContext().getSharedPreferences("nezumi_ai_prefs", android.content.Context.MODE_PRIVATE)
                            prefs.edit().putLong("current_session_id", newSessionId).apply()
                            viewModel.setCurrentSession(newSessionId)
                        }
                    } else {
                        Log.d("ChatFragment", "No saved session found. Creating new session.")
                        val newSessionId = sessionRepository.createSession(getString(R.string.chat_new_session_title))
                        settingsRepository.saveCurrentSessionId(newSessionId)
                        val prefs = requireContext().getSharedPreferences("nezumi_ai_prefs", android.content.Context.MODE_PRIVATE)
                        prefs.edit().putLong("current_session_id", newSessionId).apply()
 // setCurrentSession は suspend 関数に変更されたため、直接 await する
                        viewModel.setCurrentSession(newSessionId)
                    }
                } catch (e: Exception) {
                    Log.e("ChatFragment", "Failed to handle session", e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(requireContext(), getString(R.string.chat_session_dispatch_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    if (!navigationIsIncognito) {
                        settingsRepository.saveCurrentSessionId(sessionId)
                        // SharedPreferencesにも保存（SessionListFragmentで参照）
                        val prefs = requireContext().getSharedPreferences("nezumi_ai_prefs", android.content.Context.MODE_PRIVATE)
                        prefs.edit().putLong("current_session_id", sessionId).apply()
                    }
 // setCurrentSession は suspend 関数に変更されたため、直接 await する
                    viewModel.setCurrentSession(sessionId)

                    // 検索結果からのジャンプ: scrollToMessageId が指定されている場合
                    val scrollToId = arguments?.getLong(
                        AppRoute.Arguments.SCROLL_TO_MESSAGE_ID,
                        -1L
                    ) ?: -1L
                    if (scrollToId > 0L) {
                        withContext(Dispatchers.Main) {
                            scrollToMessageId(scrollToId)
                        }
                    }
                } catch (e: Exception) {
                    Log.e("ChatFragment", "Failed to save session", e)
                }
            }
        }

        currentToolCallState = null

        // backButton のクリックは Compose 側 (onBackClick) で openDrawer() を呼ぶ。
        // RecyclerView の IME insets アニメーションは setupMessagesRecyclerView() に移設。
        messagesRv?.let { rv ->
        ViewCompat.setWindowInsetsAnimationCallback(
            rv,
            object : androidx.core.view.WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
                private var wasAtBottom = false

                override fun onPrepare(animation: androidx.core.view.WindowInsetsAnimationCompat) {
                    wasAtBottom = isAtBottom()
                }

                override fun onProgress(
                    insets: androidx.core.view.WindowInsetsCompat,
                    runningAnimations: List<androidx.core.view.WindowInsetsAnimationCompat>
                ): androidx.core.view.WindowInsetsCompat {
                    return insets
                }

                override fun onEnd(animation: androidx.core.view.WindowInsetsAnimationCompat) {
                    if (wasAtBottom && isUserAtBottom) {
                        scrollToBottomImmediate()
                    }
                }
            }
        )
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.currentSessionId.collect {
                pendingInitialScrollToBottom = true
                userScrolledAwayDuringGeneration = false
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                viewModel.messages,
                viewModel.pendingMediaMessage
            ) { messages, pendingMedia ->
                if (pendingMedia != null) messages + listOf(pendingMedia) else messages
            }.collect { displayMessages ->
                if (BuildConfig.DEBUG && ChatViewModel.VERBOSE_STREAM_LOG) {
                    android.util.Log.d(
                        "ChatFragment",
                        "DISPLAY_MESSAGES: count=${displayMessages.size} messages=${displayMessages.map { "${it.role}:${it.content}" }}"
                    )
                }
                // インライン tool-call カード表示のため、UI 側に流す content では
                // <tool_call>...</tool_call> タグを保持したまま sanitize する。
                // タグ位置は MessageAdapter → InlineToolCallMessageBody でセグメント化され、
                // カードを差し込む目印として使われる。コピー・読み上げなどは
                // 引き続きタグなしパス (stripGemmaTokens() default = false) を使う。
                val filteredMessages = displayMessages.map { msg ->
                    val cached = sanitizedContentCache[msg.id]
                    if (cached != null && cached.first == msg.content) {
                        // 変換済みキャッシュがあれば再利用 (ストリーミング中は
                        // 末尾メッセージ以外の content は変わらないのでほぼ全件ヒットする)
                        msg.copy(content = cached.second)
                    } else {
                        val sanitized = msg.content
                            .stripGemmaTokens(preserveToolCallTags = true)
                            .stripTxtFileBlocks()
                            .stripVideoBlocks()
                        sanitizedContentCache[msg.id] = msg.content to sanitized
                        msg.copy(content = sanitized)
                    }
                }
                // メモリリーク防止: 削除済みメッセージのキャッシュが残り続けないよう、
                // キャッシュが現在件数より大きく膨らんだら生存エントリだけに間引く。
                if (sanitizedContentCache.size > displayMessages.size * 2 + 64) {
                    val liveIds = displayMessages.mapTo(HashSet()) { it.id }
                    sanitizedContentCache.keys.retainAll(liveIds)
                }
                val empty = filteredMessages.isEmpty()
                messagesIsEmpty = empty
                // ローディング中はエンプティ表示を出さない (スピナーの背後で一瞬チラつくのを防ぐ)
                showEmptyStateFlag = empty && !viewModel.isMessagesLoading.value
                adapter.submitList(filteredMessages) {
                    if (pendingInitialScrollToBottom && filteredMessages.isNotEmpty()) {
                        pendingInitialScrollToBottom = false
                        messagesRv?.post {
                            if (isViewCreated && isAdded) scrollToBottomImmediate()
                        }
                    } else if (shouldAutoFollowBottom()) {
                        scheduleAutoScrollToBottom()
                    }
                    updateScrollToBottomButtonVisibility()
                }
            }
        }

        continueOnViewCreated()
    }

    /**
     * メッセージ一覧 RecyclerView のセットアップ。AndroidView の factory から呼ばれる。
     * 旧 fragment_chat.xml の RecyclerView + onViewCreated 内の layoutManager/adapter/スクロール監視を集約。
     */
    private fun setupMessagesRecyclerView(rv: RecyclerView) {
        messagesRv = rv
        rv.layoutManager = LinearLayoutManager(requireContext()).apply {
            stackFromEnd = false
        }
        rv.adapter = adapter
        rv.itemAnimator = null

        // バグ修正: RecyclerView のスクロール状態をリアルタイム監視
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                super.onScrollStateChanged(recyclerView, newState)
                when (newState) {
                    RecyclerView.SCROLL_STATE_DRAGGING -> {
                        userIsDraggingMessages = true
                    }
                    RecyclerView.SCROLL_STATE_IDLE -> {
                        userIsDraggingMessages = false
                        // ユーザーが下端付近まで戻ったら自動追従を再開する。
                        if (isGenerating && isNearBottom(recyclerView)) {
                            autoFollowBottomLocked = true
                            userScrolledAwayDuringGeneration = false
                            scheduleAutoScrollToBottom()
                            Log.d(TAG, "USER_SCROLL_BACK_TO_BOTTOM: Re-enabling auto-follow")
                        }
                    }
                }
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                isUserAtBottom = !recyclerView.canScrollVertically(1)
                // 生成中に「上へ」ドラッグして下端から離れたときだけ auto-follow を解除する。
                if (isGenerating && userIsDraggingMessages && dy < 0 && !isNearBottom(recyclerView)) {
                    autoFollowBottomLocked = false
                    userScrolledAwayDuringGeneration = true
                }
                // 生成完了直後の settle フェーズ中でも、ユーザーが明示的に上へドラッグしたら settle を中断する。
                if (postGenerationSettleActive && userIsDraggingMessages && dy < 0 && !isNearBottom(recyclerView)) {
                    postGenerationSettleActive = false
                    autoFollowBottomLocked = false
                }
                updateScrollToBottomButtonVisibility()
            }
        })
    }

    /** + ボタン押下: 添付アクションシートを開く (IME を閉じてから)。 */
    private fun onMediaMenuClicked() {
        val v = view ?: return
        val imm = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(v.windowToken, 0)
        // Compose のクリック処理中に BottomSheet を出すと、未ロード時の再構成と
        // かち合ってメインスレッドが固まる。次のフレームで開く。
        v.post {
            if (!isAdded) return@post
            showAttachmentActionSheet()
        }
    }

    /** マイクボタン押下: 録音中なら停止、そうでなければ録音開始。 */
    private fun onMicClicked() {
        if (isRecordingAudio) {
            stopAudioRecording()
        } else {
            launchAudioRecording()
        }
    }

    /**
     * 送信ボタン押下時の実処理。旧 binding.sendButton.setOnClickListener の中身。
     */
    private fun onSendClicked() {
        if (viewModel.isLoading.value) {
            viewModel.stopGeneration()
            return
        }
        // isEnabled 制御の取りこぼし対策。動画のフレーム/音声抽出や
        // ドキュメントの Markdown 変換がまだ終わっていない間は
        // 送信できる添付物が確定していないため、ここでも明示的にブロックする。
        if (isExtractingVideo || isConvertingDocument) {
            return
        }
        val message = messageInputView?.text?.toString()?.trim() ?: ""
        val hasMediaToSend = (imageInputEnabled && selectedImageUrisList.isNotEmpty()) ||
            (audioInputEnabled && !selectedAudioUri.isNullOrEmpty()) ||
            selectedTextFiles.isNotEmpty()
        if (message.isNotEmpty() || hasMediaToSend) {
            handleSendMessage(message, hasMediaToSend)
        }
    }

    /**
     * メッセージ本文とメディアを確定して ViewModel に送信する。
     * 旧送信リスナー内のコルーチン本体。
     */
    private fun handleSendMessage(message: String, hasMediaToSend: Boolean) {
        if (message.isNotEmpty() || hasMediaToSend) {
                // ドキュメント添付 (PDF/Word/Excel等) の Markdown 変換が suspend 関数のため、
                // 送信処理全体をコルーチンで実行する。変換は IO スレッドで行い、
                // 失敗時のトーストと sendMessageWithMedia は Main に戻して呼ぶ。
                viewLifecycleOwner.lifecycleScope.launch {
                    // Fragment が変換中に detach される可能性があるため、
                    // コルーチン冒頭で applicationContext をキャプチャして使い回す。
                    val appCtx = requireContext().applicationContext
                    @Suppress("UNUSED_VARIABLE") val mediaGuard = hasMediaToSend
                    val imagesToSend = if (imageInputEnabled) selectedImageUrisList else emptyList()
                    val audioToSend = if (audioInputEnabled) selectedAudioUri else null
                    val videoUriToSend = selectedVideoUri
                    // Gemma 4 向けのプロンプト整形: 動画を送っているときだけ先頭に
                    // 英語の <video> ブロック (音声メタ / フレーム一覧) を差し込む。
                    // フレームの basename をプロンプトに埋め込むので、モデルが実際に受け取る
                    // img_<uuid>.jpg と一致させるためここで先行 persist して確定ファイル名を得る。
                    val imagesPersisted = if (videoUriToSend != null && imagesToSend.isNotEmpty()) {
                        imagesToSend.map { uriStr ->
                            com.nezumi_ai.data.media.MessageMediaStore.persistUriIfNeeded(
                                appCtx, uriStr
                            ) ?: uriStr
                        }
                    } else imagesToSend
                    // 動画本体もセッション削除時に一緒に掃除できるよう message_media にコピーしておく。
                    // 以前はピッカーが返した content:// をそのまま DB に入れていたため、
                    // セッションごと削除しても外部ストレージ側の動画は残り続けていた。
                    val videoPersisted = if (videoUriToSend != null) {
                        com.nezumi_ai.data.media.MessageMediaStore.persistVideoUriIfNeeded(
                            appCtx, videoUriToSend
                        ) ?: videoUriToSend
                    } else null
                    // テキストファイル添付: 実体を message_media に永続化した上で、
                    // 内容を <txtfile>{name:"...",body:"..."}</txtfile> としてプロンプト先頭に挿入する。
                    // このタグはモデル向けの情報であり、UI の吹き出しには表示しない
                    // (stripTxtFileBlocks で除去する)。
                    val persistedTextFiles = selectedTextFiles.mapNotNull { entry ->
                        val persisted = com.nezumi_ai.data.media.MessageMediaStore.persistTextFileIfNeeded(
                            appCtx, entry.uri, entry.name
                        )
                        if (persisted != null) entry.copy(uri = persisted) else null
                    }
                    // ドキュメント添付 (PDF/Word/Excel/PowerPoint) はピック時点で
                    // Markdown に変換済み (processPickedDocument) で、uri は変換後の
                    // .md ファイルを指している。プレーンテキスト添付と同じく
                    // buildTxtFilePromptBlocks が <txtfile>{name,body} を組み立てるだけでよい。
                    val attachmentPromptPrefix =
                        com.nezumi_ai.data.media.MessageMediaStore.buildTxtFilePromptBlocks(
                            persistedTextFiles, appCtx
                        )
                    val messageWithTextFiles = if (attachmentPromptPrefix.isNotEmpty()) {
                        attachmentPromptPrefix + message
                    } else {
                        message
                    }
                    val effectiveMessage = if (videoPersisted != null && imagesPersisted.isNotEmpty()) {
                        buildVideoAwarePrompt(
                            userText = messageWithTextFiles,
                            frameUris = imagesPersisted,
                            durationMs = selectedVideoDurationMs,
                            hasAudio = audioToSend != null
                        )
                    } else {
                        messageWithTextFiles
                    }
                    // 元動画 URI + 音声 URI + 長さ を "フレーム列の先頭にマーカーとして差し込む"
                    // ことで DB スキーマを変えずに後から MediaViewerDialog で展開できるようにする。
                    // テキスト添付は nezumi://txtfile マーカーとして imageUri 列に載せる。
                    //   DB スキーマを変えずに「このメッセージに添付されたテキストファイル一覧」を
                    //   復元できるようにするため (VideoAttachmentEncoding と同じ思想)。
                    val textFileMarkers = persistedTextFiles.map {
                        com.nezumi_ai.data.media.TextFileAttachmentEncoding.encode(it)
                    }
                    val imagesFinal = if (videoPersisted != null && imagesPersisted.isNotEmpty()) {
                        listOf(
                            com.nezumi_ai.data.media.VideoAttachmentEncoding.encode(
                                com.nezumi_ai.data.media.VideoAttachmentEncoding.Meta(
                                    originalVideoUri = videoPersisted,
                                    audioUri = audioToSend,
                                    durationMs = selectedVideoDurationMs
                                )
                            )
                        ) + imagesPersisted + textFileMarkers
                    } else {
                        imagesPersisted + textFileMarkers
                    }
                    userScrolledAwayDuringGeneration = false
                    autoFollowBottomLocked = true
                    postGenerationSettleActive = false
                    viewModel.sendMessageWithMedia(effectiveMessage, imagesFinal, audioToSend)
                    messageInputView?.text?.clear()
                    selectedImageUrisList = emptyList()
                    selectedAudioUri = null
                    selectedVideoUri = null
                    selectedVideoDurationMs = 0L
                    selectedVideoFrameCount = 0
                    selectedTextFiles = emptyList()
                    updateMediaPreview()
                }
            }
        }

    private fun continueOnViewCreated() {
        // OS の「貼り付け」経由で画像が渡ってきた時のフックは
        // ChatInputBar の onClipboardImagePaste 経由で ClipboardAwareEditText に設定済み。

        // + ボタン / マイクボタン / 録音キャンセルは Compose 側の
        // onMediaMenuClicked() / onMicClicked() / cancelAudioRecording() に移設。

 // バリアント切り替えスクロール要求を受け取るコレクター。
        //   ChatViewModel.selectAssistantVariant() から切り替え先メッセージ id が流れてくるので、
        //   そのメッセージの "一番下" をビューポート下側に合わせる。
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.scrollToVariantMessageId.collect { messageId ->
                    scrollVariantMessageBottomIntoView(messageId)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.isLoading.collect { isLoading ->
                    val wasGenerating = isGenerating
                    isGenerating = isLoading
                    // ユーザーメッセージの取り消しボタンを生成中は隠す。
                    // Bug fix: 生成中に取り消しして KV キャッシュと不整合を起こさないため。
                    adapter.setIsGenerating(isLoading)
                    renderSendButtonState()
                    if (isLoading) {
                        userScrolledAwayDuringGeneration = false
                        postGenerationSettleActive = false
                        autoFollowBottomLocked = isUserAtBottom || isNearBottom()
                        // 推論中の「応答中...」はメッセージバブル側の点滅待機に移したため、
                        // 下部インジケータは起動しない（他サービスにないため）。
                        // startResponseTypingAnimation()
                        if (autoFollowBottomLocked) {
                            messagesRv?.post {
                                val lastItem = adapter.itemCount - 1
                                if (lastItem >= 0) scrollToBottom(lastItem)
                            }
                        }
                    } else {
                        stopResponseTypingAnimation()
                        responseTypingVisible = false
                        responseTypingText = getString(R.string.response_generating)
 // Scroll bug fix: 生成完了の瞬間に、TPS 表示や各アクションボタン（再生成・スピーク）が
                        //   登場してアイテムの高さが一度局所的に変わる。この後の onItemRangeChanged は
                        //   isGenerating==false だがゆえに shouldAutoFollowBottom() は false を返し、
                        //   自動追従がかからないまま RecyclerView のレイアウト内部リセットで一番上に飛んでしまう
                        //   キャリブレーションが見られていた。
                        //   直前まで末尾追従していた場合に限り、複数フレームにわたって末尾に強制着地させることで
                        //   このジャンプを防ぐ。ユーザーが生成中に上にスクロールして見ていた場合はその位置を尊重する。
                        //   さらに: 単発の post {} だけだと、TPS/アクションボタンが遅延して登場したり、
                        //   Markdown/コードブロックの再レイアウトが後続フレームで走った場合に、その時点では
                        //   すでに isGenerating==false かつ shouldAutoFollowBottom()==false なので
                        //   一番上にジャンプしてしまう。 finishingSettleFrames の間だけ末尾追従を強制する。
                        if (wasGenerating && !userScrolledAwayDuringGeneration && autoFollowBottomLocked) {
                            postGenerationSettleActive = true
                            messagesRv?.post {
                                if (isViewCreated && isAdded) scrollToBottomImmediate()
                            }
                            messagesRv?.postDelayed({
                                if (isViewCreated && isAdded) scrollToBottomImmediate()
                            }, 32L)
                            messagesRv?.postDelayed({
                                if (isViewCreated && isAdded) scrollToBottomImmediate()
                            }, 96L)
                            messagesRv?.postDelayed({
                                if (isViewCreated && isAdded) {
                                    scrollToBottomImmediate()
                                    postGenerationSettleActive = false
                                    updateScrollToBottomButtonVisibility()
                                }
                            }, 240L)
                        } else {
                            postGenerationSettleActive = false
                            updateScrollToBottomButtonVisibility()
                        }
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.speakingMessageId.collect { messageId ->
                adapter.setSpeakingMessageId(messageId)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.chatSessionDisableThinking.collect { disabled ->
                updateThinkingToggleSelection(disabled)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.chatSessionThinkingEffort.collect { effort ->
                thinkingEffort = effort
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
                viewModel.isEmbeddingDownloadInProgress.collect { downloading ->
                    // 抽出中・埋め込みダウンロード中は入力を無効化しない。送信可否のみ
                    // renderSendButtonState() 側で isEmbeddingDownloading を見て止める。
                    // 以前は inputEnabledState = !downloading としており、コメントと矛盾し
                    // ロード中に完了イベントが来ると入力が誤って再有効化されていた。
                    isEmbeddingDownloading = downloading
                    renderSendButtonState()
                if (isGenerating) {
                    responseTypingText = when {
                        downloading -> getString(R.string.embedding_download_progress_message)
                        else -> getString(R.string.response_generating)
                    }
                }
                if (downloading) startResponseTypingAnimation() else stopResponseTypingAnimation()
            }
        }

        // Phase 3: メモリ抽出中インジケーター
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isExtracting.collect { extracting ->
                // 入力欄上部に「⟳ 記憶を整理中...」を表示
                // （既存の compressingHintText または inputHint を流用）
                if (extracting) {
                    inputHintState = getString(R.string.response_extracting)
                } else {
                    // デフォルトのヒントを復元（null をセットすると完全に消えるため）
                    inputHintState = defaultInputHint?.toString() ?: getString(R.string.enter_message)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isEmbeddingDownloadInProgress.collect { downloading ->
                if (downloading) {
                    showEmbeddingDownloadDialog()
                } else {
                    dismissEmbeddingDownloadDialog()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.embeddingDownloadProgress.collect { progress ->
                updateEmbeddingDownloadDialog(progress)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.selectedModel.collect { model ->
                currentModelKey = model
                isCloudModelSelected = CloudModelId.isCloud(model)
                refreshCurrentBackendType()
                updateMediaAvailability(model)
                updateThinkingToggleVisibility()
                updateModelNameText(model)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.sessionTitle.collect { title ->
                chatTitleContentDesc = title
                refreshPresetHeader()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            presetRepository.observePresets().collect {
                refreshPresetHeader()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.uiMessage.collect { message ->
                // ツール実行入口の長めメッセージは LONG で見せる。日本語/英語両方のプレフィックスを判定。
                val duration = if (message.startsWith("実行ツール") || message.startsWith("Running ") || message.startsWith("Tool ")) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                Toast.makeText(requireContext(), message, duration).show()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.navigationEvent.collect { event ->
                when (event) {
                    ChatViewModel.NavigationEvent.BACK_TO_HOME -> {
                        Log.i("ChatFragment", "Memory shortage detected - opening drawer instead of navigating home")
                        (activity as? com.nezumi_ai.MainActivity)?.openDrawer()
                    }
                    ChatViewModel.NavigationEvent.CLEAR_CHAT -> {}
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.meterModelLoaded.collect { loaded ->
                contextMeterModelLoaded = loaded
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.meterAwaitingSend.collect { awaiting ->
                contextMeterAwaitingSend = awaiting
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.meterTotalOnly.collect { totalOnly ->
                contextMeterTotalOnly = totalOnly
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                viewModel.contextUsageChars,
                viewModel.contextUsageTokens,
                viewModel.contextMediaTokens,
                viewModel.contextWindowSize,
                viewModel.contextMeterSegments
            ) { usedChars, exactTokens, mediaTokens, maxTokens, segments ->
                arrayOf(usedChars, exactTokens, mediaTokens, maxTokens, segments)
            }.collect { values ->
                val usedChars = values[0] as Int
                val exactTokens = values[1] as Int
                val mediaTokens = values[2] as Int
                val maxTokens = values[3] as Int
                val segments = values[4] as ChatViewModel.ContextMeterSegments
                if (!contextMeterModelLoaded) {
                    contextMeterText = getString(R.string.context_meter_format, 0, 0)
                    contextMeterToolFraction = 0f
                    contextMeterSystemFraction = 0f
                    contextMeterChatFraction = 0f
                    contextMeterMediaFraction = 0f
                    contextMeterMediaTokens = 0
                    return@collect
                }
                val media = max(segments.mediaTokens, mediaTokens).coerceAtLeast(0)
                val segmentSum = (segments.toolTokens + segments.systemTokens + segments.chatTokens + media)
                    .coerceAtLeast(0)
                val usedTokens = when {
                    exactTokens > 0 -> exactTokens
                    segmentSum > 0 -> segmentSum
                    else -> ((usedChars + 3) / 4).coerceAtLeast(0)
                }
                val safeMaxTokens = maxTokens.coerceAtLeast(1)
                contextMeterText = getString(R.string.context_meter_format, usedTokens, safeMaxTokens)
                contextMeterMediaTokens = media
                val usedRatio = (usedTokens.toFloat() / safeMaxTokens.toFloat()).coerceIn(0f, 1f)
                if (contextMeterTotalOnly) {
                    contextMeterToolFraction = 0f
                    contextMeterSystemFraction = 0f
                    contextMeterChatFraction = usedRatio
                    contextMeterMediaFraction = 0f
                } else if (segmentSum <= 0 || usedRatio <= 0f) {
                    contextMeterToolFraction = 0f
                    contextMeterSystemFraction = 0f
                    contextMeterChatFraction = 0f
                    contextMeterMediaFraction = 0f
                } else {
                    contextMeterToolFraction = usedRatio * segments.toolTokens / segmentSum
                    contextMeterSystemFraction = usedRatio * segments.systemTokens / segmentSum
                    contextMeterChatFraction = usedRatio * segments.chatTokens / segmentSum
                    contextMeterMediaFraction = usedRatio * media / segmentSum
                }
            }
        }

        // チャット履歴読み込み中スピナー: 履歴が積まれたセッションでは最初の
        // メッセージ表示まで時間がかかるため、その間は中央のぐるぐるを表示する。
        // 読み込み中はエンプティ表示も隠す (読み込み完了後のメッセージ収集側で再評価される)。
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isMessagesLoading.collect { loading ->
                if (!isViewCreated) return@collect
                showMessagesLoadingState = loading
                if (loading) {
                    showEmptyStateFlag = false
                } else if (messagesIsEmpty) {
                    showEmptyStateFlag = true
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isModelLoading.collect { loading ->
                isModelLoadingNow = loading
                modelLoadingOverlayVisible = loading
                renderSendButtonState()
                recomputeInputEnabled()
                if (loading) {
                    requireActivity().window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    requireActivity().window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.toolCallState.collect { state ->
                currentToolCallState = state
                // 入力欄上のステータスバーは画像生成ツール専用
                toolProgressVisible = isImageGenerationToolState(state)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(viewModel.messages, viewModel.toolCallState) { messages, toolState ->
                val streamingId = messages.lastOrNull { it.isStreaming && it.role == "assistant" }?.id
                streamingId to toolState
            }.collect { (streamingId, toolState) ->
                adapter.setStreamingToolCallState(streamingId, toolState)
            }
        }

 // 応答バリアント情報を Adapter に流し込む。parent ごとに (全バリアント件数, 現在選択中の index)。
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.variantInfoByParent.collect { info ->
                adapter.setVariantInfo(info)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.imageGenProgress.collect { progress ->
                currentImageGenProgress = progress
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.memoryError.collect { error ->
                if (error != null) showMemoryErrorDialog(error)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.gpuBackendFallback.collect { info ->
                if (info != null) showGpuBackendFallbackDialog(info)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.memoryWarning.collect { warning ->
                if (warning != null) showMemoryWarningDialog(warning)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.cpuCompatibilityWarning.collect { warning ->
                if (warning != null) showCpuCompatibilityWarningDialog(warning)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.modelErrorDialogMessage.collect { message ->
                if (!message.isNullOrBlank()) showModelErrorDialog(message)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isChatReady.collect { isReady ->
                isChatReadyNow = isReady
                recomputeInputEnabled()
                // sendEnabledState は renderSendButtonState() が入力有無を含めて再計算する。
                renderSendButtonState()
            }
        }

        // Bug fix (何も入力されていないのに送信ボタンが青い):
        //   ViewModel 側で入力テキストがクリアされた経路 (送信完了時など) でも
        //   EditText 表示とボタン色を同期させる。
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.inputText.collect { text ->
                    val input = messageInputView ?: return@collect
                    if (input.text?.toString() != text) {
                        input.setText(text)
                        input.setSelection(text.length)
                    }
                    renderSendButtonState()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.modelLoadingStatus.collect { status ->
                if (status.isNotEmpty()) modelLoadingText = status
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            EngineLoadLogHub.text.collect { text ->
                engineLoadLogText = text
            }
        }
        showEngineLoadLog = PreferencesHelper.isShowEngineLoadLog(requireContext())
    }

    private fun applyIncognitoModeSettings(isIncognito: Boolean) {
        // シークレットセッションの間だけスクリーンショットを禁止し、
        // 仕様どおりダークモードを強制する。シークレットセッションを抜けたら
        // ユーザーのテーマ設定（ライト/ダーク/システム）に即座に戻す。
        // どちらも recreate() を伴わず、現在のセッション状態だけで決まる（セッション駆動）。
        if (isIncognito) {
            requireActivity().window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        } else {
            if (!PreferencesHelper.isDisableScreenshot(requireContext())) {
                requireActivity().window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            PreferencesHelper.applyThemeMode(requireContext())
        }
        // Compose 化後はヘッダー / 入力バー / メディアプレビューバーの背景は
        // headerColorArgb 経由で ChatScreen に渡され、ここでの View 直接操作は不要。
        headerColorArgb = if (isIncognito)
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.incognito_surface)
        else
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.surface_card)
        disableKeyboardLearning(isIncognito)
    }

    private fun disableKeyboardLearning(disable: Boolean) {
        val isStopKeyboardLearning = PreferencesHelper.isStopKeyboardLearningEnabled(requireContext())
        val shouldDisable = disable || isStopKeyboardLearning
        val imeOptions = if (shouldDisable) {
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        } else {
            0
        }

        // Compose 化後、画面内の EditText は messageInputView (入力欄) のみ。
        // 再帰走査は不要になったため直接更新する。
        messageInputView?.let { input ->
            input.imeOptions = if (shouldDisable) {
                input.imeOptions or imeOptions
            } else {
                input.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING.inv()
            }
        }
    }

    /**
     * MainActivity 側でシークレットモードが終了/開始されたときに UI フラグを同期する。
     * これがないと通常セッションに移動してもヘッダ色などがシークレットモードのまま戻らない。
     */
    private fun presetSelectionKey(ctx: android.content.Context): String {
        val id = PreferencesHelper.getCurrentPresetId(ctx)
        val detached = PreferencesHelper.isPresetDetached(ctx)
        val override = PreferencesHelper.getPresetModelOverride(ctx)
        return "$detached|$id|$override"
    }

    override fun onResume() {
        super.onResume()
        showEngineLoadLog = PreferencesHelper.isShowEngineLoadLog(requireContext())
        disableKeyboardLearning(viewModel.isCurrentSessionIncognito.value)

        // SharedPreferences 初回読取・listFiles・プリセット取得はすべて IO へ逃がす。
        // 以前は onResume のメインスレッド上で PreferencesHelper / getCurrentPreset を
        // 呼んでいたため、チャット画面復帰時に一瞬固まることがあった。
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            // Activity 再構成などで IO 処理の完了前に Fragment が detach されると
            // requireContext() が IllegalStateException でクラッシュする。
            // 表示中でないなら処理自体を打ち切る。
            val ctx = context ?: return@launch
            val options = runCatching { buildDownloadedModelOptions() }.getOrElse { return@launch }
            val newContextMeterVisible = PreferencesHelper.isShowContextMeter(ctx)
            val newShowTps = PreferencesHelper.isShowTps(ctx)
            val newShowTtft = PreferencesHelper.isShowTtft(ctx)
            val currentPresetId = presetSelectionKey(ctx)
            val preset = presetRepository.getCurrentPreset()
            val mentionOptions = buildMentionOptions(ctx, preset?.toolCallingEnabled == true)

            withContext(Dispatchers.Main) {
                if (!isAdded || !isViewCreated) return@withContext
                modelOptions = options
                chatMentionOptions = mentionOptions
                updateModelNameText(viewModel.selectedModel.value)
                refreshCurrentBackendType()
                updateMediaAvailability(currentModelKey)
                updateThinkingToggleVisibility()
                // 設定画面などで変更された可能性のあるエフォート値を復元する。
                thinkingEffort = PreferencesHelper.getThinkingEffort(ctx, currentModelKey)
                viewModel.setChatSessionThinkingEffort(thinkingEffort)

                if (newContextMeterVisible != contextMeterVisible) {
                    contextMeterVisible = newContextMeterVisible
                    adapter.notifyDataSetChanged()
                }
                if (newShowTps != showTpsIndicator || newShowTtft != showTtftIndicator) {
                    showTpsIndicator = newShowTps
                    showTtftIndicator = newShowTtft
                    adapter.refreshPerfIndicatorVisibility(newShowTps, newShowTtft)
                }

                chatTitleText = if (preset != null) {
                    "${preset.icon} ${preset.name} ▼"
                } else {
                    getString(R.string.chat_title)
                }

                if (lastObservedPresetId != null && currentPresetId != lastObservedPresetId) {
                    lastObservedPresetId = currentPresetId
                    // プリセットを閉じたらすぐロードを始める。次フレーム待ちにすると、
                    // 復帰直後に離れたときコールバックが落ちてロード自体が始まらない。
                    // 重い初期化は ViewModel 側の IO で行い、オーバーレイは先に出す。
                    viewModel.preloadActivePresetModel()
                } else {
                    lastObservedPresetId = currentPresetId
                }

                // バグ修正: モデル管理画面でモデルを削除して戻ってきたときに、
                // 選択中のプリセットが未選択状態になっていないかここでも確認する。
                checkAndShowPresetModelUnselectedDialog()
            }
        }
    }

    private suspend fun refreshPresetHeader() {
        val preset = presetRepository.getCurrentPreset()
        chatTitleText = if (preset != null) {
            "${preset.icon} ${preset.name} ▼"
        } else {
            getString(R.string.chat_title)
        }
    }

    override fun onStop() {
        super.onStop()
        // バックグラウンドでも推論を続ける - LiteRtLmEngine の会話終了処理により
        // セッション遷移時や明示的な停止時に completeness 検証が行われる
        // onStop でのキャンセルはKVキャッシュを不完全な状態で残し、
        // 次セッションで DYNAMIC_UPDATE_SLICE エラーを引き起こすため削除
    }

    private fun applyStatusBarInset() {
        // ステータスバーだけを ComposeView の余白に反映する。IME / ナビゲーションバーは
        // ChatInputBar 側の Compose Insets で処理し、入力欄を画面外へ押し出さない。
        val rootView = view ?: return
        val initialTop = rootView.paddingTop
        val initialBottom = rootView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { root, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val imeInset = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            root.updatePadding(
                top = initialTop + topInset,
                bottom = initialBottom
            )
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) && imeInset > 0
            if (imeVisible && !wasImeVisible) {
                scrollToBottomImmediate()
            }
            wasImeVisible = imeVisible
            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }


    private fun scrollToMessageId(messageId: Long) {
        viewLifecycleOwner.lifecycleScope.launch {
            // メッセージリストが描画されるまで少し待つ
            kotlinx.coroutines.delay(400L)
            val currentList = adapter.currentList
            val position = currentList.indexOfFirst { it.id == messageId }
            if (position >= 0) {
                val lm = messagesRv?.layoutManager
                    as? androidx.recyclerview.widget.LinearLayoutManager ?: return@launch
                lm.scrollToPositionWithOffset(position, 120)
                Log.d("ChatFragment", "scrollToMessageId: id=$messageId pos=$position")
            } else {
                Log.w("ChatFragment", "scrollToMessageId: messageId=$messageId not found in list")
            }
        }
    }

    /**
 * バリアント切り替え後のスクロール: 切り替え先メッセージの「一番下」に合わせる。
 * ItemView の底辺が RecyclerView のビューポート底に合わさるよう offset を計算する。
 * submitList の後で高さが確定しないことがあるので、複数フレームにわたって追従する。
     */
    private fun scrollVariantMessageBottomIntoView(messageId: Long) {
        // ユーザーの能動的スクロール状態をリセットしてこのジャンプを優先する。
        userScrolledAwayDuringGeneration = false
        viewLifecycleOwner.lifecycleScope.launch {
            // submitList で新しいリストが反映されるまでちょっと待つ
            kotlinx.coroutines.delay(48L)
            val rv = messagesRv ?: return@launch
            val lm = rv.layoutManager
                as? androidx.recyclerview.widget.LinearLayoutManager ?: return@launch
            val currentList = adapter.currentList
            val position = currentList.indexOfFirst { it.id == messageId }
            if (position < 0) {
                Log.w(TAG, "scrollVariantMessageBottomIntoView: id=$messageId not found")
                return@launch
            }
            fun landBottom() {
                if (!isViewCreated || !isAdded) return
                val view = lm.findViewByPosition(position)
                if (view == null) {
                    // まだレイアウトされていないときは、とりあえずその位置を上に見えるようジャンプし、次フレームで再試行。
                    lm.scrollToPositionWithOffset(position, 0)
                    return
                }
                val rvBottomInside = rv.height - rv.paddingBottom
                val itemBottom = view.bottom
                val delta = itemBottom - rvBottomInside
                if (delta > 0) {
                    // ItemView の底がビューポートより下: その分だけ下スクロールして底を見える位置にする。
                    rv.scrollBy(0, delta)
                } else if (view.top < rv.paddingTop) {
                    // アイテムが高すぎて一画面に収まらない場合は、底を見せつつ top をビューポートに入れることを優先しない。
                    // 、選択中バリアントの「一番下」を見せるのが目的なので delta<=0 なら何もしない。
                }
            }
            // フレーム内でビュー内にスクロールしておいてから delta 調整する。
            lm.scrollToPositionWithOffset(position, 0)
            rv.post {
                if (!isViewCreated || !isAdded) return@post
                landBottom()
                // Markdown / コードブロックの遅延レイアウトに備えて数フレーム後にも一度確定スクロールする。
                rv.postDelayed({ landBottom() }, 64L)
                rv.postDelayed({ landBottom() }, 160L)
                rv.postDelayed({
                    landBottom()
                    updateScrollToBottomButtonVisibility()
                }, 320L)
            }
            Log.d(TAG, "scrollVariantMessageBottomIntoView: id=$messageId pos=$position")
        }
    }

    private fun scrollToBottomImmediate() {
        val rv = messagesRv ?: return
        val lastItem = adapter.itemCount - 1
        if (lastItem < 0) return
        autoFollowBottomLocked = true
        rv.removeCallbacks(autoScrollRunnable)
        autoScrollPosted = false
        rv.stopScroll()
        rv.post {
            if (!isViewCreated || !isAdded) return@post
            val lm = rv.layoutManager as? LinearLayoutManager ?: return@post
            lm.scrollToPositionWithOffset(lastItem, 0)
            // Double-post to ensure layout is complete before forcing bottom
            rv.post {
                if (!isViewCreated || !isAdded) return@post
                rv.post {
                    if (!isViewCreated || !isAdded) return@post
                    forceBottomForFrames(rv, immediateScrollMaxFrames, rv.computeVerticalScrollRange())
                }
            }
        }
    }

    private fun shouldAutoFollowBottom(): Boolean {
        if (userScrolledAwayDuringGeneration) return false
        // 生成完了直後の settle フェーズも末尾追従を続ける（バグ修正: 生成完了瞬間に一番上へ飛ぶ問題）。
        if (postGenerationSettleActive) return autoFollowBottomLocked
        if (!isGenerating) return false
        return autoFollowBottomLocked || isUserAtBottom || isNearBottom()
    }

    private fun scheduleAutoScrollToBottom() {
        val rv = messagesRv ?: return
        if (autoScrollPosted) return
        autoScrollPosted = true
        rv.removeCallbacks(autoScrollRunnable)
        rv.postDelayed(autoScrollRunnable, autoScrollDebounceMs)
    }

    private fun followBottomAfterLayout() {
        val rv = messagesRv ?: return
        if (!isViewCreated || !isAdded) return
        // 呼び出し元は既に postDelayed(autoScrollDebounceMs) でデバウンス済みなので、
        // ここでさらに rv.post して 1 フレーム遅らせる必要はない。直接実行することで
        // 追従の追いつきが 1 フレーム速くなり、キューに積まれる Runnable も減る。
        followBottomForFrames(rv, autoFollowMaxFrames, rv.computeVerticalScrollRange())
    }

    private fun followBottomForFrames(rv: RecyclerView, framesRemaining: Int, previousRange: Int) {
        if (!isViewCreated || !isAdded) return
        // settle フェーズ中は isGenerating==false でも追従を継続する。
        if ((!isGenerating && !postGenerationSettleActive) || userScrolledAwayDuringGeneration) return
        if (userIsDraggingMessages) {
            Log.d(TAG, "AUTOSCROLL_STOP: user drag in progress")
            return
        }
        if (!autoFollowBottomLocked && !isNearBottom(rv)) return

        scrollRemainingDistanceToBottom(rv)
        isUserAtBottom = !rv.canScrollVertically(1)
        updateScrollToBottomButtonVisibility()

        if (framesRemaining <= 0) return
        rv.postOnAnimation {
            if (!isViewCreated || !isAdded) return@postOnAnimation
            val currentRange = rv.computeVerticalScrollRange()
            val stillNotAtBottom = rv.canScrollVertically(1)
            if (stillNotAtBottom || currentRange != previousRange) {
                followBottomForFrames(rv, framesRemaining - 1, currentRange)
            }
        }
    }

    private fun forceBottomForFrames(rv: RecyclerView, framesRemaining: Int, previousRange: Int) {
        if (!isViewCreated || !isAdded) return

        scrollRemainingDistanceToBottom(rv)
        isUserAtBottom = !rv.canScrollVertically(1)
        updateScrollToBottomButtonVisibility()

        if (framesRemaining <= 0) return
        rv.postOnAnimation {
            if (!isViewCreated || !isAdded) return@postOnAnimation
            val currentRange = rv.computeVerticalScrollRange()
            val stillNotAtBottom = rv.canScrollVertically(1)
            if (stillNotAtBottom || currentRange != previousRange) {
                forceBottomForFrames(rv, framesRemaining - 1, currentRange)
            }
        }
    }

    private fun scrollRemainingDistanceToBottom(rv: RecyclerView): Boolean {
        val distanceToBottom = (
            rv.computeVerticalScrollRange() -
                rv.computeVerticalScrollOffset() -
                rv.computeVerticalScrollExtent()
            ).coerceAtLeast(0)
        if (distanceToBottom <= 0) return false
        rv.scrollBy(0, distanceToBottom)
        return true
    }

    private fun isNearBottom(rv: RecyclerView? = messagesRv): Boolean {
        rv ?: return false
        val distanceToBottom = (
            rv.computeVerticalScrollRange() -
                rv.computeVerticalScrollOffset() -
                rv.computeVerticalScrollExtent()
            ).coerceAtLeast(0)
        return distanceToBottom <= autoFollowBottomThresholdPx
    }

    private fun scrollToBottom(position: Int) {
        if (position < 0) return
        userScrolledAwayDuringGeneration = false
        autoFollowBottomLocked = true
        scrollToBottomImmediate()
    }

    private fun isAtBottom(): Boolean {
        val rv = messagesRv ?: return true
        return !rv.canScrollVertically(1)
    }

    private fun updateScrollToBottomButtonVisibility() {
        if (!isViewCreated || !isAdded) return
 // バグ修正: 生成中に自動スクロールフラグが ON のとき（=末尾追従中）は、
        //   ストリーミングで新トークンが挿入されるたびに一瞬底から離れて下矢印が
        //   チカチカ表示されてしまう。追従が有効な間は、そもそもボタンを出さない。
        //   生成完了直後の settle フェーズ中も同じ扱いにする（間もなく確実に底に着地するため）。
        val followingBottom = (isGenerating && !userScrolledAwayDuringGeneration &&
            (autoFollowBottomLocked || isUserAtBottom || isNearBottom()))
        if (followingBottom || postGenerationSettleActive) {
            scrollToBottomVisible = false
            return
        }
        scrollToBottomVisible = !isAtBottom()
    }

    private fun captureScrollAnchorIfNeeded(): ScrollAnchor? {
        if (isUserAtBottom) return null
        val rv = messagesRv ?: return null
        val lm = rv.layoutManager as? LinearLayoutManager ?: return null
        val firstVisible = lm.findFirstVisibleItemPosition()
        if (firstVisible == RecyclerView.NO_POSITION) return null
        val firstView = lm.findViewByPosition(firstVisible) ?: return null
        return ScrollAnchor(
            position = firstVisible,
            offset = firstView.top - rv.paddingTop
        )
    }

    private fun restoreScrollAnchor(anchor: ScrollAnchor) {
        val rv = messagesRv ?: return
        val lm = rv.layoutManager as? LinearLayoutManager ?: return
        rv.post {
            if (!isViewCreated || !isAdded) return@post
            lm.scrollToPositionWithOffset(anchor.position, anchor.offset)
            updateScrollToBottomButtonVisibility()
        }
    }

    private fun preserveScrollIfNeeded(block: () -> Unit) {
        val anchor = captureScrollAnchorIfNeeded()
        block()
        if (anchor != null) {
            restoreScrollAnchor(anchor)
        }
    }

    private fun setupModelDisplay() {
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val options = buildDownloadedModelOptions()
            withContext(Dispatchers.Main) {
                modelOptions = options
                updateModelNameText(viewModel.selectedModel.value)
            }
        }
    }

    private fun updateModelNameText(modelKey: String) {
        val selected = modelOptions.firstOrNull { it.key == modelKey }
        val label = selected?.label
            ?: if (com.nezumi_ai.data.inference.cloud.CloudModelId.isCloud(modelKey)) {
                com.nezumi_ai.data.inference.cloud.CloudModelId.displayLabel(modelKey)
            } else {
                modelKey.takeIf { it.isNotBlank() }
            }
            ?: getString(R.string.model_not_downloaded)
        modelNameText = modelDisplaySuffix(label)
    }

    private fun buildDownloadedModelOptions(): List<ModelOption> {
        val options = mutableListOf<ModelOption>()
        // Gemma 3n 2B / 4B は新規の選択肢から除外する（ダウンロードカードを提供しないため、
                // チャットのセレクターも Gemma 4 以降に絞る）。
        if (ModelFileManager.isDownloaded(requireContext(), ModelFileManager.LocalModel.GEMMA4_2B)) {
            options += ModelOption("Gemma4-2B", "Gemma 4 2B")
        }
        if (ModelFileManager.isDownloaded(requireContext(), ModelFileManager.LocalModel.GEMMA4_4B)) {
            options += ModelOption("Gemma4-4B", "Gemma 4 4B")
        }
        // 既存ダウンロード済みの Gemma 3n ファイルが残っている場合だけ、
        // 見えなくならないよう末尾に追記する（ダウンロードフローは剥がす）。
        if (ModelFileManager.isDownloaded(requireContext(), ModelFileManager.LocalModel.GEMMA3N_2B)) {
            options += ModelOption("Gemma3n-2B", "Gemma 3n 2B")
        }
        if (ModelFileManager.isDownloaded(requireContext(), ModelFileManager.LocalModel.GEMMA3N_4B)) {
            options += ModelOption("Gemma3n-4B", "Gemma 3n 4B")
        }
        ModelFileManager.listImportedTaskModels(requireContext()).forEach { imported ->
            val label = ImportedModelCapabilityStore.resolveDisplayName(
                requireContext(), imported.path, imported.shortDisplayName
            )
            options += ModelOption(imported.path, label)
        }
        // 構成済みクラウドモデルもチャットのモデル表示・選択肢に含める
        com.nezumi_ai.data.inference.cloud.CloudUserModelRegistry.listForContext(requireContext()).forEach { modelId ->
            if (!com.nezumi_ai.data.inference.cloud.CloudUserModelRegistry.isConfiguredForContext(requireContext(), modelId)) {
                return@forEach
            }
            if (com.nezumi_ai.utils.CloudModelVisibility.isHidden(requireContext(), modelId)) {
                return@forEach
            }
            options += ModelOption(
                modelId,
                com.nezumi_ai.data.inference.cloud.CloudModelId.displayLabel(modelId)
            )
        }
        return options
    }

    private data class ModelOption(
        val key: String,
        val label: String
    )

    private fun renderSendButtonState() {
        // Compose 化後は sendEnabledState を更新するだけで ChatInputBar が再構成される。
        // アイコン (ic_stop/ic_send) は isGenerating をそのまま渡して切り替える。
        // 動画のフレーム/音声抽出中は、まだ送信できる添付物が確定していないため送信不可にする。
        // 生成停止ボタンとしての利用（isGenerating時）は動画抽出中とは独立に常に有効のままにする。
        // 未入力かつメディア未添付のときは送信できないためグレー (無効) にする。
        // Bug fix (何も入力されていないのに送信ボタンが青い):
        //   旧実装はテキストの有無を見ていなかったため、空欄でも青いままだった。
        val hasTextInput = !messageInputView?.text.isNullOrBlank()
        val hasMediaInput = selectedImageUrisList.isNotEmpty() ||
            !selectedAudioUri.isNullOrEmpty() ||
            !selectedVideoUri.isNullOrEmpty() ||
            selectedTextFiles.isNotEmpty()
        sendEnabledState =
            isGenerating || (!isModelLoadingNow && !isExtractingVideo && !isConvertingDocument &&
                !isEmbeddingDownloading && (hasTextInput || hasMediaInput))
    }

    private fun updateMediaAvailability(modelKey: String) {
        val caps = ImportedModelCapabilityStore.resolveForModel(requireContext(), modelKey)
        imageInputEnabled = caps.imageEnabled
        audioInputEnabled = caps.audioEnabled

        // 画像入力非対応モデルでは画像・動画だけを破棄する。
        // テキスト / ドキュメント添付は画像入力の対応可否に依存しない。
        if (!imageInputEnabled) {
            selectedImageUrisList = emptyList()  // Phase 11: 複数画像対応
            selectedVideoUri = null
            selectedVideoDurationMs = 0L
            selectedVideoFrameCount = 0
        }
        if (!audioInputEnabled) {
            selectedAudioUri = null
        }
        updateMediaPreview()
        mediaMenuEnabledState = true
        // マイクボタンは入力バーに常設。モデルが音声入力に非対応なら非表示にする。
        micVisibleState = audioInputEnabled
    }

    private fun renderThinkingToggleState() {
        // シンキングON/OFFはチャット生成中でも切り替え可能にする（次回送信から反映）
        // Bug fix(#Thinking-Header):
        //   旧実装は `thinkingToggleEnabled = !isModelLoadingNow && thinkingToggleVisible` だったが、
        //   この式だと thinkingToggleVisible が一旦 false になると enabled も false に固定され、
        //   シンキング生成フェーズで modelSupportsThinking の再評価が遅れるタイミングで
        //   ヘッダーの Switch 自体が消失して見えなくなっていた。
        //   enabled を visible と切り離し、ヘッダーの表示自体は常に保ちつつ、
        //   押下可否のみロードステータスで制御する。
        // 常時 Thinking モデルはトグル自体を無効化 (ON 固定表示)。
        thinkingToggleEnabled = !isModelLoadingNow && thinkingToggleSwitchable
    }

    private fun updateThinkingToggleSelection(disabled: Boolean) {
        thinkingToggleChecked = disabled && thinkingToggleSwitchable
        thinkingToggleText = if (thinkingToggleChecked) {
            getString(R.string.chat_thinking_off_for_session)
        } else {
            getString(R.string.chat_thinking_follow_settings)
        }
    }

    private fun updateThinkingToggleVisibility() {
        val modelKey = currentModelKey
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val modelSupportsThinking = settingsRepository.modelSupportsGemmaThinking(modelKey, ctx)
            // 要望: 思考強度 (low / medium / high) はテンプレートが reasoning_effort を
            // 解釈するモデルのみ表示する。非対応モデルでは UI から消す。
            val thinkingEffortSupported = viewModel.isThinkingEffortSupportedForModel(modelKey)
            val thinkingSwitchable = viewModel.isThinkingSwitchableForModel(modelKey)
            // 添付シート用。未ロードの GGUF / LiteRT-LM でもメニュー表示時に
            // ファイル走査やエンジン問い合わせをしない。
            val effortLevels = runCatching {
                PreferencesHelper.resolveSupportedThinkingEffortLevels(ctx, modelKey)
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                if (!isAdded || !isViewCreated || currentModelKey != modelKey) return@withContext
                thinkingToggleVisible = modelSupportsThinking
                thinkingToggleSwitchable = thinkingSwitchable
                thinkingEffortVisible = thinkingEffortSupported
                attachmentEffortLevels = effortLevels
                updateThinkingToggleSelection(viewModel.chatSessionDisableThinking.value)
                renderThinkingToggleState()
            }
        }
    }

    private fun refreshCurrentBackendType() {
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val backend = settingsRepository.getBackendForModel(currentModelKey)
            withContext(Dispatchers.Main) {
                currentBackendType = backend.uppercase()
            }
        }
    }

    private fun startResponseTypingAnimation() {
        if (responseTypingAnimationJob?.isActive == true) return
        responseTypingVisible = true
        responseTypingAnimationJob = viewLifecycleOwner.lifecycleScope.launch {
            var dotCount = 0
            while (true) {
                val dots = ".".repeat(dotCount)
                val base = getString(R.string.response_generating)
                responseTypingText = base + dots
                dotCount = (dotCount + 1) % 4
                delay(350)
            }
        }
    }

    private fun stopResponseTypingAnimation() {
        responseTypingAnimationJob?.cancel()
        responseTypingAnimationJob = null
        responseTypingVisible = false
        responseTypingText = getString(R.string.response_generating)
    }

    /**
     * 旧 setupComposeIndicators()。XML の ComposeView 差し込みをやめ、
     * ChatScreen (onCreateView) に各セクションを直接渡す構成になったため廃止。
     * メディアプレビューの viewer 起動だけは Fragment のコンテキストが必要なので残す。
     */
    private fun openMediaViewerForPreview(selectedKey: String) {
        // バグ修正 (プレビュー混在): 旧実装はどのチップをタップしても
        //   「全画像 + 動画 + 音声」を詰めた MediaBundle を作っていたため、
        //   音声チップを開くと画像まで同じビュワーに出る (逆も同じ) 混在が起きていた。
        //   タップされたメディア種別だけをバンドルに入れて個別プレビューにする。
        //   動画だけは例外で、抽出フレーム (imageUris) と音声トラックを一体として
        //   扱う従来通りのバンドルを維持する。
        val context = requireContext()
        val bundle = when {
            selectedKey == "audio" ->
                com.nezumi_ai.presentation.ui.component.MediaViewerDialog.MediaBundle(
                    audioUri = selectedAudioUri,
                    title = context.getString(R.string.multimodal_media_preview_title)
                )
            selectedKey == "video" ->
                com.nezumi_ai.presentation.ui.component.MediaViewerDialog.MediaBundle(
                    imageUris = selectedImageUrisList,
                    videoUri = selectedVideoUri,
                    audioUri = selectedAudioUri,
                    title = context.getString(R.string.multimodal_video_frame_audio_title),
                    initialIndex = 0
                )
            else ->
                com.nezumi_ai.presentation.ui.component.MediaViewerDialog.MediaBundle(
                    imageUris = selectedImageUrisList,
                    title = context.getString(R.string.multimodal_media_preview_title),
                    initialIndex = if (selectedKey.startsWith("image:")) {
                        selectedKey.removePrefix("image:").toIntOrNull() ?: 0
                    } else 0
                )
        }
        com.nezumi_ai.presentation.ui.component.MediaViewerDialog.show(
            context,
            bundle
        )
    }

    /** ツール進捗バー (旧 toolCallProgressCompose)。画像生成中のみ表示。 */
    @Composable
    private fun ToolCallProgressSection() {
        ToolCallProgressBar(
            state = currentToolCallState,
            imageGenProgress = currentImageGenProgress
        )
    }

    /**
     * デフォルトプリセットのモデルが未ダウンロードのときに出すモーダル。
     * - [firstAvailableLabel] が非 null: 「<label> を使う」でデフォルトプリセットの
     *   モデルを付け替える。
     * - null: 利用可能モデルが無い旨を表示し、モデル管理画面への導線だけ出す。
     */
    private fun showDefaultModelMissingDialog(firstAvailableLabel: String?) {
        val dialog = android.app.Dialog(requireContext())
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val composeView = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)
            setContent {
                NezumiComposeTheme {
                    DefaultModelMissingDialog(
                        firstAvailableLabel = firstAvailableLabel,
                        onUseFirst = {
                            dialog.dismiss()
                            viewLifecycleOwner.lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    presetRepository.reassignDefaultPresetToFirstAvailableModel()
                                }
                            }
                        },
                        onOpenSettings = {
                            dialog.dismiss()
                            runCatching {
                                findNavController().navigate(R.id.modelSettingsFragment)
                            }
                        },
                        onLater = { dialog.dismiss() }
                    )
                }
            }
        }

        dialog.setContentView(composeView)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    @Composable
    private fun DefaultModelMissingDialog(
        firstAvailableLabel: String?,
        onUseFirst: () -> Unit,
        onOpenSettings: () -> Unit,
        onLater: () -> Unit
    ) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onLater,
            title = { Text(stringResource(id = R.string.default_model_missing_title)) },
            text = {
                Column {
                    Text(
                        stringResource(
                            id = if (firstAvailableLabel != null) R.string.default_model_missing_message
                            else R.string.default_model_missing_no_models
                        )
                    )
                }
            },
            confirmButton = {
                if (firstAvailableLabel != null) {
                    TextButton(onClick = onUseFirst) {
                        Text(stringResource(id = R.string.default_model_missing_use_first, firstAvailableLabel))
                    }
                } else {
                    TextButton(onClick = onOpenSettings) {
                        Text(stringResource(id = R.string.default_model_missing_open_settings))
                    }
                }
            },
            dismissButton = {
                Row {
                    if (firstAvailableLabel != null) {
                        TextButton(onClick = onOpenSettings) {
                            Text(stringResource(id = R.string.default_model_missing_open_settings))
                        }
                    }
                    TextButton(onClick = onLater) {
                        Text(stringResource(id = R.string.default_model_missing_later))
                    }
                }
            }
        )
    }

    /**
     * バグ修正: モデル削除で現在のプリセットが未選択状態になっていないか確認し、
     * なっていればモデル再選択ダイアログを出す。
     * 同じプリセットに対しては、ダイアログを閉じる/選択するまで再表示しない
     * ([presetModelUnselectedDialogShownForPresetId] でガード)。
     */
    private fun checkAndShowPresetModelUnselectedDialog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val preset = withContext(Dispatchers.IO) { presetRepository.getCurrentPreset() }
            if (preset == null || preset.modelId.isNotBlank()) {
                return@launch
            }
            if (presetModelUnselectedDialogShownForPresetId == preset.id) {
                return@launch
            }
            presetModelUnselectedDialogShownForPresetId = preset.id
            val options = withContext(Dispatchers.IO) {
                com.nezumi_ai.data.preset.PresetModelCatalog.downloadedModels(requireContext())
            }
            showPresetModelUnselectedDialog(preset, options)
        }
    }

    /**
     * 「モデルが削除されて未選択状態になったプリセット」向けのモデル再選択モーダル。
     * 利用可能なモデル一覧から選んでもらい、そのプリセットに割り当てる。
     */
    private fun showPresetModelUnselectedDialog(
        preset: com.nezumi_ai.data.database.entity.PresetEntity,
        options: List<com.nezumi_ai.data.preset.PresetModelOption>
    ) {
        val dialog = android.app.Dialog(requireContext())
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val composeView = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)
            setContent {
                NezumiComposeTheme {
                    PresetModelUnselectedDialog(
                        presetName = "${preset.icon} ${preset.name}".trim(),
                        options = options,
                        onConfirm = { selectedModelId ->
                            dialog.dismiss()
                            viewLifecycleOwner.lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    presetRepository.assignModelToPreset(preset.id, selectedModelId)
                                }
                                presetModelUnselectedDialogShownForPresetId = null
                                refreshPresetHeader()
                                viewModel.preloadActivePresetModel()
                            }
                        },
                        onOpenSettings = {
                            dialog.dismiss()
                            runCatching {
                                findNavController().navigate(R.id.modelSettingsFragment)
                            }
                        },
                        onLater = { dialog.dismiss() }
                    )
                }
            }
        }

        dialog.setContentView(composeView)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    @Composable
    private fun PresetModelUnselectedDialog(
        presetName: String,
        options: List<com.nezumi_ai.data.preset.PresetModelOption>,
        onConfirm: (String) -> Unit,
        onOpenSettings: () -> Unit,
        onLater: () -> Unit
    ) {
        var selectedId by remember(options) { mutableStateOf(options.firstOrNull()?.id ?: "") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onLater,
            title = { Text(stringResource(id = R.string.preset_model_unselected_title)) },
            text = {
                Column {
                    Text(
                        stringResource(
                            id = R.string.preset_model_unselected_message,
                            presetName
                        )
                    )
                    if (options.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(id = R.string.preset_model_unselected_no_models))
                    } else {
                        Spacer(Modifier.height(8.dp))
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            options.forEach { option ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedId = option.id },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selectedId == option.id,
                                        onClick = { selectedId = option.id }
                                    )
                                    Text(option.label)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (options.isNotEmpty()) {
                    TextButton(
                        onClick = { onConfirm(selectedId) },
                        enabled = selectedId.isNotBlank()
                    ) {
                        Text(stringResource(id = R.string.preset_model_unselected_confirm))
                    }
                } else {
                    TextButton(onClick = onOpenSettings) {
                        Text(stringResource(id = R.string.preset_model_unselected_open_settings))
                    }
                }
            },
            dismissButton = {
                Row {
                    if (options.isNotEmpty()) {
                        TextButton(onClick = onOpenSettings) {
                            Text(stringResource(id = R.string.preset_model_unselected_open_settings))
                        }
                    }
                    TextButton(onClick = onLater) {
                        Text(stringResource(id = R.string.preset_model_unselected_later))
                    }
                }
            }
        )
    }

    private fun showMemoryErrorDialog(error: ChatViewModel.MemoryErrorInfo) {
        val dialog = android.app.Dialog(requireContext())
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)

        val composeView = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)
            setContent {
                NezumiComposeTheme {
                    MemoryErrorDialog(
                        error = error,
                        onDismiss = {
                            dialog.dismiss()
                            viewModel.dismissMemoryError()
                        }
                    )
                }
            }
        }

        dialog.setContentView(composeView)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    /**
     * ユーザーが設定で選んだGPUバックエンドが端末で実際には使えず、CPUへ
     * 自動フォールバックした場合に表示するダイアログ。
     *
     * ユーザーに選ばせずに黙って別のバックエンドで動かし続けることは避け、
     * 「CPUで続行する」か「中止して設定を見直す」かを必ず選んでもらう。
     * setCancelable(false) にして、背景タップやバックキーでうやむやにできない
     * ようにする（ダイアログを消すには必ずどちらかのボタンを押す必要がある）。
     */
    private fun showGpuBackendFallbackDialog(info: ChatViewModel.GpuBackendFallbackInfo) {
        val dialog = android.app.Dialog(requireContext())
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)

        val composeView = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)
            setContent {
                NezumiComposeTheme {
                    GpuBackendFallbackDialog(
                        info = info,
                        onContinueOnCpu = {
                            dialog.dismiss()
                            viewModel.acknowledgeGpuBackendFallback()
                        },
                        onCancel = {
                            dialog.dismiss()
                            viewModel.cancelDueToGpuBackendFallback()
                        }
                    )
                }
            }
        }

        dialog.setContentView(composeView)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    @Composable
    private fun GpuBackendFallbackDialog(
        info: ChatViewModel.GpuBackendFallbackInfo,
        onContinueOnCpu: () -> Unit,
        onCancel: () -> Unit
    ) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { /* 明示的な選択を必須にするため何もしない */ },
            icon = {
                Image(
                    painter = painterResource(id = R.drawable.ic_errnezumi),
                    contentDescription = stringResource(id = R.string.chat_error_icon_description),
                    modifier = Modifier.size(128.dp)
                )
            },
            title = { Text(stringResource(id = R.string.chat_gpu_backend_fallback_title)) },
            text = {
                Text(
                    stringResource(
                        id = R.string.chat_gpu_backend_fallback_body,
                        info.requestedBackend,
                        info.actualBackend
                    )
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = onContinueOnCpu) {
                    Text(stringResource(id = R.string.chat_gpu_backend_fallback_continue, info.actualBackend))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = onCancel) {
                    Text(stringResource(id = R.string.chat_gpu_backend_fallback_cancel))
                }
            }
        )
    }

    @Composable
    private fun MemoryErrorDialog(
        error: ChatViewModel.MemoryErrorInfo,
        onDismiss: () -> Unit
    ) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            icon = {
                Image(
                    painter = painterResource(id = R.drawable.ic_errnezumi),
                    contentDescription = stringResource(id = R.string.chat_error_icon_description),
                    modifier = Modifier.size(128.dp)
                )
            },
            title = { Text(stringResource(id = R.string.chat_memory_error_title)) },
            text = {
                Column {
                    Text(stringResource(id = R.string.chat_memory_error_body))
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(stringResource(id = R.string.chat_memory_error_usage, error.usedMB, error.totalMB, error.usedPercent))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        stringResource(id = R.string.chat_memory_error_advice),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(id = R.string.chat_memory_error_close)) }
            }
        )
    }

    private fun showMemoryWarningDialog(warning: ChatViewModel.MemoryWarningInfo) {
        // Compose UIダイアログをDialogでラップして表示
        val dialog = android.app.Dialog(requireContext())
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)

        val composeView = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
            // ViewTreeLifecycleOwnerを明示的に設定
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)

            setContent {
                NezumiComposeTheme {
                    MemoryWarningDialog(
                        warning = warning,
                        onConfirm = {
                            dialog.dismiss()
                            val scope = if (view != null && isAdded) {
                                try {
                                    viewLifecycleOwner.lifecycleScope
                                } catch (e: Exception) {
                                    MainScope()
                                }
                            } else {
                                MainScope()
                            }
                            scope.launch {
                                try {
                                    viewModel.proceedWithModelLoad(viewModel.selectedModel.value)
                                } catch (e: Exception) {
                                    Log.e("ChatFragment", "Error in memory warning dialog continue button", e)
                                }
                            }
                        },
                        onDismiss = {
                            dialog.dismiss()
                            viewModel.cancelMemoryWarningAndGoHome()
                        }
                    )
                }
            }
        }

        dialog.setContentView(composeView)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    @Composable
    private fun MemoryWarningDialog(
        warning: ChatViewModel.MemoryWarningInfo,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit
    ) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            icon = {
                Image(
                    painter = painterResource(id = R.drawable.ic_wnezumi),
                    contentDescription = stringResource(id = R.string.warning_icon_description),
                    modifier = Modifier.size(128.dp)
                )
            },
            title = {
                Text(stringResource(id = R.string.chat_memory_warning_title))
            },
            text = {
                Column {
                    Text(stringResource(id = R.string.chat_memory_warning_body, warning.modelName))
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(stringResource(id = R.string.chat_memory_warning_device_info, warning.usedMemoryMB, warning.totalMemoryMB))
                    Text(stringResource(id = R.string.chat_memory_warning_usage, warning.usedPercent))
                    Text(
                        if (warning.lowMemoryFlag) stringResource(id = R.string.chat_memory_low_state) else stringResource(id = R.string.chat_memory_normal_state),
                        color = if (warning.lowMemoryFlag) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(stringResource(id = R.string.chat_memory_warning_continue))
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirm) {
                    Text(stringResource(id = R.string.chat_memory_warning_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(id = R.string.chat_memory_warning_cancel))
                }
            }
        )
    }

    private fun showEmbeddingDownloadDialog() {
        if (embeddingDownloadDialog?.isShowing == true) return
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        val messageView = TextView(context).apply {
            text = context.getString(R.string.embedding_download_progress_message)
            setPadding(0, 0, 0, (12 * resources.displayMetrics.density).toInt())
        }
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
            progress = 0
        }
        container.addView(messageView)
        container.addView(progressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.embedding_download_dialog_title))
            .setView(container)
            .setNegativeButton(context.getString(R.string.embedding_download_cancel)) { _, _ ->
                viewModel.cancelEmbeddingDownload()
            }
            .setCancelable(false)
            .create()

        dialog.show()
        embeddingDownloadDialog = dialog
        embeddingDownloadProgressTextView = messageView
        embeddingDownloadProgressBar = progressBar
    }

    private fun updateEmbeddingDownloadDialog(progress: ChatViewModel.EmbeddingDownloadProgress?) {
        if (embeddingDownloadDialog?.isShowing != true) return
        if (progress == null) {
            embeddingDownloadProgressTextView?.text = getString(R.string.embedding_download_preparing)
            embeddingDownloadProgressBar?.isIndeterminate = true
            return
        }
        embeddingDownloadProgressTextView?.text = "${progress.fileName}: ${progress.downloaded} / ${if (progress.total > 0) progress.total else "?"}"
        if (progress.total > 0) {
            embeddingDownloadProgressBar?.isIndeterminate = false
            embeddingDownloadProgressBar?.progress = ((progress.downloaded.toDouble() / progress.total.toDouble()) * 100).toInt().coerceIn(0, 100)
        } else {
            embeddingDownloadProgressBar?.isIndeterminate = true
        }
    }

    private fun dismissEmbeddingDownloadDialog() {
        embeddingDownloadDialog?.dismiss()
        embeddingDownloadDialog = null
        embeddingDownloadProgressTextView = null
        embeddingDownloadProgressBar = null
    }

    private fun showCpuCompatibilityWarningDialog(warning: ChatViewModel.CpuCompatibilityWarningInfo) {
        val alertDialog = androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.cpu_compat_warning_title))
            .setIcon(R.drawable.ic_nezumi_ai)
            .setMessage(
                getString(
                    R.string.model_load_warning_confirm,
                    warning.modelName,
                    warning.message.replace("", "").trim() + "\n\n"
                )
            )
            .setPositiveButton(getString(R.string.cpu_compat_warning_continue)) { _, _ ->
                val scope = if (view != null && isAdded) {
                    try {
                        viewLifecycleOwner.lifecycleScope
                    } catch (e: Exception) {
                        MainScope()
                    }
                } else {
                    MainScope()
                }
                scope.launch {
                    try {
                        viewModel.proceedWithCpuCompatibilityWarning(viewModel.selectedModel.value)
                    } catch (e: Exception) {
                        Log.e("ChatFragment", "Error in CPU compatibility warning continue button", e)
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel_generic)) { _, _ ->
                viewModel.cancelCpuCompatibilityWarning()
            }
            .setCancelable(false)
            .create()
        alertDialog.show()
    }

    private fun showModelErrorDialog(message: String) {
        // Parse message to extract title, body, and details
        val lines = message.split("\n\n")
        val title = lines.getOrNull(0) ?: getString(R.string.chat_error_generic_title)
        val body = lines.getOrNull(1) ?: lines.getOrNull(0) ?: message
        val detail = lines.getOrNull(2)

        val dialog = android.app.Dialog(requireContext()).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }

        val composeView = ComposeView(requireContext()).apply {
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                NezumiComposeTheme {
                    ErrorModalDialogContent(
                        title = title,
                        message = body,
                        detail = detail,
                        onDismiss = {
                            viewModel.dismissModelErrorDialogMessage()
                            dialog.dismiss()
                        }
                    )
                }
            }
        }

        dialog.setContentView(composeView)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    @Composable
    private fun NezumiComposeTheme(content: @Composable () -> Unit) {
        val isDark = androidx.compose.foundation.isSystemInDarkTheme()
        val primary = colorResource(id = R.color.primary)
        val onPrimary = colorResource(id = R.color.nezumi_on_primary)
        val primaryContainer = colorResource(id = R.color.nezumi_primary_container)
        val onPrimaryContainer = colorResource(id = R.color.nezumi_on_primary_container)
        val surface = colorResource(id = R.color.surface_card)
        val onSurface = colorResource(id = R.color.text_primary)
        val onSurfaceVariant = colorResource(id = R.color.text_secondary)
        val bg = colorResource(id = R.color.bg_chat)
        val colorScheme = if (isDark) {
            androidx.compose.material3.darkColorScheme(
                primary = primary, onPrimary = onPrimary,
                primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
                background = bg, onBackground = onSurface,
                surface = surface, onSurface = onSurface,
                surfaceVariant = surface, onSurfaceVariant = onSurfaceVariant
            )
        } else {
            androidx.compose.material3.lightColorScheme(
                primary = primary, onPrimary = onPrimary,
                primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
                background = bg, onBackground = onSurface,
                surface = surface, onSurface = onSurface,
                surfaceVariant = surface, onSurfaceVariant = onSurfaceVariant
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

    @Composable
    private fun EmptyStateScreen() {
        if (!messagesIsEmpty) return

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colorResource(id = R.color.bg_chat)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_nezumi_ai),
                contentDescription = "Nezumi AI Logo",
                modifier = Modifier.size(80.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(id = R.string.brand_name_display),
                style = MaterialTheme.typography.titleLarge,
                color = colorResource(id = R.color.text_primary),
                fontWeight = FontWeight.SemiBold
            )
        }
    }

    @Composable
    private fun ResponseTypingIndicator() {
        if (!responseTypingVisible) return
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            SvgSpinner(
                modifier = Modifier.padding(end = 8.dp).size(24.dp)
            )
            Text(
                text = responseTypingText,
                color = colorResource(id = R.color.text_secondary),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    @Composable
    private fun ModelLoadingOverlay() {
        if (!modelLoadingOverlayVisible) return
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colorResource(id = R.color.loading_overlay))
                // オーバーレイの空白部分をタップしたときに、下のボタンやメッセージ一覧へ
                // タッチが透過しないよう、ここでタップを消費する。
                .pointerInput(Unit) {
                    detectTapGestures(onTap = {})
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SvgSpinner(modifier = Modifier.size(48.dp))
                Text(
                    text = modelLoadingText,
                    color = colorResource(id = R.color.text_primary),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (showEngineLoadLog && engineLoadLogText.isNotEmpty()) {
                    val logScroll = rememberScrollState()
                    // 新しい行が来ても、ユーザーが上に戻しても、常に末尾へ固定する。
                    LaunchedEffect(engineLoadLogText) {
                        snapshotFlow { logScroll.maxValue }.collect { max ->
                            logScroll.scrollTo(max)
                        }
                    }
                    Text(
                        text = engineLoadLogText,
                        color = colorResource(id = R.color.text_secondary),
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(logScroll, enabled = false)
                    )
                }
            }
        }
    }

    @Composable
    private fun ContextMeterSection() {
 // 全般タブの「コンテキストメーターを表示」フラグが OFF のときは何も描画しない。
        // クラウドモデル選択中も描画しない (ローカル推定値が実態と一致しないため)。
        if (!contextMeterVisible || isCloudModelSelected || !contextMeterModelLoaded) return
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colorResource(id = R.color.surface_card))
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (contextMeterAwaitingSend) {
                    stringResource(id = R.string.context_meter_send_to_calculate)
                } else {
                    contextMeterText
                },
                color = colorResource(id = R.color.text_secondary),
                style = MaterialTheme.typography.bodySmall
            )
            if (contextMeterAwaitingSend) return@Column
            val track = colorResource(id = R.color.context_meter_track)
            val totalColor = colorResource(id = R.color.context_meter_progress)
            val toolColor = colorResource(id = R.color.context_meter_tools)
            val systemColor = colorResource(id = R.color.context_meter_system)
            val chatColor = colorResource(id = R.color.context_meter_chat)
            val mediaColor = colorResource(id = R.color.context_meter_media)
            val totalFraction = (contextMeterToolFraction + contextMeterSystemFraction +
                contextMeterChatFraction + contextMeterMediaFraction).coerceIn(0f, 1f)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(track)
            ) {
                var x = 0f
                fun drawSegment(fraction: Float, color: Color) {
                    if (fraction <= 0f) return
                    val width = size.width * fraction
                    drawRect(color, topLeft = Offset(x, 0f), size = Size(width, size.height))
                    x += width
                }
                if (contextMeterTotalOnly) {
                    drawSegment(totalFraction, totalColor)
                } else {
                    drawSegment(contextMeterToolFraction, toolColor)
                    drawSegment(contextMeterSystemFraction, systemColor)
                    drawSegment(contextMeterChatFraction, chatColor)
                    drawSegment(contextMeterMediaFraction, mediaColor)
                }
            }
            if (!contextMeterTotalOnly) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ContextMeterLegend(toolColor, stringResource(id = R.string.context_meter_tools))
                    ContextMeterLegend(systemColor, stringResource(id = R.string.context_meter_system))
                    ContextMeterLegend(chatColor, stringResource(id = R.string.context_meter_chat))
                    ContextMeterLegend(mediaColor, stringResource(id = R.string.context_meter_media))
                }
            }
        }
    }

    @Composable
    private fun ContextMeterLegend(color: Color, label: String) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                color = colorResource(id = R.color.text_secondary),
                style = MaterialTheme.typography.labelSmall
            )
        }
    }

    /**
     * 画像生成ツール呼び出し直前に表示する確認ダイアログ。
     *
     * ViewModel の confirmationRequest StateFlow を collect して、null でない間だけ
     * AlertDialog を表示する。プロンプト・モデル・ステップ数をその場で変更できるようにしている。
     * 「はい、生成する」で onConfirmGenerateImage、キャンセルで onCancelGenerateImage を呼ぶ。
     */
    @Composable
    private fun ImageGenConfirmationDialog() {
        if (!::viewModel.isInitialized) return
        val request by viewModel.confirmationRequest.collectAsState()
        val req = request ?: return

        // ダイアログを開くたびに編集状態をリセットする。request の identity (プロンプト文字列 +
        // defaultModelName + defaultSteps の組) が変わったときだけ初期値を入れ直したいので、
        // remember のキーに request 自体を渡す。
        var editedPrompt by remember(req) { mutableStateOf(req.prompt) }
        var selectedModel by remember(req) { mutableStateOf(req.defaultModelName) }
        var steps by remember(req) { mutableStateOf(req.defaultSteps.coerceIn(req.minSteps, req.maxSteps)) }
        var modelDropdownOpen by remember(req) { mutableStateOf(false) }

        val bg = colorResource(id = R.color.image_gen_confirm_bg)
        val titleColor = colorResource(id = R.color.image_gen_confirm_title_text)
        val subtitleColor = colorResource(id = R.color.image_gen_confirm_subtitle_text)
        val iconBg = colorResource(id = R.color.image_gen_confirm_icon_bg)
        val iconTint = colorResource(id = R.color.image_gen_confirm_icon_tint)
        val boxBg = colorResource(id = R.color.image_gen_confirm_box_bg)
        val labelColor = colorResource(id = R.color.image_gen_confirm_label_text)
        val rowBg = colorResource(id = R.color.image_gen_confirm_row_bg)
        val stepperBtnBg = colorResource(id = R.color.image_gen_confirm_stepper_btn_bg)
        val accent = colorResource(id = R.color.image_gen_confirm_accent)
        val accentSoft = colorResource(id = R.color.image_gen_confirm_accent_soft)

        androidx.compose.material3.AlertDialog(
            onDismissRequest = { viewModel.onCancelGenerateImage() },
            containerColor = bg,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .background(iconBg, shape = RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("◈", fontSize = 15.sp, color = iconTint, fontWeight = FontWeight.Bold)
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = stringResource(id = R.string.image_gen_confirm_title),
                            color = titleColor,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(id = R.string.image_gen_confirm_subtitle),
                            color = subtitleColor,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    // --- プロンプト編集ボックス ---
                    Text(
                        text = stringResource(id = R.string.image_gen_confirm_prompt_label),
                        color = labelColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(boxBg, shape = RoundedCornerShape(12.dp))
                    ) {
                        androidx.compose.foundation.text.BasicTextField(
                            value = editedPrompt,
                            onValueChange = { editedPrompt = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 72.dp, max = 140.dp)
                                .padding(12.dp),
                            textStyle = androidx.compose.ui.text.TextStyle(
                                color = titleColor,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            ),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(accent)
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = stringResource(id = R.string.image_gen_confirm_settings_label),
                        color = labelColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    // --- モデル選択行 ---
                    if (req.availableModels.isNotEmpty()) {
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(rowBg, shape = RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .clickable { modelDropdownOpen = !modelDropdownOpen },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(id = R.string.image_gen_confirm_model_label),
                                    color = subtitleColor,
                                    fontSize = 12.5.sp
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = (selectedModel ?: req.defaultModelName ?: "—").let {
                                            if (it.length > MODEL_NAME_DISPLAY_CHARS) it.take(MODEL_NAME_DISPLAY_CHARS) + "…" else it
                                        },
                                        color = titleColor,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 160.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (modelDropdownOpen) "▴" else "▾",
                                        color = labelColor,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            if (modelDropdownOpen) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 46.dp)
                                        .background(bg, shape = RoundedCornerShape(12.dp))
                                        .padding(4.dp)
                                ) {
                                    req.availableModels.forEach { name ->
                                        val isSelected = name == (selectedModel ?: req.defaultModelName)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(
                                                    if (isSelected) accentSoft else Color.Transparent,
                                                    shape = RoundedCornerShape(8.dp)
                                                )
                                                .clickable {
                                                    selectedModel = name
                                                    modelDropdownOpen = false
                                                }
                                                .padding(horizontal = 10.dp, vertical = 9.dp)
                                        ) {
                                            Text(
                                                text = name,
                                                color = titleColor,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // --- ステップ数行 ---
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(rowBg, shape = RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(id = R.string.image_gen_confirm_steps_label),
                            color = subtitleColor,
                            fontSize = 12.5.sp
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .background(stepperBtnBg, shape = RoundedCornerShape(8.dp))
                                    .clickable {
                                        steps = (steps - 1).coerceIn(req.minSteps, req.maxSteps)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text("−", color = titleColor, fontSize = 15.sp)
                            }
                            Text(
                                text = steps.toString(),
                                color = titleColor,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .padding(horizontal = 10.dp)
                                    .widthIn(min = 22.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .background(stepperBtnBg, shape = RoundedCornerShape(8.dp))
                                    .clickable {
                                        steps = (steps + 1).coerceIn(req.minSteps, req.maxSteps)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text("+", color = titleColor, fontSize = 15.sp)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stepsQualityHint(steps),
                                color = labelColor,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.onConfirmGenerateImage(
                        editedPrompt.ifBlank { req.prompt },
                        selectedModel,
                        steps
                    )
                }) {
                    Text(stringResource(id = R.string.image_gen_confirm_yes), color = accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onCancelGenerateImage() }) {
                    Text(stringResource(id = R.string.image_gen_confirm_no), color = subtitleColor)
                }
            }
        )
    }

    /** ステップ数に応じた品質の目安テキストを返す。 */
    private fun stepsQualityHint(steps: Int): String = when {
        steps <= 12 -> getString(R.string.image_gen_confirm_steps_low)
        steps <= 22 -> getString(R.string.image_gen_confirm_steps_fast)
        steps <= 34 -> getString(R.string.image_gen_confirm_steps_std)
        steps <= 48 -> getString(R.string.image_gen_confirm_steps_high)
        else -> getString(R.string.image_gen_confirm_steps_max)
    }

    @Composable
    private fun ScrollToBottomSection() {
        if (!scrollToBottomVisible) return
        val bottomPadding = if (responseTypingVisible) 44.dp else 6.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = bottomPadding),
            horizontalArrangement = Arrangement.Center
        ) {
 // 「下に戻る」ボタン：太い白い矢印 + 黒縁取りで見やすくする。
            //   Compose には Text の outline 描画が直接ないので、
            //   同位置に「太い黒い矢印（stroke）」を下に、「白い矢印」を上に重ねて描く。
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clickable {
                        val lastIndex = adapter.itemCount - 1
                        if (lastIndex >= 0) {
                            scrollToBottom(lastIndex)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val iconTint = if (isSystemInDarkTheme()) Color.White else Color.Black
                Image(
                    painter = painterResource(id = R.drawable.arrow_downward_alt_24),
                    contentDescription = getString(R.string.scroll_to_bottom),
                    modifier = Modifier.size(28.dp),
                    colorFilter = ColorFilter.tint(iconTint)
                )
            }
        }
    }

    @Composable
    private fun HeaderActionsSection() {
        // Bug fix(#Thinking-Header):
        //   旧実装ではシンキング生成中に thinkingToggleVisible が一時的な false となり、
        //   Column が完全に空になってヘッダー UI が消失して見えていた。
        //   シンキングトグルはモデルがシンキングをサポートする限り常時表示し、
        //   生成中は押下可否 (enabled) だけで制御する。コンテナにも
        //   最低幅 (heightIn) を与え、内容が一瞬空になってもレイアウトごと消失しないようにする。
        Column(
            modifier = Modifier.heightIn(min = 32.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (thinkingToggleVisible) {
                // ヘッダーのシンキング状態ピル。タップで添付シート（思考 ON/OFF・強度切替 UI）を開く。
                //   シートは従来どおり「+」からも開ける。ピル自体が切替 UI へのショートカットになる。
                val thinkingOn = !thinkingToggleChecked
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .background(
                            colorResource(id = R.color.bg_chat),
                            RoundedCornerShape(14.dp)
                        )
                        .border(
                            1.dp,
                            colorResource(id = R.color.border),
                            RoundedCornerShape(14.dp)
                        )
                        .clickable(
                            enabled = thinkingToggleEnabled,
                            onClick = { showAttachmentActionSheet() }
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(
                            id = if (thinkingOn) {
                                R.string.chat_thinking_status_on
                            } else {
                                R.string.chat_thinking_status_off
                            }
                        ),
                        color = colorResource(id = R.color.text_primary),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (thinkingOn && thinkingEffortVisible) {
                        Text(
                            text = thinkingEffort,
                            color = colorResource(id = R.color.text_secondary),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        messagesRv?.removeCallbacks(autoScrollRunnable)
        autoScrollPosted = false
        responseTypingAnimationJob?.cancel()
        responseTypingAnimationJob = null
        recordingAnimationJob?.cancel()
        recordingAnimationJob = null

        // 生成中の場合はキャンセル
        viewModel.stopGeneration()

        // 録音中の場合は停止
        if (isRecordingAudio) {
            stopAudioRecording()
        }

        requireActivity().window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroyView()
        messagesRv = null
        messageInputView = null
        isViewCreated = false
    }

    /**
     * モデルが動画フレームを扱える Gemma 系 (検索可能な mediapipe LiteRT-LM) かどうか。
     * 既存の判定と同じ 4 つのモデルキーに一元化する。
     */
    private fun isGemmaVideoCapableModel(): Boolean {
        val key = currentModelKey
        return key.equals("Gemma4-2B", ignoreCase = true) ||
            key.equals("Gemma4-4B", ignoreCase = true)
    }

    /**
     * + ボタンから開くボトムシート。 UI モックのを役割に BottomSheetDialog で実装し、
     * 「画像」「カメラ」「ファイル」の 3 タイルと 「キャンセル」を見せる。
     *   - 画像   → imagePickerLauncher (ギャラリー直行)
     *   - カメラ → launchCamera()
     *   - ファイル → genericFilePickerLauncher (画像 / 動画(gemmaのみ) / 音声)
     */
    private fun showAttachmentActionSheet() {
        val ctx = requireContext()
        // sheet_attachment_options.xml を廃止し、Compose 版 (AttachmentOptionsSheet) を
        // BottomSheetDialog のコンテンツとして表示する。
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(ctx)
        val composeView = androidx.compose.ui.platform.ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(viewLifecycleOwner)
            setViewTreeViewModelStoreOwner(this@ChatFragment)
            setViewTreeSavedStateRegistryOwner(this@ChatFragment)
            setContent {
                this@ChatFragment.NezumiComposeTheme {
                    com.nezumi_ai.presentation.ui.screen.AttachmentOptionsSheet(
                        imageEnabled = imageInputEnabled,
                        // シンキング非対応モデルではセクション自体を出さない (従来どおり添付のみ)。
                        thinkingOn = if (thinkingToggleVisible) !thinkingToggleChecked else null,
                        thinkingSwitchable = thinkingToggleSwitchable,
                        thinkingEffort = thinkingEffort,
                        // 未ロード時にここで GGUF を読むとメニューが開かず固まる。
                        // モデル選択時に IO で解決済みの値だけを渡す。
                        effortLevels = attachmentEffortLevels,
                        onThinkingChange = { checked ->
                            if (!thinkingToggleSwitchable) return@AttachmentOptionsSheet
                            viewModel.setChatSessionDisableThinking(!checked)
                        },
                        onEffortChange = { effort ->
                            viewModel.setChatSessionThinkingEffort(effort)
                        },
                        onImageClick = {
                            dialog.dismiss()
                            if (!imageInputEnabled) {
                                Toast.makeText(ctx, getString(R.string.multimodal_image_disabled), Toast.LENGTH_SHORT).show()
                                return@AttachmentOptionsSheet
                            }
                            imagePickerLauncher.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        onCameraClick = {
                            dialog.dismiss()
                            // 非対応時は launchCamera() 側がトーストを出して何もしない。
                            launchCamera()
                        },
                        onFileClick = {
                            dialog.dismiss()
                            launchGenericFilePicker(ctx)
                        },
                        onCancel = { dialog.dismiss() }
                    )
                }
            }
        }
        dialog.setContentView(composeView)
        dialog.show()
    }

    /**
     * アクションシート「ファイル」の MIME リストを組み立てて汎用ピッカーを開く。
     * 旧 sheet_attachment_options.xml の opt_file リスナーから切り出し。
     */
    private fun launchGenericFilePicker(ctx: android.content.Context) {
        // 画像 / 動画(gemmaのみ) / 音声 を履ける MIME リストを作る。
        val mimes = mutableListOf<String>()
        if (imageInputEnabled) mimes += "image/*"
        if (imageInputEnabled && isGemmaVideoCapableModel()) mimes += "video/*"
        if (audioInputEnabled) mimes += "audio/*"
        // テキスト系ファイル (md / js / ts / cs / log / py / txt など)。
        //   拡張子だけで MIME が application/octet-stream になるものは、後段の
        //   handlePickedGenericFile() で拡張子フォールバック判定する。
        mimes += listOf("text/*", "application/json", "application/octet-stream")
        // ドキュメント (PDF / Word / Excel / PowerPoint)。
        //   バイナリ本文はモデルに直接渡せないため、送信時に Chaquopy 経由の
        //   MarkItDown で Markdown 変換し、その本文を <txtfile> としてモデルに渡す。
        mimes += listOf(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        )
        if (mimes.isEmpty()) {
            Toast.makeText(ctx, getString(R.string.multimodal_file_disabled), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            genericFilePickerLauncher.launch(mimes.toTypedArray())
        } catch (e: Throwable) {
            Log.e("ChatFragment", "Error launching file picker", e)
            Toast.makeText(ctx, getString(R.string.file_picker_open_failed), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * OpenDocument で選ばれた任意のファイルを、MIME (フォールバックで拡張子) を見て
     * 画像 / 動画 / 音声 に振り分ける。
     */
    private fun handlePickedGenericFile(uri: Uri) {
        val cr = requireContext().contentResolver
        val mime = (cr.getType(uri) ?: "").lowercase()
        val fallbackExt = try {
            uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase() ?: ""
        } catch (_: Throwable) { "" }

        val isImage = mime.startsWith("image/") ||
            fallbackExt in listOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
        val isVideo = mime.startsWith("video/") ||
            fallbackExt in listOf("mp4", "mov", "m4v", "webm", "3gp", "mkv", "avi")
        val isAudio = mime.startsWith("audio/") ||
            fallbackExt in listOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus", "amr")
        // プレーンテキストとして読めるものをテキスト添付として受け付ける。
        //   md / js / ts / cs / log / txt / py 以外にも、ソースコード・設定・データ交換系の
        //   プレーンテキスト拡張子を広めに拾う (MIME が text/* のものも含む)。
        // SAF の content:// URI では lastPathSegment に拡張子が無いことがあるため、
        // 表示名 (DISPLAY_NAME) 側の拡張子でも判定する。
        val displayNameExt = extractDisplayName(uri.toString(), fallback = "")
            .substringAfterLast('.', "")
            .lowercase()
        val isText = mime.startsWith("text/") ||
            mime == "application/json" ||
            fallbackExt in TEXT_FILE_EXTENSIONS ||
            displayNameExt in TEXT_FILE_EXTENSIONS
        // ドキュメント (PDF / Word / Excel / PowerPoint) 判定。
        //   表示名の拡張子も見るのは isText と同じ理由 (SAF 経由だと lastPathSegment に
        //   拡張子が載らないことがあるため)。
        val isDocument = mime == "application/pdf" ||
            mime == "application/msword" ||
            mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ||
            mime == "application/vnd.ms-excel" ||
            mime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ||
            mime == "application/vnd.ms-powerpoint" ||
            mime == "application/vnd.openxmlformats-officedocument.presentationml.presentation" ||
            com.nezumi_ai.data.media.TextFileAttachmentEncoding.isDocumentFile(
                extractDisplayName(uri.toString(), fallback = "")
            )

        when {
            isImage -> {
                if (!imageInputEnabled) {
                    Toast.makeText(requireContext(), getString(R.string.multimodal_image_disabled), Toast.LENGTH_SHORT).show()
                    return
                }
                if (selectedImageUrisList.size >= MAX_SELECTABLE_IMAGES) {
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.multimodal_image_max_reached, MAX_SELECTABLE_IMAGES),
                        Toast.LENGTH_SHORT
                    ).show()
                    return
                }
                selectedImageUrisList = selectedImageUrisList + uri.toString()
                updateMediaPreview()
                Toast.makeText(
                    requireContext(),
                    getString(R.string.multimodal_image_added, selectedImageUrisList.size, MAX_SELECTABLE_IMAGES),
                    Toast.LENGTH_SHORT
                ).show()
            }
            isVideo -> {
                if (!imageInputEnabled) {
                    Toast.makeText(requireContext(), getString(R.string.multimodal_video_disabled), Toast.LENGTH_SHORT).show()
                    return
                }
                if (!isGemmaVideoCapableModel()) {
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.multimodal_video_gemma3n_only),
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                processPickedVideo(uri)
            }
            isAudio -> {
                if (!audioInputEnabled) {
                    Toast.makeText(requireContext(), getString(R.string.multimodal_audio_disabled), Toast.LENGTH_SHORT).show()
                    return
                }
                selectedAudioUri = uri.toString()
                updateMediaPreview()
                Toast.makeText(requireContext(), getString(R.string.multimodal_audio_added), Toast.LENGTH_SHORT).show()
            }
            isDocument -> {
                // ドキュメント (PDF/Word/Excel/PowerPoint) はピック時点で
                // Markdown に変換する (動画のフレーム抽出と同じ思想)。
                // 変換が済んでから送信可能になり、変換後の .md はビュワーで閲覧できる。
                val displayName = extractDisplayName(uri.toString(), fallback = "document.pdf")
                processPickedDocument(uri, displayName)
            }
            isText -> {
                val displayName = extractDisplayName(uri.toString(), fallback = "text.txt")
                val entry = com.nezumi_ai.data.media.TextFileAttachmentEncoding.TextFileEntry(
                    name = displayName,
                    uri = uri.toString()
                )
                if (selectedTextFiles.any { it.uri == entry.uri }) {
                    Toast.makeText(requireContext(), getString(R.string.attachment_already_added), Toast.LENGTH_SHORT).show()
                    return
                }
                selectedTextFiles = selectedTextFiles + entry
                updateMediaPreview()
                Toast.makeText(
                    requireContext(),
                    getString(R.string.txtfile_added_toast, displayName),
                    Toast.LENGTH_SHORT
                ).show()
            }
            else -> {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.unsupported_file_format, mime),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun launchCamera() {
        if (!imageInputEnabled) {
            Toast.makeText(requireContext(), getString(R.string.multimodal_image_disabled), Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        launchCameraInternal()
    }

    private fun launchCameraInternal() {
        val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        try {
            // #10 fix: ACTION_IMAGE_CAPTURE 'data' extra only returns thumbnail (128-240px).
            // Use MediaStore.EXTRA_OUTPUT with a URI to capture full-size image.
            val cameraDir = java.io.File(requireContext().cacheDir, "camera").also { it.mkdirs() }
            val imageFile = java.io.File(cameraDir, "IMG_${System.currentTimeMillis()}.jpg")
            val fileUri = androidx.core.content.FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                imageFile
            )
            cameraImageUri = fileUri
            cameraIntent.putExtra(MediaStore.EXTRA_OUTPUT, fileUri)
            cameraIntent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            cameraIntent.clipData = ClipData.newUri(
                requireContext().contentResolver,
                "ImageCapture",
                fileUri
            )
            cameraLauncher.launch(cameraIntent)
        } catch (e: Exception) {
            Log.e("ChatFragment", "Camera app not found", e)
            Toast.makeText(requireContext(), getString(R.string.camera_app_not_found), Toast.LENGTH_SHORT).show()
        }
    }

    private fun pasteFromClipboard(providedUri: android.net.Uri? = null) {
        if (!imageInputEnabled) {
            Toast.makeText(requireContext(), getString(R.string.multimodal_image_disabled), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            // OnReceiveContent / commitContent から URI が渡された場合はそれを優先する。
            // primaryClip を再照会すると、ペースト直後に URI がまだ反映されていない
            // またはテキスト扱いになるケースがあり「クリップボードに画像またはURIがありません」
            // になるバグの原因だった。
            val uriFromCallback = providedUri
            if (uriFromCallback != null) {
                processClipboardImageUri(uriFromCallback)
                return
            }

            val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
            val primaryClip = clipboard.primaryClip

            if (primaryClip != null && primaryClip.itemCount > 0) {
                val item = primaryClip.getItemAt(0)

                // Phase 11: 複数画像対応（最大5枚まで）
                // URIが直接利用可能な場合
                if (item.uri != null) {
                    processClipboardImageUri(item.uri)
                } else if (item.text != null) {
                    // テキストがコピーされている場合（テキストURLなど）
                    val text = item.text.toString()
                    if (text.startsWith("content://") || text.startsWith("file://")) {
                        try {
                            val uri = Uri.parse(text)
                            processClipboardImageUri(uri)
                        } catch (e: Exception) {
                            Log.e("ChatFragment", "Invalid URI in clipboard", e)
                            Toast.makeText(requireContext(), getString(R.string.clipboard_invalid_uri), Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(requireContext(), getString(R.string.clipboard_empty), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(requireContext(), getString(R.string.clipboard_no_valid_data), Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(requireContext(), getString(R.string.clipboard_is_empty), Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e("ChatFragment", "Error accessing clipboard", e)
            Toast.makeText(requireContext(), getString(R.string.clipboard_access_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun processClipboardImageUri(uri: android.net.Uri) {
        // 5枚制限に達している場合は、キャッシュファイルを作らずに返す
        if (selectedImageUrisList.size >= 5) {
            Toast.makeText(requireContext(), "Max 5 images allowed", Toast.LENGTH_SHORT).show()
            return
        }
        // キャッシュディレクトリにコピー (use ブロックで IS/OS リークを防ぐ)
        try {
            val cacheDir = java.io.File(requireContext().cacheDir, "clipboard")
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val cachedFile = java.io.File(cacheDir, "IMG_${System.currentTimeMillis()}.jpg")
            val inputStream = requireContext().contentResolver.openInputStream(uri)
            if (inputStream == null) {
                Toast.makeText(requireContext(), getString(R.string.clipboard_image_fetch_failed), Toast.LENGTH_SHORT).show()
                return
            }
            inputStream.use { input ->
                java.io.FileOutputStream(cachedFile).use { output ->
                    input.copyTo(output)
                }
            }

            // FileProviderでURIを取得
            val fileUri = androidx.core.content.FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                cachedFile
            )
            selectedImageUrisList = selectedImageUrisList + fileUri.toString()
            updateMediaPreview()
            Toast.makeText(requireContext(), getString(R.string.clipboard_image_pasted, selectedImageUrisList.size, 5), Toast.LENGTH_SHORT).show()
            Log.d("ChatFragment", "Image pasted from clipboard: ${cachedFile.absolutePath}")
        } catch (e: Exception) {
            Log.e("ChatFragment", "Error processing clipboard URI", e)
            Toast.makeText(requireContext(), getString(R.string.clipboard_image_fetch_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchAudioRecording() {
        if (!audioInputEnabled) {
            Toast.makeText(requireContext(), getString(R.string.multimodal_audio_disabled), Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        startAudioRecording()
    }

    @Suppress("DEPRECATION")
    private fun startAudioRecording() {
        try {
            // 録音開始
            isRecordingAudio = true

            // 録音ファイルの作成
            val recordingDir = java.io.File(requireContext().cacheDir, "recordings")
            if (!recordingDir.exists()) {
                recordingDir.mkdirs()
            }
            recordingFile = java.io.File(recordingDir, "REC_${System.currentTimeMillis()}.m4a")

            // MediaRecorderの初期化
            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(requireContext())
            } else {
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(128000)
                setAudioSamplingRate(44100)
                setOutputFile(recordingFile?.absolutePath)
                // 上限 30 秒。長時間録音による端末側 OOM / STT レイテンシ悪化を回避する。
                setMaxDuration(MAX_RECORDING_DURATION_MS)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        // メインスレッドで UI 後処理も含めて停止する。
                        view?.post {
                            if (isRecordingAudio) {
                                stopAudioRecording()
                                Toast.makeText(
                                    requireContext(),
                                    getString(R.string.recording_limit_reached, (MAX_RECORDING_DURATION_MS / 1000).toInt()),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
                prepare()
                start()
            }

            // 録音 UI をインラインに切り替える
            //  - テキスト入力を隠して録音バーを見せる
            //  - + ボタンを一時的に隠して誤タップを防ぐ
            //  - マイクボタンは「停止」へ
            showInlineRecordingBar()
            recomputeInputEnabled()
            mediaMenuEnabledState = false

            // 録音アニメーションを開始
            startRecordingAmplitudeAnimation()
        } catch (e: Exception) {
            Log.e("ChatFragment", "Error starting audio recording", e)
            Toast.makeText(requireContext(), getString(R.string.recording_start_failed), Toast.LENGTH_SHORT).show()
            isRecordingAudio = false
            mediaRecorder?.release()
            mediaRecorder = null
            recomputeInputEnabled()
        }
    }

    private fun stopAudioRecording() {
        try {
            if (mediaRecorder != null && isRecordingAudio) {
                mediaRecorder?.apply {
                    try {
                        stop()
                        release()
                    } catch (e: Exception) {
                        Log.e("ChatFragment", "Error stopping audio recording", e)
                    }
                }
                mediaRecorder = null
                isRecordingAudio = false

                // アニメーション停止
                recordingAnimationJob?.cancel()
                recordingAnimationJob = null

                // hintを元に戻す（cancelするとアニメJob内の後処理が走らないため明示的に戻す）
                inputHintState = getString(R.string.chat_input_hint)

                // インライン録音バーを閉じて通常の入力 UI に戻す
                hideInlineRecordingBar()

                renderSendButtonState()
                recomputeInputEnabled()
                mediaMenuEnabledState = true

                // キャンセル時は録音ファイルを破棄する。
                if (discardRecordingOnStop) {
                    try { recordingFile?.delete() } catch (_: Throwable) {}
                    recordingFile = null
                    discardRecordingOnStop = false
                    return
                }

                // 録音ファイルをコンテキストに追加
                if (recordingFile != null && recordingFile!!.exists()) {
                    try {
                        val recordingUri = androidx.core.content.FileProvider.getUriForFile(
                            requireContext(),
                            "${requireContext().packageName}.fileprovider",
                            recordingFile!!
                        )
                        selectedAudioUri = recordingUri.toString()
                        updateMediaPreview()
                        Toast.makeText(requireContext(), getString(R.string.multimodal_audio_added), Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Log.e("ChatFragment", "Error creating FileProvider URI for recording", e)
                        Toast.makeText(requireContext(), getString(R.string.recording_audio_process_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("ChatFragment", "Error stopping audio recording", e)
            Toast.makeText(requireContext(), getString(R.string.recording_stop_failed), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * モーダルの代わりに入力欄と入れ替わるインライン録音バーを開く。
     * Compose 化後は isRecordingState / recordingElapsedTextState / recordingWaveHeightsState を
     * 更新するだけで ChatInputBar 内の InlineRecordingBar に差し替わる。
     */
    private fun showInlineRecordingBar() {
        isRecordingState = true
        recordingElapsedTextState = "0:00"
        recordingWaveHeightsState = listOf(11, 19, 15, 11, 15, 19, 11, 15)
    }

    private fun hideInlineRecordingBar() {
        isRecordingState = false
        recordingElapsedTextState = "0:00"
    }

    /** 録音を破棄して入力に戻す（インラインバーの「削除」ボタン向け） */
    private fun cancelAudioRecording() {
        if (!isRecordingAudio) {
            // 録音中ではないがバーが残っている場合に備えて閉じる。
            hideInlineRecordingBar()
            return
        }
        discardRecordingOnStop = true
        stopAudioRecording()
    }

    private fun startRecordingAmplitudeAnimation() {
        recordingAnimationJob?.cancel()

        recordingAnimationJob = viewLifecycleOwner.lifecycleScope.launch {
            var dotCount = 0
            val startedAt = System.currentTimeMillis()
            while (isRecordingAudio && mediaRecorder != null) {
                try {
                    // ドット数を循環（1個 → 2個 → 3個 → 1個）
                    dotCount = (dotCount % 3) + 1
                    val dots = ".".repeat(dotCount)
                    val elapsedMs = System.currentTimeMillis() - startedAt
                    val remainSec = ((MAX_RECORDING_DURATION_MS - elapsedMs).coerceAtLeast(0L) / 1000L).toInt()

                    withContext(Dispatchers.Main) {
                        // インラインバーではタイマーを mm:ss で見せる。
                        val recSec = ((System.currentTimeMillis() - startedAt) / 1000L).toInt()
                        val mm = recSec / 60
                        val ss = recSec % 60
                        recordingElapsedTextState = String.format("%d:%02d", mm, ss)
                        // インラインバーは 22dp 高さ。 6dp 〜 21dp の間でバーを揺らす。
                        recordingWaveHeightsState = List(8) { index ->
                            6 + ((dotCount + index) % 6) * 3
                        }
                    }

                    delay(500) // 500msごとに更新
                } catch (e: Exception) {
                    Log.d("ChatFragment", "Recording animation error", e)
                }
            }

            // アニメーション終了時にプレースホルダーを元に戻す
            withContext(Dispatchers.Main) {
                inputHintState = getString(R.string.chat_input_hint)
            }
        }
    }

    /**
     * 生成を停止します。スクリーンがオフになった場合に外部から呼ばれます。
     */
    fun stopGeneration() {
        try {
            viewModel.stopGeneration()
            Log.d("ChatFragment", "Generation stopped on screen off")
        } catch (e: Exception) {
            Log.w("ChatFragment", "Failed to stop generation", e)
        }
    }

    private class CpuUsageSampler {
        private var lastProcJiffies: Long? = null
        private var lastTotalJiffies: Long? = null

        fun sampleProcessCpuPercent(): Int {
            val total = readTotalCpuJiffies() ?: return 0
            val proc = readProcessCpuJiffies() ?: return 0

            val prevProc = lastProcJiffies
            val prevTotal = lastTotalJiffies
            lastProcJiffies = proc
            lastTotalJiffies = total

            if (prevProc == null || prevTotal == null) return 0
            val procDelta = (proc - prevProc).coerceAtLeast(0L)
            val totalDelta = (total - prevTotal).coerceAtLeast(1L)
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val percent = (procDelta * 100.0 * cores.toDouble()) / totalDelta.toDouble()
            return percent.toInt().coerceIn(0, 100)
        }

        private fun readTotalCpuJiffies(): Long? {
            return runCatching {
                val line = java.io.File("/proc/stat").useLines { lines ->
                    lines.firstOrNull { it.startsWith("cpu ") }
                } ?: return null
                line.trim().split(Regex("\\s+"))
                    .drop(1)
                    .mapNotNull { it.toLongOrNull() }
                    .sum()
            }.getOrNull()
        }

        private fun readProcessCpuJiffies(): Long? {
            return runCatching {
                val stat = java.io.File("/proc/self/stat").readText()
                val end = stat.lastIndexOf(')')
                if (end <= 0) return null
                val tail = stat.substring(end + 2).trim()
                val parts = tail.split(Regex("\\s+"))
                if (parts.size <= 13) return null
                val utime = parts[11].toLongOrNull() ?: return null
                val stime = parts[12].toLongOrNull() ?: return null
                utime + stime
            }.getOrNull()
        }
    }
}
