package app.couplespace.twogether

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.cos
import kotlin.math.sin

private fun pathOf(data: String) = PathParser().parsePathString(data).toPath()

// Same 400-unit polar coordinates as the V5 illustration, with upright day numbers.
private val petal = pathOf("M0-114C-8-116-16-144-16-157Q-16-173 0-174Q16-173 16-157C16-144 8-116 0-114Z")
private val leaf = pathOf("M0-114C-14-125-23-159 0-175C23-159 14-125 0-114Z")
private val gold = pathOf("M0-113C-13-117-17-137-16-155Q-16-169-6-172L0-175L6-172Q16-169 16-155C17-137 13-117 0-113Z")
private val veins = pathOf("M0-119v-15m0 9-6-7m6 2 5-6")
private val glint = pathOf("M-10-158q0-6 6-9")
private val star = pathOf("M0-137l2.4 6 5 2-5 2-2.4 6-2.4-6-5-2 5-2Z")
private val pin = pathOf("M0 6C-19-5-5-12 0-3C5-12 19-5 0 6Z")
private val dashed = Stroke(1.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
private val selectedStroke = Stroke(2.6f, join = StrokeJoin.Round)

private data class PetalStyle(val fill: Brush, val text: Color, val path: Path)

private fun petalStyles(dusk: Float): Map<PeriodMark, PetalStyle> {
    fun style(a: Long, b: Long, c: Long, d: Long, ink: Long, nightInk: Long = ink, shape: Path = petal): PetalStyle {
        fun mix(day: Long, night: Long) = lerp(Color(day), Color(night), dusk)
        val gradient = Brush.linearGradient(listOf(mix(a, c), mix(b, d)), Offset(-8f, -174f), Offset(6f, -114f))
        return PetalStyle(gradient, mix(ink, nightInk), shape)
    }
    return mapOf(
        PeriodMark.NONE to style(0xFFCBDED1, 0xFFE2ECDC, 0xFF4C5276, 0xFF3B405F, 0xFF405949, 0xFFF0EFFF),
        PeriodMark.ACTUAL to style(0xFFFF8177, 0xFFFFBCAB, 0xFFFF9588, 0xFFF97974, 0xFF712827),
        PeriodMark.PENDING to style(0xFFFFB7AA, 0xFFFFD3C7, 0xFFE09A99, 0xFFF6BDB5, 0xFF712827),
        PeriodMark.EXPECTED to style(0xFFFFF0ED, 0xFFFFDED9, 0xFF553B54, 0xFF523C50, 0xFF843944, 0xFFFFD5D3),
        PeriodMark.WINDOW to style(0xFF59CA9F, 0xFFADEBC9, 0xFF89E4BB, 0xFF57C8A5, 0xFF084C39, shape = leaf),
        PeriodMark.OVULATION to style(0xFFFFB323, 0xFFFFDC78, 0xFFFFDB75, 0xFFFFAC38, 0xFF633400, shape = gold),
    )
}

@Composable
private fun PetalDrawing(month: YearMonth, today: LocalDate, selected: LocalDate, marks: List<PeriodMark>,
                         notes: Set<String>, intimate: Set<String>, modifier: Modifier) {
    val dusk = LocalDusk.current
    val palette = remember(dusk) { petalStyles(dusk) }
    val selectColor = Ink
    val red = lerp(Color(0xFFD94946), Color(0xFFFF9A90), dusk)
    val paper = Paper
    val normal = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f; textAlign = Paint.Align.CENTER } }
    val bold = remember { Paint(normal).apply { isFakeBoldText = true } }
    Canvas(modifier) {
        val k = size.minDimension / 400f
        translate(center.x, center.y) {
            scale(k, Offset.Zero) {
                val step = 360f / marks.size
                marks.forEachIndexed { index, mark ->
                    val day = month.atDay(index + 1)
                    val chosen = day == selected
                    val angle = step * index
                    val style = palette.getValue(mark)
                    rotate(angle, Offset.Zero) {
                        scale(28f / marks.size, 1f, Offset.Zero) {
                            drawPath(style.path, style.fill)
                            when (mark) {
                                PeriodMark.ACTUAL -> drawPath(glint, Color(0xFFFFF8ED), style = Stroke(2.2f, cap = StrokeCap.Round))
                                PeriodMark.EXPECTED -> drawPath(petal, red, style = dashed)
                                PeriodMark.WINDOW -> drawPath(veins, style.text.copy(alpha = .5f), style = Stroke(1.2f))
                                PeriodMark.OVULATION -> {
                                    drawPath(star, Color(0xFFFFF9DE))
                                    drawPath(star, Color(0xFFB77209), style = Stroke(.9f))
                                }
                                else -> Unit
                            }
                            if (chosen) drawPath(style.path, selectColor, style = selectedStroke)
                            if (day.toString() in notes) drawCircle(style.text, 2.1f, Offset(0f, -161f))
                            if (day.toString() in intimate) drawCircle(style.text, 1.9f, Offset(0f, -167f))
                        }
                    }
                    val radians = Math.toRadians(angle.toDouble())
                    val direction = Offset(sin(radians).toFloat(), -cos(radians).toFloat())
                    val pos = direction * 149f
                    val paint = if (chosen || mark != PeriodMark.NONE) bold else normal
                    paint.color = style.text.toArgb()
                    drawContext.canvas.nativeCanvas.drawText((index + 1).toString(), pos.x,
                        pos.y - (paint.ascent() + paint.descent()) / 2, paint)
                    if (day == today) translate(direction.x * 187, direction.y * 187) {
                        drawPath(pin, red)
                        drawPath(pin, paper, style = Stroke(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun PetalCentre(today: LocalDate, selected: LocalDate, mark: PeriodMark, period: CycleEntry?,
                        forecast: PeriodForecast?, visible: Boolean, modifier: Modifier) {
    val dusk = LocalDusk.current
    val colors = listOf(lerp(Color(0xFFF0FAFF), Color(0xFF34335C), dusk),
        lerp(Color(0xFFFFFDE8), Color(0xFF4B446D), dusk))
    val count = period?.takeUnless { it.endUnknown }?.let { ChronoUnit.DAYS.between(it.start, selected) + 1 }
    val left = forecast?.start?.takeIf { selected == today && it > today && period == null &&
        mark == PeriodMark.NONE }?.let { ChronoUnit.DAYS.between(today, it) }
    val title = when {
        mark == PeriodMark.PENDING -> "结束日待确认"
        count != null -> if (selected == period.end) "经期结束" else "经期中"
        mark == PeriodMark.ACTUAL -> "经期开始"
        mark != PeriodMark.NONE -> mark.label
        left != null -> "距预计经期"
        today == selected -> "今天"
        else -> "星期" + "一二三四五六日"[selected.dayOfWeek.value - 1]
    }
    val detail = when {
        count != null -> selected.monthDayLabel()
        left != null -> "预计 ${forecast.start.monthDayLabel()} 开始"
        mark in listOf(PeriodMark.OVULATION, PeriodMark.WINDOW, PeriodMark.EXPECTED) -> "日历估算"
        else -> ""
    }
    BoxWithConstraints(modifier.clip(CircleShape).background(Brush.verticalGradient(colors))) {
        val ratio = (maxWidth.value / 200f).coerceIn(.65f, 1.2f)
        // The central label scales with the ring. Full-size date and actions are available below it.
        val font = ratio / LocalDensity.current.fontScale.coerceAtLeast(1f)
        GardenScene(Modifier.fillMaxWidth().fillMaxHeight(.58f).align(Alignment.BottomCenter), visible, petal = true)
        Column(Modifier.fillMaxWidth().padding(top = maxHeight * .1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = (18 * font).sp, lineHeight = (24 * font).sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((4 * ratio).dp)) {
                Text(if (count != null) "第" else if (left != null) "约" else "${selected.monthValue} 月", fontSize = (15 * font).sp)
                Text((count ?: left ?: selected.dayOfMonth).toString(), fontSize = (36 * font).sp,
                    lineHeight = (39 * font).sp, fontWeight = FontWeight.SemiBold)
                Text(if (count != null || left != null) "天" else "日", fontSize = (15 * font).sp)
            }
            Text(detail, fontSize = (12 * font).sp, lineHeight = (17 * font).sp)
        }
    }
}

@Composable
internal fun PetalMonth(today: LocalDate, selected: LocalDate, period: CycleEntry?, recorded: Set<LocalDate>,
                         pending: ClosedRange<LocalDate>?, forecast: PeriodForecast?, notes: Set<String>, intimate: Set<String>,
                         visible: Boolean, enabled: Boolean, move: (Int) -> Unit, select: (LocalDate) -> Unit,
                         calendar: () -> Unit) {
    val month = YearMonth.from(selected)
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val diameter = with(LocalDensity.current) { (windowHeight.toDp() - 365.dp).coerceIn(272.dp, 400.dp) }
    val marks = remember(month, recorded, pending, forecast) {
        (1..month.lengthOfMonth()).map { calendarMark(month.atDay(it), recorded, pending, forecast) }
    }
    val latestMove by rememberUpdatedState(move)
    val latestSelect by rememberUpdatedState(select)
    val latestCalendar by rememberUpdatedState(calendar)
    val selectedMark = marks[selected.dayOfMonth - 1]
    val description = listOfNotNull("${selected.year}年${selected.monthDayLabel()}", "今天".takeIf { selected == today },
        selectedMark.label.takeIf(String::isNotEmpty),
        "有速记".takeIf { selected.toString() in notes }, "有爱爱记录".takeIf { selected.toString() in intimate }).joinToString("，")
    Column(Modifier.fillMaxWidth().pointerInput(month, enabled) {
        if (!enabled) return@pointerInput
        var distance = 0f
        detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
            if (distance > 40.dp.toPx()) latestMove(-1)
            if (distance < -40.dp.toPx()) latestMove(1)
        }) { change, amount -> change.consume(); distance += amount }
    }, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(enabled = enabled, onClick = { move(-1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上个月") }
            TextButton(onClick = calendar, enabled = enabled) {
                Text("${month.year}年${month.monthValue}月", color = Ink, style = MaterialTheme.typography.titleMedium)
                Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp))
            }
            IconButton(enabled = enabled, onClick = { move(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下个月") }
        }
        var previous by remember { mutableStateOf(month) }
        val direction = remember(month) { if (month < previous) -1 else 1 }
        SideEffect { previous = month }
        Box(Modifier.widthIn(max = diameter).fillMaxWidth().aspectRatio(1f).gardenEntry(month, direction, 14, 190)
            .pointerInput(month, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { point ->
                    val x = (point.x / size.width - .5f) * 400f
                    val y = (point.y / size.height - .5f) * 400f
                    if (x * x + y * y <= 110f * 110f) latestCalendar()
                    else petalDate(month, x, y)?.let(latestSelect)
                }
            }.clearAndSetSemantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(selected.dayOfMonth.toFloat(), 1f..marks.size.toFloat(), marks.size - 2)
                setProgress { value ->
                    if (enabled) select(month.preferredDay(Math.round(value)))
                    enabled
                }
                onClick("打开月历") { if (enabled) calendar(); enabled }
            }, contentAlignment = Alignment.Center) {
            PetalDrawing(month, today, selected, marks, notes, intimate, Modifier.matchParentSize())
            PetalCentre(today, selected, selectedMark, period, forecast, visible, Modifier.fillMaxSize(.546f))
        }
    }
}
