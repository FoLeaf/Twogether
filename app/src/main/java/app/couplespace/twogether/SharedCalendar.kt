package app.couplespace.twogether

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val weekdayFormat = DateTimeFormatter.ofPattern("EEEE", Locale.SIMPLIFIED_CHINESE)

internal class CalendarPeriods(
    actual: List<ClosedRange<LocalDate>>,
    private val expected: ClosedRange<LocalDate>?,
    private val pending: ClosedRange<LocalDate>? = null,
) {
    private val periods = actual.sortedByDescending { it.start }
    val starts = listOfNotNull(
        periods.getOrNull(1)?.let { "上次" to it.start },
        periods.firstOrNull()?.let { "最近" to it.start },
        expected?.let { "预计" to it.start },
    )

    private fun cycle(day: LocalDate): PeriodForecast? {
        val index = periods.indexOfFirst { day >= it.start }
        if (index < 0) return null
        val next = periods.getOrNull(index - 1)?.start ?: expected?.start ?: return null
        if (day >= next) return null
        return PeriodForecast(next, 1, periods[index].start)
    }

    fun mark(day: LocalDate): PeriodMark = when {
        periods.any { day in it } -> PeriodMark.ACTUAL
        pending?.contains(day) == true -> PeriodMark.PENDING
        expected?.contains(day) == true -> PeriodMark.EXPECTED
        else -> cycle(day)?.mark(day) ?: PeriodMark.NONE
    }

    fun label(day: LocalDate): String {
        val mark = mark(day)
        if (mark == PeriodMark.ACTUAL) {
            val index = periods.indexOfFirst { day in it }
            val period = periods[index]
            val name = when (index) { 0 -> "最近一次经期"; 1 -> "上次经期"; else -> mark.label }
            return "$name · 第 ${day.toEpochDay() - period.start.toEpochDay() + 1} 天"
        }
        return mark.label
    }
}

internal enum class CalendarSymbol(val title: String, val mark: PeriodMark? = null) {
    ACTUAL("实际经期", PeriodMark.ACTUAL),
    PENDING("待确认", PeriodMark.PENDING),
    EXPECTED("预计经期", PeriodMark.EXPECTED),
    WINDOW("预计排卵期", PeriodMark.WINDOW),
    OVULATION("预计排卵日", PeriodMark.OVULATION),
    EVENT("共同日程"),
    SPECIAL("特别日"),
}

internal fun calendarLegend(
    month: YearMonth, own: CalendarPeriods, partner: CalendarPeriods,
    events: Set<LocalDate>, special: Set<LocalDate>,
): Map<CalendarSymbol, List<LocalDate>> {
    val days = (1..month.lengthOfMonth()).map(month::atDay)
    val marks = days.associateWith { setOf(own.mark(it), partner.mark(it)) }
    return CalendarSymbol.entries.associateWith { symbol ->
        days.filter { day ->
            when (symbol) {
                CalendarSymbol.EVENT -> day in events
                CalendarSymbol.SPECIAL -> day in special
                else -> symbol.mark in marks.getValue(day)
            }
        }
    }.filterValues { it.isNotEmpty() }
}

internal fun nextMarkedDate(days: List<LocalDate>, selected: LocalDate) =
    days.firstOrNull { it > selected } ?: days.first()

@Composable
private fun SymbolDot(symbol: CalendarSymbol, legend: Boolean = false) {
    val edge = if (legend) 10.dp else 6.dp
    val shape = when (symbol) {
        CalendarSymbol.ACTUAL -> Modifier.size(edge).background(PeriodTint, CircleShape)
        CalendarSymbol.PENDING -> Modifier.size(edge).border(1.dp, Muted, CircleShape)
        CalendarSymbol.EXPECTED -> Modifier.size(edge + 2.dp).predictionRing()
        CalendarSymbol.WINDOW -> Modifier.size(edge).background(WindowInk, CircleShape)
        CalendarSymbol.OVULATION -> Modifier.size(edge).graphicsLayer { rotationZ = 45f }.background(OvulationInk)
        CalendarSymbol.EVENT -> Modifier.size(width = edge + 4.dp, height = 4.dp).background(Rose, CircleShape)
        CalendarSymbol.SPECIAL -> Modifier.size(edge).graphicsLayer { rotationZ = 45f }.border(1.5.dp, Terracotta)
    }
    Box(shape)
}

@Composable
private fun MonthLegend(symbols: Map<CalendarSymbol, List<LocalDate>>, selected: LocalDate, select: (LocalDate) -> Unit) {
    if (symbols.isEmpty()) return
    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Line)
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
        maxItemsInEachRow = if (symbols.size > 4) 3 else 4,
        horizontalArrangement = Arrangement.SpaceEvenly) {
        symbols.forEach { (symbol, days) ->
            Row(Modifier.clip(ControlShape).clickable(onClickLabel = "跳到下一个${symbol.title}") {
                select(nextMarkedDate(days, selected))
            }.heightIn(min = 42.dp).padding(horizontal = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                SymbolDot(symbol, legend = true)
                Text(symbol.title, color = if (selected in days) SelectedInk else Muted,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected in days) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

private fun JSONObject?.calendarPeriods(): CalendarPeriods {
    fun range(row: JSONObject) = LocalDate.parse(row.getString("start"))..LocalDate.parse(row.getString("end"))
    return CalendarPeriods(this?.optJSONArray("actual")?.objects()?.map(::range).orEmpty(),
        this?.optJSONObject("expected")?.let(::range), this?.optJSONObject("pending")?.let(::range))
}

@Composable
internal fun SharedCalendarSheet(repo: CoupleRepository, data: ScreenData, today: LocalDate, selected: LocalDate,
                                 select: (LocalDate) -> Unit, resumed: Boolean, close: () -> Unit) {
    val owner = data.session?.id ?: return
    val editor = rememberSaveable(owner) { mutableStateOf<String?>(null) }
    ActionSheet(close) {
        Header("共同日历", back = LocalSheetDismiss.current,
            subtitle = "${selected.monthDayLabel()}  ${selected.format(weekdayFormat)}") {
            GardenButton("加个约定", Icons.Filled.Add, Modifier, enabled = true, primary = true) {
                editor.value = "new:${newId()}"
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SharedCalendar(repo, data, today, selected, select, resumed, editor)
        }
    }
}

@Composable
private fun SharedCalendar(repo: CoupleRepository, data: ScreenData, today: LocalDate, selected: LocalDate,
                           select: (LocalDate) -> Unit, resumed: Boolean, editor: MutableState<String?>) {
    val owner = data.session?.id ?: return
    val online = periodOnline()
    var own by remember(owner) { mutableStateOf(repo.ownCalendarDates(owner).takeIf { data.session.gender == Gender.FEMALE }) }
    var partner by remember(owner, resumed, online) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(owner, online, resumed) {
        if (online && resumed) {
            while (true) {
                try {
                    val dates = repo.sharedCalendarDates(owner)
                    own = dates.optJSONObject("own")
                    partner = dates.optJSONObject("partner")
                } catch (_: IOException) {
                    partner = null
                }
                delay(2_000)
            }
        }
    }

    val ownDates = remember(own) { own.calendarPeriods() }
    val partnerDates = remember(partner) { partner.calendarPeriods() }
    val events = data.items("shared_events")
    val special = data.items("dates")
    val month = YearMonth.from(selected)
    val startOfMonth = month.atDay(1)
    val endOfMonth = month.atEndOfMonth()
    val specialByDay = remember(special, month) {
        special.groupBy { it.nextDate(startOfMonth) }.filterKeys { it <= endOfMonth }
    }
    val visibleEvents = remember(events, month) {
        events.filter { it.getString("startDay") <= endOfMonth.toString() && it.getString("endDay") >= startOfMonth.toString() }
    }

    var edit by editor
    var specialId by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var choosingDate by rememberSaveable { mutableStateOf(false) }
    var drafts by remember(owner) { mutableStateOf(repo.calendarDrafts(owner) ?: JSONObject()) }

    fun move(newMonth: YearMonth) {
        select(if (newMonth == YearMonth.from(today)) today else newMonth.atDay(1))
    }

    val eventDates = remember(visibleEvents, month) {
        (1..month.lengthOfMonth()).map(month::atDay).filterTo(mutableSetOf()) { day ->
            visibleEvents.any { it.eventOn(day) }
        }
    }
    val symbols = remember(month, ownDates, partnerDates, eventDates, specialByDay) {
        calendarLegend(month, ownDates, partnerDates, eventDates, specialByDay.keys)
    }
    val daySurface = Paper
    val markedDay = PeriodTint
    val selectedFill = Blush
    val selectedDayInk = SelectedInk
    val pendingInk = Muted
    CalendarMonthGrid(month, ::move, modifier = Modifier.fillMaxWidth(), returnToToday = { select(today) },
        chooseDate = { choosingDate = true }, footer = { MonthLegend(symbols, selected, select) }) { day, modifier ->
        val sharedEvent = day in eventDates
        val specialDay = day in specialByDay
        val ownMark = ownDates.mark(day)
        val partnerMark = partnerDates.mark(day)
        val actual = ownMark == PeriodMark.ACTUAL || partnerMark == PeriodMark.ACTUAL
        val expected = ownMark == PeriodMark.EXPECTED || partnerMark == PeriodMark.EXPECTED
        val pending = ownMark == PeriodMark.PENDING || partnerMark == PeriodMark.PENDING
        val ovulationMark = listOf(ownMark, partnerMark).firstOrNull { it == PeriodMark.OVULATION || it == PeriodMark.WINDOW }
        val indicators = listOfNotNull("有共同日程".takeIf { sharedEvent }, "有特别日".takeIf { specialDay },
            ownMark.label.takeIf(String::isNotEmpty), partnerMark.label.takeIf(String::isNotEmpty)?.let { "伴侣$it" })
        val interaction = remember(day) { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val focused by interaction.collectIsFocusedAsState()
        val chosen = day == selected
        CalendarDayCell(modifier, day, today, chosen, true, indicators, select, interaction) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 3.dp)) {
                Box(Modifier.defaultMinSize(minWidth = 32.dp, minHeight = 30.dp)
                    .drawBehind {
                        val radius = size.minDimension / 2f
                        if (chosen && !expected) drawCircle(if (actual) daySurface else selectedFill, radius)
                        if (actual) drawCircle(markedDay, (radius - (if (chosen || focused) 4.dp.toPx() else 0f)).coerceAtLeast(0f))
                        if (pending) drawCircle(pendingInk, radius - 4.dp.toPx(), style = Stroke(1.dp.toPx()))
                        if (pressed) drawCircle(selectedDayInk.copy(alpha = 0.14f), radius)
                        if (chosen || focused) drawCircle(selectedDayInk, radius - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                    }
                    .then(if (expected) Modifier.predictionRing(if (chosen || focused) 4.dp else 1.dp) else Modifier)
                    .padding(horizontal = 2.dp, vertical = 1.dp), contentAlignment = Alignment.Center) {
                    Text(day.dayOfMonth.toString(), color = if (day == today || chosen) SelectedInk else Ink,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (day == today || chosen) FontWeight.SemiBold else FontWeight.Normal)
                }
                Row(Modifier.height(8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (ovulationMark == PeriodMark.OVULATION) SymbolDot(CalendarSymbol.OVULATION)
                    else if (ovulationMark == PeriodMark.WINDOW) SymbolDot(CalendarSymbol.WINDOW)
                    if (sharedEvent) SymbolDot(CalendarSymbol.EVENT)
                    if (specialDay) SymbolDot(CalendarSymbol.SPECIAL)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val daily = visibleEvents.filter { it.eventOn(selected) }.sortedBy { it.optString("startTime") }
        val markedDates = specialByDay[selected].orEmpty()
        val ownLabel = ownDates.label(selected)
        val partnerLabel = partnerDates.label(selected)
        if (daily.isEmpty() && markedDates.isEmpty() && ownLabel.isEmpty() && partnerLabel.isEmpty()) {
            Text("这天还没有安排", color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (ownLabel.isNotEmpty()) CycleLine(ownLabel)
        if (partnerLabel.isNotEmpty()) CycleLine("伴侣 · $partnerLabel")
        if (partnerDates.starts.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().background(Paper, ControlShape).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                partnerDates.starts.forEach { (title, start) ->
                    val current = selected == start
                    Column(Modifier.weight(1f).clip(ControlShape)
                        .then(if (current) Modifier.background(Blush) else Modifier)
                        .clickable(onClickLabel = "查看伴侣经期") { select(start) }
                        .padding(horizontal = 3.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${title}经期", color = Muted, style = MaterialTheme.typography.labelSmall)
                        Text(start.monthDayLabel(), color = SelectedInk, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
        markedDates.forEach { date ->
            CalendarAgendaRow(date.getString("title"), if (date.optString("kind") == "birthday") "生日" else "纪念日") {
                specialId = date.id
            }
        }
        daily.forEach { row ->
            val subtitle = if (drafts.has(row.id)) "继续编辑草稿" else row.eventTiming()
            CalendarAgendaRow(row.getString("title"), subtitle) { edit = row.id }
        }
        val dailyIds = daily.mapTo(hashSetOf()) { it.id }
        for (key in drafts.keys()) {
            if (key in dailyIds) continue
            val fields = drafts.getJSONObject(key).getJSONObject("fields")
            CalendarAgendaRow(fields.optString("title").ifBlank { "新日程" }, "继续编辑草稿") { edit = key }
        }
    }
    if (choosingDate) DateSheet("选择日期", selected, onDismiss = { choosingDate = false }) {
        select(it)
        choosingDate = false
    }
    edit?.let { key ->
        SharedEventSheet(repo, owner, key, events.firstOrNull { it.id == key }, selected, online && data.connected) {
            drafts = repo.calendarDrafts(owner) ?: JSONObject()
            edit = null
            if (it != null) select(it)
        }
    }
    special.firstOrNull { it.id == specialId }?.let { DateEditor(repo, it) { specialId = null } }
}

@Composable
private fun CycleLine(label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(PeriodIcon, null, Modifier.size(18.dp), tint = Terracotta)
        Text(label, color = Ink, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CalendarAgendaRow(title: String, subtitle: String, open: () -> Unit) {
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = ControlShape, color = Paper,
        contentColor = Ink, border = BorderStroke(1.dp, Line)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (subtitle != title && subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Muted)
        }
    }
}
