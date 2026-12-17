package app.couplespace.twogether

import java.io.File
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal enum class WidgetKind(val title: String, val provider: Class<*>) {
    GARDEN("相恋花园", RelationshipWidget::class.java),
    DATE("纪念日", AnniversaryWidget::class.java),
    COUNTDOWN("倒数日", CountdownWidget::class.java),
    LETTER("给你的短笺", LetterWidget::class.java),
    PHOTO("桌面照片", DesktopPhotoWidget::class.java),
    AGENDA("共同日历", AgendaWidget::class.java)
}

internal data class WidgetDay(
    val key: String, val title: String, val day: LocalDate, val last: LocalDate = day,
    val timing: String = "", val firstYear: Int? = null, val anniversaryDate: java.time.MonthDay = java.time.MonthDay.from(day),
) {
    val annual get() = firstYear != null
    fun yearsYesterday(today: LocalDate): Int? {
        val origin = firstYear ?: return null
        val yesterday = today.minusDays(1)
        val previous = anniversaryDate.atYear(yesterday.year)
        return (yesterday.year - origin).takeIf { it > 0 && previous == yesterday }
    }
    fun distance(today: LocalDate) = ChronoUnit.DAYS.between(today, day)
    fun stage(today: LocalDate): String {
        val days = distance(today)
        val years = day.year - (firstYear ?: day.year)
        return when {
            days > 1 -> "还有 $days 天"
            days == 1L -> if (annual) "就在明天" else "明天见"
            days == 0L && years > 0 -> "${years}周年快乐"
            days == 0L -> "就在今天"
            today <= last -> "进行中"
            today == last.plusDays(1) -> "昨天"
            else -> "已过去 ${ChronoUnit.DAYS.between(last, today)} 天"
        }
    }
    fun detail(today: LocalDate): String {
        val date = (if (today.year == day.year) "" else "${day.year}年") +
            "${day.monthValue}月${day.dayOfMonth}日"
        return "$date · " + timing.ifBlank { "周" + "一二三四五六日"[day.dayOfWeek.value - 1] }
    }
}

internal fun ScreenData.widgetDays(today: LocalDate): List<WidgetDay> {
    val dates = items("dates").filter { it.optString("kind") == "anniversary" }.map { row ->
        val origin = LocalDate.parse(row.getString("day"))
        WidgetDay("date:${row.id}", row.getString("title"), row.nextDate(today),
            firstYear = origin.year, anniversaryDate = java.time.MonthDay.from(origin))
    }
    val events = items("shared_events").filterNot { it.optBoolean("deleted") }.map { row ->
        val start = LocalDate.parse(row.getString("startDay"))
        val end = LocalDate.parse(row.getString("endDay"))
        val last = if (end > start && row.optString("endTime") == "00:00") end.minusDays(1) else end
        val timing = listOf(row.optString("startTime"), row.optString("place")).filter { it.isNotBlank() }.joinToString(" · ")
        WidgetDay("event:${row.id}", row.getString("title"), start, last, timing)
    }
    return (dates + events).sortedWith(compareBy<WidgetDay> { it.last < today }.thenBy {
        if (it.last < today) -it.last.toEpochDay() else it.day.toEpochDay()
    }.thenBy { it.timing }.thenBy { it.key })
}

internal data class WidgetCard(
    val kind: WidgetKind, val title: String, val main: String = "", val detail: String = "",
    val note: String = "", val shareId: String = "", val photo: File? = null,
    val target: String = "letter", val day: LocalDate? = null, val hug: Boolean = false,
    val celebrate: Boolean = false, val paused: Boolean = false, val agenda: List<WidgetDay> = emptyList(),
    val today: LocalDate = LocalDate.now(), val owner: String = "",
    val partnerAvatar: File? = null, val partnerBear: Boolean = false,
) {
    val description get() = listOf(title, main, detail, note).filter { it.isNotBlank() }.joinToString("，")
}

internal fun widgetDayChoice(days: List<WidgetDay>, annual: Boolean, key: String, today: LocalDate): WidgetDay? {
    val choices = days.filter { it.annual == annual }
    if (key.isNotEmpty()) return choices.find { it.key == key }
    return choices.firstOrNull { today in it.day..it.last }
        ?: choices.firstOrNull { it.yearsYesterday(today) != null || it.last == today.minusDays(1) }
        ?: choices.firstOrNull { it.day > today }
}
