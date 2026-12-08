package com.nezumi_ai.data.inference.localapi

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.nezumi_ai.utils.PreferencesHelper

/**
 * ローカル OpenAI / llama.cpp 互換 API サーバーの起動・停止を一元化する。
 * 設定トグル・アプリ起動時の自動開始・サービス再起動から呼ぶ。
 */
object LocalApiServerController {
    private const val TAG = "LocalApiServerCtrl"

    fun startIfEnabled(context: Context) {
        if (!PreferencesHelper.isLocalApiServerEnabled(context)) {
            Log.d(TAG, "Local API server disabled; skip start")
            return
        }
        start(context)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, LocalApiServerService::class.java).apply {
            action = LocalApiServerService.ACTION_START
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
            Log.i(TAG, "Requested LocalApiServerService start")
        }.onFailure { t ->
            Log.e(TAG, "Failed to start LocalApiServerService", t)
        }
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, LocalApiServerService::class.java).apply {
            action = LocalApiServerService.ACTION_STOP
        }
        runCatching {
            app.startService(intent)
            Log.i(TAG, "Requested LocalApiServerService stop")
        }.onFailure { t ->
            // サービス未起動時は stopService にフォールバック
            runCatching { app.stopService(Intent(app, LocalApiServerService::class.java)) }
            Log.w(TAG, "stop via action failed; tried stopService", t)
        }
    }

    /** 設定変更後に有効なら再起動、無効なら停止。 */
    fun applySettings(context: Context) {
        if (PreferencesHelper.isLocalApiServerEnabled(context)) {
            start(context)
        } else {
            stop(context)
        }
    }
}
