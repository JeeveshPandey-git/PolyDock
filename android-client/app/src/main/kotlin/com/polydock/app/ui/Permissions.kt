package com.polydock.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

object Permissions {
    /** Runtime permission for LAN traffic on Android 17 (API 37) and later. */
    const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    fun localNetworkGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 37 || granted(context, LOCAL_NETWORK)

    fun cameraGranted(context: Context): Boolean = granted(context, Manifest.permission.CAMERA)

    /** True when the connection notification would be hidden. */
    fun shouldAskForNotifications(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(context, Manifest.permission.POST_NOTIFICATIONS)

    fun appSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
