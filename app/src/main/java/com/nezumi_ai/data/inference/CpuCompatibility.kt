package com.nezumi_ai.data.inference

import android.os.Build
import java.io.File

/**
 * GGUF / llama.cpp 向けの CPU 特性ヘルパ。
 *
 * arm64-v8a では ggml の動的 CPU バリアント
 * (`libggml-cpu-android_armv8.0_1.so` 〜 `armv8.6_1`) を実行時に選ぶ。
 * ベースラインの ARMv8-A（dotprod / i8mm / FP16 無し）でも armv8.0 バリアントで動作する。
 * 警告は「動かない」ではなく、最適化カーネルが使えず遅くなる可能性があることの通知に留める。
 */
object CpuCompatibility {
    /** armv8.2-a の FP16 シグナル（/proc/cpuinfo Features） */
    private val ARM_V82A_FEATURES = setOf("fphp", "asimdhp")
    /** armv8.2+dotprod シグナル */
    private val ARM_DOTPROD_FEATURES = setOf("asimddp", "dotprod")
    /** armv8.6 / i8mm シグナル */
    private val ARM_I8MM_FEATURES = setOf("i8mm")

    data class Warning(
        val userMessage: String,
        val logMessage: String,
        /** true のとき非対応寄り（現状は非 arm64 のみ）。UI は同じダイアログだが文言が強い。 */
        val severe: Boolean = false
    )

    /**
     * llama.rn / Off Grid AI と同じ考え方で「性能クラスタ」のコア数を数える。
     * cpuinfo_max_freq が最速の 85% 以上のコアを性能コアとみなす。
     * 読めないときは llama.rn 既定に合わせて min(4, 論理コア数)。
     */
    fun performanceCoreCount(): Int {
        val logical = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val freqs = (0 until logical).mapNotNull { i ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                    .readText()
                    .trim()
                    .toInt()
            }.getOrNull()
        }
        if (freqs.isEmpty()) {
            return if (logical <= 4) logical.coerceAtLeast(1) else 4
        }
        val maxF = freqs.maxOrNull() ?: return 4.coerceAtMost(logical)
        val minF = freqs.minOrNull() ?: maxF
        // Pixel 8a 等: 1xX3@2.9 + 4xA715@2.37 + 3xA510@1.7。
        // 85%閾値だと mid が落ちて perfCores=1 になる。最低周波数クラスタだけを
        // efficiency とみなし、それ以外を性能コアにする（Off Grid / llama.rn 寄せ）。
        val perf = if (maxF == minF) {
            freqs.size
        } else {
            freqs.count { it > minF }
        }.coerceAtLeast(1)
        return perf.coerceIn(1, logical).coerceAtMost(8)
    }

    /**
     * GGUF ロード前に出す互換メモ。
     * - 非 arm64: 強い警告（通常 APK は arm64-v8a のみなので到達しにくい）
     * - arm64 だが armv8.2 FP16 無し（純粋な ARMv8-A 含む）: 動作はする旨の注意のみ
     * - それ以外: null（ダイアログなし）
     */
    fun armV82aWarningOrNull(): Warning? {
        val abis = Build.SUPPORTED_ABIS.orEmpty().map { it.lowercase() }
        val isArm64 = abis.any { it == "arm64-v8a" }
        if (!isArm64) {
            return Warning(
                userMessage = "この端末は arm64-v8a ではないため、GGUF 推論はサポート対象外です。動作しないか極端に遅くなる可能性があります。",
                logMessage = "Device ABI is not arm64-v8a: abis=${abis.joinToString()}",
                severe = true
            )
        }

        val features = readCpuFeatures()
        if (features.isEmpty()) return null

        val hasFp16 = ARM_V82A_FEATURES.any { it in features }
        val hasDotprod = ARM_DOTPROD_FEATURES.any { it in features }
        val hasI8mm = ARM_I8MM_FEATURES.any { it in features }

        // armv8.2-a 相当（少なくとも FP16）があれば追加の注意は不要。
        // dotprod/i8mm はより新しいバリアントが選ばれるだけで、無くても armv8.0/8.2 で動く。
        if (hasFp16) return null

        // 純粋な ARMv8-A（または FP16 非搭載）。android_armv8.0_1 バリアントで動作する。
        return Warning(
            userMessage = "この端末は ARMv8-A ベースライン（armv8.2-a / FP16 なし）の可能性があります。" +
                "GGUF 推論はベースライン用 CPU カーネル（armv8.0）で動作しますが、" +
                "新しい CPU 向け最適化が使えないため推論が遅くなることがあります。クラッシュの原因にはなりません。",
            logMessage = "ARM64 baseline (no armv8.2 FP16): " +
                "fp16=$hasFp16 dotprod=$hasDotprod i8mm=$hasI8mm " +
                "features=${features.sorted().joinToString()}",
            severe = false
        )
    }

    private fun readCpuFeatures(): Set<String> {
        return runCatching {
            File("/proc/cpuinfo")
                .readLines()
                .asSequence()
                .filter { it.startsWith("Features", ignoreCase = true) }
                .flatMap { line ->
                    line.substringAfter(':', "")
                        .trim()
                        .lowercase()
                        .splitToSequence(Regex("\\s+"))
                }
                .filter { it.isNotBlank() }
                .toSet()
        }.getOrDefault(emptySet())
    }
}
