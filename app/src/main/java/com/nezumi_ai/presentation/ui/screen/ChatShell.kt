package com.nezumi_ai.presentation.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.text.Editable
import android.text.Selection
import android.text.Spannable
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.inputmethod.BaseInputConnection
import android.graphics.Typeface
import com.nezumi_ai.R
import com.nezumi_ai.presentation.ui.screen.SharedChatHeader
import com.nezumi_ai.presentation.ui.widget.ClipboardAwareEditText

data class ChatMentionOption(
    val kind: String,
    val displayName: String,
    val promptText: String,
    val searchText: String = displayName,
    val aliases: List<String> = listOf(promptText.substringAfter(' '), displayName)
)

internal data class MentionQuery(val start: Int, val end: Int, val query: String)

internal fun resolveExactMention(
    query: String,
    options: List<ChatMentionOption>
): ChatMentionOption? {
    if (query.isBlank()) return null
    return options.filter { option ->
        option.aliases.any { it.equals(query, ignoreCase = true) }
    }.singleOrNull()
}

internal fun filterMentionOptions(
    query: String,
    options: List<ChatMentionOption>
): List<ChatMentionOption> = options.filter { option ->
    query.isBlank() ||
        option.searchText.contains(query, ignoreCase = true) ||
        option.displayName.contains(query, ignoreCase = true)
}

internal fun findMentionQuery(text: CharSequence, cursor: Int): MentionQuery? {
    if (cursor !in 0..text.length) return null
    val prefix = text.subSequence(0, cursor).toString()
    val match = Regex("(^|\\s)([/@])([^\\s]*)$").find(prefix) ?: return null
    val tokenStart = match.range.first + match.groupValues[1].length
    return MentionQuery(tokenStart, cursor, match.groupValues[3])
}

private data class PromptTagRange(
    var start: Int,
    var end: Int,
    val background: BackgroundColorSpan,
    val foreground: ForegroundColorSpan,
    val style: StyleSpan
)

private fun restorePromptTagSpans(editable: Editable, tags: List<PromptTagRange>) {
    tags.forEach { tag ->
        if (tag.start >= 0 && tag.end <= editable.length && tag.start < tag.end) {
            editable.setSpan(tag.background, tag.start, tag.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            editable.setSpan(tag.foreground, tag.start, tag.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            editable.setSpan(tag.style, tag.start, tag.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

private fun applyMentionTag(
    view: ClipboardAwareEditText,
    query: MentionQuery,
    option: ChatMentionOption,
    tags: MutableList<PromptTagRange>
) {
    val editable = view.text ?: return
    if (query.start !in 0..editable.length || query.end !in query.start..editable.length) return
    val promptText = option.promptText
    editable.replace(query.start, query.end, "$promptText ")
    BaseInputConnection.removeComposingSpans(editable)
    val spanEnd = query.start + promptText.length
    tags += PromptTagRange(
        start = query.start,
        end = spanEnd,
        background = BackgroundColorSpan(view.context.getColor(R.color.nezumi_primary_container)),
        foreground = ForegroundColorSpan(view.context.getColor(R.color.text_primary)),
        style = StyleSpan(Typeface.BOLD)
    )
    restorePromptTagSpans(editable, tags)
    Selection.setSelection(editable, spanEnd + 1)
}

/**
 * 旧 fragment_chat.xml のヘッダー部 (chat_header) の Compose 置き換え。
 * シークレットモード時は headerColor が incognito_surface に差し替わる。
 */
@Composable
fun ChatHeader(
    title: String,
    titleContentDescription: String?,
    modelName: String,
    headerColor: Color,
    onBackClick: () -> Unit,
    onTitleClick: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit = {}
) {
    SharedChatHeader(
        title = title,
        titleContentDescription = titleContentDescription,
        modelName = modelName,
        headerColor = headerColor,
        backButtonColor = colorResource(R.color.primary_light),
        borderColor = colorResource(R.color.border),
        textColor = colorResource(R.color.text_primary),
        secondaryTextColor = colorResource(R.color.text_secondary),
        menuIcon = painterResource(R.drawable.ic_menu),
        logo = painterResource(R.drawable.ic_nezumi_ai),
        menuContentDescription = stringResource(R.string.open_sidebar),
        logoContentDescription = stringResource(R.string.app_name),
        onBackClick = onBackClick,
        onTitleClick = onTitleClick,
        modifier = modifier,
        actions = actions
    )
}

/**
 * 旧 fragment_chat.xml の入力バー (input_bar / input_bar_card) の Compose 置き換え。
 * テキスト入力のみ IME の画像コミット対応のため ClipboardAwareEditText を AndroidView でホストする。
 */
@Composable
fun ChatInputBar(
    barColor: Color,
    isGenerating: Boolean,
    sendEnabled: Boolean,
    inputEnabled: Boolean,
    inputHint: String,
    mediaMenuEnabled: Boolean,
    micVisible: Boolean,
    micEnabled: Boolean,
    isRecording: Boolean,
    recordingElapsedText: String = "0:00",
    recordingWaveHeights: List<Int> = emptyList(),
    mentionOptions: List<ChatMentionOption> = emptyList(),
    onSendClick: () -> Unit,
    onMediaMenuClick: () -> Unit,
    onMicClick: () -> Unit,
    onRecordCancel: () -> Unit,
    onClipboardImagePaste: (android.net.Uri) -> Unit,
    onInputViewReady: (ClipboardAwareEditText) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val currentMentionOptions = rememberUpdatedState(mentionOptions)
    val promptTags = remember { mutableListOf<PromptTagRange>() }
    var mentionQuery by remember { mutableStateOf<MentionQuery?>(null) }
    var inputView by remember { mutableStateOf<ClipboardAwareEditText?>(null) }
    val matchingMentions = mentionQuery?.let { query ->
        filterMentionOptions(query.query, mentionOptions)
    }.orEmpty()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(barColor)
            // ジェスチャーナビゲーション領域と IME の上に入力欄を配置する。
            .navigationBarsPadding()
            .imePadding()
            .padding(10.dp)
    ) {
        if (matchingMentions.isNotEmpty() && !isRecording) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colorResource(R.color.surface_card))
                    .border(1.dp, colorResource(R.color.border), RoundedCornerShape(14.dp))
            ) {
                items(matchingMentions) { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val query = mentionQuery ?: return@clickable
                                val view = inputView ?: return@clickable
                                applyMentionTag(view, query, option, promptTags)
                                mentionQuery = null
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = option.kind,
                            color = colorResource(R.color.text_primary),
                            fontSize = 12.sp
                        )
                        Text(
                            text = option.displayName,
                            modifier = Modifier.padding(start = 10.dp),
                            color = colorResource(R.color.text_primary),
                            fontSize = 14.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        // bg_input_bar_card.xml (surface_card + border + 20dp 角) 相当
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colorResource(R.color.surface_card), RoundedCornerShape(20.dp))
                .border(1.dp, colorResource(R.color.border), RoundedCornerShape(20.dp))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            // bg_plus_btn_circle.xml (nezumi_primary_container の円) 相当
            IconButton(
                onClick = {
                    focusManager.clearFocus()
                    onMediaMenuClick()
                },
                enabled = mediaMenuEnabled,
                // 当たり判定は36dpのまま、丸い表示部分だけ6dp小さくする。
                modifier = Modifier.requiredSize(36.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(colorResource(R.color.nezumi_primary_container), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_add),
                        contentDescription = stringResource(R.string.add_media_menu),
                        tint = colorResource(R.color.nezumi_primary),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 6.dp, end = 4.dp)
            ) {
                if (isRecording) {
                    // 録音中は EditText を隠して録音バーに差し替える
                    InlineRecordingBar(
                        elapsedText = recordingElapsedText,
                        waveHeights = recordingWaveHeights,
                        onCancel = onRecordCancel
                    )
                } else {
                    AndroidView(
                        factory = { ctx ->
                            ClipboardAwareEditText(ctx).apply {
                                promptTags.clear()
                                background = null
                                hint = inputHint
                                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                                maxLines = 6
                                setPadding(6, 6, 6, 6)
                                setTextColor(ctx.getColor(R.color.text_primary))
                                setHintTextColor(ctx.getColor(R.color.text_secondary))
                                textSize = 15f
                                isVerticalScrollBarEnabled = true
                                this.onClipboardImagePaste = onClipboardImagePaste
                                inputView = this
                                addTextChangedListener(object : android.text.TextWatcher {
                                    private var insertingTag = false
                                    private val tagsRemovedByEdit = mutableListOf<PromptTagRange>()

                                    override fun beforeTextChanged(
                                        s: CharSequence?,
                                        start: Int,
                                        count: Int,
                                        after: Int
                                    ) {
                                        val editEnd = start + count
                                        val offset = after - count
                                        val iterator = promptTags.iterator()
                                        while (iterator.hasNext()) {
                                            val tag = iterator.next()
                                            when {
                                                editEnd <= tag.start -> {
                                                    tag.start += offset
                                                    tag.end += offset
                                                }
                                                start >= tag.end -> Unit
                                                else -> {
                                                    iterator.remove()
                                                    tagsRemovedByEdit += tag
                                                }
                                            }
                                        }
                                    }

                                    override fun onTextChanged(
                                        s: CharSequence?,
                                        start: Int,
                                        before: Int,
                                        count: Int
                                    ) = Unit

                                    override fun afterTextChanged(editable: Editable?) {
                                        editable?.let { current ->
                                            tagsRemovedByEdit.forEach { tag ->
                                                current.removeSpan(tag.background)
                                                current.removeSpan(tag.foreground)
                                                current.removeSpan(tag.style)
                                            }
                                            tagsRemovedByEdit.clear()
                                            restorePromptTagSpans(current, promptTags)
                                        }
                                        if (insertingTag) return
                                        val query = editable?.let {
                                            findMentionQuery(it, selectionStart)
                                        }
                                        if (query == null) {
                                            mentionQuery = null
                                            return
                                        }
                                        val exactOption = resolveExactMention(
                                            query.query,
                                            currentMentionOptions.value
                                        )
                                        if (exactOption != null) {
                                            insertingTag = true
                                            try {
                                                applyMentionTag(
                                                    this@apply,
                                                    query,
                                                    exactOption,
                                                    promptTags
                                                )
                                            } finally {
                                                insertingTag = false
                                            }
                                            mentionQuery = null
                                        } else {
                                            mentionQuery = query
                                        }
                                    }
                                })
                                setOnEditorActionListener { editor, actionId, _ ->
                                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                                        editor.post {
                                            (editor.text as? Editable)?.let { current ->
                                                restorePromptTagSpans(current, promptTags)
                                            }
                                        }
                                    }
                                    false
                                }
                                onInputViewReady(this)
                            }
                        },
                        update = { view ->
                            view.isEnabled = inputEnabled
                            if (view.hint?.toString() != inputHint) view.hint = inputHint
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                    )
                }
            }

            if (micVisible) {
                // bg_mic_btn_circle.xml: 選択中 (録音中) は recording_red の円、非選択は透明
                IconButton(
                    onClick = onMicClick,
                    enabled = micEnabled,
                    // 操作領域は36dpに保ち、背景は内側の円だけに描画する。
                    // IconButton全体に背景を付けると、録音中だけタッチ領域の
                    // 計測サイズが見た目の円に反映されて大きくなることがある。
                    modifier = Modifier.requiredSize(36.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(
                                if (isRecording) colorResource(R.color.recording_red) else Color.Transparent,
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(
                                if (isRecording) R.drawable.ic_stop else R.drawable.ic_mic
                            ),
                            contentDescription = stringResource(
                                if (isRecording) R.string.audio_stop_and_send else R.string.audio_input
                            ),
                            // 録音中の停止アイコンは白、平常時はテキスト副色
                            tint = if (isRecording) Color.White else colorResource(R.color.text_secondary),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // bg_send_btn_circle.xml (nezumi_primary の円) 相当
            // 未入力時(sendEnabled=false)はグレー、入力時/送信中はブルーに切り替える
            IconButton(
                onClick = onSendClick,
                enabled = sendEnabled,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .requiredSize(36.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(
                            if (sendEnabled) colorResource(R.color.nezumi_primary)
                            else colorResource(R.color.send_btn_disabled_bg),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(
                            if (isGenerating) R.drawable.ic_stop else R.drawable.ic_send
                        ),
                        contentDescription = stringResource(R.string.send_icon),
                        tint = if (sendEnabled) Color.White
                            else colorResource(R.color.send_btn_disabled_icon),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

/**
 * 旧 fragment_chat.xml のインライン録音バー (inline_record_bar) の Compose 置き換え。
 * 「削除」・録音ドット・経過時間・波形 8 本を表示する。
 */
@Composable
fun InlineRecordingBar(
    elapsedText: String,
    waveHeights: List<Int>,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .background(colorResource(R.color.surface_card))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "削除",
            color = colorResource(R.color.text_secondary),
            fontSize = 12.sp,
            modifier = Modifier
                .clickable(onClick = onCancel)
                .padding(4.dp)
        )
        // bg_record_dot.xml (recording_red の円) 相当
        Box(
            modifier = Modifier
                .padding(start = 10.dp)
                .size(9.dp)
                .background(colorResource(R.color.recording_red), CircleShape)
        )
        Text(
            text = elapsedText,
            color = colorResource(R.color.text_primary),
            fontSize = 13.sp,
            modifier = Modifier.padding(start = 8.dp)
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // bg_wave_bar.xml (nezumi_primary + 2dp 角) 相当
            waveHeights.forEachIndexed { index, heightDp ->
                Box(
                    modifier = Modifier
                        .padding(end = if (index == waveHeights.lastIndex) 0.dp else 3.dp)
                        .width(3.dp)
                        .height(heightDp.dp)
                        .background(
                            colorResource(R.color.nezumi_primary),
                            RoundedCornerShape(2.dp)
                        )
                )
            }
        }
    }
}
