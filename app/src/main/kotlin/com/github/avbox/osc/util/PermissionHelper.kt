package com.github.avbox.osc.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock

import androidx.core.content.ContextCompat

import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission

object PermissionHelper {

    @Volatile
    private var notificationAsked: Boolean = false

    private const val HOST_ASK_WINDOW_MS = 5_000L

    @Volatile
    private var hostAskAt = 0L

    @JvmStatic
    fun hostAskedStorageRecently(): Boolean =
        hostAskAt != 0L && SystemClock.elapsedRealtime() - hostAskAt <= HOST_ASK_WINDOW_MS

    @JvmStatic
    fun isStorageGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return XXPermissions.isGrantedPermission(context, PermissionLists.getManageExternalStoragePermission())
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    @JvmStatic
    fun requestStorage(activity: Activity, callback: OnPermissionCallback) {
        hostAskAt = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            XXPermissions.with(activity)
                .permission(PermissionLists.getManageExternalStoragePermission())
                .request(callback)
            return
        }
        // XXPermissions 在 targetSdk >= 33 时拒绝申请旧存储权限（库的合规检查，与设备版本无关）。
        // API < 30 的设备只能走旧权限，这里用 unchecked() 跳过库的 policy 检查，走系统原生请求。
        XXPermissions.with(activity)
            .permissions(arrayOf<IPermission>(
                PermissionLists.getReadExternalStoragePermission(),
                PermissionLists.getWriteExternalStoragePermission()
            ))
            .unchecked()
            .request(callback)
    }

    @JvmStatic
    fun requestNotificationIfNeeded(activity: Activity?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (activity == null) return
        if (notificationAsked) return
        if (XXPermissions.isGrantedPermission(activity, PermissionLists.getPostNotificationsPermission())) return
        notificationAsked = true
        XXPermissions.with(activity)
            .permission(PermissionLists.getPostNotificationsPermission())
            .request { permissions, allGranted ->
            }
    }

    private const val SDK_ANDROID_17 = 37

    @Volatile
    private var localNetworkAutoAsked: Boolean = false

    @JvmStatic
    fun isLocalNetworkGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < SDK_ANDROID_17) return true
        return XXPermissions.isGrantedPermission(context, PermissionLists.getAccessLocalNetworkPermission())
    }

    @JvmStatic
    fun requestLocalNetwork(activity: Activity?, callback: OnPermissionCallback) {
        if (activity == null) return
        if (isLocalNetworkGranted(activity)) return
        XXPermissions.with(activity)
            .permission(PermissionLists.getAccessLocalNetworkPermission())
            .request(callback)
    }

    @JvmStatic
    fun requestLocalNetworkAuto(activity: Activity?, callback: OnPermissionCallback) {
        if (activity == null) return
        if (isLocalNetworkGranted(activity)) return
        if (localNetworkAutoAsked) return
        localNetworkAutoAsked = true
        requestLocalNetwork(activity, callback)
    }
}
