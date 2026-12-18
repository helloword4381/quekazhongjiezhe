package com.warmguard.checkin.data

import android.content.Context
import com.warmguard.checkin.util.TimeUtil
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime

/** 当日打卡状态 */
class StateStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("guard_state", Context.MODE_PRIVATE)

    fun load(): DayState {
        val raw = prefs.getString(KEY, null) ?: return DayState()
        return try {
            val o = JSONObject(raw)
            DayState(
                date = o.optString("date"),
                morningDone = o.optBoolean("morningDone"),
                morningTime = o.optString("morningTime").ifBlank { null },
                morningSilenced = o.optBoolean("morningSilenced"),
                eveningDone = o.optBoolean("eveningDone"),
                eveningTime = o.optString("eveningTime").ifBlank { null },
                eveningSilenced = o.optBoolean("eveningSilenced"),
                snoozeUntil = o.optLong("snoozeUntil"),
                mutedSlot = Slot.entries.find { it.name == o.optString("mutedSlot") },
                followUpSlot = Slot.entries.find { it.name == o.optString("followUpSlot") },
                followUpUntil = o.optLong("followUpUntil"),
            )
        } catch (e: Exception) {
            DayState()
        }
    }

    fun save(s: DayState) {
        val o = JSONObject()
        o.put("date", s.date)
        o.put("morningDone", s.morningDone)
        o.put("morningTime", s.morningTime ?: "")
        o.put("morningSilenced", s.morningSilenced)
        o.put("eveningDone", s.eveningDone)
        o.put("eveningTime", s.eveningTime ?: "")
        o.put("eveningSilenced", s.eveningSilenced)
        o.put("snoozeUntil", s.snoozeUntil)
        o.put("mutedSlot", s.mutedSlot?.name)
        o.put("followUpSlot", s.followUpSlot?.name)
        o.put("followUpUntil", s.followUpUntil)
        prefs.edit().putString(KEY, o.toString()).apply()
    }

    companion object {
        private const val KEY = "state"
    }
}

/** 打卡记录（最多保留 500 条） */
class RecordStore(context: Context) {

    private val state = StateStore(context)
    private val prefs = context.applicationContext
        .getSharedPreferences("guard_records", Context.MODE_PRIVATE)

    fun all(): List<CheckInRecord> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<CheckInRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    CheckInRecord(
                        id = o.optLong("id"),
                        businessDate = o.optString("date"),
                        slot = try {
                            Slot.valueOf(o.optString("slot"))
                        } catch (e: Exception) {
                            Slot.OTHER
                        },
                        timeText = o.optString("time"),
                        secondText = o.optString("second"),
                        location = o.optString("location"),
                        receivedAt = o.optLong("receivedAt"),
                        packageName = o.optString("pkg"),
                        keyword = o.optString("keyword"),
                        rawText = o.optString("raw"),
                    )
                )
            }
            out.sortedByDescending { it.receivedAt }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(r: CheckInRecord) {
        val list = (all() + r).sortedByDescending { it.receivedAt }.take(MAX)
        val arr = JSONArray()
        for (item in list) {
            val o = JSONObject()
            o.put("id", item.id)
            o.put("date", item.businessDate)
            o.put("slot", item.slot.name)
            o.put("time", item.timeText)
            o.put("second", item.secondText)
            o.put("location", item.location)
            o.put("receivedAt", item.receivedAt)
            o.put("pkg", item.packageName)
            o.put("keyword", item.keyword)
            o.put("raw", item.rawText)
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    /** 保留历史打卡时间、地点和状态，移除已不在监控范围内的通知原文。 */
    internal fun removeUnwatchedText(allowed: Set<String>) {
        val raw = prefs.getString(KEY, null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        var changed = false
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val pkg = item.optString("pkg")
            if (pkg != "manual" && pkg !in allowed && item.remove("raw") != null) changed = true
        }
        if (changed) prefs.edit().putString(KEY, arr.toString()).apply()
    }

    fun clearAndReset(cfg: Config): DayState {
        val empty = DayState(date = TimeUtil.businessDate(LocalDateTime.now(), cfg.morningStart).toString())
        prefs.edit().remove(KEY).putLong(CLEARED_AT, System.currentTimeMillis()).apply()
        state.save(empty)
        return empty
    }

    /** 旧版清空只会移除 records 键。仅在该键缺失且还标为已打卡时修复。 */
    fun repairLegacyClear(cfg: Config) {
        if (prefs.contains(KEY)) return
        val saved = state.load()
        if (saved.morningDone || saved.eveningDone) clearAndReset(cfg)
    }

    fun wasCleared(postTime: Long) = postTime <= prefs.getLong(CLEARED_AT, -1L)

    companion object {
        private const val KEY = "records"
        private const val CLEARED_AT = "cleared_at"
        private const val MAX = 500
    }
}

/** 只缓存当前监控列表内的最近通知。 */
object NoticeDebugStore {
    private const val KEY = "debug_notices"
    private const val MAX = 6

    fun add(ctx: Context, notice: DebugNotice) {
        val cfg = ConfigStore.get(ctx).load()
        if (!cfg.watchEnabled || notice.pkg == ctx.packageName || notice.pkg !in cfg.watchPackages) return
        val previous = readAllowed(ctx, cfg.watchPackages)
        write(ctx, listOf(notice) + previous)
    }

    internal fun retainOnly(ctx: Context, allowed: Set<String>) {
        write(ctx, readAllowed(ctx, allowed))
    }

    private fun write(ctx: Context, notices: List<DebugNotice>) {
        val prefs = ctx.applicationContext
            .getSharedPreferences("guard_debug", Context.MODE_PRIVATE)
        if (notices.isEmpty()) prefs.edit().remove(KEY).apply()
        else prefs.edit().putString(KEY, encode(notices)).apply()
    }

    internal fun encode(notices: List<DebugNotice>): String {
        val arr = JSONArray()
        for (n in notices.take(MAX)) {
            arr.put(JSONObject().apply {
                put("pkg", n.pkg)
                put("title", n.title.take(60))
                put("text", n.text.take(160))
                put("at", n.at)
                put("result", n.result)
            })
        }
        return arr.toString()
    }

    fun load(ctx: Context): List<DebugNotice> = readAllowed(ctx, ConfigStore.get(ctx).load().watchPackages)

    private fun readAllowed(ctx: Context, allowed: Set<String>): List<DebugNotice> {
        val prefs = ctx.applicationContext
            .getSharedPreferences("guard_debug", Context.MODE_PRIVATE)
        return decode(prefs.getString(KEY, "[]") ?: "[]")
            .filter { it.pkg != ctx.packageName && it.pkg in allowed }
    }

    internal fun decode(raw: String): List<DebugNotice> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            // 兼容 1.3.2 及之前写入的 JSON 字符串数组，单条损坏不影响其他通知。
            val o = when (val value = arr.opt(i)) {
                is JSONObject -> value
                is String -> runCatching { JSONObject(value) }.getOrNull()
                else -> null
            } ?: return@mapNotNull null
            DebugNotice(
                pkg = o.optString("pkg").ifBlank { return@mapNotNull null },
                title = o.optString("title"),
                text = o.optString("text"),
                at = o.optLong("at"),
                result = o.optString("result"),
            )
        }
    }
}
