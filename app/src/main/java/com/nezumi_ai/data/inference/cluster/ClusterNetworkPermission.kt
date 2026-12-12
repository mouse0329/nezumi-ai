package com.nezumi_ai.data.inference.cluster

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal object ClusterNetworkPermission {
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val ANDROID_17_API = 37

    fun isGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17_API ||
            context.checkSelfPermission(ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}
