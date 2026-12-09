package com.nezumi_ai.data.inference.localapi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nezumi_ai.MainActivity
import com.nezumi_ai.R
import com.nezumi_ai.utils.PreferencesHelper

/**
 * ローカル OpenAI / llama.cpp 互換 HTTP API を前面通知付きで動かすサービス。
 * specialUse 型のフォアグラウンドサービスとして登録する（dataSync は Android 15+ で
 * 約 6 時間のタイムアウトがあり、常駐サーバーには不向き）。
 */
class LocalApiServerService : Service() {

    private var httpServer: LocalApiHttpServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServerInternal()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                // ACTION_START または再配信
                if (!PreferencesHelper.isLocalApiServerEnabled(this)) {
                    stopServerInternal()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                ensureNotificationChannel()
                val port = PreferencesHelper.getLocalApiServerPort(this)
                val bind = PreferencesHelper.getLocalApiServerBind(this)
                startForeground(NOTIFICATION_ID, buildNotification(port, bind))
                startOrRestartServer()
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout (type=$fgsType); stopping")
        stopServerInternal()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int) = onTimeout(startId, 0)

    override fun onDestroy() {
        stopServerInternal()
        super.onDestroy()
    }

    private fun startOrRestartServer() {
        val port = PreferencesHelper.getLocalApiServerPort(this)
        val bind = PreferencesHelper.getLocalApiServerBind(this)
        val apiKey = PreferencesHelper.getLocalApiServerApiKey(this)
        val existing = httpServer
        if (existing != null &&
            existing.port == port &&
            existing.bindAddress == bind &&
            existing.apiKey == apiKey &&
            existing.isRunning
        ) {
            Log.d(TAG, "Server already running on $bind:$port")
            return
        }
        stopServerInternal()
        val server = LocalApiHttpServer(
            context = applicationContext,
            bindAddress = bind,
            requestedPort = port,
            apiKey = apiKey
        )
        runCatching {
            server.start()
            httpServer = server
            // 実際にバインドできたポートで通知を更新
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, buildNotification(server.port, server.bindAddress))
            Log.i(TAG, "Local API server listening on ${server.bindAddress}:${server.port}")
        }.onFailure { t ->
            Log.e(TAG, "Failed to start LocalApiHttpServer", t)
            httpServer = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopServerInternal() {
        runCatching { httpServer?.stop() }
        httpServer = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.local_api_server_notification_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.local_api_server_notification_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(port: Int, bind: String): Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = getString(R.string.local_api_server_notification_title)
        val text = getString(R.string.local_api_server_notification_text, bind, port)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_chat_24)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val TAG = "LocalApiServerService"
        const val ACTION_START = "com.nezumi_ai.localapi.START"
        const val ACTION_STOP = "com.nezumi_ai.localapi.STOP"
        private const val CHANNEL_ID = "local_api_server"
        private const val NOTIFICATION_ID = 71042

        fun isLikelyRunning(context: Context): Boolean {
            // 簡易: 設定が有効なら「動かしている想定」。厳密なプロセス検査はしない。
            return PreferencesHelper.isLocalApiServerEnabled(context)
        }
    }
}
