package app.couplespace.twogether

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth

private val dropOutline = PathParser().parsePathString("M22 5C18 14 10 18 10 26a12 12 0 0 0 24 0C34 18 26 14 22 5Z").toPath()
private val sprout = PathParser().parsePathString("M21 26Q7 26 5 10Q21 10 21 26M22 24Q23 7 39 6Q38 22 22 24Z").toPath()
private val stem = PathParser().parsePathString("M22 37Q22 22 13 18M22 27L32 15").toPath()

@Composable
internal fun PredictionIcon(mark: PeriodMark) {
    Canvas(Modifier.size(21.dp)) {
        scale(size.minDimension / 44f, Offset.Zero) {
            when (mark) {
                PeriodMark.WINDOW -> {
                    drawPath(sprout, Color(0xFF5ACD97))
                    drawPath(sprout, Color(0xFF167253), style = Stroke(2f))
                    drawPath(stem, Color(0xFF17654B), style = Stroke(2f))
                }
                PeriodMark.OVULATION -> {
                    repeat(8) {
                        rotate(it * 45f, Offset(22f, 22f)) {
                            drawOval(Color(0xFFFFBF31), Offset(17.5f, 4f), Size(9f, 18f))
                            drawOval(Color(0xFFCD7D15), Offset(17.5f, 4f), Size(9f, 18f), style = Stroke(1.2f))
                        }
                    }
                    drawCircle(Color(0xFFFFF8D0), 7f, Offset(22f, 22f))
                    drawCircle(Color(0xFFEF881A), 4f, Offset(22f, 22f))
                }
                else -> {
                    val predicted = mark == PeriodMark.EXPECTED
                    drawPath(dropOutline, if (predicted) Color(0xFFFFE3DF) else Color(0xFFFF786C))
                    drawPath(dropOutline, Color(0xFFB93937), style = if (predicted)
                        Stroke(2.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f))) else Stroke(1.6f))
                }
            }
        }
    }
}

private fun rangeText(start: LocalDate, end: LocalDate): String {
    if (start == end) return start.monthDayLabel()
    if (YearMonth.from(start) == YearMonth.from(end)) return "${start.monthValue}月${start.dayOfMonth}–${end.dayOfMonth}日"
    return "${start.monthValue}.${start.dayOfMonth.toString().padStart(2, '0')}–${end.monthValue}.${end.dayOfMonth.toString().padStart(2, '0')}"
}

@Composable
private fun RowScope.PredictionCell(mark: PeriodMark, start: LocalDate?, end: LocalDate?, selected: PeriodMark,
                                    enabled: Boolean, select: (LocalDate) -> Unit) {
    val chosen = selected == mark
    Column(Modifier.weight(1f).clip(ControlShape).background(if (chosen) Blush else Color.Transparent)
        .clickable(enabled = enabled && start != null, role = Role.Button) { start?.let(select) }
        .semantics { this.selected = chosen }.padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            PredictionIcon(mark)
            Text(mark.label, color = Muted, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
        }
        Text(if (start != null && end != null) rangeText(start, end) else "暂不估算",
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun PredictionPanel(model: PeriodProjection, selected: PeriodMark, today: LocalDate, busy: Boolean,
                             select: (LocalDate) -> Unit, info: () -> Unit) {
    val forecast = model.forecast
    Surface(Modifier.fillMaxWidth(), shape = Panel, color = Paper, shadowElevation = 1.dp) {
        Column(Modifier.padding(horizontal = 6.dp)) {
            if (forecast != null) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
                    PredictionCell(PeriodMark.EXPECTED, forecast.start, forecast.end, selected, !busy, select)
                    PredictionCell(PeriodMark.WINDOW, forecast.window?.start, forecast.window?.endInclusive, selected, !busy, select)
                    PredictionCell(PeriodMark.OVULATION, forecast.ovulation, forecast.ovulation, selected, !busy, select)
                }
                HorizontalDivider(color = Line)
            }
            TextButton(onClick = info, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !busy) {
                Icon(Icons.Filled.Info, null, Modifier.size(16.dp), tint = Muted)
                Text(if (forecast != null && forecast.start < today) "预计日期已过 · 核对记录" else model.basis,
                    Modifier.padding(horizontal = 6.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = Muted)
            }
        }
    }
}

@Composable
internal fun ForecastDetails(model: PeriodProjection, close: () -> Unit, history: () -> Unit) {
    PanelSheet("日期怎么估算？", close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val forecast = model.forecast
            Text(model.basis, style = MaterialTheme.typography.titleMedium)
            if (forecast == null) {
                Text("日期有重叠、结束日未确认或周期间隔超出参考范围时，暂不推算。")
            } else {
                Text("下次经期", style = MaterialTheme.typography.titleMedium)
                val basis = when (model.intervals.size) {
                    0 -> "还没有两次开始日期，暂用 ${model.fallbackDays} 天作参考。"
                    1 -> "按两次开始日之间的间隔推算。"
                    else -> "最近的间隔为 ${model.intervals.joinToString("、")} 天，取中位数推算。"
                }
                Text(basis + if (forecast.duration == 1) "预计从 ${forecast.start.monthDayLabel()} 开始。"
                    else "按已记录的经期时长中位数，预计为 ${rangeText(forecast.start, forecast.end)}。")
                if (model.excluded) Text("仅参考 21–35 天的间隔。", color = Muted)
                Text("排卵时间", style = MaterialTheme.typography.titleMedium)
                if (forecast.window != null && forecast.ovulation != null) {
                    Text("按英国 NHS 提供的常见范围，排卵可能发生在下次月经前 10–16 天，约为 ${rangeText(forecast.window.start, forecast.window.endInclusive)}。")
                    Text("按美国生殖医学会介绍的日历法，从周期天数减去 14，得到单日参考 ${forecast.ovulation.monthDayLabel()}。")
                } else Text("本次周期长度不适合用日历法估算排卵时间。")
                Text("实际日期可能提前或推后。日历不能确认排卵，也不能用于避孕。", color = Muted)
            }
            GardenButton("核对经期记录", ClockIcon, Modifier.fillMaxWidth(), true, click = history)
        }
    }
}

@Composable
internal fun PeriodDateNav(day: LocalDate, today: LocalDate, busy: Boolean, calendar: () -> Unit, select: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton(enabled = !busy, onClick = { select(day.minusDays(1)) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "前一天") }
        val prefix = if (day == today) "今天" else "周" + "一二三四五六日"[day.dayOfWeek.value - 1]
        TextButton(enabled = !busy, onClick = calendar, contentPadding = PaddingValues(horizontal = 2.dp), modifier = Modifier.weight(1f)) {
            Text("$prefix · ${day.monthDayLabel()}", color = Ink, style = MaterialTheme.typography.titleMedium)
            Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(16.dp))
        }
        if (day != today) TextButton(onClick = { select(today) }, enabled = !busy, contentPadding = PaddingValues(3.dp)) {
            Text("回到今天")
        }
        IconButton(enabled = !busy, onClick = { select(day.plusDays(1)) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "后一天") }
    }
}

@Composable
internal fun PeriodDateEntry(today: LocalDate, kind: String, initial: LocalDate?, initialMonth: YearMonth, entries: List<CycleEntry>,
                             active: Boolean, announce: Boolean, busy: Boolean, error: String?, close: () -> Unit,
                             save: (LocalDate, LocalDate?) -> Unit) {
    val starting = kind == "start"
    val ending = kind == "end"
    val latest = entries.firstOrNull()
    var startString by rememberSaveable { mutableStateOf((if (ending) latest?.start else initial)?.toString()) }
    var endString by rememberSaveable { mutableStateOf(if (ending) (initial ?: today).toString() else null) }
    var pickEnd by rememberSaveable { mutableStateOf(ending) }
    var month by rememberSaveable { mutableStateOf(initialMonth.toString()) }
    val start = startString?.let(LocalDate::parse)
    val end = endString?.let(LocalDate::parse)
    val selected = if (pickEnd) end else start
    val conflict = if (start == null || ending) null else entries.firstOrNull {
        it.start <= (end ?: if (starting) today else start) && start <= it.through(today, active && it == latest)
    }
    val invalid = when {
        start != null && end != null && end < start -> "结束日不能早于开始日"
        conflict != null -> "与 ${conflict.start.monthDayLabel()} 开始的经期重叠"
        else -> null
    }
    val title = when { starting -> "这次月经哪天来的？"; ending -> "月经哪天结束的？"; else -> "补记经期" }
    val verb = if (starting) "开始" else "结束"
    val label = when {
        !starting && !ending -> "保存"
        announce && selected == today -> "确认${verb}并通知伴侣"
        selected == today -> "今天$verb"
        else -> "${selected?.monthDayLabel().orEmpty()}$verb"
    }
    EditorSheet(title, busy, start != null && (!ending || end != null) && invalid == null, close,
        closeLabel = "关闭", saveLabel = label, error = invalid ?: error, save = { if (start != null) save(start, end) }) {
        if (!starting && !ending) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (right in listOf(false, true)) {
                    val chosen = pickEnd == right
                    Surface(onClick = {
                        pickEnd = right
                        (if (right) end ?: start else start)?.let { month = YearMonth.from(it).toString() }
                    }, enabled = !busy && (!right || start != null), shape = ControlShape, modifier = Modifier.weight(1f)
                        .semantics { this.selected = chosen }, border = androidx.compose.foundation.BorderStroke(1.dp, if (chosen) Rose else Line),
                        color = if (chosen) Blush else Paper) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (right) "结束日期 · 选填" else "开始日期", color = Muted, style = MaterialTheme.typography.bodySmall)
                            Text(if (right) end?.monthDayLabel() ?: "暂不填写" else start?.monthDayLabel() ?: "请选择",
                                style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
        MonthCalendar(today, selected, YearMonth.parse(month), emptySet(), null, max = today, min = if (pickEnd) start else null,
            move = { month = it.toString() }, select = { day ->
                if (!busy) {
                    if (pickEnd) endString = day.toString() else {
                        startString = day.toString()
                        if (end != null && day > end) endString = null
                    }
                }
            })
        if (pickEnd && end != null && !ending) TextButton(onClick = { endString = null }, enabled = !busy) { Text("清除结束日期") }
    }
}
