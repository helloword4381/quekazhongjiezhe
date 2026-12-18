package com.warmguard.checkin.service

import com.warmguard.checkin.data.Config

internal data class NoticeMatch(val keyword: String?, val result: String)

internal fun matchNotice(pkg: String, content: String, cfg: Config): NoticeMatch {
    if (content.isBlank()) return NoticeMatch(null, "通知没有可读取的文字")
    if (cfg.watchPackages.isNotEmpty() && pkg !in cfg.watchPackages && "云之家" !in content) {
        return NoticeMatch(null, "包名不在监控范围")
    }
    if (cfg.keywords.isEmpty()) return NoticeMatch(null, "尚未设置关键词")
    val keyword = cfg.keywords.firstOrNull { it.isNotBlank() && it in content }
        ?: return NoticeMatch(null, "未匹配到打卡关键词")
    return NoticeMatch(keyword, "匹配到“$keyword”")
}
