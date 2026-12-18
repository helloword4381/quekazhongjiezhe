package com.warmguard.checkin

import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.DebugNotice
import com.warmguard.checkin.data.NoticeDebugStore
import com.warmguard.checkin.service.matchNotice
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationTest {
    private val wechat = "com.tencent.mm"
    private val cloud = "com.kdweibo.client"
    private val config = Config()

    @Test fun legacyStringEntriesSurviveAlongsideObjectsAndBadEntries() {
        val obj = JSONObject().put("pkg", cloud).put("title", "云之家").put("text", "打卡成功").put("at", 123)
        val raw = JSONArray().put(obj.toString()).put("bad").put(obj.put("pkg", wechat)).toString()
        val notices = NoticeDebugStore.decode(raw)
        assertEquals(listOf(cloud, wechat), notices.map { it.pkg })
        assertEquals("打卡成功", notices.first().text)
        assertEquals(notices, NoticeDebugStore.decode(NoticeDebugStore.encode(notices)))
    }

    @Test fun newCacheKeepsSixResultsIncludingEmptyNotifications() {
        val notices = (1L..8L).map { DebugNotice(wechat, "", "", it, "通知没有可读取的文字") }
        val raw = NoticeDebugStore.encode(notices)
        assertEquals(wechat, JSONArray(raw).getJSONObject(0).getString("pkg"))
        assertEquals(notices.take(6), NoticeDebugStore.decode(raw))
    }

    @Test fun bothAppsMatchAndCustomPackageRulesStillApply() {
        assertEquals("打卡成功", matchNotice(cloud, "上班打卡成功", config).keyword)
        assertEquals("签到成功", matchNotice(wechat, "考勤\n签到成功", config).keyword)
        assertEquals("包名不在监控范围", matchNotice("other", "打卡成功", config).result)
        assertNull(matchNotice("other", "云之家 打卡成功", config).keyword)
        assertNull(matchNotice(cloud, "打卡成功", config.copy(watchPackages = emptySet())).keyword)
        val custom = config.copy(watchPackages = setOf("other"))
        assertEquals("打卡成功", matchNotice("other", "打卡成功", custom).keyword)
        assertNull(matchNotice(wechat, "云之家 打卡成功", custom).keyword)
    }

    @Test fun missingTextAndMissingKeywordsAreDistinct() {
        assertEquals("通知没有可读取的文字", matchNotice(wechat, "", config).result)
        assertEquals("未匹配到打卡关键词", matchNotice(wechat, "你收到一条新消息", config).result)
        assertNull(matchNotice(wechat, "打卡失败", config).keyword)
        assertEquals("尚未设置关键词", matchNotice(cloud, "打卡成功", config.copy(keywords = emptySet())).result)
    }
}
