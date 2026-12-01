package com.freetime.app.utils

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

object OemCompatibilityHelper {
    private const val TAG = "OemCompatibility"

    fun ensureCompatibility(context: Context) {
        val manufacturer = android.os.Build.MANUFACTURER.lowercase()
        Log.d(TAG, "Device manufacturer: $manufacturer")

        // Request battery optimization exemption (already done elsewhere, but repeat for safety).
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                !pm.isIgnoringBatteryOptimizations(context.packageName)
            ) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = android.net.Uri.parse("package:${context.packageName}")
                }
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Battery optimization request failed: ${e.message}")
        }

        // Open manufacturer-specific auto-start / background settings when possible.
        val intents = when {
            manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco") -> listOf(
                Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                Intent().setClassName("com.miui.securitycenter", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
            )
            manufacturer.contains("huawei") || manufacturer.contains("honor") -> listOf(
                Intent().setClassName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                Intent().setClassName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
            )
            manufacturer.contains("oppo") || manufacturer.contains("realme") -> listOf(
                Intent().setClassName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                Intent().setClassName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                Intent().setClassName("com.realme.securitycenter", "com.realme.securitycenter.permission.startup.StartupAppListActivity")
            )
            manufacturer.contains("vivo") -> listOf(
                Intent().setClassName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            )
            manufacturer.contains("oneplus") -> listOf(
                Intent().setClassName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
            )
            else -> emptyList()
        }

        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Log.d(TAG, "Opened OEM settings: ${intent.component}")
                return
            } catch (e: Exception) {
                Log.d(TAG, "OEM settings not available: ${intent.component}")
            }
        }
    }
}
EOF
echo created