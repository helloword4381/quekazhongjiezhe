package com.warmguard.checkin.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.SoundMode
import com.warmguard.checkin.data.StateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 未打卡提醒播放器：
 * 按“响 ringDurationSec 秒 -> 停 ringRestSec 秒”循环，直到 stop() 被调用或不再需要提醒。
 * WakeLock 仅在警报期间持有：PARTIAL 保持 CPU，屏幕唤醒锁只短暂持有以点亮屏幕；
 * 停止时立即释放音频焦点、播放器、震动与 WakeLock。
 */
class PanicController(private val ctx: Context, private val onRoundEnd: (Config) -> Unit) {

    private var job: Job? = null
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var cpuLock: PowerManager.WakeLock? = null
    private var screenLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var active = false

    private var volume = 100
    private var mode = AlertMode.QUIET
    private var playing: Reminder? = null

    @Synchronized
    fun update(scope: CoroutineScope, session: AlertSession?) {
        if (session == null || session.muted || session.mode == AlertMode.QUIET) {
            stop()
            return
        }
        if (active && mode == session.mode && playing == session.reminder) {
            if (volume != session.volume) {
                volume = session.volume
                val gain = volume / 100f
                player?.setVolume(gain, gain)
                if (tone != null) startBeep(volume)
            }
            return
        }
        stop()
        playing = session.reminder
        volume = session.volume
        mode = session.mode
        active = true
        acquireCpuLock()
        job = scope.launch {
            while (isActive && active) {
                if (!session.reminder.isTest && !shouldContinue()) break
                val cfg = ConfigStore.get(ctx).load()
                try {
                    synchronized(this@PanicController) {
                        if (!isActive || !active) return@launch
                        playRound(cfg)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "playRound error", e)
                }
                val dur = cfg.ringDurationSec.coerceIn(1, 300)
                delay(dur * 1000L)
                synchronized(this@PanicController) {
                    if (!isActive) return@launch
                    stopSound()
                }
                // 在间隔开始时同步重置弹窗和播放器，间隔中再按键仍可调整下一轮。
                if (session.mode == AlertMode.RING) {
                    withContext(Dispatchers.Main.immediate) { onRoundEnd(ConfigStore.get(ctx).load()) }
                }
                val rest = cfg.ringRestSec.coerceIn(0, 300)
                if (rest > 0) delay(rest * 1000L)
            }
            // 自然结束（如截止时间已过）：自行清理并通知服务刷新状态栏
            synchronized(this@PanicController) {
                if (!isActive || !active) return@launch
                active = false
                releaseAll()
                try {
                    GuardService.refresh(ctx)
                } catch (_: Exception) {
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        active = false
        playing = null
        job?.cancel()
        job = null
        releaseAll()
    }

    /** 每轮响铃前确认仍然需要提醒（已打卡 / 手动停止 / 稍后提醒 / 超出窗口 / 已关闭守护则退出） */
    private fun shouldContinue(): Boolean {
        return try {
            val cfg = ConfigStore.get(ctx).load()
            Reminder.current(cfg, StateStore(ctx).load()) != null
        } catch (e: Exception) {
            Log.w(TAG, "shouldContinue error", e)
            false
        }
    }

    private fun releaseAll() {
        stopSound()
        abandonFocus()
        releaseWakeLocks()
    }

    // ---------- 播放 ----------

    private fun playRound(cfg: Config) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val current = AlertMode.from(am.ringerMode)
        if (current == AlertMode.QUIET) return
        wakeScreenBriefly()
        startVibrate()
        if (playing?.followUp != true && current == AlertMode.RING && mode == AlertMode.RING) {
            requestFocus(am)
            if (cfg.soundMode == SoundMode.BEEP) {
                startBeep(volume)
            } else {
                val uri = pickUri(cfg.soundMode)
                if (uri != null) startPlayer(uri, volume) else startBeep(volume)
            }
        }
    }

    private fun pickUri(mode: String): Uri? {
        val types = if (mode == SoundMode.RINGTONE) {
            intArrayOf(
                RingtoneManager.TYPE_RINGTONE,
                RingtoneManager.TYPE_ALARM,
                RingtoneManager.TYPE_NOTIFICATION
            )
        } else {
            intArrayOf(
                RingtoneManager.TYPE_ALARM,
                RingtoneManager.TYPE_RINGTONE,
                RingtoneManager.TYPE_NOTIFICATION
            )
        }
        for (t in types) {
            try {
                val u = RingtoneManager.getDefaultUri(t)
                if (u != null) return u
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun startPlayer(uri: Uri, volumePercent: Int) {
        stopPlayer()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setDataSource(ctx, uri)
            mp.isLooping = true
            mp.prepare()
            val v = volumePercent.coerceIn(0, 100) / 100f
            mp.setVolume(v, v)
            mp.start()
            player = mp
        } catch (e: Exception) {
            try {
                mp.release()
            } catch (_: Exception) {
            }
            startBeep(volumePercent)
        }
    }

    /** 蜂鸣器：持续单音，直到 stopTone() */
    private fun startBeep(volumePercent: Int) {
        stopTone()
        try {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, volumePercent.coerceIn(0, 100))
            tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD)
            tone = tg
        } catch (_: Exception) {
        }
    }

    private fun startVibrate() {
        val v = getVibrator() ?: return
        vibrator = v
        try {
            // 强震动节奏：短停 + 600ms 强震循环，作为闹钟用途触发，更容易被系统放行
            val timings = longArrayOf(0, 600, 250, 600, 250, 600, 900)
            val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255, 0)
            val effect = VibrationEffect.createWaveform(timings, amplitudes, 0)
            if (Build.VERSION.SDK_INT >= 33) {
                val attrs = android.os.VibrationAttributes.Builder()
                    .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                    .build()
                v.vibrate(effect, attrs)
            } else {
                v.vibrate(effect)
            }
        } catch (e: Exception) {
            // 个别机型不支持自定义振幅，降级为默认强度的循环波形
            try {
                val fallback = VibrationEffect.createWaveform(longArrayOf(0, 800, 300), 0)
                if (Build.VERSION.SDK_INT >= 33) {
                    val attrs = android.os.VibrationAttributes.Builder()
                        .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                        .build()
                    v.vibrate(fallback, attrs)
                } else {
                    v.vibrate(fallback)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun getVibrator(): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val ids = vm?.vibratorIds
                val v = if (ids != null && ids.isNotEmpty()) vm.getVibrator(ids[0]) else vm?.defaultVibrator
                if (v != null && v.hasVibrator()) v else null
            } else {
                @Suppress("DEPRECATION")
                val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (v != null && v.hasVibrator()) v else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun stopSound() {
        stopPlayer()
        stopTone()
        stopVibrate()
    }

    private fun stopPlayer() {
        try {
            player?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {
        }
        player = null
    }

    private fun stopTone() {
        try {
            tone?.stopTone()
        } catch (_: Exception) {
        }
        try {
            tone?.release()
        } catch (_: Exception) {
        }
        tone = null
    }

    private fun stopVibrate() {
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        vibrator = null
    }

    // ---------- 音频焦点 ----------

    private fun requestFocus(am: AudioManager) {
        if (focusRequest != null) return
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } catch (_: Exception) {
        }
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    // ---------- WakeLock（仅警报期间持有） ----------

    /** 警报期间保持 CPU 运行，最长 4 小时兜底超时；stop() 时立即释放 */
    private fun acquireCpuLock() {
        if (cpuLock?.isHeld == true) return
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CloudGuard:panic_cpu")
            wl.setReferenceCounted(false)
            wl.acquire(4 * 60 * 60 * 1000L)
            cpuLock = wl
        } catch (_: Exception) {
        }
    }

    /** 每轮响铃时短暂点亮屏幕，超时自动释放，避免整段警报期间常亮 */
    @Suppress("DEPRECATION")
    private fun wakeScreenBriefly() {
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val old = screenLock
            if (old != null && old.isHeld) {
                try {
                    old.release()
                } catch (_: Exception) {
                }
            }
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "CloudGuard:panic_screen"
            )
            wl.setReferenceCounted(false)
            wl.acquire(10_000L)
            screenLock = wl
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLocks() {
        try {
            if (screenLock?.isHeld == true) screenLock?.release()
        } catch (_: Exception) {
        }
        screenLock = null
        try {
            if (cpuLock?.isHeld == true) cpuLock?.release()
        } catch (_: Exception) {
        }
        cpuLock = null
    }

    companion object {
        private const val TAG = "PanicController"
    }
}
