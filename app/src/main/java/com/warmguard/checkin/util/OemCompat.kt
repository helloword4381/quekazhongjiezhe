package com.warmguard.checkin.util

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.warmguard.checkin.service.CheckInNotificationListener

/** 国产 ROM 权限跳转兼容层 */
object OemCompat {

    fun manufacturer(): String = Build.MANUFACTURER.lowercase()

    /** 通知使用权是否已开启 */
    fun hasNotificationAccess(ctx: Context): Boolean {
        val listener = ComponentName(ctx, CheckInNotificationListener::class.java)
        if (Build.VERSION.SDK_INT >= 27) {
            return ctx.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(listener)
        }
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
        return flat.orEmpty().split(':').any { ComponentName.unflattenFromString(it) == listener }
    }

    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        return try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(ctx.packageName)
        } catch (e: Exception) {
            false
        }
    }

    /** 是否允许精确闹钟（Android 12+；声明 USE_EXACT_ALARM 后 13+ 默认允许） */
    fun canScheduleExactAlarms(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            am.canScheduleExactAlarms()
        } catch (e: Exception) {
            false
        }
    }

    fun openExactAlarmSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val direct = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${ctx.packageName}")
            )
            if (safeStart(ctx, direct)) return
        }
        openAppDetails(ctx)
    }

    fun canShowFullScreen(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun openFullScreenSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 34 && safeStart(ctx, Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}")
            ))) return
        openAppDetails(ctx)
    }

    fun canShowOverlay(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun openReminderChannel(ctx: Context) {
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, Notifier.CH_PANIC)
        if (!safeStart(ctx, intent)) openAppDetails(ctx)
    }

    fun openOverlaySettings(ctx: Context) {
        if (safeStart(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))) return
        if (!safeStart(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))) openAppDetails(ctx)
    }

    fun openNotificationAccess(ctx: Context) {
        safeStart(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    fun openSoundSettings(ctx: Context) {
        if (!safeStart(ctx, Intent(Settings.ACTION_SOUND_SETTINGS))) {
            safeStart(ctx, Intent(Settings.ACTION_SETTINGS))
        }
    }

    fun openBatteryOptimization(ctx: Context) {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${ctx.packageName}")
        )
        if (!safeStart(ctx, direct)) {
            safeStart(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    fun openAppDetails(ctx: Context) {
        safeStart(
            ctx,
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${ctx.packageName}")
            )
        )
    }

    /** 打开厂商“自启动/后台运行”管理页，失败时退回到应用详情页 */
    fun openAutoStart(ctx: Context): Boolean {
        val candidates = listOf(
            // 小米 / Redmi
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            // 华为 / 荣耀
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            // OPPO / 一加 / Realme
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            // vivo / iQOO
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            // 三星
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
        )
        for (c in candidates) {
            if (safeStart(ctx, Intent().setComponent(c))) return true
        }
        openAppDetails(ctx)
        return false
    }

    private fun safeStart(ctx: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 厂商名称，用于界面提示 */
    fun romLabel(): String = when {
        manufacturer().contains("xiaomi") || manufacturer().contains("redmi") -> "小米 / Redmi"
        manufacturer().contains("huawei") || manufacturer().contains("honor") -> "华为 / 荣耀"
        manufacturer().contains("oppo") || manufacturer().contains("realme") || manufacturer().contains("oneplus") -> "OPPO / 一加"
        manufacturer().contains("vivo") || manufacturer().contains("iqoo") -> "vivo"
        manufacturer().contains("samsung") -> "三星"
        else -> Build.MANUFACTURER
    }
}
