package com.nezumi_ai.speech;

import kotlin.jvm.functions.Function1;

/**
 * Sherpa-ONNX OfflineTts のコールバックを安全に受けるための Java アダプタ。
 * Kotlin ラムダを直接渡すと D8 脱糖後のメソッドシグネチャが JNI の期待と合わず abort するため、
 * 明示的な Java クラスで Function1 を実装する。
 *
 * コールバックは 1 を返すと生成を継続、0 を返すと中断する。
 */
public final class SherpaStreamingCallback implements Function1<float[], Integer> {
    public interface Listener {
        /** @return true で継続、false で中断 */
        boolean onSamples(float[] samples);
    }

    private final Listener listener;

    public SherpaStreamingCallback(Listener listener) {
        this.listener = listener;
    }

    @Override
    public Integer invoke(float[] samples) {
        if (samples == null || samples.length == 0) return 1;
        try {
            return listener.onSamples(samples) ? 1 : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
