package com.warmguard.checkin.util

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

object TimeUtil {

    /** 分钟数 -> "HH:mm"（超过 1440 自动取模） */
    fun fmt(minutes: Int): String {
        val m = ((minutes % 1440) + 1440) % 1440
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** 分钟数 -> "HH:mm" 或 "次日 HH:mm" */
    fun fmtWithNextDay(minutes: Int): String {
        return if (minutes >= 1440) "次日 " + fmt(minutes) else fmt(minutes)
    }

    /**
     * 把一天中的时刻换算成“业务分钟”：
     * 凌晨 0 点到 morningStart（默认 02:30）之间的时间归属前一天，加 1440。
     * 例如 00:10 -> 1450，仍能落在前一天的下班提醒区间内。
     */
    fun businessMinutes(t: LocalTime, morningStart: Int): Int {
        val m = t.hour * 60 + t.minute
        return if (m < morningStart) m + 1440 else m
    }

    fun businessDate(now: LocalDateTime, morningStart: Int): LocalDate {
        val m = now.hour * 60 + now.minute
        return if (m < morningStart) now.toLocalDate().minusDays(1) else now.toLocalDate()
    }

    fun hmToMinutes(h: Int, m: Int): Int = h * 60 + m
}
