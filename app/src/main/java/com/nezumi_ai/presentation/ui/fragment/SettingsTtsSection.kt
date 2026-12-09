package com.nezumi_ai.presentation.ui.fragment

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nezumi_ai.R
import java.text.DateFormat
import java.util.Date

/** Qwen3-TTS 動作確認 UI。モデル → 声色 → 読み上げ の 3 ステップに分け、現在できる操作だけを強調する。 */
@Composable
internal fun SettingsComposeFragment.TtsDebugSection(settingsSearchJumpState: SettingsSearchJumpState) {
    val localContext = LocalContext.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val secondary = colorResource(id = R.color.text_secondary)
    val readyText = stringResource(id = R.string.settings_debug_tts_ready)

    LaunchedEffect(Unit) { refreshTtsDebugStatus(localContext) }

    Text(
        text = stringResource(id = R.string.settings_debug_tts_title),
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.settingsSearchAnchor(R.string.settings_debug_tts_title, settingsSearchJumpState)
    )
    Text(
        text = stringResource(id = R.string.settings_debug_tts_desc),
        color = secondary,
        style = MaterialTheme.typography.bodySmall
    )

    // ステップ 1: モデル
    TtsStepCard(title = stringResource(id = R.string.settings_debug_tts_step_model)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ttsDebugReady) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = colorResource(id = R.color.primary),
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = when {
                    ttsDebugReady -> readyText
                    ttsDebugDownloading -> stringResource(
                        id = R.string.settings_debug_tts_downloading,
                        ttsDebugDownloadProgress?.let { "${(it * 100).toInt()}%" } ?: ""
                    )
                    else -> stringResource(id = R.string.settings_debug_tts_not_downloaded)
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            if (ttsDebugReady) {
                TextButton(
                    onClick = { showDeleteConfirm = true },
                    enabled = !ttsDebugSynthesizing
                ) { Text(stringResource(id = R.string.settings_debug_tts_delete)) }
            }
        }
        if (ttsDebugDownloading) {
            ttsDebugDownloadProgress?.let {
                LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
            } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else if (!ttsDebugReady) {
            Button(
                onClick = { downloadTtsDebugModels(localContext) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(id = R.string.settings_debug_tts_download))
            }
        }
        // 成功メッセージ (準備完了) との重複を避け、エラー/削除結果だけを表示する
        ttsDebugStatus?.takeIf { it != readyText && !ttsDebugDownloading }?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = if (it.startsWith("失敗")) MaterialTheme.colorScheme.error else secondary
            )
        }
    }

    // ステップ 2: 声色
    TtsStepCard(title = stringResource(id = R.string.settings_debug_tts_step_speaker)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = ttsDebugSpeakerName ?: stringResource(id = R.string.settings_debug_tts_speaker_none),
                style = MaterialTheme.typography.bodyMedium,
                color = if (ttsDebugSpeakerName == null) secondary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (ttsDebugSpeakerName != null) {
                TextButton(
                    onClick = {
                        ttsDebugSpeakerPath = null
                        ttsDebugSpeakerName = null
                    },
                    enabled = !ttsDebugSynthesizing
                ) { Text(stringResource(id = R.string.settings_debug_tts_speaker_clear)) }
            }
            OutlinedButton(
                onClick = { ttsSpeakerPickLauncher.launch("audio/*") },
                enabled = ttsDebugReady && !ttsDebugSynthesizing
            ) {
                Text(
                    stringResource(
                        id = if (ttsDebugSpeakerName == null) R.string.settings_debug_tts_pick_speaker
                        else R.string.settings_debug_tts_speaker_change
                    )
                )
            }
        }
    }

    // ステップ 3: 読み上げ
    TtsStepCard(title = stringResource(id = R.string.settings_debug_tts_step_text)) {
        OutlinedTextField(
            value = ttsDebugTextInput,
            onValueChange = { ttsDebugTextInput = it },
            label = { Text(stringResource(id = R.string.settings_debug_tts_text_label)) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp),
            enabled = !ttsDebugSynthesizing,
            maxLines = 6,
            supportingText = { Text("${ttsDebugTextInput.length}") }
        )
        Button(
            onClick = { runTtsDebugSynthesis(localContext) },
            enabled = ttsDebugReady && !ttsDebugSynthesizing && ttsDebugTextInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (ttsDebugSynthesizing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(id = R.string.settings_debug_tts_synthesizing))
            } else {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(id = R.string.settings_debug_tts_synthesize))
            }
        }
        if (!ttsDebugReady && !ttsDebugDownloading) {
            Text(
                text = stringResource(id = R.string.settings_debug_tts_need_model),
                style = MaterialTheme.typography.bodySmall,
                color = secondary
            )
        }
        ttsDebugResult?.let {
            Text(text = it, color = colorResource(id = R.color.primary), style = MaterialTheme.typography.bodySmall)
        }
    }

    if (ttsDebugAudioHistory.isNotEmpty()) {
        Text(
            text = stringResource(id = R.string.settings_debug_tts_history_title),
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.settingsSearchAnchor(
                R.string.settings_debug_tts_history_title,
                settingsSearchJumpState
            )
        )
        val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ttsDebugAudioHistory.forEach { audio ->
                val isPlayingThis = ttsDebugPlaying && ttsDebugOutputPath == audio.file.absolutePath
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(audio.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = dateFormat.format(Date(audio.createdAt)),
                                style = MaterialTheme.typography.bodySmall,
                                color = secondary
                            )
                        }
                        IconButton(
                            onClick = {
                                if (isPlayingThis) {
                                    stopTtsDebugAudio()
                                } else {
                                    ttsDebugOutputPath = audio.file.absolutePath
                                    playTtsDebugAudio(audio.file)
                                }
                            },
                            enabled = audio.file.isFile
                        ) {
                            Icon(
                                if (isPlayingThis) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                contentDescription = stringResource(
                                    id = if (isPlayingThis) R.string.settings_debug_tts_stop
                                    else R.string.settings_debug_tts_play
                                )
                            )
                        }
                        IconButton(onClick = { requestSaveTtsDebugAudio(audio) }) {
                            Icon(
                                Icons.Filled.Save,
                                contentDescription = stringResource(id = R.string.settings_debug_tts_save)
                            )
                        }
                        IconButton(onClick = { deleteTtsDebugAudio(audio) }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(id = R.string.settings_debug_tts_delete_audio)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(id = R.string.settings_debug_tts_delete_confirm_title)) },
            text = { Text(stringResource(id = R.string.settings_debug_tts_delete_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    deleteTtsDebugModels(localContext)
                }) { Text(stringResource(id = R.string.settings_debug_tts_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(id = R.string.settings_debug_tts_cancel))
                }
            }
        )
    }
}

@Composable
private fun TtsStepCard(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
            content()
        }
    }
}
