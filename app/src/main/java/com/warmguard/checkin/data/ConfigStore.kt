package com.warmguard.checkin.data

import android.content.Context

class ConfigStore(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("guard_config", Context.MODE_PRIVATE)

    private fun pruneNotices(packages: Set<String>) {
        val allowed = packages - app.packageName
        NoticeDebugStore.retainOnly(app, allowed)
        RecordStore(app).removeUnwatchedText(allowed)
    }

    fun load(): Config {
        val d = Config()
        val pkgs = prefs.getString(K_PKGS, null)
        val kws = prefs.getString(K_KWS, null)
        val packages = pkgs?.split(SEP)?.filter { it.isNotBlank() }?.toSet() ?: d.watchPackages
        // 首次读取旧配置即清理，后台服务先于设置页启动时同样生效。
        if (!prefs.getBoolean(K_SCOPED_NOTICES, false)) {
            pruneNotices(packages)
            prefs.edit().putBoolean(K_SCOPED_NOTICES, true).apply()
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
            soundMode = prefs.getString(K_SOUND, d.soundMode)?.takeUnless { it == "SILENT" } ?: d.soundMode,
            volumePercent = prefs.getInt(K_VOLUME, d.volumePercent),
            cancelOriginal = prefs.getBoolean(K_CANCEL_ORIG, d.cancelOriginal),
            confirmNotification = prefs.getBoolean(K_CONFIRM, d.confirmNotification),
            autoStart = prefs.getBoolean(K_AUTOSTART, d.autoStart),
            watchEnabled = prefs.getBoolean(K_ENABLED, d.watchEnabled),
        )
    }

    fun save(c: Config) {
        if (load().watchPackages != c.watchPackages) pruneNotices(c.watchPackages)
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
            .putInt(K_VOLUME, c.volumePercent)
            .putBoolean(K_CANCEL_ORIG, c.cancelOriginal)
            .putBoolean(K_CONFIRM, c.confirmNotification)
            .putBoolean(K_AUTOSTART, c.autoStart)
            .putBoolean(K_ENABLED, c.watchEnabled)
            .apply()
    }

    companion object {
        private const val SEP = "\u0001"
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
        private const val K_VOLUME = "volumePercent"
        private const val K_CANCEL_ORIG = "cancelOriginal"
        private const val K_CONFIRM = "confirmNotification"
        private const val K_AUTOSTART = "autoStart"
        private const val K_ENABLED = "watchEnabled"
        private const val K_SCOPED_NOTICES = "scopedNotices_v1"

        fun get(context: Context) = ConfigStore(context)
    }
}
