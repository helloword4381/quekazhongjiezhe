package com.warmguard.checkin.data

import android.content.Context

class ConfigStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("guard_config", Context.MODE_PRIVATE)

    fun load(): Config {
        val d = Config()
        val pkgs = prefs.getString(K_PKGS, null)
        val kws = prefs.getString(K_KWS, null)
        var packages = pkgs?.split(SEP)?.filter { it.isNotBlank() }?.toSet() ?: d.watchPackages
        // 旧版本升级：把微信（com.tencent.mm）加入已有监控包名列表（用户主动留空=不限的保持不变）
        if (pkgs != null && !prefs.getBoolean(K_WECHAT_MIGRATED, false)) {
            if (packages.isNotEmpty() && WECHAT_PKG !in packages) {
                packages = packages + WECHAT_PKG
                prefs.edit()
                    .putString(K_PKGS, packages.joinToString(SEP))
                    .putBoolean(K_WECHAT_MIGRATED, true)
                    .apply()
            } else {
                prefs.edit().putBoolean(K_WECHAT_MIGRATED, true).apply()
            }
        }
        return Config(
            watchPackages = packages,
            keywords = kws?.split(SEP)?.filter { it.isNotBlank() }?.toSet() ?: d.keywords,
            morningStart = prefs.getInt(K_M_START, d.morningStart),
            morningEnd = prefs.getInt(K_M_END, d.morningEnd),
            morningPanic = prefs.getInt(K_M_PANIC, d.morningPanic),
            morningPanicUntil = prefs.getInt(K_M_PANIC_UNTIL, d.morningPanicUntil),
            eveningStart = prefs.getInt(K_E_START, d.eveningStart),
            eveningEnd = prefs.getInt(K_E_END, d.eveningEnd),
            eveningPanic = prefs.getInt(K_E_PANIC, d.eveningPanic),
            eveningPanicUntil = prefs.getInt(K_E_PANIC_UNTIL, d.eveningPanicUntil),
            checkIntervalSec = prefs.getInt(K_INTERVAL, d.checkIntervalSec),
            ringDurationSec = prefs.getInt(K_RING_DUR, d.ringDurationSec),
            ringRestSec = prefs.getInt(K_RING_REST, d.ringRestSec),
            soundMode = prefs.getString(K_SOUND, d.soundMode) ?: d.soundMode,
            vibrate = prefs.getBoolean(K_VIBRATE, d.vibrate),
            volumePercent = prefs.getInt(K_VOLUME, d.volumePercent),
            cancelOriginal = prefs.getBoolean(K_CANCEL_ORIG, d.cancelOriginal),
            confirmNotification = prefs.getBoolean(K_CONFIRM, d.confirmNotification),
            autoStart = prefs.getBoolean(K_AUTOSTART, d.autoStart),
            watchEnabled = prefs.getBoolean(K_ENABLED, d.watchEnabled),
        )
    }

    fun save(c: Config) {
        prefs.edit()
            .putString(K_PKGS, c.watchPackages.joinToString(SEP))
            .putString(K_KWS, c.keywords.joinToString(SEP))
            .putInt(K_M_START, c.morningStart)
            .putInt(K_M_END, c.morningEnd)
            .putInt(K_M_PANIC, c.morningPanic)
            .putInt(K_M_PANIC_UNTIL, c.morningPanicUntil)
            .putInt(K_E_START, c.eveningStart)
            .putInt(K_E_END, c.eveningEnd)
            .putInt(K_E_PANIC, c.eveningPanic)
            .putInt(K_E_PANIC_UNTIL, c.eveningPanicUntil)
            .putInt(K_INTERVAL, c.checkIntervalSec)
            .putInt(K_RING_DUR, c.ringDurationSec)
            .putInt(K_RING_REST, c.ringRestSec)
            .putString(K_SOUND, c.soundMode)
            .putBoolean(K_VIBRATE, c.vibrate)
            .putInt(K_VOLUME, c.volumePercent)
            .putBoolean(K_CANCEL_ORIG, c.cancelOriginal)
            .putBoolean(K_CONFIRM, c.confirmNotification)
            .putBoolean(K_AUTOSTART, c.autoStart)
            .putBoolean(K_ENABLED, c.watchEnabled)
            .putBoolean(K_WECHAT_MIGRATED, true)
            .apply()
    }

    companion object {
        private const val SEP = "\u0001"
        private const val WECHAT_PKG = "com.tencent.mm"
        private const val K_PKGS = "watchPackages"
        private const val K_KWS = "keywords"
        private const val K_M_START = "morningStart"
        private const val K_M_END = "morningEnd"
        private const val K_M_PANIC = "morningPanic"
        private const val K_M_PANIC_UNTIL = "morningPanicUntil"
        private const val K_E_START = "eveningStart"
        private const val K_E_END = "eveningEnd"
        private const val K_E_PANIC = "eveningPanic"
        private const val K_E_PANIC_UNTIL = "eveningPanicUntil"
        private const val K_INTERVAL = "checkIntervalSec"
        private const val K_RING_DUR = "ringDurationSec"
        private const val K_RING_REST = "ringRestSec"
        private const val K_SOUND = "soundMode"
        private const val K_VIBRATE = "vibrate"
        private const val K_VOLUME = "volumePercent"
        private const val K_CANCEL_ORIG = "cancelOriginal"
        private const val K_CONFIRM = "confirmNotification"
        private const val K_AUTOSTART = "autoStart"
        private const val K_ENABLED = "watchEnabled"
        private const val K_WECHAT_MIGRATED = "wechatPkgMigrated_v1"

        fun get(context: Context) = ConfigStore(context)
    }
}
