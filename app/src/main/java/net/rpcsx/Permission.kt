package net.rpcsx

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

enum class Permission(val id: Int, val key: String) {
    @SuppressLint("InlinedApi")
    PostNotifications(100, Manifest.permission.POST_NOTIFICATIONS);

    fun checkPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, key) == PackageManager.PERMISSION_GRANTED

    fun requestPermission(activity: Activity) {
        if (!checkPermission(activity)) {
            ActivityCompat.requestPermissions(activity, arrayOf(key), id)
        }
    }
}

object StoragePermission {
    fun isGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
    }

    fun requestPermission(activity: Activity) {
        if (isGranted()) {
            return
        }

        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${activity.packageName}")
        )

        try {
            activity.startActivity(intent)
        } catch (_: Exception) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }
}
