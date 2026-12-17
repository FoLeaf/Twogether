package app.couplespace.twogether

import org.json.JSONObject

internal val periodReviewKinds = setOf("request", "setup", "proposal", "painProposal", "performance", "quiz")

internal fun periodCardTitle(kind: String, payload: JSONObject? = null) = when {
    // 「record」同时承载每日记录和经期记录两类分享，按载荷区分：含 day 的是每日症状，含 start/end 的是经期起止日。
    isDailyPeriodRecord(kind, payload) -> "每日记录"
    else -> when (kind) {
        "start" -> "经期开始"
        "end" -> "经期结束"
        "care" -> "经期关心"
        "request" -> "经期请求"
        "proposal" -> "代填建议"
        "record" -> "经期记录"
        "opened" -> "已启用经期日历"
        "intimacy" -> "爱爱"
        "invite" -> "启用经期日历"
        "setup" -> "代填开通资料"
        "performance", "selfReport" -> "伴侣表现"
        "painProposal" -> "痛经代填建议"
        "quiz" -> "周期三题"
        else -> "经期卡片"
    }
}

internal fun isDailyPeriodRecord(kind: String, payload: JSONObject?): Boolean =
    kind == "record" && payload?.has("day") == true && !payload.has("start")

internal data class PeriodCardField(val key: String, val label: String, val value: String)

internal data class PeriodCardContent(
    val text: String?,
    val details: List<PeriodCardField>,
    val notes: List<PeriodCardField>,
    val quizScore: String?,
) {
    val hasContent: Boolean get() = text != null || details.isNotEmpty() || notes.isNotEmpty() || quizScore != null
}

internal fun periodCardContent(
    kind: String,
    payload: JSONObject,
    showQuizScore: Boolean,
    includeDates: Boolean = true,
    dateLabel: (String) -> String = { it },
): PeriodCardContent {
    fun field(key: String, label: String, format: (String) -> String = { it }): PeriodCardField? =
        payload.optString(key).takeIf(String::isNotBlank)?.let { PeriodCardField(key, label, format(it)) }

    val details = listOfNotNull(
        field("selfRating", "伴侣自评")?.takeIf { it.value != payload.optString("performance") },
        if (includeDates) field("day", "日期", dateLabel) else null,
        if (includeDates) field("start", "开始日", dateLabel) else null,
        if (includeDates) field("end", "结束日", dateLabel) else null,
        field("cycle", "周期") { "$it 天" },
        field("duration", "经期时长") { "$it 天" },
    )
    val notes = noteFields.mapNotNull { (key, label) -> field(key, label) }
    val quizScore = if (showQuizScore && (kind == "quiz" || payload.optBoolean("quizResult"))) {
        "答对 ${payload.optInt("correct")} 题 · 答错 ${payload.optInt("wrong")} 题"
    } else null
    return PeriodCardContent(payload.optString("text").takeIf(String::isNotBlank), details, notes, quizScore)
}
