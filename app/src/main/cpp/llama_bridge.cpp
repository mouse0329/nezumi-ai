/**
 * llama_bridge.cpp
 *
 * 本家 llama.cpp (app/src/main/vendor/llama.cpp, git submodule) 直結の JNI ブリッジ。
 * LlamaBridge.kt の external fun と対応する。
 *
 * rn-llama 中間層 (llama_rn/) を経由せず、llama.h / common/chat.h / mtmd.h を直接叩く。
 * 実装方針・引数構成は旧方式 (RnLlamaNative / NezumiRnLlamaJni.cpp) に揃えてあり、
 * フェーズ10で GgufInferenceEngine からの切り替え時に差分が最小になるようにしている。
 *
 * 提供機能:
 *   - ライフサイクル (llamaInit / llamaFree)
 *     n_batch/n_ubatch/mmap/mlock/rope/flash_attn/context_shift 対応
 *   - トークナイザ (llamaTokenize / llamaTokenToPiece)
 *   - KV キャッシュ (llamaClearKvCache)
 *   - 低レベル推論プリミティブ (llamaDecode / llamaSample)
 *   - トークンストリーミングコールバック (nativeSetTokenCallback)
 *   - 高レベル補完 (nativeComplete / nativeCompleteWithMedia / nativeInterrupt / nativeClearInterrupt)
 *   - チャットテンプレート (nativeApplyGgufChatTemplate / nativeApplyJinjaChatTemplate /
 *     nativeFormatChatSingle / nativeHasGgufChatTemplate / nativeParseGgufChatOutput)
 *   - マルチモーダル (mtmd): nativeIsVisionSupported / nativeIsAudioSupported / nativeGetAudioSampleRate
 *   - タイミング統計 (nativeGetLastTimings)
 *   - GPU バックエンド選択 (CPU / OpenCL / Vulkan)
 *   - コンテキストメーター正確化 (nativeGetPastTokenCount / nativeCountPromptTokens)
 */

#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#include "llama.h"
#include "common.h"
#include "sampling.h"
#include "chat.h"
#include "json.hpp"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "llama_diag.h"

#define LOG_TAG "llama_bridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// コンテキスト溢れ時のシフト量（llama.cpp 系ツールの慣例: 半分捨てる）
static constexpr float CONTEXT_SHIFT_DISCARD_RATIO = 0.5f;
// stop word 判定用に保持する生成テキストの最大長
static constexpr size_t STOP_WORD_BUFFER_MAX = 1024;
static std::once_flag g_backend_init_once;

static bool nezumi_iequals(const char *a, const char *b)
{
    if (!a || !b)
        return false;
    while (*a && *b)
    {
        if (std::tolower(static_cast<unsigned char>(*a)) !=
            std::tolower(static_cast<unsigned char>(*b)))
            return false;
        ++a;
        ++b;
    }
    return *a == *b;
}

static void nezumi_prepare_opencl_icd_paths()
{
    if (getenv("OCL_ICD_VENDORS") != nullptr)
        return;
    setenv("OCL_ICD_VENDORS",
           "/vendor/etc/OpenCL/vendors:/system/etc/OpenCL/vendors:/etc/OpenCL/vendors",
           0);
}

static const char *nezumi_backend_reg_want(const char *gpu_backend)
{
    if (gpu_backend == nullptr || gpu_backend[0] == '\0' || nezumi_iequals(gpu_backend, "CPU"))
        return nullptr;
    if (nezumi_iequals(gpu_backend, "OPENCL") || nezumi_iequals(gpu_backend, "CL"))
        return "OpenCL";
    if (nezumi_iequals(gpu_backend, "VULKAN") || nezumi_iequals(gpu_backend, "VK"))
        return "Vulkan";
    return nullptr;
}

// gpu_backend: 要求されたバックエンド文字列 ("CPU" / "OPENCL" / "VULKAN")。
// n_gpu_layers: 失敗時に 0 へ書き換えられる（in/out）。
// fallback_occurred: 要求バックエンドが見つからずCPUにフォールバックした場合 true（out）。
static std::vector<ggml_backend_dev_t> nezumi_collect_devices(const char *gpu_backend, int *n_gpu_layers, bool *fallback_occurred)
{
    std::vector<ggml_backend_dev_t> selected;
    if (fallback_occurred)
        *fallback_occurred = false;

    const char *want = nezumi_backend_reg_want(gpu_backend);
    if (want == nullptr)
    {
        // 最初から CPU が要求された場合はフォールバックではない。
        if (n_gpu_layers)
            *n_gpu_layers = 0;
        selected.push_back(nullptr);
        return selected;
    }

    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; ++i)
    {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(dev);
        const char *reg_name = ggml_backend_reg_name(reg);
        if (reg_name && nezumi_iequals(reg_name, want))
        {
            selected.push_back(dev);
            LOGI("llamaInit: selected device %s (%s)", ggml_backend_dev_name(dev), reg_name);
        }
    }

    if (selected.empty())
    {
        LOGW("llamaInit: requested backend %s is not available; falling back to CPU", want);
        if (n_gpu_layers)
            *n_gpu_layers = 0;
        if (fallback_occurred)
            *fallback_occurred = true;
    }
    // ヌル終端。中身が {nullptr} だけのときは llama.cpp の --device none。
    // オフロード先 0 台になり、repack 済み CPU バッファは維持される。
    // NULL を渡すと「全デバイス」になり、n_gpu_layers=0 でも Vulkan0 が選ばれる。
    selected.push_back(nullptr);
    return selected;
}

// ネイティブコンテキストを保持する構造体
struct NezumiLlamaCtx
{
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    common_sampler *sampler = nullptr;
    common_batch batch;

    // マルチモーダル (mtmd)。mmproj 未指定/ロード失敗時は nullptr のまま。
    mtmd_context *mtmd_ctx = nullptr;

    // チャットテンプレート (GGUF 埋め込み)。llamaFree で解放する。
    common_chat_templates *chat_templates = nullptr;

    // 直近の common_chat_templates_apply() 結果。旧 rnllama 方式
    // (NezumiRnLlamaJni.cpp の gguf_chat_params) と同様にキャッシュし、
    // nativeParseGgufChatOutput でテンプレート対応パーサーによる
    // content / reasoning_content 分離に再利用する。
    common_chat_params chat_params;
    bool chat_params_valid = false;
    // 直近にテンプレート適用でレンダリングした生プロンプト全体 (ツール定義を含む)。
    // 「raw コンテキストが実際にモデルへ渡した全文ではない」問題への対応として、
    // 適用のたびにここへ記録し、常に最新の真の全文を参照可能にする。
    std::string last_applied_prompt;

    int n_ctx = 0;
    int n_batch = 1024;
    int n_ubatch = 512;
    int n_past = 0;                       // KVキャッシュに書き込み済みのトークン数（位置オフセット）
    int32_t last_prompt_tokens = 0;       // 直近リクエストのプロンプトトークン数 (画像・音声含む)
    int32_t last_prompt_media_tokens = 0; // うち画像・音声のトークン数
    // 直近 prefill の KV 再利用経路 ("full" / "exact" / "append" / "rewind" / "append_suffix" / "media")
    std::string last_cache_path = "full";
    // 再利用できたトークン数 (full なら 0、append/exact/rewind は prefill_from、append_suffix は n_past_before)
    int32_t last_kv_reused_tokens = 0;
    bool context_shift_enabled = true;

    // ---- 計測用 (PERF ログ) ----
    std::vector<llama_token> perf_prev_prompt_tokens; // 直前の nativeComplete のプロンプトトークン
    // KV 上のトークン列 (prompt + 生成)。Path A (append) 判定用。
    // llama-cli / common_chat_format_single 前提の「差分だけ足す」運用と組み合わせる。
    std::vector<llama_token> session_tokens;
    // true のときだけ session_tokens が n_past と 1:1 で信頼できる (text Path A/B)。
    // media 経路後は false にし、部分トークン追跡による誤フルクリアを防ぐ。
    bool session_prefix_valid = false;
    // hybrid / recurrent: partial seq_rm が原理的に失敗しやすい (llama.cpp #22534 等)
    bool is_hybrid_memory = false;
    // nativeFormatChatSingle 成功直後 true。次の nativeComplete を append_suffix 扱いする。
    // 長さヒューリスティック誤爆を避け、多ターンの KV リサイクルを最大化する。
    bool expect_append_suffix = false;
    // 直近 prefill 完了時点の n_past。キャンセル時はここまで巻き戻し、生成途中トークンだけ捨てる。
    int post_prefill_n_past = 0;
    // 明示 Jinja テンプレートのコンパイル結果キャッシュ（毎回 common_chat_templates_init しない）
    std::string explicit_chat_template_src;
    common_chat_templates *explicit_chat_templates = nullptr;
    // formatChatSingle 用: past 側 apply 結果キャッシュ（多ターンで二重 apply を削減）
    std::string cached_fmt_past_key;
    std::string cached_fmt_past;
    std::chrono::steady_clock::time_point perf_t0{};
    bool perf_first_token_logged = false;

    // 要求バックエンドと実際に使われたバックエンド（フォールバック検知用）。
    std::string requested_gpu_backend = "CPU";
    std::string actual_gpu_backend = "CPU";
    bool gpu_backend_fallback_occurred = false;

    // 生成中断フラグ（nativeInterrupt / nativeClearInterrupt）
    std::atomic<bool> interrupted{false};
    int repeat_last_n = 64;

    // トークンストリーミングコールバック
    JavaVM *jvm = nullptr;
    jobject token_callback = nullptr; // GlobalRef
    jmethodID on_token_mid = nullptr;

    // マルチモーダル トークン読込進捗コールバック
    jobject media_progress_callback = nullptr; // GlobalRef
    jmethodID on_media_progress_mid = nullptr;

    // サンプラーパラメータキャッシュ
    int32_t seed = -1;
    float cached_temp = -1.0f;
    float cached_top_p = -1.0f;
    int cached_top_k = -1;
    float cached_repeat_penalty = -1.0f;
};

// ─── 内部ヘルパー ─────────────────────────────────────────────────

// mtmd / ggml のログを logcat に流す
static void nezumi_ggml_log_callback(ggml_log_level level, const char *text, void * /* user_data */)
{
    int prio = ANDROID_LOG_INFO;
    if (level == GGML_LOG_LEVEL_WARN)
        prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_ERROR)
        prio = ANDROID_LOG_ERROR;
    __android_log_write(prio, LOG_TAG, text);
}

// llama.cpp のログ状態はグローバルで、llama_log_set() 自体もスレッドセーフではない。
// GgufInferenceEngine の modelMutex でロードを直列化している前提。ERROR はワーカースレッド
// から来ることもあるので thread_local ではなく mutex 付きグローバルに保持する。
static std::mutex g_load_error_mutex;
static std::string g_last_load_error;
static std::atomic<bool> g_capture_load_errors{false};

// モデルロード・解放・推論開始で古い生プロンプトが残らないようにするリセット用。
static void nezumi_reset_raw_prompt_storage(NezumiLlamaCtx *nc)
{
    if (nc)
        nc->last_applied_prompt.clear();
}

static void nezumi_llama_load_log_callback(ggml_log_level level, const char *text, void *user_data)
{
    nezumi_ggml_log_callback(level, text, user_data);
    if (g_capture_load_errors.load() && level == GGML_LOG_LEVEL_ERROR && text != nullptr)
    {
        constexpr size_t max_error_length = 8192;
        std::lock_guard<std::mutex> lock(g_load_error_mutex);
        if (g_last_load_error.size() < max_error_length)
        {
            g_last_load_error.append(text, std::min(std::strlen(text), max_error_length - g_last_load_error.size()));
        }
    }
}

// buf[0, n) のうち、完成した UTF-8 符号点だけを含むプレフィックス長。
// 日本語・絵文字などは複数バイトに跨るトークン分割が普通なので、
// 末尾の未完成シーケンスは呼び出し側が保留する。
static size_t utf8_complete_size(const char *buf, size_t n)
{
    size_t i = 0;
    size_t last_complete = 0;
    while (i < n)
    {
        unsigned char c = static_cast<unsigned char>(buf[i]);
        int bytes = 0;
        if (c < 0x80)
            bytes = 1;
        else if ((c & 0xE0) == 0xC0)
            bytes = 2;
        else if ((c & 0xF0) == 0xE0)
            bytes = 3;
        else if ((c & 0xF8) == 0xF0)
            bytes = 4;
        else
        {
            i++;
            last_complete = i;
            continue;
        }
        if (i + static_cast<size_t>(bytes) > n)
            break;
        bool valid_cont = true;
        for (int b = 1; b < bytes; b++)
        {
            if ((static_cast<unsigned char>(buf[i + b]) & 0xC0) != 0x80)
            {
                valid_cont = false;
                break;
            }
        }
        if (!valid_cont)
        {
            i++;
            last_complete = i;
            continue;
        }
        i += static_cast<size_t>(bytes);
        last_complete = i;
    }
    return last_complete;
}

// UTF-8 → jstring (NewStringUTF は Modified UTF-8 のみ対応のため UTF-16 経由にする)
static jstring utf8_to_jstring(JNIEnv *env, const char *buf, size_t n)
{
    std::vector<jchar> utf16;
    size_t i = 0;
    while (i < n)
    {
        unsigned char c = static_cast<unsigned char>(buf[i]);
        uint32_t cp = 0;
        int bytes = 0;
        if (c < 0x80)
        {
            cp = c;
            bytes = 1;
        }
        else if ((c & 0xE0) == 0xC0)
        {
            cp = c & 0x1F;
            bytes = 2;
        }
        else if ((c & 0xF0) == 0xE0)
        {
            cp = c & 0x0F;
            bytes = 3;
        }
        else if ((c & 0xF8) == 0xF0)
        {
            cp = c & 0x07;
            bytes = 4;
        }
        else
        {
            i++;
            continue;
        } // 不正バイトはスキップ
        bool valid = true;
        for (int b = 1; b < bytes; b++)
        {
            if (i + b >= n)
            {
                valid = false;
                break;
            }
            cp = (cp << 6) | (static_cast<unsigned char>(buf[i + b]) & 0x3F);
        }
        if (!valid)
            break;
        i += bytes;
        if (cp < 0x10000)
        {
            utf16.push_back(static_cast<jchar>(cp));
        }
        else
        {
            // サロゲートペア
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 | (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 | (cp & 0x3FF)));
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

static jstring utf8_to_jstring(JNIEnv *env, const std::string &s)
{
    return utf8_to_jstring(env, s.data(), s.size());
}

// 1トークンを KV キャッシュ末尾にデコードする。成功時 true。
// mtmd-cli generate_response をベースに、現バージョンの batch_ext + llama_process で実装。
static bool decode_single_token(NezumiLlamaCtx *nc, llama_token token)
{
    // CLI 相当: clear → add(token, n_past++, 0, true) → process(DECODE)
    nc->batch.clear();
    nc->batch.add(token, nc->n_past++, 0, true);
    if (nc->session_prefix_valid)
        nc->session_tokens.push_back(token);
    const int process_ret = llama_process(nc->ctx, LLAMA_PROCESS_TYPE_DECODE, nc->batch.get());
    if (process_ret != 0)
    {
        NEZUMI_DIAG("DIAG|decode|fail|token=%d|n_past=%d|ret=%d", token, nc->n_past, process_ret);
        return false;
    }
    // 固着切り分け用
    llama_memory_t mem = llama_get_memory(nc->ctx);
    const llama_pos pos_max = llama_memory_seq_pos_max(mem, 0);
    NEZUMI_DIAG("DIAG|decode|ok|token=%d|n_past=%d|pos_max=%d|ret=%d", token, nc->n_past, (int)pos_max, process_ret);
    return true;
}

// コンテキストシフト: 先頭側 (n_keep=0) 以外の半分を捨てて位置を詰める。
// 旧方式 (rn-completion.cpp) の context shift と同等の動作。
static void context_shift(NezumiLlamaCtx *nc)
{
    llama_memory_t mem = llama_get_memory(nc->ctx);
    if (!llama_memory_can_shift(mem))
    {
        LOGW("context_shift: memory does not support shift, clearing KV cache instead");
        llama_memory_clear(mem, false);
        nc->n_past = 0;
        nc->session_tokens.clear();
        return;
    }
    const int n_keep = 0; // 先頭保護なし（システムプロンプト保持が必要になったら引数化する）
    const int n_discard = (nc->n_past - n_keep) > 0
                              ? static_cast<int>((nc->n_past - n_keep) * CONTEXT_SHIFT_DISCARD_RATIO)
                              : 0;
    if (n_discard <= 0)
        return;

    llama_memory_seq_rm(mem, 0, n_keep, n_keep + n_discard);
    llama_memory_seq_add(mem, 0, n_keep + n_discard, nc->n_past, -n_discard);
    nc->n_past -= n_discard;
    // シフト後は位置と session_tokens の対応が崩れるので追跡を破棄（次は full）
    nc->session_tokens.clear();
    nc->session_prefix_valid = false;
    LOGI("context_shift: discarded %d tokens, n_past=%d (session_tokens cleared)", n_discard, nc->n_past);
}

// 生成途中のトークンだけ捨てて、prefill 済み位置へ巻き戻す。
// seq_rm 失敗時はフルクリア（再利用不能な中途半端状態を残さない）。
static void rewind_kv_to(NezumiLlamaCtx *nc, int target_n_past)
{
    if (!nc || !nc->ctx)
        return;
    if (target_n_past < 0)
        target_n_past = 0;
    if (target_n_past >= nc->n_past)
        return;
    llama_memory_t mem = llama_get_memory(nc->ctx);
    const llama_pos p0 = static_cast<llama_pos>(target_n_past);
    if (llama_memory_seq_rm(mem, 0, p0, -1))
    {
        nc->n_past = target_n_past;
        if (nc->session_prefix_valid &&
            static_cast<int>(nc->session_tokens.size()) > target_n_past)
            nc->session_tokens.resize(static_cast<size_t>(target_n_past));
        LOGI("rewind_kv_to: n_past=%d session_tokens=%zu", nc->n_past, nc->session_tokens.size());
        return;
    }
    // hybrid/recurrent では部分削除が常に失敗しうる。プロンプト接頭辞まで失うのは痛いが、
    // n_past だけ書き換えて KV を残すと logits 位置が壊れるため clear する。
    LOGW("rewind_kv_to: seq_rm failed (target=%d n_past=%d hybrid=%d), full clear",
         target_n_past, nc->n_past, nc->is_hybrid_memory ? 1 : 0);
    llama_memory_clear(mem, true);
    nc->n_past = 0;
    nc->session_tokens.clear();
    nc->session_prefix_valid = false;
    nc->post_prefill_n_past = 0;
}

// 明示テンプレート文字列が同じならコンパイル結果を再利用する。
static common_chat_templates *get_or_init_explicit_templates(NezumiLlamaCtx *nc, const std::string &chat_template)
{
    if (!nc || !nc->model)
        return nullptr;
    if (chat_template.empty())
        return nc->chat_templates;
    if (nc->explicit_chat_templates && nc->explicit_chat_template_src == chat_template)
        return nc->explicit_chat_templates;
    if (nc->explicit_chat_templates)
    {
        common_chat_templates_free(nc->explicit_chat_templates);
        nc->explicit_chat_templates = nullptr;
        nc->explicit_chat_template_src.clear();
    }
    common_chat_templates_ptr owned = common_chat_templates_init(nc->model, chat_template);
    if (!owned)
    {
        LOGE("get_or_init_explicit_templates: init failed");
        return nullptr;
    }
    nc->explicit_chat_templates = owned.release();
    nc->explicit_chat_template_src = chat_template;
    nc->cached_fmt_past_key.clear();
    nc->cached_fmt_past.clear();
    LOGI("get_or_init_explicit_templates: compiled (%zu chars)", chat_template.size());
    return nc->explicit_chat_templates;
}

// llama.cpp CLI (common/sampling.cpp) の common_sampler を組み立てる。
static void rebuild_sampler(NezumiLlamaCtx *nc, float temperature, float top_p, int top_k, float repeat_penalty)
{
    if (nc->sampler)
    {
        common_sampler_free(nc->sampler);
        nc->sampler = nullptr;
    }

    common_params_sampling sparams;
    sparams.temp = temperature;
    sparams.top_p = top_p;
    sparams.top_k = top_k;
    sparams.penalty_repeat = repeat_penalty;
    sparams.penalty_last_n = nc->repeat_last_n;
    sparams.n_prev = std::max(32, nc->repeat_last_n);
    sparams.seed = nc->seed >= 0 ? static_cast<uint32_t>(nc->seed) : LLAMA_DEFAULT_SEED;

    try
    {
        nc->sampler = common_sampler_init(nc->model, sparams);
    }
    catch (const std::exception &e)
    {
        LOGE("rebuild_sampler: common_sampler_init failed: %s", e.what());
        nc->sampler = nullptr;
        return;
    }

    nc->cached_temp = temperature;
    nc->cached_top_p = top_p;
    nc->cached_top_k = top_k;
    nc->cached_repeat_penalty = repeat_penalty;
}

static std::string token_to_piece(NezumiLlamaCtx *nc, llama_token token)
{
    return common_token_to_piece(nc->ctx, token, /* special */ false);
}

// 生成ループ本体。プロンプトは既に KV キャッシュへデコード済みの前提。
// 戻り値: 生成テキスト（stop word 自体は含まない）。
static std::string generate_loop(JNIEnv *env, NezumiLlamaCtx *nc,
                                 int n_predict, float temperature, float top_p, int top_k,
                                 float repeat_penalty,
                                 const std::vector<std::string> &stop_words)
{
    if (!nc->sampler || nc->cached_temp != temperature || nc->cached_top_p != top_p ||
        nc->cached_top_k != top_k || nc->cached_repeat_penalty != repeat_penalty)
    {
        rebuild_sampler(nc, temperature, top_p, top_k, repeat_penalty);
    }
    if (!nc->sampler)
        return "";
    common_sampler_reset(nc->sampler);
    llama_perf_context_reset(nc->ctx);

    const llama_vocab *vocab = llama_model_get_vocab(nc->model);
    std::string result;
    result.reserve(1024);
    // stop word 判定用のローリングバッファ
    std::string sw_buffer;
    // stop word の先頭部分を先行送信しないためのストリーム位置
    size_t streamed_size = 0;

    for (int i = 0; i < n_predict; ++i)
    {
        if (nc->interrupted.load(std::memory_order_acquire))
        {
            LOGI("generate_loop: interrupted");
            if (nc->post_prefill_n_past >= 0 && nc->post_prefill_n_past < nc->n_past)
                rewind_kv_to(nc, nc->post_prefill_n_past);
            break;
        }

        // コンテキスト溢れ対策
        if (nc->n_past + 1 > nc->n_ctx)
        {
            if (!nc->context_shift_enabled)
            {
                LOGI("generate_loop: context full and shift disabled (n_past=%d n_ctx=%d)", nc->n_past, nc->n_ctx);
                break;
            }
            context_shift(nc);
            if (nc->n_past == 0)
            {
                LOGE("generate_loop: context_shift left empty state, abort");
                break;
            }
        }

        llama_token token = common_sampler_sample(nc->sampler, nc->ctx, /* idx */ -1);
        if (!nc->perf_first_token_logged && nc->perf_t0 != std::chrono::steady_clock::time_point{})
        {
            nc->perf_first_token_logged = true;
            LOGI("PERF|native|first_token_ms=%.1f|n_past=%d",
                 std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - nc->perf_t0).count(),
                 nc->n_past);
        }
        if (i < 3)
        {
            NEZUMI_DIAG("DIAG|pos|gen|step=%d|n_past=%d", i, nc->n_past);
            nezumi_diag::log_logits("gen", nc->ctx, i, token);
        }
        if (llama_vocab_is_eog(vocab, token))
        {
            LOGI("generate_loop: EOG token %d", token);
            break;
        }
        common_sampler_accept(nc->sampler, token, true);

        std::string piece = token_to_piece(nc, token);
        result += piece;

        // stop word 判定（複数トークンに跨る場合を考慮してローリングバッファで判定）
        bool hit = false;
        if (!stop_words.empty())
        {
            sw_buffer += piece;
            if (sw_buffer.size() > STOP_WORD_BUFFER_MAX)
                sw_buffer.erase(0, sw_buffer.size() - STOP_WORD_BUFFER_MAX);
            for (const auto &sw : stop_words)
            {
                if (sw.empty())
                    continue;
                auto pos = sw_buffer.find(sw);
                if (pos != std::string::npos)
                {
                    // result から stop word 以降を除去
                    auto rpos = result.rfind(sw);
                    if (rpos != std::string::npos)
                        result.erase(rpos);
                    LOGI("generate_loop: stop word matched: %s", sw.c_str());
                    hit = true;
                    break;
                }
            }
        }

        // ストップ語の先頭と一致し得る末尾は保留する。
        // これにより、タグが複数トークンに分割されても途中まで UI へ流れない。
        if (nc->token_callback && nc->on_token_mid && !piece.empty())
        {
            size_t safe_end = result.size();
            if (!hit)
            {
                size_t pending = 0;
                for (const auto &sw : stop_words)
                {
                    if (sw.empty())
                        continue;
                    const size_t max_prefix = std::min(result.size(), sw.size() - 1);
                    for (size_t prefix = max_prefix; prefix > pending; --prefix)
                    {
                        if (result.compare(result.size() - prefix, prefix, sw, 0, prefix) == 0)
                        {
                            pending = prefix;
                            break;
                        }
                    }
                }
                safe_end -= pending;
            }
            // stop word 保留のあと、末尾の未完成 UTF-8 も残す。
            // utf8_to_jstring は未完成シーケンスを捨てるため、ここで streamed_size
            // まで進めると「あ」の先頭 2 バイトが欠落したまま次トークンの継続バイトだけ
            // が届き、ストリーミング中の日本語だけ欠ける (最終 result は完全)。
            safe_end = utf8_complete_size(result.data(), safe_end);
            // JNI CallVoidMethod はトークンごとに重い。数トークン分まとめて渡す
            // （ストリーム体感はほぼ同じで decode を阻害しにくい）。
            if (safe_end > streamed_size)
            {
                const size_t pending_bytes = safe_end - streamed_size;
                const bool force_flush = hit || (i + 1 >= n_predict);
                // ~3 トークン相当 or 16B 超 or 終端で flush
                if (force_flush || pending_bytes >= 16 || (i % 3) == 2)
                {
                    const std::string safe_piece = result.substr(streamed_size, pending_bytes);
                    streamed_size = safe_end;
                    jstring j_piece = utf8_to_jstring(env, safe_piece);
                    env->CallVoidMethod(nc->token_callback, nc->on_token_mid, j_piece);
                    env->DeleteLocalRef(j_piece);
                    if (env->ExceptionCheck())
                    {
                        LOGE("generate_loop: exception in token callback, aborting");
                        env->ExceptionDescribe();
                        env->ExceptionClear();
                        break;
                    }
                }
            }
        }

        if (hit)
            break;

        if (!decode_single_token(nc, token))
        {
            LOGE("generate_loop: llama_decode failed at n_past=%d", nc->n_past);
            break;
        }
    }
    // 通常終了や割り込みで保留していた末尾を送る（stop 語自体は result から除去済み）。
    if (nc->token_callback && nc->on_token_mid && streamed_size < result.size())
    {
        jstring j_piece = utf8_to_jstring(env, result.substr(streamed_size));
        env->CallVoidMethod(nc->token_callback, nc->on_token_mid, j_piece);
        env->DeleteLocalRef(j_piece);
    }
    return result;
}

// messages JSON ([{role, content}, ...]) を common_chat_msg 配列に変換
static std::vector<common_chat_msg> parse_messages_json(const std::string &messages_json)
{
    std::vector<common_chat_msg> msgs;
    try
    {
        auto arr = nlohmann::ordered_json::parse(messages_json);
        if (!arr.is_array())
        {
            LOGE("parse_messages_json: not an array");
            return msgs;
        }
        for (const auto &m : arr)
        {
            common_chat_msg msg;
            msg.role = m.value("role", "");
            msg.content = m.value("content", "");
            msgs.push_back(std::move(msg));
        }
    }
    catch (const std::exception &e)
    {
        LOGE("parse_messages_json: %s", e.what());
    }
    return msgs;
}

// OpenAI 互換の tools 配列 JSON 文字列を common_chat_tool 列に変換する。
// 空文字 / null / パース失敗時は空配列 (ツールなし = 従来動作) にフォールバックする
// 後方互換を維持する。
static std::vector<common_chat_tool> parse_tools_json(const std::string &tools_json)
{
    if (tools_json.empty())
        return {};
    try
    {
        auto arr = common_json::parse(tools_json);
        return common_chat_tools_parse_oaicompat(arr);
    }
    catch (const std::exception &e)
    {
        LOGE("parse_tools_json: %s", e.what());
        return {};
    }
}

// ─── ライフサイクル ───────────────────────────────────────────────

extern "C" JNIEXPORT jlong JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaInit(
    JNIEnv *env,
    jobject /* obj */,
    jstring j_model_path,
    jint n_ctx,
    jint n_batch,
    jint n_ubatch,
    jint n_threads,
    jint n_threads_batch,
    jint n_gpu_layers,
    jboolean use_mmap,
    jboolean use_mlock,
    jfloat rope_freq_base,
    jfloat rope_freq_scale,
    jstring j_mmproj_path,
    jboolean flash_attn_enabled,
    jboolean context_shift_enabled,
    jboolean kv_unified,
    jint seed,
    jint repeat_last_n,
    jboolean offload_kqv,
    jstring j_cache_type_k,
    jstring j_cache_type_v,
    jstring j_gpu_backend,
    jint image_max_tokens,
    jboolean projector_use_gpu,
    jint vision_threads)
{
    std::call_once(g_backend_init_once, []()
                   {
                       nezumi_prepare_opencl_icd_paths();
                       llama_backend_init(); });

    const char *model_path = env->GetStringUTFChars(j_model_path, nullptr);
    const char *gpu_backend_chars = j_gpu_backend ? env->GetStringUTFChars(j_gpu_backend, nullptr) : nullptr;
    const char *cache_type_k_chars = j_cache_type_k ? env->GetStringUTFChars(j_cache_type_k, nullptr) : nullptr;
    const char *cache_type_v_chars = j_cache_type_v ? env->GetStringUTFChars(j_cache_type_v, nullptr) : nullptr;
    // ReleaseStringUTFChars の前にコピーする。解放後のポインタを cache_type_from_name に
    // 渡すと use-after-free になり、量子化 KV 種別として誤解釈されることがあった。
    const std::string cache_type_k_str = cache_type_k_chars ? cache_type_k_chars : "";
    const std::string cache_type_v_str = cache_type_v_chars ? cache_type_v_chars : "";
    const std::string requested_gpu_backend = gpu_backend_chars ? gpu_backend_chars : "CPU";
    const std::string model_path_str = model_path ? model_path : "";
    int gpu_layers = n_gpu_layers;
    bool gpu_backend_fallback_occurred = false;
    std::vector<ggml_backend_dev_t> devices = nezumi_collect_devices(
        requested_gpu_backend.c_str(), &gpu_layers, &gpu_backend_fallback_occurred);
    // フォールバック時は実際に使われたバックエンドを "CPU" として記録する。
    // ログや呼び出し元 (Kotlin) には「要求値」ではなくこちらを返す。
    // Vulkan が使えてもハイブリッドモデルだから、という理由では立てない。
    // 立てると UI が「Vulkan を初期化できない」と誤報する。
    const std::string actual_gpu_backend = gpu_backend_fallback_occurred ? "CPU" : requested_gpu_backend;
    // {nullptr} は --device none。ユーザーが CPU を選んだとき、または要求
    // バックエンドが無いときだけ true。Vulkan デバイスが入っているときは false。
    const bool cpu_only_devices = devices.front() == nullptr;

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = gpu_layers;
    // 常にヌル終端リストを渡す。NULL は全デバイスで、CPU 指定でも
    // llama_prepare_model_devices が Vulkan0 (Mali) を掴む。Qwen3.5 の
    // Gated DeltaNet がその経路で壊れ、'@' や空白の繰り返しになる。
    mparams.devices = devices.data();
    if (cpu_only_devices)
    {
        LOGI("llamaInit: offload devices = none (CPU only)");
    }
    // mmap/mlock: 新APIでは llama_load_mode で指定する
    if (use_mmap && use_mlock)
        mparams.load_mode = LLAMA_LOAD_MODE_MMAP_MLOCK;
    else if (use_mmap)
        mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    else if (use_mlock)
        mparams.load_mode = LLAMA_LOAD_MODE_MLOCK;
    else
        mparams.load_mode = LLAMA_LOAD_MODE_NONE;

    {
        std::lock_guard<std::mutex> lock(g_load_error_mutex);
        g_last_load_error.clear();
    }
    g_capture_load_errors.store(true);
    llama_log_set(nezumi_llama_load_log_callback, nullptr);
    llama_model *model = llama_model_load_from_file(model_path_str.c_str(), mparams);
    if (!model && cpu_only_devices)
    {
        // 一部の llama.cpp はデバイス 0 件を拒否する。NULL で再試行するが
        // op_offload は切ったままにする（Vulkan をスケジューラで動かさない）。
        LOGW("llamaInit: --device none was rejected; retrying default devices with op_offload off");
        mparams.devices = nullptr;
        model = llama_model_load_from_file(model_path_str.c_str(), mparams);
    }
    env->ReleaseStringUTFChars(j_model_path, model_path);
    if (gpu_backend_chars)
        env->ReleaseStringUTFChars(j_gpu_backend, gpu_backend_chars);
    if (cache_type_k_chars)
        env->ReleaseStringUTFChars(j_cache_type_k, cache_type_k_chars);
    if (cache_type_v_chars)
        env->ReleaseStringUTFChars(j_cache_type_v, cache_type_v_chars);

    if (!model)
    {
        g_capture_load_errors.store(false);
        LOGE("llamaInit: failed to load model");
        return 0L;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(n_ctx);
    cparams.n_batch = static_cast<uint32_t>(n_batch > 0 ? n_batch : 1024);
    cparams.n_ubatch = static_cast<uint32_t>(n_ubatch > 0 ? n_ubatch : cparams.n_batch);
    // decode はメモリ帯域律速でスレッド過多は逆効果（big.LITTLE で 2–4 が定石）。
    // prefill (n_threads_batch) は計算律速なので多めを許可。
    {
        int32_t thr = static_cast<int32_t>(n_threads > 0 ? n_threads : 4);
        if (thr > 4)
        {
            LOGW("llamaInit: n_threads %d -> 4 (decode is bandwidth-bound on mobile)", thr);
            thr = 4;
        }
        cparams.n_threads = thr;
        int32_t thr_b = static_cast<int32_t>(n_threads_batch > 0 ? n_threads_batch : thr);
        if (thr_b < thr)
            thr_b = thr;
        if (thr_b > 6)
            thr_b = 6;
        cparams.n_threads_batch = thr_b;
    }
    cparams.offload_kqv = offload_kqv == JNI_TRUE;
    auto cache_type_from_name = [](const std::string &name)
    {
        if (name.empty())
            return GGML_TYPE_F16;
        if (nezumi_iequals(name.c_str(), "f32"))
            return GGML_TYPE_F32;
        if (nezumi_iequals(name.c_str(), "bf16"))
            return GGML_TYPE_BF16;
        if (nezumi_iequals(name.c_str(), "q8_0"))
            return GGML_TYPE_Q8_0;
        if (nezumi_iequals(name.c_str(), "q4_0"))
            return GGML_TYPE_Q4_0;
        if (nezumi_iequals(name.c_str(), "q5_0"))
            return GGML_TYPE_Q5_0;
        return GGML_TYPE_F16;
    };
    cparams.type_k = cache_type_from_name(cache_type_k_str);
    cparams.type_v = cache_type_from_name(cache_type_v_str);
    cparams.rope_freq_base = rope_freq_base;   // 0 = モデルのデフォルト (llama-cli / llama.rn)
    cparams.rope_freq_scale = rope_freq_scale; // 0 = モデルのデフォルト
    if (rope_freq_base != 0.0f)
    {
        LOGW("llamaInit: RoPE freq_base override %.1f (0 uses GGUF metadata; Qwen3.5 trains at 10000000)",
             rope_freq_base);
    }
    cparams.flash_attn_type = flash_attn_enabled ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                                 : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    cparams.kv_unified = kv_unified ? true : false;
    if (cpu_only_devices || gpu_layers <= 0)
    {
        // n_gpu_layers=0 でも op_offload が残ると、プリフィルの GDN が Mali に乗る
        // （ログ上 splits=388、Vulkan0 compute buffer が数百 MiB）。
        cparams.op_offload = false;
        cparams.offload_kqv = false;
    }
    // Vulkan の Gated DeltaNet は予約グラフが n_ubatch=512 だと壊れて
    // 同一トークンを吐き続ける（llama.cpp#27237。1024 以上は正常）。
    // デバイスは Vulkan のまま。CPU へ落とすと UI が初期化失敗と誤報する。
    // 1024 でコンテキスト確保に失敗したら元のバッチで再試行する。
    const uint32_t requested_n_batch = cparams.n_batch;
    const uint32_t requested_n_ubatch = cparams.n_ubatch;
    bool vulkan_gdn_batch_bumped = false;
    if (gpu_layers > 0 && nezumi_iequals(actual_gpu_backend.c_str(), "VULKAN") &&
        (llama_model_is_hybrid(model) || llama_model_is_recurrent(model)))
    {
        constexpr uint32_t k_min_batch = 1024;
        const uint32_t ctx_limit = cparams.n_ctx == 0 ? k_min_batch : cparams.n_ctx;
        const uint32_t target = std::min(k_min_batch, ctx_limit);
        if (cparams.n_batch < target)
        {
            LOGW("llamaInit: hybrid model on Vulkan: n_batch %u -> %u "
                 "(GDN garbage at 512; llama.cpp#27237)",
                 cparams.n_batch, target);
            cparams.n_batch = target;
            vulkan_gdn_batch_bumped = true;
        }
        if (cparams.n_ubatch < target)
        {
            LOGW("llamaInit: hybrid model on Vulkan: n_ubatch %u -> %u",
                 cparams.n_ubatch, target);
            cparams.n_ubatch = target;
            vulkan_gdn_batch_bumped = true;
        }
        if (cparams.n_ubatch > cparams.n_batch)
            cparams.n_ubatch = cparams.n_batch;
        if (ctx_limit < k_min_batch)
        {
            LOGW("llamaInit: n_ctx=%u < 1024; Qwen3.5 on Vulkan may still repeat tokens. "
                 "Raise context size to at least 1024.",
                 ctx_limit);
        }
    }
    // Quantized V cache requires flash attention. GPT-2 conservative settings disable FA,
    // so fall back to F16 instead of failing with a misleading init error.
    if (ggml_is_quantized(cparams.type_v) &&
        cparams.flash_attn_type != LLAMA_FLASH_ATTN_TYPE_ENABLED)
    {
        LOGW("llamaInit: quantized V cache (%s) requires flash_attn; falling back type_v to F16",
             cache_type_v_str.c_str());
        cparams.type_v = GGML_TYPE_F16;
    }

    llama_context *ctx = llama_init_from_model(model, cparams);
    if (!ctx && vulkan_gdn_batch_bumped)
    {
        LOGW("llamaInit: context init failed at n_batch=%u n_ubatch=%u; "
             "retrying requested %u/%u so Vulkan still comes up",
             cparams.n_batch, cparams.n_ubatch, requested_n_batch, requested_n_ubatch);
        cparams.n_batch = requested_n_batch;
        cparams.n_ubatch = requested_n_ubatch;
        ctx = llama_init_from_model(model, cparams);
    }
    g_capture_load_errors.store(false);
    if (!ctx)
    {
        LOGE("llamaInit: failed to create context");
        llama_model_free(model);
        return 0L;
    }

    auto *nc = new NezumiLlamaCtx();
    nc->model = model;
    nc->ctx = ctx;
    nc->n_ctx = n_ctx;
    nc->n_batch = static_cast<int>(cparams.n_batch);
    nc->n_ubatch = static_cast<int>(cparams.n_ubatch);
    nc->context_shift_enabled = context_shift_enabled;
    nc->seed = seed;
    nc->repeat_last_n = std::max(0, static_cast<int>(repeat_last_n));
    nc->requested_gpu_backend = requested_gpu_backend;
    nc->actual_gpu_backend = actual_gpu_backend;
    nc->gpu_backend_fallback_occurred = gpu_backend_fallback_occurred;
    nc->batch = common_batch(ctx); // 生成用バッチ (CLI の ctx.batch 相当)
    env->GetJavaVM(&nc->jvm);

    // マルチモーダル (mtmd): mmproj が指定された場合のみ初期化
    if (j_mmproj_path != nullptr)
    {
        const char *mmproj_path = env->GetStringUTFChars(j_mmproj_path, nullptr);
        mtmd_helper_log_set(nezumi_ggml_log_callback, nullptr);

        mtmd_context_params mctx_params = mtmd_context_params_default();
        // mtmd-cli init_vision_context と同じ既定値に揃える
        // ビジョンエンコードのスレッド数は設定で制御（0 = LLM と同じ n_threads）。
        // UI フレームドロップ防止のため上限を設けられる。
        mctx_params.use_gpu = projector_use_gpu == JNI_TRUE;
        const int vision_thr = (vision_threads > 0) ? std::min(n_threads, vision_threads) : n_threads;
        mctx_params.n_threads = vision_thr;
        mctx_params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO; // CLI 既定 (CLIP 側で自動判定)
        mctx_params.warmup = true;                                 // CLI 既定
        mctx_params.image_max_tokens = image_max_tokens > 0 ? image_max_tokens : -1; // -1 = モデル metadata
        NEZUMI_DIAG("DIAG|mtmd_cfg|use_gpu=%d|n_threads=%d|flash_attn_type=%d|warmup=%d|image_max_tokens=%d",
                    mctx_params.use_gpu ? 1 : 0, mctx_params.n_threads,
                    static_cast<int>(mctx_params.flash_attn_type), mctx_params.warmup ? 1 : 0,
                    mctx_params.image_max_tokens);

        nc->mtmd_ctx = mtmd_init_from_file(mmproj_path, model, mctx_params);
        env->ReleaseStringUTFChars(j_mmproj_path, mmproj_path);

        if (!nc->mtmd_ctx)
        {
            LOGW("llamaInit: failed to init mtmd (mmproj=%s), continuing with text-only mode", mmproj_path);
        }
        else
        {
            LOGI("llamaInit: mtmd loaded (vision=%d audio=%d) image_max_tokens=%d",
                 mtmd_support_vision(nc->mtmd_ctx), mtmd_support_audio(nc->mtmd_ctx),
                 mctx_params.image_max_tokens);
        }
    }

    // GGUF 埋め込みチャットテンプレートを初期化（失敗しても推論自体は続行可能）
    nc->chat_templates = common_chat_templates_init(model, /* chat_template_override */ "").release();
    nc->is_hybrid_memory = llama_model_is_hybrid(model) || llama_model_is_recurrent(model);
    if (nc->is_hybrid_memory)
        LOGI("llamaInit: hybrid/recurrent memory — prefer Path A / append_suffix; avoid Path B full clear");
    if (!nc->chat_templates)
    {
        LOGW("llamaInit: no usable chat template in GGUF");
    }

    NEZUMI_DIAG("DIAG|llama_cfg|n_ctx=%d|n_batch=%d|n_ubatch=%d|n_threads=%d|n_threads_batch=%d|n_gpu_layers=%d|backend=%s|flash_attn=%d|kv_unified=%d|type_k=%d|type_v=%d|offload_kqv=%d|ctx_shift=%d|rope_freq_base=%.1f|rope_freq_scale_train=%.4f",
                n_ctx, nc->n_batch, nc->n_ubatch, n_threads, n_threads_batch, gpu_layers,
                actual_gpu_backend.c_str(), flash_attn_enabled ? 1 : 0, kv_unified ? 1 : 0,
                static_cast<int>(cparams.type_k), static_cast<int>(cparams.type_v),
                offload_kqv ? 1 : 0, context_shift_enabled ? 1 : 0,
                static_cast<double>(cparams.rope_freq_base),
                static_cast<double>(llama_model_rope_freq_scale_train(model)));
    // backend= には実際に使われたバックエンドを出す（要求値ではない）。
    // フォールバック発生時は requested= も併記し、ログだけで矛盾なく状況が追える
    // ようにする（以前は backend=OPENCL なのに n_gpu_layers=0 という矛盾ログだった）。
    if (gpu_backend_fallback_occurred)
    {
        LOGI("llamaInit: OK n_ctx=%d n_batch=%d n_ubatch=%d n_gpu_layers=%d backend=%s requested=%s (FALLBACK) flash_attn=%d kv_unified=%d ctx_shift=%d mtmd=%s chat_tmpl=%s",
             n_ctx, nc->n_batch, nc->n_ubatch, gpu_layers,
             actual_gpu_backend.c_str(), requested_gpu_backend.c_str(),
             flash_attn_enabled, kv_unified, context_shift_enabled,
             nc->mtmd_ctx ? "loaded" : "none",
             nc->chat_templates ? "ok" : "none");
    }
    else
    {
        LOGI("llamaInit: OK n_ctx=%d n_batch=%d n_ubatch=%d n_gpu_layers=%d backend=%s flash_attn=%d kv_unified=%d ctx_shift=%d mtmd=%s chat_tmpl=%s",
             n_ctx, nc->n_batch, nc->n_ubatch, gpu_layers,
             actual_gpu_backend.c_str(),
             flash_attn_enabled, kv_unified, context_shift_enabled,
             nc->mtmd_ctx ? "loaded" : "none",
             nc->chat_templates ? "ok" : "none");
    }
    return reinterpret_cast<jlong>(nc);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetLastLoadError(
    JNIEnv *env,
    jobject /* this */)
{
    std::string copy;
    {
        std::lock_guard<std::mutex> lock(g_load_error_mutex);
        copy = g_last_load_error;
    }
    if (copy.empty())
        return env->NewStringUTF("");
    return utf8_to_jstring(env, copy.c_str(), copy.size());
}

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaFree(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx)
{
    if (j_ctx == 0)
        return;
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);

    if (nc->token_callback)
    {
        env->DeleteGlobalRef(nc->token_callback);
        nc->token_callback = nullptr;
    }
    if (nc->sampler)
    {
        common_sampler_free(nc->sampler);
        nc->sampler = nullptr;
    }
    if (nc->chat_templates)
    {
        common_chat_templates_free(nc->chat_templates);
        nc->chat_templates = nullptr;
    }
    if (nc->explicit_chat_templates)
    {
        common_chat_templates_free(nc->explicit_chat_templates);
        nc->explicit_chat_templates = nullptr;
        nc->explicit_chat_template_src.clear();
    }
    if (nc->mtmd_ctx)
    {
        mtmd_free(nc->mtmd_ctx);
        nc->mtmd_ctx = nullptr;
    }
    if (nc->ctx)
    {
        llama_free(nc->ctx);
        nc->ctx = nullptr;
    }
    if (nc->model)
    {
        llama_model_free(nc->model);
        nc->model = nullptr;
    }
    delete nc;
    LOGI("llamaFree: done");
}

// ─── トークナイザ ─────────────────────────────────────────────────

extern "C" JNIEXPORT jintArray JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaTokenize(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_text,
    jboolean add_bos)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    nezumi_reset_raw_prompt_storage(nc); // llamaFree
    const char *text = env->GetStringUTFChars(j_text, nullptr);
    size_t text_len = strlen(text);

    // 最大トークン数を見積もる（文字数 * 1.5 + 余裕）- より正確な見積もり
    int max_tokens = static_cast<int>(text_len * 1.5f) + 128;
    std::vector<llama_token> tokens(max_tokens);

    int n = llama_tokenize(
        llama_model_get_vocab(nc->model),
        text,
        static_cast<int32_t>(text_len),
        tokens.data(),
        max_tokens,
        add_bos,
        /* special */ true);
    env->ReleaseStringUTFChars(j_text, text);

    if (n < 0)
    {
        LOGE("llamaTokenize: failed n=%d", n);
        return nullptr;
    }

    jintArray result = env->NewIntArray(n);
    env->SetIntArrayRegion(result, 0, n, reinterpret_cast<const jint *>(tokens.data()));
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaTokenToPiece(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jint token)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    std::string piece = token_to_piece(nc, static_cast<llama_token>(token));
    return utf8_to_jstring(env, piece);
}

// ─── KV キャッシュ ────────────────────────────────────────────────

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaClearKvCache(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return;
    llama_memory_clear(llama_get_memory(nc->ctx), true);
    nc->n_past = 0; // 位置カウンタもリセット
    nc->post_prefill_n_past = 0;
    nc->session_tokens.clear();
    nc->session_prefix_valid = false;
    nc->expect_append_suffix = false;
    nc->perf_prev_prompt_tokens.clear();
    nc->cached_fmt_past_key.clear();
    nc->cached_fmt_past.clear();
    LOGI("llamaClearKvCache: done (n_past reset to 0, session_tokens cleared)");
}

// Kotlin が同一経路で suffix を組み立てたとき、次の nativeComplete を append_suffix にする。
extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeSetExpectAppendSuffix(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx,
    jboolean expect)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc)
        return;
    nc->expect_append_suffix = (expect == JNI_TRUE);
    LOGI("nativeSetExpectAppendSuffix: %d (n_past=%d)",
         nc->expect_append_suffix ? 1 : 0, nc->n_past);
}

// ─── 推論（低レベルプリミティブ） ─────────────────────────────────

extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaDecode(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jintArray j_tokens)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    jsize len = env->GetArrayLength(j_tokens);
    jint *raw = env->GetIntArrayElements(j_tokens, nullptr);

    // 事前確保したバッチを再利用してトークン配列を埋める
    if (len > nc->n_batch)
    {
        LOGE("llamaDecode: token batch size %d exceeds capacity %d", len, nc->n_batch);
        env->ReleaseIntArrayElements(j_tokens, raw, JNI_ABORT);
        return static_cast<jint>(-1);
    }

    nc->batch.clear();
    for (int i = 0; i < len; ++i)
        nc->batch.add(static_cast<llama_token>(raw[i]), nc->n_past + i, 0, i == len - 1);
    int ret = llama_process(nc->ctx, LLAMA_PROCESS_TYPE_DECODE, nc->batch.get());
    env->ReleaseIntArrayElements(j_tokens, raw, JNI_ABORT);

    if (ret == 0)
        nc->n_past += static_cast<int>(len); // 成功時のみ位置を進める

    return static_cast<jint>(ret);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaGetBatchCapacity(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    return static_cast<jint>(nc ? nc->n_batch : 0);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaSample(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx,
    jfloat temperature,
    jfloat top_p,
    jint top_k,
    jfloat repeat_penalty)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return static_cast<jint>(LLAMA_TOKEN_NULL);

    if (!nc->sampler || nc->cached_temp != temperature || nc->cached_top_p != top_p ||
        nc->cached_top_k != top_k || nc->cached_repeat_penalty != repeat_penalty)
    {
        rebuild_sampler(nc, temperature, top_p, top_k, repeat_penalty);
    }

    if (!nc->sampler)
        return static_cast<jint>(LLAMA_TOKEN_NULL);
    llama_token token = common_sampler_sample(nc->sampler, nc->ctx, /* idx */ -1);
    common_sampler_accept(nc->sampler, token, true);
    return static_cast<jint>(token);
}

// ─── トークンストリーミングコールバック ───────────────────────────

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeSetTokenCallback(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jobject j_callback)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc)
        return;

    if (nc->token_callback)
    {
        env->DeleteGlobalRef(nc->token_callback);
        nc->token_callback = nullptr;
        nc->on_token_mid = nullptr;
    }
    if (nc->media_progress_callback)
    {
        env->DeleteGlobalRef(nc->media_progress_callback);
        nc->media_progress_callback = nullptr;
        nc->on_media_progress_mid = nullptr;
    }

    if (j_callback)
    {
        jclass cls = env->GetObjectClass(j_callback);
        nc->on_token_mid = env->GetMethodID(cls, "onToken", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
        if (!nc->on_token_mid)
        {
            LOGE("nativeSetTokenCallback: onToken method not found");
            return;
        }
        nc->token_callback = env->NewGlobalRef(j_callback);
        LOGI("nativeSetTokenCallback: callback installed");
    }
}

// ─── 生成中断 ─────────────────────────────────────────────────────

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeSetMediaProgressCallback(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jobject j_callback)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc)
        return;

    if (nc->media_progress_callback)
    {
        env->DeleteGlobalRef(nc->media_progress_callback);
        nc->media_progress_callback = nullptr;
        nc->on_media_progress_mid = nullptr;
    }

    if (j_callback)
    {
        nc->media_progress_callback = env->NewGlobalRef(j_callback);
        jclass cls = env->GetObjectClass(j_callback);
        nc->on_media_progress_mid = env->GetMethodID(cls, "onMediaProgress", "(Ljava/lang/String;IJF)V");
        env->DeleteLocalRef(cls);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeInterrupt(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (nc)
        nc->interrupted.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeClearInterrupt(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (nc)
        nc->interrupted.store(false, std::memory_order_release);
}

// ─── 高レベル補完 API ─────────────────────────────────────────────

// stop words 配列を std::vector に変換
static std::vector<std::string> jstring_array_to_vector(JNIEnv *env, jobjectArray arr)
{
    std::vector<std::string> out;
    if (!arr)
        return out;
    jsize len = env->GetArrayLength(arr);
    for (jsize i = 0; i < len; ++i)
    {
        auto js = reinterpret_cast<jstring>(env->GetObjectArrayElement(arr, i));
        if (js)
        {
            const char *s = env->GetStringUTFChars(js, nullptr);
            out.emplace_back(s);
            env->ReleaseStringUTFChars(js, s);
            env->DeleteLocalRef(js);
        }
    }
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeComplete(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_prompt,
    jint n_predict,
    jfloat temperature,
    jfloat top_p,
    jint top_k,
    jfloat repeat_penalty,
    jobjectArray j_stop_words)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    nezumi_reset_raw_prompt_storage(nc); // 推論開始時に前回分をクリア
    if (!nc || !nc->ctx)
        return env->NewStringUTF("");

    nc->interrupted.store(false, std::memory_order_release);
    nc->perf_t0 = std::chrono::steady_clock::now();
    nc->perf_first_token_logged = false;

    const char *prompt = env->GetStringUTFChars(j_prompt, nullptr);
    std::string prompt_str(prompt);
    env->ReleaseStringUTFChars(j_prompt, prompt);
    std::vector<std::string> stop_words = jstring_array_to_vector(env, j_stop_words);

    // Kotlin が同一経路で作った suffix を明示するマーカー。
    // トークナイズ前に剥がし、expect_append_suffix を立てる。
    static const char kAppendSuffixMarker[] = "\x01NEZUMI_APPEND_SUFFIX\x01";
    if (prompt_str.rfind(kAppendSuffixMarker, 0) == 0)
    {
        prompt_str.erase(0, sizeof(kAppendSuffixMarker) - 1);
        nc->expect_append_suffix = true;
        LOGI("nativeComplete: APPEND_SUFFIX marker stripped, remainder_len=%zu n_past=%d",
             prompt_str.size(), nc->n_past);
    }

    // add_special=false: チャットテンプレート適用後の文字列が渡る前提（旧 rn-completion と同じ）
    const llama_vocab *vocab = llama_model_get_vocab(nc->model);
    std::vector<llama_token> tokens = common_tokenize(vocab, prompt_str, /* add_special */ false, /* parse_special */ true);
    const int n_tokens = static_cast<int>(tokens.size());
    if (n_tokens <= 0)
    {
        LOGE("nativeComplete: tokenize failed");
        return env->NewStringUTF("");
    }

    // コンテキストメーター正確化用に、実際にトークナイズされたプロンプト長を記録する。
    // テキストのみなのでメディアトークンは 0。
    nc->last_prompt_tokens = n_tokens;
    nc->last_prompt_media_tokens = 0;

    // ---- PERF + prompt cache (llama-cli 流: 共通接頭辞は再利用、差分だけ eval) ----
    const auto perf_tok_done = std::chrono::steady_clock::now();
    const int perf_n_past_before = nc->n_past;
    nc->perf_prev_prompt_tokens = tokens;

    // session と n_past の不整合は、信頼できる prefix 追跡時だけフルクリア。
    // media 後は session_prefix_valid=false で部分トークンしか無いため、ここでは消さない。
    if (nc->session_prefix_valid &&
        !nc->session_tokens.empty() &&
        static_cast<int>(nc->session_tokens.size()) != nc->n_past)
    {
        LOGW("nativeComplete: session_tokens(%zu) != n_past(%d), clearing",
             nc->session_tokens.size(), nc->n_past);
        llama_memory_clear(llama_get_memory(nc->ctx), true);
        nc->n_past = 0;
        nc->session_tokens.clear();
        nc->session_prefix_valid = false;
    }

    size_t common = 0;
    if (nc->session_prefix_valid)
    {
        while (common < nc->session_tokens.size() && common < tokens.size() &&
               nc->session_tokens[common] == tokens[common])
            ++common;
    }

    const char *cache_path = "full";
    int prefill_from = 0;
    // formatChatSingle フラグは append_suffix 分岐で消費。Path A/B に入る場合はここで捨てる。
    const bool pending_suffix = nc->expect_append_suffix;

    if (nc->session_prefix_valid &&
        common == static_cast<size_t>(nc->n_past) && common <= tokens.size())
    {
        // Path A: 入力が session の接頭辞一致（フル prompt 再送時の差分）。hybrid OK
        nc->expect_append_suffix = false;
        cache_path = (common == tokens.size()) ? "exact" : "append";
        prefill_from = static_cast<int>(common);
    }
    else if (nc->session_prefix_valid &&
             common > 0 && common < static_cast<size_t>(nc->n_past))
    {
        // Path B: 途中まで一致。末尾削除を試す。
        // hybrid/recurrent (Mamba/SSM 系) は recurrent state が累積型のため部分 seq_rm が
        // 原理的に失敗する (llama.cpp #20498 / #21099 / #22534 / memory-recurrent.cpp)。
        // 失敗が分かっているのに試すとログノイズと無駄なクリアになるので、hybrid では
        // 最初からフルクリアへ倒す。多ターンは Kotlin formatChatSingle + append_suffix 必須。
        nc->expect_append_suffix = false;
        llama_memory_t mem = llama_get_memory(nc->ctx);
        if (nc->is_hybrid_memory)
        {
            LOGW("nativeComplete: hybrid Path B skipped (common=%zu n_past=%d) — full prefill "
                 "(prefer formatChatSingle/append_suffix; SSM cannot partial seq_rm)",
                 common, perf_n_past_before);
            llama_memory_clear(mem, true);
            nc->n_past = 0;
            nc->session_tokens.clear();
            nc->session_prefix_valid = false;
            cache_path = "full";
            prefill_from = 0;
            common = 0;
        }
        else
        {
            // pure transformer: 範囲指定 → 失敗時は p1=-1 も試す
            const llama_pos p0 = static_cast<llama_pos>(common);
            const llama_pos p1 = static_cast<llama_pos>(nc->n_past);
            bool removed = llama_memory_seq_rm(mem, 0, p0, p1);
            if (!removed)
            {
                LOGW("nativeComplete: seq_rm[%d,%d) failed, retry seq_rm[%d,-1)",
                     (int)p0, (int)p1, (int)p0);
                removed = llama_memory_seq_rm(mem, 0, p0, -1);
            }
            if (removed)
            {
                nc->n_past = static_cast<int>(common);
                nc->session_tokens.resize(common);
                cache_path = "rewind";
                prefill_from = static_cast<int>(common);
            }
            else
            {
                LOGW("nativeComplete: seq_rm failed (common=%zu n_past=%d n_tokens=%d), full clear",
                     common, perf_n_past_before, n_tokens);
                llama_memory_clear(mem, true);
                nc->n_past = 0;
                nc->session_tokens.clear();
                nc->session_prefix_valid = false;
                cache_path = "full";
                prefill_from = 0;
                common = 0;
            }
        }
    }
    else if (common == 0 && nc->n_past > 0 && n_tokens > 0)
    {
        // append_suffix 判定:
        // 1) formatChatSingle が直前に成功 → pending_suffix (最優先・長さ不問)
        // 2) フォールバック: n_tokens < n_past（全文再送と区別）
        // 全文を誤って append すると会話が二重になるため、フラグ無しでは厳しめに。
        const bool flagged = pending_suffix;
        const bool likely_suffix = flagged || (n_tokens < nc->n_past);
        nc->expect_append_suffix = false; // 一回限り
        if (likely_suffix && nc->n_past + n_tokens <= nc->n_ctx)
        {
            cache_path = "append_suffix";
            prefill_from = 0;
            LOGI("nativeComplete: append_suffix n_past=%d n_new=%d flagged=%d hybrid=%d",
                 nc->n_past, n_tokens, flagged ? 1 : 0, nc->is_hybrid_memory ? 1 : 0);
        }
        else if (likely_suffix)
        {
            LOGW("nativeComplete: append_suffix would overflow (n_past=%d n_new=%d n_ctx=%d), full clear",
                 nc->n_past, n_tokens, nc->n_ctx);
            llama_memory_clear(llama_get_memory(nc->ctx), true);
            nc->n_past = 0;
            nc->session_tokens.clear();
            nc->session_prefix_valid = false;
            cache_path = "full";
            prefill_from = 0;
        }
        else
        {
            // 全文再送とみなす (common=0 のフルプロンプト)
            LOGI("nativeComplete: common=0 full prompt (n_tokens=%d n_past=%d), full clear",
                 n_tokens, nc->n_past);
            llama_memory_clear(llama_get_memory(nc->ctx), true);
            nc->n_past = 0;
            nc->session_tokens.clear();
            nc->session_prefix_valid = false;
            cache_path = "full";
            prefill_from = 0;
        }
    }
    else if (common == 0 && nc->n_past >  0)
    {
        nc->expect_append_suffix = false;
        // n_tokens==0 など異常。全文再送とみなし full clear
        llama_memory_clear(llama_get_memory(nc->ctx), true);
        nc->n_past = 0;
        nc->session_tokens.clear();
        nc->session_prefix_valid = false;
        cache_path = "full";
        prefill_from = 0;
    }
    else
    {
        nc->expect_append_suffix = false;
    }

    // プロンプトがコンテキストに収まらない場合は先にシフト/クリア
    const int n_new = n_tokens - prefill_from;
    if (nc->n_past + n_new > nc->n_ctx)
    {
        if (nc->context_shift_enabled)
        {
            context_shift(nc);
            // shift で session 破棄済み → フル prefill
            prefill_from = 0;
            cache_path = "full";
            common = 0;
            nc->n_past = 0;
        }
        if (nc->n_past + (n_tokens - prefill_from) > nc->n_ctx)
        {
            LOGW("nativeComplete: prompt does not fit, clearing KV cache (n_past=%d tokens=%d n_ctx=%d)",
                 nc->n_past, n_tokens, nc->n_ctx);
            llama_memory_clear(llama_get_memory(nc->ctx), true);
            nc->n_past = 0;
            nc->session_tokens.clear();
            prefill_from = 0;
            cache_path = "full";
            common = 0;
        }
    }

    // n_batch ずつ分割してデコード（差分のみ）
    // append_suffix: prefill_from=0 でも n_past は維持し、入力トークンを末尾に積む
    const int n_past_at_prefill_start = nc->n_past;
    const int n_prefill_tokens = n_tokens - prefill_from;
    // UI / 計測向けに最終 path を記録 (shift 後の full も含む)
    nc->last_cache_path = cache_path;
    nc->last_kv_reused_tokens =
        (std::string(cache_path) == "append_suffix")
            ? n_past_at_prefill_start
            : prefill_from;
    bool prefill_interrupted = false;
    int batch_idx = 0;
    for (int i = prefill_from; i < n_tokens; i += nc->n_batch, ++batch_idx)
    {
        if (nc->interrupted.load(std::memory_order_acquire))
        {
            prefill_interrupted = true;
            break;
        }
        const int chunk = std::min(nc->n_batch, n_tokens - i);
        nc->batch.clear();
        for (int j = 0; j < chunk; ++j)
        {
            const bool want_logits = (i + j + 1 == n_tokens);
            nc->batch.add(tokens[i + j], nc->n_past + j, 0, want_logits);
        }
        if (llama_process(nc->ctx, LLAMA_PROCESS_TYPE_DECODE, nc->batch.get()) != 0)
        {
            LOGE("nativeComplete: prompt decode failed at offset %d", i);
            return utf8_to_jstring(env, "");
        }
        nc->n_past += chunk;
        // 長文 prefill のみ UI スレッドに CPU を譲る。
        // usleep は TTFT を悪化させるため使わない（on-device prefill スループット優先）。
        if (n_prefill_tokens > nc->n_batch)
            std::this_thread::yield();
    }
    if (prefill_interrupted)
    {
        LOGI("nativeComplete: prefill interrupted, rewind to %d", n_past_at_prefill_start);
        rewind_kv_to(nc, n_past_at_prefill_start);
        nc->post_prefill_n_past = nc->n_past;
        return utf8_to_jstring(env, "");
    }
    nc->post_prefill_n_past = nc->n_past;
    // session_tokens 更新
    if (std::string(cache_path) == "append_suffix")
    {
        // 差分追記: 既存 prefix が信頼できるときだけ末尾に足す。
        // media 後など valid=false のときは触らず、次の full で再構築させる。
        if (nc->session_prefix_valid)
        {
            nc->session_tokens.resize(static_cast<size_t>(n_past_at_prefill_start));
            const int added = nc->n_past - n_past_at_prefill_start;
            for (int i = 0; i < added && (prefill_from + i) < n_tokens; ++i)
                nc->session_tokens.push_back(tokens[static_cast<size_t>(prefill_from + i)]);
            // 生成ループがさらに push するので、ここでの size は prefill 後位置と一致
        }
    }
    else if (nc->n_past <= n_tokens)
    {
        // full / append / rewind / exact: session は今回の prompt 先頭から
        nc->session_tokens.assign(tokens.begin(), tokens.begin() + static_cast<size_t>(nc->n_past));
        nc->session_prefix_valid = true;
    }
    else
    {
        nc->session_tokens.clear();
        nc->session_prefix_valid = false;
    }

    const auto perf_prefill_done = std::chrono::steady_clock::now();
    LOGI("PERF|native|path=%s|n_tokens=%d|n_common=%zu|n_new=%d|n_past_before=%d|n_past_after_prefill=%d|n_ctx=%d|tokenize_ms=%.1f|prefill_ms=%.1f",
         cache_path, n_tokens, common, n_tokens - prefill_from, perf_n_past_before, nc->n_past, nc->n_ctx,
         std::chrono::duration<double, std::milli>(perf_tok_done - nc->perf_t0).count(),
         std::chrono::duration<double, std::milli>(perf_prefill_done - perf_tok_done).count());

    std::string result = generate_loop(env, nc, n_predict, temperature, top_p, top_k,
                                       /* repeat_penalty */ repeat_penalty, stop_words);
    return utf8_to_jstring(env, result);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeCompleteWithMedia(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_prompt,
    jint n_predict,
    jfloat temperature,
    jfloat top_p,
    jint top_k,
    jfloat repeat_penalty,
    jobjectArray j_stop_words,
    jobjectArray j_media_paths)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return env->NewStringUTF("");

    // メディアなし or mtmd 未初期化ならテキストのみの complete にフォールバック
    jsize n_media = j_media_paths ? env->GetArrayLength(j_media_paths) : 0;
    if (n_media == 0 || !nc->mtmd_ctx)
    {
        if (n_media > 0 && !nc->mtmd_ctx)
            LOGW("nativeCompleteWithMedia: media given but mtmd not initialized, falling back to text-only");
        return Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeComplete(
            env, nullptr, j_ctx, j_prompt, n_predict, temperature, top_p, top_k, repeat_penalty, j_stop_words);
    }
    // メディアはテキスト session_tokens と 1:1 にならないため prefix 追跡を無効化。
    // session_tokens を中途半端に残すと「size != n_past」で次ターンがフルクリアされる。
    // n_past は維持し、同一セッションへの画像追記 prefill を可能にする。
    nc->session_tokens.clear();
    nc->session_prefix_valid = false;

    nc->interrupted.store(false, std::memory_order_release);

    const char *prompt = env->GetStringUTFChars(j_prompt, nullptr);
    std::string prompt_str(prompt);
    env->ReleaseStringUTFChars(j_prompt, prompt);
    std::vector<std::string> stop_words = jstring_array_to_vector(env, j_stop_words);

    // メディアファイルを bitmap に変換
    std::vector<mtmd_bitmap *> bitmaps;
    bitmaps.reserve(n_media);
    mtmd_helper_init_opt helper_opt = mtmd_helper_init_opt_default();
    for (jsize i = 0; i < n_media; ++i)
    {
        auto js = reinterpret_cast<jstring>(env->GetObjectArrayElement(j_media_paths, i));
        if (!js)
            continue;
        const char *path = env->GetStringUTFChars(js, nullptr);
        auto wrapper = mtmd_helper_bitmap_init_from_file(nc->mtmd_ctx, path, /* placeholder */ false, helper_opt);
        env->ReleaseStringUTFChars(js, path);
        env->DeleteLocalRef(js);
        if (wrapper.bitmap)
        {
            bitmaps.push_back(wrapper.bitmap);
        }
        else
        {
            LOGE("nativeCompleteWithMedia: failed to load media file");
        }
    }

    if (bitmaps.empty())
    {
        LOGE("nativeCompleteWithMedia: no media could be loaded, aborting");
        return env->NewStringUTF("");
    }

    // mtmd-cli eval_message と同じ組み立て: <__media__> で分割し、テキスト/メディアを交互に
    // mtmd_tokenize_from_parts へ渡す。BOS は会話の先頭 (n_past == 0) のときだけ付ける。
    const std::string marker = mtmd_default_marker();
    std::vector<std::string> segments;
    size_t seg_start = 0;
    for (size_t pos; (pos = prompt_str.find(marker, seg_start)) != std::string::npos; seg_start = pos + marker.size())
        segments.push_back(prompt_str.substr(seg_start, pos - seg_start));
    segments.push_back(prompt_str.substr(seg_start));

    if (segments.size() - 1 != bitmaps.size())
    {
        LOGE("nativeCompleteWithMedia: marker/media mismatch markers=%zu bitmaps=%zu",
             segments.size() - 1, bitmaps.size());
        for (auto *bmp : bitmaps)
            mtmd_bitmap_free(bmp);
        return env->NewStringUTF("");
    }

    std::vector<mtmd_input_text> texts(segments.size());
    std::vector<mtmd_input_part> parts;
    parts.reserve(segments.size() * 2);
    // Qwen-VL 系の自動 frame merge (llama.cpp #21858/#24303) による
    // 連続画像のフレームドロップを防ぐため、空テキスト間にセパレータを挿入。
    static const std::string k_sep = " ";
    for (size_t i = 0; i < segments.size(); ++i)
    {
        const std::string &seg = segments[i];
        if (seg.empty() && i > 0 && i < bitmaps.size())
        {
            // 連続メディア間の空セグメントをスペースで置換して merge を抑止
            texts[i] = {k_sep.data(), k_sep.size(), /* add_special */ false, /* parse_special */ true};
        }
        else
        {
            texts[i] = {seg.data(), seg.size(), /* add_special */ false, /* parse_special */ true};
        }
        parts.push_back({&texts[i], nullptr});
        if (i < bitmaps.size())
            parts.push_back({nullptr, bitmaps[i]});
    }
    std::vector<const mtmd_input_part *> parts_ptr;
    parts_ptr.reserve(parts.size());
    for (const auto &p : parts)
        parts_ptr.push_back(&p);

    mtmd_input_chunks *chunks = mtmd_input_chunks_init();
    const bool add_bos = (nc->n_past == 0);
    const int32_t tok_ret = mtmd_tokenize_from_parts(nc->mtmd_ctx, chunks,
                                                     parts_ptr.data(), parts_ptr.size(), add_bos);
    // bitmap は tokenize 後に解放してよい（チャンクが必要情報を保持）
    for (auto *bmp : bitmaps)
        mtmd_bitmap_free(bmp);
    if (tok_ret != 0)
    {
        LOGE("nativeCompleteWithMedia: mtmd_tokenize_from_parts failed ret=%d", tok_ret);
        mtmd_input_chunks_free(chunks);
        return env->NewStringUTF("");
    }
    LOGI("nativeCompleteWithMedia: media=%zu add_bos=%d", bitmaps.size(), add_bos ? 1 : 0);
    NEZUMI_DIAG("DIAG|prompt|media=%zu|add_bos=%d|n_past_before=%d", bitmaps.size(), add_bos ? 1 : 0, nc->n_past);
    nezumi_diag::log_chunks("prompt", chunks);

    // コンテキストメーター正確化用に、実際にトークナイズされた
    // プロンプト + メディアのトークン数を記録する。
    // mtmd_input_chunk_get_n_tokens() はテキストチャンクでも有効 (llama_tokenize 結果)。
    {
        int32_t total_tokens = 0;
        int32_t media_tokens = 0;
        const size_t n_chunks = mtmd_input_chunks_size(chunks);
        for (size_t i = 0; i < n_chunks; ++i)
        {
            const mtmd_input_chunk *chunk = mtmd_input_chunks_get(chunks, i);
            if (!chunk)
                continue;
            const size_t n = mtmd_input_chunk_get_n_tokens(chunk);
            total_tokens += static_cast<int32_t>(n);
            if (mtmd_input_chunk_get_type(chunk) != MTMD_INPUT_CHUNK_TYPE_TEXT)
                media_tokens += static_cast<int32_t>(n);
        }
        nc->last_prompt_tokens = total_tokens;
        nc->last_prompt_media_tokens = media_tokens;
        LOGI("nativeCompleteWithMedia: chunks=%zu total_tokens=%d media_tokens=%d total_pos=%d n_past_before=%d",
             n_chunks, total_tokens, media_tokens, mtmd_helper_get_n_pos(chunks), nc->n_past);
    }

    // コンテキストに収まるか確認（超過時はクリア）
    size_t total_pos = mtmd_helper_get_n_pos(chunks);
    const int media_n_past_before = nc->n_past;
    if (nc->n_past + static_cast<int>(total_pos) > nc->n_ctx)
    {
        LOGW("nativeCompleteWithMedia: prompt+media too large, clearing KV cache");
        llama_memory_clear(llama_get_memory(nc->ctx), true);
        nc->n_past = 0;
        nc->session_tokens.clear();
        nc->session_prefix_valid = false;
        nc->last_cache_path = "media";
        nc->last_kv_reused_tokens = 0;
    }
    else
    {
        // メディア経路は session_prefix を無効化するが、n_past が残っていれば末尾追記扱い
        nc->last_cache_path = "media";
        nc->last_kv_reused_tokens = media_n_past_before;
    }

    // mtmd-cli eval_message と同じ評価。テキストは mtmd_helper_eval_chunk_single、
    // メディアは mtmd_batch でエンコードしてから mtmd_helper_decode_image_chunk。
    // logits は最後のチャンクだけ要求する。
    llama_pos new_n_past = nc->n_past;
    const size_t n_chunks = mtmd_input_chunks_size(chunks);
    int32_t eval_ret = 0;
    for (size_t i = 0; i < n_chunks; ++i)
    {
        const mtmd_input_chunk *chunk = mtmd_input_chunks_get(chunks, i);
        if (!chunk)
            continue;
        const auto chunk_type = mtmd_input_chunk_get_type(chunk);
        const size_t n_tok = mtmd_input_chunk_get_n_tokens(chunk);
        const bool is_media = (chunk_type != MTMD_INPUT_CHUNK_TYPE_TEXT);
        LOGI("eval_chunk[%zu]: type=%s n_tok=%zu n_past_before=%d",
             i, is_media ? "media" : "text", n_tok, static_cast<int>(new_n_past));

        auto t0 = std::chrono::steady_clock::now();
        llama_pos chunk_new_past = new_n_past;
        // llama.rn と同じく、テキストもメディアも mtmd_helper_eval_chunk_single に任せる
        // （画像のエンコード＋M-RoPE 位置計算がヘルパー内部で正しく処理される）
        eval_ret = mtmd_helper_eval_chunk_single(nc->mtmd_ctx, nc->ctx, chunk,
                                                 new_n_past, /* seq_id */ 0, nc->n_batch,
                                                 /* logits_last */ i + 1 == n_chunks,
                                                 &chunk_new_past);
        auto t1 = std::chrono::steady_clock::now();
        LOGI("eval_chunk[%zu]: n_past_after=%d ret=%d", i, static_cast<int>(chunk_new_past), eval_ret);
        // 画像トークンの位置が進んでいるか確認
        llama_memory_t mem = llama_get_memory(nc->ctx);
        const llama_pos pos_max = llama_memory_seq_pos_max(mem, 0);
        NEZUMI_DIAG("DIAG|eval_chunk|i=%zu|type=%s|n_past_before=%d|n_past_after=%d|pos_max=%d|ret=%d",
                    i, is_media ? "media" : "text", static_cast<int>(new_n_past),
                    static_cast<int>(chunk_new_past), (int)pos_max, eval_ret);
        if (eval_ret != 0)
        {
            LOGE("nativeCompleteWithMedia: eval failed at chunk %zu ret=%d", i, eval_ret);
            break;
        }
        new_n_past = chunk_new_past;

        if (is_media && n_tok > 0 && nc->media_progress_callback && nc->on_media_progress_mid)
        {
            auto elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
            float tps = (elapsed_ms > 0) ? (static_cast<float>(n_tok) * 1000.0f / static_cast<float>(elapsed_ms)) : 0.0f;
            jstring j_stage = env->NewStringUTF("トークン読込処理");
            env->CallVoidMethod(nc->media_progress_callback, nc->on_media_progress_mid,
                                j_stage, static_cast<jint>(n_tok), static_cast<jlong>(elapsed_ms), tps);
            env->DeleteLocalRef(j_stage);
            if (env->ExceptionCheck())
            {
                LOGE("media progress callback exception");
                env->ExceptionClear();
            }
        }
    }
    mtmd_input_chunks_free(chunks);
    if (eval_ret != 0)
    {
        LOGE("nativeCompleteWithMedia: media eval failed ret=%d", eval_ret);
        return env->NewStringUTF("");
    }
    nc->n_past = new_n_past;
    nc->post_prefill_n_past = nc->n_past;
    // 生成トークンを session に積まない（prefix 無効のまま）。次の text は append_suffix 可能。
    // 同一画像の再送は上位で避ける。KV 上の vision token は n_past に残し、次ターンは差分追記。
    nc->session_tokens.clear();
    nc->session_prefix_valid = false;
    NEZUMI_DIAG("DIAG|pos|eval_done|n_past=%d", nc->n_past);
    LOGI("nativeCompleteWithMedia: eval done n_past=%d (session prefix invalid, append_suffix ok)", nc->n_past);

    std::string result = generate_loop(env, nc, n_predict, temperature, top_p, top_k,
                                       repeat_penalty, stop_words);
    return utf8_to_jstring(env, result);
}

// ─── チャットテンプレート ─────────────────────────────────────────

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeApplyGgufChatTemplate(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_messages_json,
    jstring j_tools_json,
    jboolean enable_thinking,
    jstring j_reasoning_effort,
    jboolean add_generation_prompt)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->chat_templates)
    {
        LOGE("nativeApplyGgufChatTemplate: no chat templates");
        return env->NewStringUTF("");
    }

    const char *json = env->GetStringUTFChars(j_messages_json, nullptr);
    std::string messages_json(json);
    env->ReleaseStringUTFChars(j_messages_json, json);
    const char *tools = j_tools_json ? env->GetStringUTFChars(j_tools_json, nullptr) : nullptr;
    std::string tools_json = tools ? tools : "";
    if (tools)
        env->ReleaseStringUTFChars(j_tools_json, tools);

    common_chat_templates_inputs inputs;
    inputs.messages = parse_messages_json(messages_json);
    // tools を jinja に渡すと、GGUF 内蔵テンプレートがツール指示文を自前で
    // レンダリングする (Kotlin 側のハードコード指示文は不要になる)。
    // tool_choice / parallel_tool_calls は struct のデフォルト
    // (AUTO / false) のまま使う。
    inputs.tools = parse_tools_json(tools_json);
    inputs.add_generation_prompt = add_generation_prompt;
    inputs.use_jinja = true;
    inputs.enable_thinking = enable_thinking;
    // reasoning_effort (low / medium / high 等) を jinja テンプレート変数として渡す。
    // Kotlin 側でモデルのテンプレート解釈粒度に正規化済みの値だけが届く。
    // 空文字 (未指定) のときはテンプレートのデフォルト分岐に委ねる。
    const char *effort = j_reasoning_effort ? env->GetStringUTFChars(j_reasoning_effort, nullptr) : nullptr;
    std::string reasoning_effort = effort ? effort : "";
    if (effort)
        env->ReleaseStringUTFChars(j_reasoning_effort, effort);
    if (!reasoning_effort.empty())
        inputs.chat_template_kwargs["reasoning_effort"] = nlohmann::json(reasoning_effort).dump();
    inputs.now = std::chrono::system_clock::now();

    try
    {
        common_chat_params params = common_chat_templates_apply(nc->chat_templates, inputs);
        // パース用に params 全体をキャッシュ (旧 rnllama の gguf_chat_params と同等)
        nc->chat_params = params;
        nc->chat_params_valid = true;
        nc->last_applied_prompt = params.prompt.str();
        return utf8_to_jstring(env, nc->last_applied_prompt);
    }
    catch (const std::exception &e)
    {
        LOGE("nativeApplyGgufChatTemplate: %s", e.what());
        return env->NewStringUTF("");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeApplyJinjaChatTemplate(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_messages_json,
    jstring j_chat_template,
    jstring j_tools_json,
    jboolean enable_thinking,
    jstring j_reasoning_effort,
    jboolean add_generation_prompt)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->model)
        return env->NewStringUTF("");

    const char *json = env->GetStringUTFChars(j_messages_json, nullptr);
    std::string messages_json(json);
    env->ReleaseStringUTFChars(j_messages_json, json);
    const char *tmpl = env->GetStringUTFChars(j_chat_template, nullptr);
    std::string chat_template(tmpl);
    env->ReleaseStringUTFChars(j_chat_template, tmpl);
    const char *tools = j_tools_json ? env->GetStringUTFChars(j_tools_json, nullptr) : nullptr;
    std::string tools_json = tools ? tools : "";
    if (tools)
        env->ReleaseStringUTFChars(j_tools_json, tools);

    common_chat_templates_inputs inputs;
    inputs.messages = parse_messages_json(messages_json);
    // GGUF 内蔵テンプレート経路 (nativeApplyGgufChatTemplate) と同様に
    // tools を jinja へ委譲する。空なら従来通りツールなしでレンダリング。
    inputs.tools = parse_tools_json(tools_json);
    inputs.add_generation_prompt = add_generation_prompt;
    inputs.use_jinja = true;
    inputs.enable_thinking = enable_thinking;
    // reasoning_effort (low / medium / high 等) を jinja テンプレート変数として渡す。
    // Kotlin 側でモデルのテンプレート解釈粒度に正規化済みの値だけが届く。
    // 空文字 (未指定) のときはテンプレートのデフォルト分岐に委ねる。
    const char *effort = j_reasoning_effort ? env->GetStringUTFChars(j_reasoning_effort, nullptr) : nullptr;
    std::string reasoning_effort = effort ? effort : "";
    if (effort)
        env->ReleaseStringUTFChars(j_reasoning_effort, effort);
    if (!reasoning_effort.empty())
        inputs.chat_template_kwargs["reasoning_effort"] = nlohmann::json(reasoning_effort).dump();
    inputs.now = std::chrono::system_clock::now();

    try
    {
        common_chat_templates *tmpls = get_or_init_explicit_templates(nc, chat_template);
        if (!tmpls)
        {
            LOGE("nativeApplyJinjaChatTemplate: failed to init template");
            return env->NewStringUTF("");
        }
        common_chat_params params = common_chat_templates_apply(tmpls, inputs);
        // 明示テンプレートでも同様にキャッシュし、対応パーサーで分離できるようにする
        nc->chat_params = params;
        nc->chat_params_valid = true;
        nc->last_applied_prompt = params.prompt.str();
        return utf8_to_jstring(env, nc->last_applied_prompt);
    }
    catch (const std::exception &e)
    {
        LOGE("nativeApplyJinjaChatTemplate: %s", e.what());
        return env->NewStringUTF("");
    }
}


// llama.cpp common_chat_format_single の JNI ラッパ。
// past messages + 1 通の new message から「差分文字列」だけ返す。
// Path A (append) と組み合わせ、hybrid でも multi-turn の full prefill を避ける。
extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeFormatChatSingle(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_past_messages_json,
    jstring j_new_role,
    jstring j_new_content,
    jboolean add_generation_prompt,
    jboolean use_jinja,
    jstring j_chat_template,
    jboolean enable_thinking)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->model)
        return env->NewStringUTF("");

    const char *past_c = env->GetStringUTFChars(j_past_messages_json, nullptr);
    std::string past_json = past_c ? past_c : "[]";
    if (past_c)
        env->ReleaseStringUTFChars(j_past_messages_json, past_c);

    const char *role_c = env->GetStringUTFChars(j_new_role, nullptr);
    std::string new_role = role_c ? role_c : "user";
    if (role_c)
        env->ReleaseStringUTFChars(j_new_role, role_c);

    const char *content_c = env->GetStringUTFChars(j_new_content, nullptr);
    std::string new_content = content_c ? content_c : "";
    if (content_c)
        env->ReleaseStringUTFChars(j_new_content, content_c);

    const char *tmpl_c = j_chat_template ? env->GetStringUTFChars(j_chat_template, nullptr) : nullptr;
    std::string chat_template = tmpl_c ? tmpl_c : "";
    if (tmpl_c)
        env->ReleaseStringUTFChars(j_chat_template, tmpl_c);

    std::vector<common_chat_msg> past = parse_messages_json(past_json);
    common_chat_msg neu;
    neu.role = std::move(new_role);
    neu.content = std::move(new_content);

    try
    {
        // フル経路と同じ apply で差分を取る（enable_thinking 対応のため format_single は使わない）。
        // 明示テンプレはキャッシュ。past 側 apply もキー一致なら再利用して二重コストを削る。
        common_chat_templates *tmpls_raw = get_or_init_explicit_templates(nc, chat_template);
        if (!tmpls_raw)
        {
            LOGE("nativeFormatChatSingle: templates_init failed");
            return env->NewStringUTF("");
        }

        const bool use_jinja_b = use_jinja != JNI_FALSE;
        const bool enable_thinking_b = enable_thinking != JNI_FALSE;
        std::string past_key = past_json;
        past_key.push_back('|');
        past_key.push_back(use_jinja_b ? '1' : '0');
        past_key.push_back('|');
        past_key.push_back(enable_thinking_b ? '1' : '0');
        past_key.push_back('|');
        past_key.append(chat_template);

        // past/all は必ず同一 now で apply する。
        // キャッシュ済み fmt_past を流用すると日時埋め込みテンプレで接頭辞不一致になる
        // (実機 logcat: Qwen3.5-2B past=315 all=371 → 毎回 full prefill)。
        const auto now_tp = std::chrono::system_clock::now();

        common_chat_templates_inputs inputs_past;
        inputs_past.messages = past;
        inputs_past.add_generation_prompt = false;
        inputs_past.use_jinja = use_jinja_b;
        inputs_past.enable_thinking = enable_thinking_b;
        inputs_past.now = now_tp;
        common_chat_params params_past = common_chat_templates_apply(tmpls_raw, inputs_past);
        const std::string fmt_past = params_past.prompt.str();
        nc->cached_fmt_past_key = past_key;
        nc->cached_fmt_past = fmt_past;

        std::vector<common_chat_msg> all = past;
        all.push_back(neu);
        common_chat_templates_inputs inputs_all;
        inputs_all.messages = all;
        inputs_all.add_generation_prompt = add_generation_prompt != JNI_FALSE;
        inputs_all.use_jinja = use_jinja_b;
        inputs_all.enable_thinking = enable_thinking_b;
        inputs_all.now = now_tp;
        common_chat_params params_all = common_chat_templates_apply(tmpls_raw, inputs_all);
        const std::string fmt_all = params_all.prompt.str();

        std::string suffix;
        if (fmt_all.size() >= fmt_past.size() &&
            fmt_all.compare(0, fmt_past.size(), fmt_past) == 0)
        {
            suffix = fmt_all.substr(fmt_past.size());
        }
        else
        {
            // Qwen3.x 等: assistant 終端や thinking で past 末尾だけ食い違うことがある。
            // LCP が past の 90% 以上なら all の残りを suffix にする (hybrid の full より安い)。
            size_t lcp = 0;
            const size_t lim = std::min(fmt_past.size(), fmt_all.size());
            while (lcp < lim && fmt_past[lcp] == fmt_all[lcp])
                ++lcp;
            const size_t min_lcp = fmt_past.empty() ? 0 : (fmt_past.size() * 9 / 10);
            if (lcp >= min_lcp && lcp < fmt_all.size())
            {
                suffix = fmt_all.substr(lcp);
                LOGW("nativeFormatChatSingle: soft LCP suffix lcp=%zu past=%zu all=%zu suffix=%zu",
                     lcp, fmt_past.size(), fmt_all.size(), suffix.size());
            }
            else
            {
                LOGE("nativeFormatChatSingle: prefix mismatch past=%zu all=%zu lcp=%zu (need>=%zu)",
                     fmt_past.size(), fmt_all.size(), lcp, min_lcp);
                return env->NewStringUTF("");
            }
        }

        if (suffix.empty())
        {
            LOGW("nativeFormatChatSingle: empty suffix");
            return env->NewStringUTF("");
        }

        // 次の nativeComplete で確実に append_suffix にする
        nc->expect_append_suffix = true;
        LOGI("nativeFormatChatSingle: thinking=%d suffix_len=%zu past_len=%zu all_len=%zu expect_append=1",
             enable_thinking != JNI_FALSE, suffix.size(), fmt_past.size(), fmt_all.size());
        return utf8_to_jstring(env, suffix);
    }
    catch (const std::exception &e)
    {
        LOGE("nativeFormatChatSingle: %s", e.what());
        return env->NewStringUTF("");
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeHasGgufChatTemplate(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    return (nc && nc->chat_params_valid) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeHasExplicitChatTemplate(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->chat_templates)
        return JNI_FALSE;
    return common_chat_templates_was_explicit(nc->chat_templates) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeParseGgufChatOutput(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_output,
    jboolean is_partial)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);

    const char *output = env->GetStringUTFChars(j_output, nullptr);
    std::string output_str(output);
    env->ReleaseStringUTFChars(j_output, output);

    nlohmann::ordered_json result;
    try
    {
        if (nc && nc->chat_params_valid)
        {
            // テンプレート適用時にキャッシュした params から、テンプレートが選択した
            // フォーマット/パーサーで content / reasoning_content を分離する
            // (旧 rnllama 方式 nativeParseGgufChatOutput と同等)。
            common_chat_parser_params parser_params(nc->chat_params);
            parser_params.parser = nc->chat_params.parser;

            common_chat_msg msg = common_chat_parse(common_chat_input(output_str), is_partial, parser_params);
            result["content"] = msg.content;
            result["reasoning_content"] = msg.reasoning_content;
            // テンプレートから自動選択されたパーサーが検出したツールコールも返す。
            // Kotlin 側の手書き正規表現パーサーが拾えないテンプレート固有形式の救済に使う。
            {
                nlohmann::ordered_json calls = nlohmann::ordered_json::array();
                for (const auto &tc : msg.tool_calls)
                {
                    nlohmann::ordered_json c;
                    c["name"] = tc.name;
                    c["arguments"] = tc.arguments;
                    calls.push_back(c);
                }
                result["tool_calls"] = calls;
            }
        }
        else
        {
            // テンプレート無し: そのまま content として返す
            result["content"] = output_str;
            result["reasoning_content"] = "";
            result["tool_calls"] = nlohmann::ordered_json::array();
        }
    }
    catch (const std::exception &e)
    {
        LOGE("nativeParseGgufChatOutput: %s", e.what());
        result["content"] = output_str;
        result["reasoning_content"] = "";
    }
    std::string out = result.dump();
    return utf8_to_jstring(env, out);
}

// ─── マルチモーダル情報 ───────────────────────────────────────────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeIsVisionSupported(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    return (nc && nc->mtmd_ctx && mtmd_support_vision(nc->mtmd_ctx)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeIsAudioSupported(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    return (nc && nc->mtmd_ctx && mtmd_support_audio(nc->mtmd_ctx)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetAudioSampleRate(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->mtmd_ctx)
        return static_cast<jint>(-1);
    return static_cast<jint>(mtmd_get_audio_sample_rate(nc->mtmd_ctx));
}

// ─── タイミング統計 ───────────────────────────────────────────────

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetLastTimings(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return nullptr;

    const llama_perf_context_data t = llama_perf_context(nc->ctx);
    // 旧方式 nativeGetLastTimings と同じ並び:
    // [promptMs, promptTokens, decodeMs, decodeTokens]
    jfloat timings[4] = {
        static_cast<jfloat>(t.t_p_eval_ms),
        static_cast<jfloat>(t.n_p_eval),
        static_cast<jfloat>(t.t_eval_ms),
        static_cast<jfloat>(t.n_eval),
    };
    jfloatArray result = env->NewFloatArray(4);
    env->SetFloatArrayRegion(result, 0, 4, timings);
    return result;
}

// ─── コンテキストメーター正確化 ──────────────────────────────────

/**
 * 現在の KV キャッシュ使用量 (n_past) を返す。
 * テキスト・画像・音声すべての評価済みトークンを含む実測値。
 */
extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetPastTokenCount(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return -1;
    return static_cast<jint>(nc->n_past);
}

/**
 * 直近リクエストのプロンプトトークン情報を返す。
 * 戻り値: [合計トークン数, うちメディア (画像/音声) のトークン数]。未推論時は null。
 */
extern "C" JNIEXPORT jintArray JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetLastPromptTokenInfo(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return nullptr;
    jint values[2] = {
        static_cast<jint>(nc->last_prompt_tokens),
        static_cast<jint>(nc->last_prompt_media_tokens),
    };
    jintArray result = env->NewIntArray(2);
    env->SetIntArrayRegion(result, 0, 2, values);
    return result;
}

/**
 * 直近 prefill の KV 再利用情報。
 * 戻り値: [再利用トークン数, path を短いコードで表した値は使わず path は別 API]。
 * ここでは [reusedTokens, reusedFlag] を返す。
 *   reusedFlag: 1 = 何らかの再利用あり (full 以外), 0 = フル prefill
 *   reusedTokens: 再利用できたトークン数
 */
extern "C" JNIEXPORT jintArray JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetLastKvCacheInfo(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return nullptr;
    const bool reused = (nc->last_cache_path != "full");
    jint values[2] = {
        static_cast<jint>(nc->last_kv_reused_tokens),
        reused ? 1 : 0,
    };
    jintArray result = env->NewIntArray(2);
    env->SetIntArrayRegion(result, 0, 2, values);
    return result;
}

/** 直近 prefill の cache path 文字列 ("full" / "append" / ...)。未初期化時は null。 */
extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetLastKvCachePath(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx)
        return nullptr;
    return env->NewStringUTF(nc->last_cache_path.c_str());
}

/**
 * テキストを実トークナイザでトークナイズし、トークン数だけを返す。
 * プロンプト評価は行わないため推論よりはるかに軽い。
 * 失敗時 (コンテキスト未初期化 / トークナイズ失敗) は -1。
 */
extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeCountPromptTokens(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx,
    jstring j_text)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->ctx || !j_text)
        return -1;

    const char *text = env->GetStringUTFChars(j_text, nullptr);
    if (!text)
        return -1;
    const size_t text_len = strlen(text);

    const llama_vocab *vocab = llama_model_get_vocab(nc->model);
    // まず必要数を取得 (負の戻り値 = 必要バッファサイズ)
    int n = llama_tokenize(vocab, text, static_cast<int32_t>(text_len),
                           nullptr, 0, /* add_special */ false, /* parse_special */ true);
    if (n < 0)
        n = -n;
    if (n <= 0)
    {
        env->ReleaseStringUTFChars(j_text, text);
        return -1;
    }
    std::vector<llama_token> tokens(n);
    n = llama_tokenize(vocab, text, static_cast<int32_t>(text_len),
                       tokens.data(), n, false, true);
    env->ReleaseStringUTFChars(j_text, text);
    return n > 0 ? static_cast<jint>(n) : -1;
}

// ─── ユーティリティ ──────────────────────────────────────────────

extern "C" JNIEXPORT jint JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaEosToken(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc || !nc->model)
        return static_cast<jint>(-1);
    const llama_vocab *vocab = llama_model_get_vocab(nc->model);
    return static_cast<jint>(llama_vocab_eos(vocab));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_llamaVersion(
    JNIEnv *env,
    jobject /* obj */)
{
    return env->NewStringUTF(llama_print_system_info());
}

/**
 * モデルをロードせずに、要求バックエンド ("OPENCL" / "VULKAN") が実行時に
 * 本当に使える（ggml_backend_registry にデバイスが1つ以上ある）かどうかを判定する。
 *
 * 設定画面はこれまで libOpenCL.so / libvulkan.so の「ファイルの有無」だけで
 * 選択可否 (enabled) を決めていたため、ライブラリはあってもICD/ドライバが
 * 機能しない端末では「選択できるのに実際は動かない」状態になっていた。
 * この関数は llamaInit と同じ ggml_backend_dev_* API で実デバイスを問い合わせる
 * ため、設定画面の選択可否判定にはファイル存在チェックではなくこちらを使うべき。
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeProbeGpuBackendAvailable(
    JNIEnv *env,
    jobject /* obj */,
    jstring j_gpu_backend)
{
    std::call_once(g_backend_init_once, []()
                   {
                       nezumi_prepare_opencl_icd_paths();
                       llama_backend_init(); });

    if (j_gpu_backend == nullptr)
        return JNI_FALSE;

    const char *gpu_backend_chars = env->GetStringUTFChars(j_gpu_backend, nullptr);
    const char *want = nezumi_backend_reg_want(gpu_backend_chars);
    if (want == nullptr)
    {
        env->ReleaseStringUTFChars(j_gpu_backend, gpu_backend_chars);
        return JNI_FALSE;
    }

    bool found = false;
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; ++i)
    {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(dev);
        const char *reg_name = ggml_backend_reg_name(reg);
        if (reg_name && nezumi_iequals(reg_name, want))
        {
            found = true;
            break;
        }
    }

    env->ReleaseStringUTFChars(j_gpu_backend, gpu_backend_chars);
    return found ? JNI_TRUE : JNI_FALSE;
}

// llamaInit 完了後、実際にロードされたバックエンドを問い合わせる。
// UI 側でリクエストと異なる場合にフォールバック通知ダイアログを出すために使う。
extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetActualGpuBackend(
    JNIEnv *env,
    jobject /* obj */,
    jlong ctx_ptr)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(ctx_ptr);
    if (!nc)
        return env->NewStringUTF("CPU");
    return env->NewStringUTF(nc->actual_gpu_backend.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGpuBackendFallbackOccurred(
    JNIEnv *env,
    jobject /* obj */,
    jlong ctx_ptr)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(ctx_ptr);
    if (!nc)
        return JNI_FALSE;
    return nc->gpu_backend_fallback_occurred ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeCompiledGpuBackends(
    JNIEnv *env,
    jobject /* obj */)
{
    std::vector<const char *> names;
#ifdef NEZUMI_LLAMA_OPENCL
    names.push_back("OPENCL");
#endif
#ifdef NEZUMI_LLAMA_VULKAN
    names.push_back("VULKAN");
#endif
    jclass string_class = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(names.size()), string_class, nullptr);
    for (size_t i = 0; i < names.size(); ++i)
    {
        jstring item = env->NewStringUTF(names[i]);
        env->SetObjectArrayElement(result, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
    }
    return result;
}

// ─── TTS (Qwen3-TTS / mtmd gen_audio) ───────────────────────────
//
// 設定 > デバッグ の TTS 動作確認用。チャット用コンテキスト (NezumiLlamaCtx)
// とは独立に、バックボーン GGUF と トークナイザ GGUF (mmproj 相当) を都度
// ロードして音声合成を行い、結果を WAV ファイルへ書き出す。
// 手順は tools/tts/tts.cpp (llama-tts) と同じものを JNI 経由で再現したもの。
//
// 戻り値: JSON 文字列
//   成功: {"ok":true,"path":"...","sample_rate":24000,"audio_sec":1.23,"frames":N}
//   失敗: {"ok":false,"error":"..."}
extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeTtsSynthesize(
    JNIEnv *env, jobject /* thiz */,
    jstring jModelPath, jstring jTokenizerPath, jstring jText,
    jstring jSpeakerPath, jstring jOutPath,
    jint nThreads, jint nPredict, jint seed)
{
    auto fail = [&](const char *msg) -> jstring
    {
        // JSON 直組みのため引用符・バックスラッシュだけ潰す
        std::string esc;
        for (const char *p = msg ? msg : "unknown"; *p; ++p)
        {
            esc += (*p == '"' || *p == '\\') ? '\'' : *p;
        }
        std::string json = "{\"ok\":false,\"error\":\"" + esc + "\"}";
        return env->NewStringUTF(json.c_str());
    };

    if (!jModelPath || !jTokenizerPath || !jText || !jOutPath)
    {
        return fail("null argument");
    }

    // Java 文字列の RAII ラッパー（早期 return でも確実に Release する）
    struct JStr
    {
        JNIEnv *env;
        jstring js;
        const char *p = nullptr;
        JStr(JNIEnv *e, jstring s) : env(e), js(s)
        {
            if (js)
                p = env->GetStringUTFChars(js, nullptr);
        }
        ~JStr()
        {
            if (js && p)
                env->ReleaseStringUTFChars(js, p);
        }
        const char *get() const { return p ? p : ""; }
    };
    JStr modelPath(env, jModelPath), tokenizerPath(env, jTokenizerPath);
    JStr text(env, jText), outPath(env, jOutPath), speakerPath(env, jSpeakerPath);

    // ネイティブリソースの RAII ラッパー（解放順序: gen → bitmap → sampler → mtmd → ctx → model）
    struct TtsRes
    {
        llama_model *model = nullptr;
        llama_context *lctx = nullptr;
        mtmd_context *mctx = nullptr;
        mtmd_helper_gen_audio *gen = nullptr;
        mtmd_bitmap *speaker = nullptr;
        common_sampler *smpl = nullptr;
        ~TtsRes()
        {
            if (gen)
                mtmd_helper_gen_audio_free(gen);
            if (speaker)
                mtmd_bitmap_free(speaker);
            if (smpl)
                common_sampler_free(smpl);
            if (mctx)
                mtmd_free(mctx);
            if (lctx)
                llama_free(lctx);
            if (model)
                llama_model_free(model);
        }
    } res;

    static std::once_flag tts_backend_once;
    std::call_once(tts_backend_once, []()
                   { llama_backend_init(); });
    // バックボーン読み込み時の llama.cpp 内部エラーも logcat に転送する。
    // これを設定しないと JNI 側では「failed to load backbone」しか分からず、
    // 未対応アーキテクチャ・テンソル不一致・メモリ不足を切り分けられない。
    llama_log_set(nezumi_ggml_log_callback, nullptr);

    // バックボーン (talker) ロード
    llama_model_params mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    // ダウンロードする自前変換 GGUF (Mouserat/qwen3-tts-0.6b-base-gguf) は
    // general.architecture=qwen3tts / general.file_type=u32 が最初から正しく
    // 書き込まれているため、以前 Serveurperso 配布版向けに入れていた KV
    // オーバーライドは撤去した。将来別量子化 (例: Q4) に切り替えた際に
    // file_type=7 固定のまま残ると逆にロードを壊すため。
    res.model = llama_model_load_from_file(modelPath.get(), mparams);
    if (!res.model)
    {
        LOGE("nativeTtsSynthesize: failed to load backbone: %s", modelPath.get());
        return fail("failed to load backbone model");
    }

    // コンテキスト。hidden state を音声生成ヘルパーへ渡すため embeddings=true が必須。
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = 4096;
    cparams.n_batch = 1024;
    cparams.n_ubatch = 512;
    cparams.n_threads = nThreads > 0 ? nThreads : 4;
    cparams.embeddings = true;
    res.lctx = llama_init_from_model(res.model, cparams);
    if (!res.lctx)
    {
        return fail("failed to create llama context");
    }

    // トークナイザ (mmproj 相当)。デバッグ用途のため GPU オフロードは使わず CPU 固定。
    mtmd_context_params mtmd_params = mtmd_context_params_default();
    mtmd_params.use_gpu = false;
    res.mctx = mtmd_init_from_file(tokenizerPath.get(), res.model, mtmd_params);
    if (!res.mctx)
    {
        LOGE("nativeTtsSynthesize: failed to load tokenizer: %s", tokenizerPath.get());
        return fail("failed to load tokenizer (mmproj)");
    }
    if (mtmd_gen_audio_get_info(res.mctx).type == MTMD_GEN_AUDIO_TYPE_NONE)
    {
        return fail("tokenizer gguf does not support audio generation");
    }

    // 声色クローン用の参照音声 (wav/mp3/flac。miniaudio が自動判定)
    if (speakerPath.get()[0] != '\0')
    {
        mtmd_helper_bitmap_wrapper wrapper = mtmd_helper_bitmap_init_from_file(
            res.mctx, speakerPath.get(), false, mtmd_helper_init_opt_default());
        if (!wrapper.bitmap)
        {
            LOGE("nativeTtsSynthesize: failed to load speaker file: %s", speakerPath.get());
            return fail("failed to load speaker reference audio");
        }
        res.speaker = wrapper.bitmap;
    }

    res.gen = mtmd_helper_gen_audio_init(res.lctx, res.mctx);
    if (!res.gen)
    {
        return fail("failed to init audio generation helper");
    }

    mtmd_helper_gen_audio_inp inp{};
    inp.seq_id = 0;
    inp.prompt = text.get();
    inp.prompt_len = strlen(text.get());
    inp.speaker_ref = res.speaker;
    inp.lang = nullptr; // 言語は自動判定
    inp.top_k = 40;
    inp.top_p = 0.9f;
    inp.seed = seed < 0 ? 0xFFFFFFFFu : (uint32_t)seed;
    inp.out_type = MTMD_HELPER_GEN_AUDIO_OUTTYPE_WAV;

    // stage 1: プロンプトをバックボーンで処理しセマンティック表現を作る
    if (mtmd_helper_gen_audio_set_input(res.gen, &inp) != 0)
    {
        return fail("set_input failed");
    }
    for (;;)
    {
        int32_t ret = mtmd_helper_gen_audio_step_prompt(res.gen, cparams.n_batch);
        if (ret < 0)
        {
            return fail("prompt processing failed");
        }
        if (ret == 0)
        {
            break;
        }
    }

    // tools/tts/tts.cpp: llama_init->sampler(0) = common_sampler
    common_params_sampling tts_sparams;
    tts_sparams.top_k = 40;
    tts_sparams.top_p = 0.9f;
    tts_sparams.temp = 0.8f;
    tts_sparams.seed = seed < 0 ? LLAMA_DEFAULT_SEED : static_cast<uint32_t>(seed);
    try
    {
        res.smpl = common_sampler_init(res.model, tts_sparams);
    }
    catch (const std::exception &e)
    {
        LOGE("nativeTtsSynthesize: common_sampler_init failed: %s", e.what());
        return fail("failed to init sampler");
    }
    if (!res.smpl)
        return fail("failed to init sampler");

    auto sampleSemantic = [&]() -> llama_token
    {
        llama_token t = common_sampler_sample(res.smpl, res.lctx, -1);
        common_sampler_accept(res.smpl, t, true);
        return t;
    };

    // stage 2+3: セマンティック → 音響詳細 → 波形 (フレーム単位の自己回帰ループ)
    const int maxNew = nPredict > 0 ? nPredict : 512;
    int nFrames = 0;
    bool stop = false;
    llama_token sampled = sampleSemantic();
    const float *hState = llama_get_embeddings_ith(res.lctx, -1);
    while (!stop && nFrames < maxNew)
    {
        const float *hNext = nullptr;
        if (mtmd_helper_gen_audio_step_gen(res.gen, sampled, hState, &hNext, &stop) != 0)
        {
            return fail("audio frame generation failed");
        }
        if (!hNext)
        {
            break; // フレームを生成せず停止
        }
        nFrames++;
        hState = hNext;
        sampled = sampleSemantic();
    }
    if (nFrames == 0)
    {
        return fail("no audio frames generated");
    }

    int32_t sampleRate = 0;
    const char *data = nullptr;
    size_t dataLen = 0;
    int64_t nSamples = 0;
    if (mtmd_helper_gen_audio_get_output(res.gen, &sampleRate, &data, &dataLen, &nSamples) != 0)
    {
        return fail("get_output failed");
    }
    if (!data || dataLen == 0)
    {
        return fail("empty audio output");
    }

    FILE *f = fopen(outPath.get(), "wb");
    if (!f)
    {
        LOGE("nativeTtsSynthesize: failed to open output: %s", outPath.get());
        return fail("failed to open output wav");
    }
    fwrite(data, 1, dataLen, f);
    fclose(f);
    LOGI("nativeTtsSynthesize: wrote %s (%zu bytes, %d Hz, %d frames)",
         outPath.get(), dataLen, sampleRate, nFrames);

    double audioSec = sampleRate > 0 ? (double)nSamples / (double)sampleRate : 0.0;
    std::string json = "{\"ok\":true,\"path\":\"";
    json += outPath.get();
    json += "\",\"sample_rate\":" + std::to_string(sampleRate);
    json += ",\"audio_sec\":" + std::to_string(audioSec);
    json += ",\"frames\":" + std::to_string(nFrames);
    json += "}";
    return env->NewStringUTF(json.c_str());
}

// ─── デバッグ: 生プロンプト全文 ──────────────────────────────────

extern "C" JNIEXPORT jstring JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeGetLastAppliedPrompt(
    JNIEnv *env,
    jobject /* obj */,
    jlong j_ctx)
{
    auto *nc = reinterpret_cast<NezumiLlamaCtx *>(j_ctx);
    if (!nc)
        return env->NewStringUTF("");
    // 直近のテンプレート適用で実際にレンダリングされた全文 (ツール定義含む) を返す。
    return utf8_to_jstring(env, nc->last_applied_prompt);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeClearLastAppliedPrompt(
    JNIEnv * /* env */,
    jobject /* obj */,
    jlong j_ctx)
{
    nezumi_reset_raw_prompt_storage(reinterpret_cast<NezumiLlamaCtx *>(j_ctx));
}

// 診断ログの有効/無効。llamaInit より前に呼ぶ。
extern "C" JNIEXPORT void JNICALL
Java_com_nezumi_1ai_data_inference_LlamaBridge_nativeSetDiagEnabled(
    JNIEnv * /* env */,
    jobject /* obj */,
    jboolean enabled)
{
    nezumi_diag::flag().store(enabled == JNI_TRUE, std::memory_order_relaxed);
}
