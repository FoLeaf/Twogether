package app.couplespace.twogether

import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

internal data class CycleEntry(val id: String, val start: LocalDate, val end: LocalDate?, val endUnknown: Boolean) {
    fun through(today: LocalDate, active: Boolean) = end ?: if (active && !endUnknown) today else start
}

internal data class PeriodForecast(val start: LocalDate, val duration: Int, val cycleStart: LocalDate? = null) {
    val end: LocalDate = start.plusDays(duration.coerceAtLeast(1).toLong() - 1)
    // ASRM calendar method: cycle day 14 for a 28-day cycle (day 1 is inclusive).
    val ovulation = start.minusDays(15).takeIf {
        cycleStart == null || start.toEpochDay() - cycleStart.toEpochDay() in 21L..35L
    }
    // NHS population timing, relative to the next onset. Not a fertile window or a confidence interval.
    val window = ovulation?.let { start.minusDays(16)..start.minusDays(10) }

    fun mark(day: LocalDate): PeriodMark = when {
        day in start..end -> PeriodMark.EXPECTED
        day == ovulation -> PeriodMark.OVULATION
        window?.contains(day) == true -> PeriodMark.WINDOW
        else -> PeriodMark.NONE
    }
}

internal enum class PeriodMark(val label: String) {
    NONE(""), ACTUAL("经期"), PENDING("待确认"), EXPECTED("预计经期"), WINDOW("预计排卵期"), OVULATION("预计排卵日"),
}

internal fun calendarMark(day: LocalDate, recorded: Set<LocalDate>, pending: ClosedRange<LocalDate>?,
                          forecast: PeriodForecast?): PeriodMark = when {
    day in recorded -> PeriodMark.ACTUAL
    pending?.contains(day) == true -> PeriodMark.PENDING
    else -> forecast?.mark(day) ?: PeriodMark.NONE
}

internal fun recordedDays(month: YearMonth, entries: List<CycleEntry>): Set<LocalDate> {
    val first = month.atDay(1)
    val last = month.atEndOfMonth()
    return buildSet {
        for (entry in entries) {
            var day = maxOf(first, entry.start)
            val through = minOf(last, entry.end ?: entry.start)
            while (day <= through) {
                add(day)
                day = day.plusDays(1)
            }
        }
    }
}

internal val noteFields = linkedMapOf("flow" to "流量", "spotting" to "点滴出血", "pain" to "疼痛", "mood" to "心情",
    "performance" to "伴侣表现")

internal fun periodDayFieldLabel(field: String, actual: Boolean): String =
    if (field == "pain" && actual) "痛经" else noteFields.getValue(field)

internal val periodLevels = mapOf(
    "flow" to listOf("极少", "少量", "中量", "大量", "极多"),
    "spotting" to listOf("无", "点状", "少量", "较多"),
    "pain" to listOf("不痛", "轻微痛", "比较痛", "非常痛", "剧烈痛"),
    "mood" to listOf("很难过", "难过", "一般", "开心", "很开心"),
    "performance" to listOf("很糟糕", "一般般", "还不错", "非常棒", "超级棒"),
)

internal val intimacyMeasures = linkedMapOf("none" to "无措施", "condom" to "避孕套", "pill" to "事前避孕药",
    "emergency" to "事后避孕药", "withdrawal" to "体外排精", "other" to "其他")

internal fun JSONObject.periodDate(key: String): LocalDate? =
    optString(key).takeIf(String::isNotBlank)?.let(LocalDate::parse)

internal fun periodQuickFields(inPeriod: Boolean, flow: String) =
    if (inPeriod || flow.isNotBlank()) listOf("flow", "pain", "mood") else listOf("pain", "mood")

internal fun periodChanges(initial: Map<String, String>, edited: Map<String, String>) =
    edited.filter { (key, value) -> key in noteFields && value != initial[key].orEmpty() }

// Keep in sync with status() in backend/pb_hooks/period.js. The client also supports older servers.
internal data class PeriodProjection(
    val forecast: PeriodForecast?, val intervals: List<Int>, val excluded: Boolean, val fallbackDays: Int,
) {
    val basis: String get() = when {
        forecast == null -> "请核对最近的经期日期"
        excluded -> "部分间隔待核对 · 查看估算依据"
        intervals.isEmpty() -> "仅 1 次记录，暂按 ${fallbackDays} 天估算"
        intervals.size == 1 -> "按上次间隔 ${intervals.first()} 天估算"
        else -> "按最近 ${intervals.size} 个周期间隔估算"
    }
}

private fun List<Int>.roundedMedian(): Int {
    val ordered = sorted()
    return (ordered[(size - 1) / 2] + ordered[size / 2] + 1) / 2
}

internal fun projectPeriod(entries: List<CycleEntry>, today: LocalDate, fallback: Int = 28): PeriodProjection? {
    val rows = entries.sortedByDescending { it.start }.take(7)
    val latest = rows.firstOrNull() ?: return null
    val intervals = rows.zipWithNext { a, b -> (a.start.toEpochDay() - b.start.toEpochDay()).toInt() }
        .filter { it in 21..35 }
    val excluded = intervals.size < rows.size - 1
    val cycle = if (intervals.isEmpty()) fallback else intervals.roundedMedian()
    val durations = rows.mapNotNull { row -> row.end?.let { (it.toEpochDay() - row.start.toEpochDay() + 1).toInt() } }
    val duration = if (durations.isEmpty()) 1 else durations.roundedMedian()
    val next = latest.start.plusDays(cycle.toLong())
    val conflict = (excluded && intervals.size < 2) || duration >= cycle || latest.through(today, true) >= next
    return PeriodProjection(if (conflict) null else PeriodForecast(next, duration, latest.start), intervals, excluded, fallback)
}

internal fun petalDate(month: YearMonth, x: Float, y: Float): LocalDate? {
    // Coordinates relative to the centre in the 400-unit drawing.
    if (x * x + y * y !in 112f * 112f..196f * 196f) return null
    val count = month.lengthOfMonth()
    val angle = kotlin.math.atan2(x.toDouble(), -y.toDouble())
    val index = Math.floorMod(Math.round(angle * count / (2 * Math.PI)).toInt(), count)
    return month.atDay(index + 1)
}

internal fun YearMonth.preferredDay(day: Int): LocalDate = atDay(day.coerceIn(1, lengthOfMonth()))

internal fun JSONObject.periodEntries(): List<CycleEntry> = optJSONArray("entries")?.objects().orEmpty().map {
    CycleEntry(it.id, LocalDate.parse(it.getString("start")), it.periodDate("end"), it.optBoolean("endUnknown"))
}
