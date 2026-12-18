package com.warmguard.checkin.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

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
        prefs.edit().putString(KEY, o.toString()).apply()
    }

    companion object {
        private const val KEY = "state"
    }
}

/** 打卡记录（最多保留 500 条） */
class RecordStore(context: Context) {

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

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        private const val KEY = "records"
        private const val MAX = 500
    }
}

/** 最近收到的通知原文缓存，方便核对云之家的真实包名和文案格式 */
object NoticeDebugStore {
    private const val KEY = "debug_notices"
    private const val MAX = 6

    fun add(ctx: Context, pkg: String, title: String, text: String) {
        if (title.isBlank() && text.isBlank()) return
        if (pkg == ctx.packageName) return
        val prefs = ctx.applicationContext
            .getSharedPreferences("guard_debug", Context.MODE_PRIVATE)
        val old = try {
            val arr = JSONArray(prefs.getString(KEY, "[]"))
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
        val entry = JSONObject()
        entry.put("pkg", pkg)
        entry.put("title", title.take(60))
        entry.put("text", text.take(160))
        entry.put("at", System.currentTimeMillis())
        val raw = entry.toString()
        val newList = (listOf(raw) + old.filter { it != raw }).take(MAX)
        prefs.edit().putString(KEY, JSONArray(newList).toString()).apply()
    }

    fun load(ctx: Context): List<DebugNotice> {
        val prefs = ctx.applicationContext
            .getSharedPreferences("guard_debug", Context.MODE_PRIVATE)
        return try {
            val arr = JSONArray(prefs.getString(KEY, "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DebugNotice(
                    pkg = o.optString("pkg"),
                    title = o.optString("title"),
                    text = o.optString("text"),
                    at = o.optLong("at"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
