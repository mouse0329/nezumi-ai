package com.nezumi_ai.voicevox

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * VoiceVox / Neural TTS 用ストリーミング TTS ヘルパー
 *
 * 動作モデル:
 * - VOICEVOX で synthesizeStreaming が渡された場合: createAudioFeature + セグメント render による
 *   リアルタイム API を使い、約 0.3 秒単位の PCM を生成でき次第 AudioTrack に書き込む
 * - それ以外: テキストを句読点で区切って文単位合成し、最初の有効チャンクから順次再生する
 * - 例外発生・キャンセル・正常終了、いずれの経路でも必ず onComplete を呼ぶ
 */
class VoicevoxStreamingTts(
    private val synthesizeChunk: suspend (String) -> ByteArray?,
    private val synthesizeStreaming: (suspend (String, (ByteArray, Int, Int) -> Unit) -> Boolean)? = null
) {
    constructor(voicevoxManager: VoicevoxManager) : this(
        { text -> voicevoxManager.synthesize(text) },
        { text, onPcm -> voicevoxManager.synthesizeStreaming(text, onPcmChunk = onPcm) }
    )

    companion object {
        private const val TAG = "VoicevoxStreamingTts"
    }

    @Volatile
    private var playJob: Job? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    fun stop() {
        playJob?.cancel()
        playJob = null
        audioTrack?.let { track ->
            try {
                track.pause()
            } catch (_: Exception) {}
            try {
                track.flush()
            } catch (_: Exception) {}
            try {
                track.stop()
            } catch (_: Exception) {}
            try {
                track.release()
            } catch (_: Exception) {}
        }
        audioTrack = null
    }

    fun speakStreaming(
        scope: CoroutineScope,
        text: String,
        onChunkStart: ((String) -> Unit)? = null,
        onError: ((Throwable) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ): Job {
        stop()

        playJob = scope.launch(Dispatchers.Default) {
            var track: AudioTrack? = null
            var completeInvoked = false

            fun invokeCompleteOnce() {
                if (!completeInvoked) {
                    completeInvoked = true
                    try {
                        onComplete?.invoke()
                    } catch (e: Throwable) {
                        Log.w(TAG, "onComplete threw", e)
                    }
                }
            }

            try {
                val chunks = splitToChunks(text)
                if (chunks.isEmpty()) {
                    // 空文字などの即時完了。onComplete は finally で呼ぶ
                    return@launch
                }

                // VOICEVOX リアルタイム API パス（createAudioFeature + render）
                // 失敗した場合は文単位 progressive にフォールバックする
                val streamFn = synthesizeStreaming
                var usedStreaming = false
                if (streamFn != null) {
                    var sampleRate = 24000
                    var channels = 1
                    var totalBytes = 0L
                    val bytesPerSample = 2
                    var started = false

                    val ok = streamFn(text) { pcm, sr, ch ->
                        if (!isActive) return@streamFn
                        if (!started) {
                            sampleRate = sr
                            channels = ch
                            val streamingTrack = createAudioTrack(sampleRate, channels)
                            track = streamingTrack
                            audioTrack = streamingTrack
                            streamingTrack.play()
                            started = true
                        } else if (sr != sampleRate || ch != channels) {
                            Log.w(TAG, "Format mismatch in streaming PCM. Skipping chunk.")
                            return@streamFn
                        }
                        writeAudioTrack(track, pcm)
                        totalBytes += pcm.size
                    }

                    if (started) {
                        usedStreaming = true
                        if (ok && totalBytes > 0L && isActive) {
                            val totalFrames = totalBytes / (channels * bytesPerSample)
                            var lastHead = 0
                            var stallLoops = 0
                            while (isActive) {
                                val head = try {
                                    track?.playbackHeadPosition ?: break
                                } catch (_: Exception) {
                                    break
                                }
                                if (head >= totalFrames) break
                                if (head == lastHead) {
                                    stallLoops++
                                    if (stallLoops >= 20) break
                                } else {
                                    stallLoops = 0
                                    lastHead = head
                                }
                                kotlinx.coroutines.delay(50)
                            }
                        }
                    }
                }

                if (usedStreaming) return@launch

                // Progressive streaming (sentence chunks):
                // 最初の有効チャンクが合成できたらすぐに再生を開始し、
                // 以降のチャンクは合成でき次第 AudioTrack に書き込む。
                var sampleRate = 24000
                var channels = 1
                var totalBytes = 0L
                val bytesPerSample = 2
                var started = false

                for (chunk in chunks) {
                    if (!isActive) return@launch
                    onChunkStart?.invoke(chunk)

                    val audioData = withContext(Dispatchers.IO) {
                        synthesizeChunk(chunk)
                    }

                    if (audioData == null || audioData.isEmpty()) {
                        Log.w(TAG, "Empty audio for chunk: $chunk")
                        continue
                    }

                    val wavData = parseWav(audioData)
                    if (wavData == null) {
                        Log.w(TAG, "Invalid WAV data for chunk: $chunk")
                        continue
                    }

                    if (!started) {
                        sampleRate = wavData.sampleRate
                        channels = wavData.channels
                        track = createAudioTrack(sampleRate, channels)
                        audioTrack = track
                        track.play()
                        started = true
                    } else if (wavData.sampleRate != sampleRate || wavData.channels != channels) {
                        Log.w(TAG, "Format mismatch on chunk (expected ${sampleRate}Hz/${channels}ch). Skipping.")
                        continue
                    }

                    writeAudioTrack(track, wavData.pcmData)
                    totalBytes += wavData.pcmData.size
                }

                if (!isActive) return@launch
                if (!started || totalBytes == 0L) return@launch

                // 全書き込み後、AudioTrack の実際の再生位置をポーリングして完了を厳密に待つ。
                //
                // getPlaybackHeadPosition() はハードウェアが実際に何サンプル再生したかを返すので、これを監視する。
                val totalFrames = totalBytes / (channels * bytesPerSample)
                var lastHead = 0
                var stallLoops = 0
                while (isActive) {
                    val head = try {
                        track?.playbackHeadPosition ?: break
                    } catch (_: Exception) {
                        break
                    }
                    if (head >= totalFrames) break
                    // 再生が停滞したとき (underrun 等) は最大 1 秒で打ち切る。stallLoops は 20 回 × 50ms で 1 秒。
                    if (head == lastHead) {
                        stallLoops++
                        if (stallLoops >= 20) break
                    } else {
                        stallLoops = 0
                        lastHead = head
                    }
                    kotlinx.coroutines.delay(50)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Streaming TTS failed", e)
                try {
                    onError?.invoke(e)
                } catch (inner: Throwable) {
                    Log.w(TAG, "onError threw", inner)
                }
            } finally {
                try {
                    track?.pause()
                } catch (_: Exception) {}
                try {
                    track?.flush()
                } catch (_: Exception) {}
                try {
                    track?.stop()
                } catch (_: Exception) {}
                try {
                    track?.release()
                } catch (_: Exception) {}
                if (audioTrack === track) audioTrack = null
                // 正常終了・例外・キャンセルの全経路で onComplete を必ず一度だけ呼ぶ
                invokeCompleteOnce()
            }
        }

        return playJob!!
    }

    private fun writeAudioTrack(track: AudioTrack?, data: ByteArray) {
        if (track == null) return
        var offset = 0
        while (offset < data.size) {
            val written = try {
                track.write(data, offset, data.size - offset)
            } catch (e: Exception) {
                Log.w(TAG, "AudioTrack write failed", e)
                break
            }
            if (written <= 0) break
            offset += written
        }
    }

    private fun createAudioTrack(sampleRate: Int, channels: Int): AudioTrack {
        val channelConfig = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            channelConfig,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRate * 2)

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfig)
                    .build()
            )
            .setBufferSizeInBytes(minBufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private data class WavData(
        val sampleRate: Int,
        val channels: Int,
        val pcmData: ByteArray
    )

    private fun parseWav(bytes: ByteArray): WavData? {
        if (bytes.size < 44) return null
        val stream = ByteArrayInputStream(bytes)
        val header = ByteArray(12)
        if (stream.read(header) != 12) return null
        if (!header.copyOfRange(0, 4).contentEquals("RIFF".toByteArray())) return null
        if (!header.copyOfRange(8, 12).contentEquals("WAVE".toByteArray())) return null

        var sampleRate = 24000
        var channels = 1
        var dataOffset = -1
        var dataSize = -1

        while (stream.available() >= 8) {
            val chunkHeader = ByteArray(8)
            if (stream.read(chunkHeader) != 8) break
            val chunkId = String(chunkHeader.copyOfRange(0, 4), Charsets.US_ASCII)
            val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int

            if (chunkId == "fmt ") {
                val fmtBytes = ByteArray(chunkSize)
                if (stream.read(fmtBytes) != chunkSize) return null
                val fmtBuffer = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                fmtBuffer.position(2)
                channels = fmtBuffer.short.toInt()
                sampleRate = fmtBuffer.int
            } else if (chunkId == "data") {
                dataOffset = bytes.size - stream.available()
                dataSize = chunkSize.coerceAtMost(stream.available())
                break
            } else {
                stream.skip(chunkSize.toLong())
            }
        }

        if (dataOffset < 0 || dataSize <= 0) return null
        val pcm = bytes.copyOfRange(dataOffset, dataOffset + dataSize)
        return WavData(sampleRate, channels, pcm)
    }

    private fun splitToChunks(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val regex = Regex("(?<=[。！？!?.,，、\u3000])\\s*")
        return text.split(regex).map { it.trim() }.filter { it.isNotEmpty() }
    }
}
