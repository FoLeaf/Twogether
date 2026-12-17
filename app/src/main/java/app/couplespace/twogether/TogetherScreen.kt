package app.couplespace.twogether

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import org.json.JSONObject

internal data class EventWindow(val start: Instant, val end: Instant) {
    fun rank(now: Instant): Pair<Int, Instant> = when {
        now < start -> 1 to start
        now < end -> 0 to end
        else -> 2 to end
    }
}

internal fun nearestEventIndex(events: List<EventWindow>, now: Instant): Int? =
    events.indices.minWithOrNull { left, right ->
        val (a, first) = events[left].rank(now)
        val (b, second) = events[right].rank(now)
        if (a != b) a.compareTo(b) else if (a == 2) second.compareTo(first) else first.compareTo(second)
    }

private fun JSONObject.window(): EventWindow {
    val zone = runCatching { ZoneId.of(optString("zone")) }.getOrDefault(ZoneId.systemDefault())
    val first = LocalDate.parse(getString("startDay"))
    val last = LocalDate.parse(getString("endDay"))
    fun at(day: LocalDate, time: String) = day.atTime(java.time.LocalTime.parse(time)).atZone(zone).toInstant()
    val start = at(first, optString("startTime").ifBlank { "00:00" })
    val end = when {
        optString("endTime").isNotEmpty() -> at(last, getString("endTime"))
        first == last && optString("startTime").isNotEmpty() -> start.plusSeconds(60)
        else -> last.plusDays(1).atStartOfDay(zone).toInstant()
    }
    return EventWindow(start, end)
}

@Composable
internal fun TogetherScreen(repo: CoupleRepository, data: ScreenData, moodDay: String, openShare: (String) -> Unit,
                           openPeriod: () -> Unit, openUsage: () -> Unit, openQuestions: () -> Unit,
                           location: LiveLocation, locationState: LocationState, openMap: () -> Unit,
                           resumed: Boolean, openChecklist: () -> Unit, writeReply: (String) -> Unit) {
    val now by produceState(Instant.now(), resumed) {
        while (resumed) {
            value = Instant.now()
            delay(60_000L - value.toEpochMilli() % 60_000L)
        }
    }
    val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
    val space = data.items("spaces").firstOrNull()
    val start = space?.optString("started")?.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
    val session = data.session ?: return
    val member = session.id
    val messages = data.items("messages")
    val receipts = data.items("receipts")
    val newShare = remember(messages, receipts, member) {
        val read = receipts.filter { it.optString("owner") == member }.mapTo(HashSet()) { it.optString("message") }
        messages.lastOrNull { it.isShare && !it.optBoolean("recalled") && it.optString("owner") != member && it.id !in read }
    }
    val next = nearestAnniversary(data.items("dates"), today)
    var choosingCover by rememberSaveable(member) { mutableStateOf(false) }
    var composing by rememberSaveable { mutableStateOf(false) }
    var calendarDay by rememberSaveable(member) { mutableStateOf(today.toString()) }
    var calendarOpen by rememberSaveable(member) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val incoming = messages.lastOrNull { it.optString("owner") != member && !it.optBoolean("recalled") }
    var lastSeen by rememberSaveable(member) { mutableStateOf(incoming?.id) }
    var greeting by remember(member) { mutableStateOf<String?>(null) }
    LaunchedEffect(incoming?.id, resumed) {
        if (resumed && incoming != null && lastSeen != incoming.id) {
            if (lastSeen != null || messages.size == 1) greeting = incoming.id
            lastSeen = incoming.id
        }
    }
    val insets = contentInsets
    val margin = Modifier.fillMaxWidth().padding(horizontal = PageMargin)
    Column(Modifier.fillMaxSize().verticalScroll(scroll)
        .padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val short = LocalWindowInfo.current.containerSize.height <= with(LocalDensity.current) { 710.dp.roundToPx() }
        val height = with(LocalDensity.current) { (if (short) 250.dp else 294.dp) + 150.dp * (fontScale - 1f).coerceAtLeast(0f) }
        val limit = with(LocalDensity.current) { height.roundToPx() }
        val onScreen by remember(scroll, limit) { derivedStateOf { scroll.value < limit } }
        val cover = space?.let { mediaAt(repo, data, "spaces", it, "cover") }
        RelationshipHeader(cover, start, today, margin.height(height), short,
            active = resumed && onScreen && !calendarOpen && !composing && !choosingCover,
            anniversary = next?.nextDate(today) == today, greeting = greeting,
            changeCover = if (space == null) null else ({ choosingCover = true }))
        HomeMap(repo, data, location, locationState, margin, openMap)
        Box(margin) { MoodPanel(repo, data, moodDay, writeReply) }
        val events = data.items("shared_events")
        val plans = remember(events) { events.filterNot { it.optBoolean("deleted") } }
        val windows = remember(plans) { plans.map { it.window() } }
        val plan = remember(windows, now, plans) { nearestEventIndex(windows, now)?.let(plans::get) }
        val day = plan?.let { if (it.eventOn(today)) today else LocalDate.parse(it.getString("startDay")) } ?: today
        Surface(onClick = { calendarDay = day.toString(); calendarOpen = true }, modifier = margin,
            shape = Panel, color = Blush, contentColor = SelectedInk) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Surface(color = Paper, shape = ControlShape) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("周" + "一二三四五六日"[day.dayOfWeek.value - 1], style = MaterialTheme.typography.labelMedium)
                        Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.titleLarge, color = Rose)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(plan?.optString("title") ?: "共同日历", style = MaterialTheme.typography.titleMedium)
                    Text(plan?.let { listOf(it.eventTiming(includeDates = day != today), it.optString("place")).filter(String::isNotBlank).joinToString(" · ") }
                        ?: "看看日程，约个时间", style = MaterialTheme.typography.labelLarge)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "打开共同日历")
            }
        }
        newShare?.let { share ->
            val photo = mediaAt(repo, data, "messages", share, "media")
            Row(margin.heightIn(min = 56.dp).clip(ControlShape).background(Paper).border(1.dp, Line, ControlShape)
                .clickable(role = Role.Button, onClickLabel = "在聊天中打开分享") { openShare(share.id) }.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (photo != null) Photo(photo, "分享的照片", Modifier.size(40.dp))
                else Icon(ShareIcon, null, Modifier.size(24.dp), tint = SelectedInk)
                Column(Modifier.weight(1f)) {
                    Text("新分享", style = MaterialTheme.typography.labelLarge, color = SelectedInk)
                    share.optString("body").takeIf(String::isNotBlank)?.let {
                        Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Muted)
            }
        }
        next?.let {
            val occurrence = it.nextDate(today)
            Row(margin.heightIn(min = 48.dp).clip(ControlShape).clickable(role = Role.Button,
                onClickLabel = "在日历查看纪念日") { calendarDay = occurrence.toString(); calendarOpen = true }
                .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(RingsIcon, null, tint = Rose)
                Text(it.getString("title"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(if (occurrence == today) "就在今天" else occurrence.monthDayLabel(), color = SelectedInk)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted)
            }
        }
        ToolCard(margin) {
            val gap = 8.dp
            val labelSize = MaterialTheme.typography.labelLarge.fontSize
            val tileWidth = with(LocalDensity.current) { labelSize.toDp() * 4 } + 20.dp
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = ((maxWidth + gap) / (tileWidth + gap)).toInt().coerceIn(1, 3)
                FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                    horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                    val tile = Modifier.weight(1f)
                    HomeTool("分享此刻", ShareIcon, tile) { composing = true }
                    if (session.periodMode == PeriodMode.CARE) HomeTool("伴侣关怀", PeriodIcon, tile, openPeriod)
                    else HomeTool("经期助手", PeriodIcon, tile, openPeriod)
                    HomeTool("屏幕时光", PhoneIcon, tile, openUsage)
                    HomeTool("想更懂你", ChatIcon, tile, openQuestions)
                    HomeTool("小事清单", RingsIcon, tile, openChecklist)
                }
            }
            UsagePreview(repo, member, data.connected)
        }
    }
    if (calendarOpen) SharedCalendarSheet(repo, data, today, LocalDate.parse(calendarDay),
        { calendarDay = it.toString() }, resumed) { calendarOpen = false }
    if (composing) ShareComposer(repo, close = { composing = false }, sent = { id ->
        composing = false
        openShare(id)
    })
    if (choosingCover && space != null) {
        SharedCoverSheet(repo, data, space, start, today) { choosingCover = false }
    }
}

@Composable
private fun HomeTool(label: String, icon: ImageVector, modifier: Modifier, open: () -> Unit) {
    Column(modifier.heightIn(min = 72.dp).clip(ControlShape)
        .clickable(role = Role.Button, onClick = open).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        ToolIcon(icon)
        Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
    }
}
