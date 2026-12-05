package com.nezumi_ai.data.inference

import android.os.Build
import java.io.File

object CpuCompatibility {
    private val ARM_V82A_FEATURES = setOf("fphp", "asimdhp")

    data class Warning(
        val userMessage: String,
        val logMessage: String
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

    fun armV82aWarningOrNull(): Warning? {
        val abis = Build.SUPPORTED_ABIS.orEmpty().map { it.lowercase() }
        val isArm64 = abis.any { it == "arm64-v8a" }
        if (!isArm64) {
            return Warning(
                userMessage = "この端末は arm64-v8a ではないため、GGUF推論が遅い/不安定になる可能性があります。",
                logMessage = "Device ABI is below arm64-v8a or non-ARM64: abis=${abis.joinToString()}"
            )
        }

        val features = readCpuFeatures()
        if (features.isEmpty()) return null

        val hasArmV82aSignal = ARM_V82A_FEATURES.any { it in features }
        if (hasArmV82aSignal) return null

        return Warning(
            userMessage = "この端末のCPUは armv8.2-a 未満の可能性があります。GGUF推論が遅くなる場合またはアプリがクラッシュする可能性があります。",
            logMessage = "ARM64 CPU does not report armv8.2-a FP16 features: requiredAny=$ARM_V82A_FEATURES features=${features.sorted().joinToString()}"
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
