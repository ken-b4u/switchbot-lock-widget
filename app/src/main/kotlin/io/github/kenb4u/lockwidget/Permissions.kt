package io.github.kenb4u.lockwidget

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

object Permissions {
    val REQUIRED = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)

    fun granted(context: Context): Boolean = REQUIRED.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
}
