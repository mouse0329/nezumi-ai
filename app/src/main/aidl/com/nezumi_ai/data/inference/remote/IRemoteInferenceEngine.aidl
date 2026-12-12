package com.nezumi_ai.data.inference.remote;

import android.os.Bundle;
import com.nezumi_ai.data.inference.remote.IRemoteResultCallback;
import com.nezumi_ai.data.inference.remote.IRemoteStringCallback;
import com.nezumi_ai.data.inference.remote.IRemoteTokenCallback;

/**
 * 別プロセスで動作する推論エンジン (GGUF / LiteRT-LM) への共通 AIDL。
 *
 * AIInferenceEngine (Kotlin 側インターフェース) を Binder 越しに再現したもの。
 * エンジン固有の情報は [getEngineStatus] の Bundle 経由、および
 * 各 Remote アダプタの public メソッド経由で取得する。
 *
 * 推論・テンプレート操作など「サービス内のワーカースレッドで完了する処理」は
 * コールバック経由で結果を返す。Binder スレッドで長時間ブロックしないため、
 * Stub 側ではメソッドを抜けてから非同期に処理する。
 */
interface IRemoteInferenceEngine {
    /** モデルをロード。完了 / 失敗は callback で通知。 */
    void loadModel(String modelName, in Bundle config, IRemoteResultCallback callback);

    /** モデルをアンロード。完了 / 失敗は callback で通知。 */
    void unloadModel(IRemoteResultCallback callback);

    /**
     * テキストのみの推論。トークンは callback.onToken で逐次返す。
     * 終了は onComplete / 失敗は onError。
     */
    void inference(long sessionId, String prompt, in Bundle config, IRemoteTokenCallback callback);

    /**
     * マルチモーダル推論。画像・音声は Binder サイズ上限 (1MB) を避けるため
     * バイナリではなく「アプリ内部ストレージ上の一時ファイルパス」で渡す。
     * 受け取ったプロセスは読み終わったらファイルを削除する。
     */
    void inferenceWithMedia(long sessionId, String prompt,
                            in String[] imagePaths, in String[] audioPaths,
                            in Bundle config, IRemoteTokenCallback callback);

    /** 推論キャンセル (fire-and-forget)。 */
    oneway void cancelInference();

    /** エンジンが利用可能か。軽量な判定のみ行い、ネイティブ初期化は行わないこと。 */
    boolean isAvailable();

    /**
     * エンジン固有の状態を Bundle で返す。
     * GGUF: hasGgufChatTemplate / gpuBackendFallbackOccurred / actualGpuBackend 等
     * LiteRT-LM: loadedBackend 等
     */
    Bundle getEngineStatus();

    // ─── GGUF 固有 (LiteRT 側では no-op / デフォルト値) ─────────

    void clearKvCacheIfLoaded();
    void requestForceClearBeforeNextInference();
    // toolsJson: OpenAI 互換 tools 配列 JSON。空文字ならツールなし (従来動作)。
    // reasoningEffort: chat_template が解釈する思考強度 (low / medium / high 等)。
    // 空文字なら未指定 (テンプレートのデフォルト分岐)。Kotlin 側でモデルの
    // テンプレート粒度に正規化済みの値のみが渡る。
    void formatWithGgufChatTemplate(String messagesJson, boolean enableThinking,
                                    String toolsJson, String reasoningEffort,
                                    IRemoteStringCallback callback);
    void formatWithJinjaChatTemplate(String messagesJson, String chatTemplate,
                                     boolean enableThinking, String toolsJson,
                                     String reasoningEffort,
                                     IRemoteStringCallback callback);
    /**
     * llama.cpp common_chat_format_single 相当。
     * past messages + 新規1通の差分文字列を返す（KV Path A 用）。
     * chatTemplate 空なら GGUF 内蔵。
     */
    void formatChatSingle(String pastMessagesJson, String newRole, String newContent,
                          boolean addGenerationPrompt, String chatTemplate,
                          boolean enableThinking,
                          IRemoteStringCallback callback);
    /** parseGgufChatOutput の結果を {"content":..., "reasoning_content":...} JSON で返す。 */
    void parseWithGgufChatTemplate(String output, boolean isPartial,
                                   IRemoteStringCallback callback);

    // ─── コンテキストメーター正確化 (GGUF 固有) ─────────────────

    /** 現在の KV キャッシュ使用量 (n_past)。画像・音声を含む実測値。未ロード時は -1。 */
    int getGgufPastTokenCount();

    /** 直近リクエストのプロンプトトークン [合計, うちメディア]。未推論時は null。 */
    int[] getGgufLastPromptTokenInfo();

    /**
     * 直近 prefill の KV 再利用情報 [reusedTokens, reusedFlag]。
     * reusedFlag: 1=再利用あり, 0=フル prefill。未推論時は null。
     */
    int[] getGgufLastKvCacheInfo();

    /** 直近 prefill の cache path ("full" / "append" / ...)。未推論時は null。 */
    String getGgufLastKvCachePath();

    /**
     * テキストを実トークナイザでトークナイズしてトークン数だけを返す。
     * プロンプト評価はしないので軽い。失敗時・未ロード時は -1。
     */
    int countGgufPromptTokens(String text);

    // ─── LiteRT-LM 固有 (GGUF 側では no-op) ────────────────────

    oneway void markSessionHasMedia(long sessionId);
    oneway void clearSessionMediaHistory(long sessionId);
    /** forceReset() 相当 (Engine.close() を経ない強制無効化)。 */
    void forceReset(IRemoteResultCallback callback);

    /** Probe tool support without loading a model into an inference engine. */
    void probeToolCallingSupport(String modelPath, String chatTemplate, IRemoteStringCallback callback);

    // ─── プロセス管理 ──────────────────────────────────────────

    /**
     * このサービスを動かしているプロセスの PID を返す。
     * killRemoteProcess 後の死亡確認 (killProcess 送信済みプロセスの生存監視) に使う。
     */
    int getRemotePid();

    /**
     * 生存確認。Binder スレッドで即返す。ネイティブロード中でも応答できること。
     * 呼び出し側は応答が途絶えたらプロセス hung とみなす。
     */
    int ping();

    /**
     * プロセス自身に終了を指示する (自殺方式)。
     * Stub 側で unloadModel 相当のクリーンアップ後に
     * Process.killProcess(Process.myPid()) を呼ぶ。
     */
    oneway void requestProcessExit();

    /**
     * GGUF プロセス用: ネイティブ GPU バックエンド (OPENCL / VULKAN) が
     * 実際に初期化可能かを llama.cpp 側でプローブする。
     * :main プロセスで実行するとバックエンド初期化が main に残ってしまうため、
     * 必ず :gguf プロセス内で行う。
     */
    boolean probeGpuBackend(String backend);

    /** GGUF プロセス用: ビルドに含まれる GPU バックエンド名の一覧を返す。 */
    String[] getCompiledGpuBackends();

    /**
     * GGUF プロセス用: モデルをロードせずメモリ見積もり JSON を返す。
     * メインで llama_bridge を載せないための入口。
     */
    String estimateMemoryUsage(String modelPath, int nCtx, int nGpuLayers, int nBatch, String kvCacheType);

    /** GGUF worker-only cluster pairing; invitation JSON contains a short-lived secret. */
    String startClusterPairing(String transport);
    void acceptClusterPairing(IRemoteStringCallback callback);
    void joinCluster(String invitationJson, IRemoteStringCallback callback);
    String getClusterNodes();
    void setClusterPlacement(in int[] endpoints, in float[] splitWeights,
                             IRemoteStringCallback callback);

    /**
     * GGUF プロセス用: Qwen3-TTS のデバッグ合成 (設定画面のデバッグ機能)。
     * llama_bridge をメインプロセスにロードしないため、TTS も :gguf 側で実行する。
     * 結果は {"ok":true,...} / {"ok":false,...} 形式の JSON 文字列で callback に返す。
     */
    void ttsSynthesize(String modelPath, String tokenizerPath, String text,
                       String speakerPath, String outPath, int nThreads,
                       int nPredict, int seed, IRemoteStringCallback callback);
}
