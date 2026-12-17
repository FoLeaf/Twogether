package app.couplespace.twogether

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

internal val WindowInk: Color @Composable get() = if (LocalNight.current) Color(0xFF89E4BB) else Color(0xFF147651)
internal val OvulationInk: Color @Composable get() = if (LocalNight.current) Color(0xFFFFDB75) else Color(0xFF945300)

@Composable
internal fun MonthCalendar(today: LocalDate, day: LocalDate?, month: YearMonth, recorded: Set<LocalDate>,
                           forecast: PeriodForecast?, notes: Set<String> = emptySet(), intimateDays: Set<String> = emptySet(),
                           max: LocalDate? = null, min: LocalDate? = null, pending: ClosedRange<LocalDate>? = null,
                           move: (YearMonth) -> Unit, select: (LocalDate) -> Unit) {
    CalendarMonthGrid(month, move, max = max, mondayFirst = true, footer = {
        if (max == null) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val marks = (1..month.lengthOfMonth()).map { calendarMark(month.atDay(it), recorded, pending, forecast) }.toSet()
                for (mark in PeriodMark.entries.filter { it != PeriodMark.NONE && it in marks }) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (mark == PeriodMark.PENDING) Box(Modifier.size(12.dp).border(1.dp, Muted, CircleShape))
                    else PredictionIcon(mark)
                    Text(mark.label, color = Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }) { date, modifier ->
        val mark = calendarMark(date, recorded, pending, forecast)
        val noted = date.toString() in notes
        val intimate = date.toString() in intimateDays
        val allowed = (max == null || date <= max) && (min == null || date >= min)
        val indicators = listOfNotNull(mark.label.takeIf(String::isNotEmpty), "有记录".takeIf { noted },
            "有爱爱记录".takeIf { intimate })
        CalendarDayCell(modifier, date, today, date == day, allowed, indicators, select) {
            val picked = date == day && max != null
            Box(Modifier.size(42.dp)
                .then(if (picked) Modifier.background(Rose, CircleShape) else if (date == day) Modifier.border(2.dp, SelectedInk, CircleShape) else Modifier)
                .padding(3.dp).then(when (mark) {
                    PeriodMark.ACTUAL -> Modifier.background(PeriodTint, CircleShape)
                    PeriodMark.EXPECTED -> Modifier.background(PeriodTint.copy(alpha = .6f), CircleShape).predictionRing()
                    PeriodMark.WINDOW -> Modifier.background(if (LocalNight.current) Color(0xFF22534B) else Color(0xFFADEBC9), CircleShape)
                    PeriodMark.OVULATION -> Modifier.background(if (LocalNight.current) Color(0xFF674716) else Color(0xFFFFDC78), CircleShape)
                    PeriodMark.PENDING -> Modifier.border(1.dp, Muted, CircleShape)
                    else -> Modifier
                }), contentAlignment = Alignment.Center) {
                Text(date.dayOfMonth.toString(), color = when {
                    picked -> MaterialTheme.colorScheme.onPrimary
                    !allowed -> Muted.copy(alpha = 0.55f)
                    mark == PeriodMark.WINDOW || mark == PeriodMark.OVULATION -> Ink
                    date == today -> SelectedInk
                    else -> Ink
                }, style = MaterialTheme.typography.bodyLarge)
                if (date == today && !picked || noted || mark == PeriodMark.OVULATION) {
                    val diamond = mark == PeriodMark.OVULATION
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(if (diamond) 5.dp else 3.dp)
                        .then(if (diamond) Modifier.graphicsLayer { rotationZ = 45f } else Modifier)
                        .background(if (diamond) OvulationInk else Rose,
                            if (diamond) ShapeCorner else CircleShape))
                }
                if (intimate) Icon(CoupleIcon, null, Modifier.align(Alignment.BottomEnd).size(11.dp), tint = Rose)
            }
        }
    }
}

private val ShapeCorner = androidx.compose.foundation.shape.RoundedCornerShape(1.dp)

@Composable
internal fun CalendarMonthGrid(month: YearMonth, move: (YearMonth) -> Unit, modifier: Modifier = Modifier,
                               max: LocalDate? = null, returnToToday: (() -> Unit)? = null,
                               chooseDate: (() -> Unit)? = null, mondayFirst: Boolean = false,
                               footer: @Composable () -> Unit = {},
                               cell: @Composable (LocalDate, Modifier) -> Unit) {
    val first = month.atDay(1)
    var lastMonth by remember { mutableStateOf(month) }
    val direction = remember(month) { if (month < lastMonth) -1 else 1 }
    SideEffect { lastMonth = month }
    val offset = if (mondayFirst) first.dayOfWeek.value - 1 else first.dayOfWeek.value % 7
    val currentMove by rememberUpdatedState(move)
    val nextEnabled = max == null || month < YearMonth.from(max)
    Surface(modifier, shape = Panel, color = Paper, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().gardenEntry(month, direction, 14, 190).padding(vertical = 4.dp).pointerInput(month, nextEnabled) {
            var displacement = 0f
            detectHorizontalDragGestures(onDragStart = { displacement = 0f }, onDragEnd = {
                if (displacement > 48.dp.toPx()) currentMove(month.minusMonths(1))
                if (displacement < -48.dp.toPx() && nextEnabled) currentMove(month.plusMonths(1))
            }) { change, amount ->
                change.consume()
                displacement += amount
            }
        }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (returnToToday == null) {
                    IconButton(onClick = { move(month.minusMonths(1)) }) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上月")
                    }
                }
                val monthLabel = "${month.year}年${month.monthValue}月"
                if (chooseDate != null) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .clickable(onClickLabel = "选择日期", onClick = chooseDate).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(monthLabel, Modifier.weight(1f, fill = false).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp), tint = SelectedInk)
                    }
                } else {
                    Text(monthLabel, Modifier.weight(1f).semantics { heading() }, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium)
                }
                if (returnToToday != null) {
                    TextButton(onClick = returnToToday, contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "回到今天" }) {
                        Text("今天", maxLines = 1)
                    }
                    IconButton(onClick = { move(month.minusMonths(1)) }) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上月")
                    }
                }
                IconButton(onClick = { move(month.plusMonths(1)) }, enabled = nextEnabled) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下月")
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                (if (mondayFirst) "一二三四五六日" else "日一二三四五六").forEach {
                    Text(it.toString(), Modifier.weight(1f), textAlign = TextAlign.Center, color = Muted,
                        style = MaterialTheme.typography.labelLarge)
                }
            }
            repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { column ->
                        val number = week * 7 + column - offset + 1
                        if (number !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f))
                        else cell(month.atDay(number), Modifier.weight(1f))
                    }
                }
            }
            footer()
        }
    }
}

@Composable
internal fun CalendarDayCell(modifier: Modifier, date: LocalDate, today: LocalDate, chosen: Boolean,
                            enabled: Boolean, indicators: List<String>, select: (LocalDate) -> Unit,
                            interactionSource: MutableInteractionSource? = null,
                            content: @Composable BoxScope.() -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clickable(
        interactionSource = interactionSource, indication = if (interactionSource == null) LocalIndication.current else null,
        enabled = enabled, role = Role.Button, onClick = { select(date) },
    ).semantics {
        selected = chosen
        contentDescription = (listOfNotNull(date.monthDayLabel(), "今天".takeIf { date == today }) + indicators).joinToString("，")
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.clearAndSetSemantics {}, content = content)
    }
}

@Composable
internal fun Modifier.predictionRing(inset: Dp = 1.dp): Modifier {
    val accent = Terracotta
    return drawBehind {
        drawCircle(accent, radius = (size.minDimension / 2 - inset.toPx()).coerceAtLeast(0f),
            style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))))
    }
}

@Composable
internal fun PeriodHistory(entries: List<CycleEntry>, sharing: Boolean, busy: Boolean,
                           close: () -> Unit, add: () -> Unit, edit: (String) -> Unit, delete: (String) -> Unit,
                           share: (String) -> Unit) {
    PanelSheet("经期历史", close, dismissEnabled = !busy, action = {
                GardenButton("补记经期", CalendarIcon, Modifier, !busy, click = add)
    }) {
            LazyColumn(contentPadding = PaddingValues(PageMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(if (entries.isEmpty()) "暂无经期记录" else "共 ${entries.size} 条记录", color = Muted)
                }
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    ToolCard {
                        Text(entry.start.toString(), style = MaterialTheme.typography.titleMedium)
                        val detail = entry.end?.let {
                            "至 ${it.monthDayLabel()} · ${ChronoUnit.DAYS.between(entry.start, it) + 1} 天"
                        } ?: "结束日待确认"
                        Text(detail, color = Muted)
                        entries.getOrNull(index + 1)?.let { previous ->
                            val interval = ChronoUnit.DAYS.between(previous.start, entry.start)
                            Text("间隔 $interval 天" + if (interval < 17) " · 间隔较短" else "",
                                color = if (interval < 17) Terracotta else Muted)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !busy, onClick = { edit(entry.id) }) { Text("编辑") }
                            if (sharing) TextButton(enabled = !busy, onClick = { share(entry.id) }) { Text("发到聊天") }
                            TextButton(enabled = !busy, onClick = { delete(entry.id) }) { Text("删除", color = Terracotta) }
                        }
                    }
                }
            }
    }
}

@Composable
internal fun PeriodFieldEditor(field: String, initial: String, busy: Boolean, error: String?, close: () -> Unit,
                               title: String = noteFields.getValue(field), allowClear: Boolean = true, save: (String) -> Unit) {
    val options = periodLevels.getValue(field)
    var value by rememberSaveable { mutableStateOf(initial) }
    ActionSheet(close, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (initial.isNotBlank() && initial !in options) Text("已有记录 · $initial", color = Muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option ->
                    FilterChip(selected = value == option, onClick = {
                        value = option
                    }, enabled = !busy, label = {
                        PeriodGlyph(field, option, 24.dp)
                        Text(option)
                    })
                }
            }
            if (allowClear && initial.isNotEmpty()) TextButton(onClick = { save("") }, enabled = !busy) { Text("清除此项") }
            error?.let { Text(it, color = Terracotta) }
            PrimaryButton(onClick = { save(value) }, Modifier.fillMaxWidth(),
                enabled = value in options && value != initial, working = busy) { Text("保存") }
        }
    }
}

@Composable
internal fun PeriodTextComposer(request: Boolean, busy: Boolean, allowed: Boolean, error: String?, close: () -> Unit,
                                preset: String = "", send: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(preset) }
    val limit = if (request) 22 else 400
    val presets = remember(request) {
        if (request) listOf("暖肚子" to "帮我暖暖肚子",
            "陪伴" to "想请你陪我一会儿", "家务" to "今天可以帮我做家务吗", "好吃的" to "带我吃点好吃的")
        else listOf("暖肚子" to "我帮你暖暖肚子吧",
            "家务" to "今天的家务交给我", "多休息" to "今晚想早点休息吗？我陪你。", "陪伴" to "有需要就叫我，我在")
    }
    ActionSheet(close, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (request) "请对方帮个忙" else "写句关心的话", Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            CareButtons(request, !busy && allowed, text) { text = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, body) in presets) AssistChip(onClick = { text = body }, label = { Text(label) }, enabled = !busy && allowed)
            }
            OutlinedTextField(text, { if (it.codePointCount(0, it.length) <= limit) text = it }, Modifier.fillMaxWidth(),
                label = { Text(if (request) "想请对方做什么" else "想对伴侣说什么") }, minLines = 2, maxLines = 4,
                enabled = !busy && allowed, colors = fieldColors(), shape = ControlShape)
            if (!allowed) Text("经期共享不可用", color = Muted)
            error?.let { Text(it, color = Terracotta) }
            PrimaryButton(onClick = { send(text.trim()) }, Modifier.fillMaxWidth(),
                enabled = allowed && text.isNotBlank(), working = busy) { Text("发送") }
        }
    }
}
