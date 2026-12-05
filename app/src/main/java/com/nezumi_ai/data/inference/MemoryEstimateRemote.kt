package com.nezumi_ai.data.inference

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.nezumi_ai.data.inference.remote.GgufInferenceService
import com.nezumi_ai.data.inference.remote.IRemoteInferenceEngine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * メインプロセスから GGUF メモリ見積もりを :gguf に依頼する。
 * llama_bridge を本体にロードしないための橋。
 */
object MemoryEstimateRemote {
    private const val TAG = "MemoryEstimateRemote"
    private const val BIND_TIMEOUT_MS = 8_000L

    @Volatile
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    fun estimateJson(
        modelPath: String,
        nCtx: Int,
        nGpuLayers: Int,
        nBatch: Int,
        kvCacheType: String
    ): String? {
        val ctx = appContext
        if (ctx == null) {
            Log.w(TAG, "app Context not installed; cannot bind :gguf")
            return null
        }
        val result = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val engineRef = AtomicReference<IRemoteInferenceEngine?>(null)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val eng = IRemoteInferenceEngine.Stub.asInterface(service)
                engineRef.set(eng)
                try {
                    Log.i(TAG, "ANALYZE|iso|event=estimate_remote|model=$modelPath|nCtx=$nCtx|layers=$nGpuLayers")
                    result.set(
                        eng.estimateMemoryUsage(modelPath, nCtx, nGpuLayers, nBatch, kvCacheType)
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "estimateMemoryUsage failed", t)
                } finally {
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }
        val intent = Intent(ctx, GgufInferenceService::class.java)
        val bound = try {
            ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (t: Throwable) {
            Log.e(TAG, "bindService failed", t)
            return null
        }
        if (!bound) {
            Log.e(TAG, "bindService returned false")
            return null
        }
        try {
            latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return result.get()
        } finally {
            runCatching { ctx.unbindService(conn) }
        }
    }
}
