package app.couplespace.twogether

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

@Composable
internal fun PeriodSetup(today: LocalDate, busy: Boolean, error: String?, close: () -> Unit,
                         title: String = "启用经期日历", finalLabel: String = "启用", initial: JSONObject? = null,
                         invite: (() -> Unit)? = null, save: (JSONObject) -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var startText by rememberSaveable { mutableStateOf(initial?.optString("start").orEmpty()) }
    var endText by rememberSaveable { mutableStateOf(initial?.optString("end").orEmpty()) }
    var ongoing by rememberSaveable { mutableStateOf(initial?.takeIf { it.has("ongoing") }?.optBoolean("ongoing")) }
    var cycle by rememberSaveable { mutableIntStateOf(initial?.optInt("cycle", 28) ?: 28) }
    var duration by rememberSaveable { mutableIntStateOf(initial?.optInt("duration", 5) ?: 5) }
    var monthText by rememberSaveable { mutableStateOf(YearMonth.from(initial?.periodDate("start") ?: today).toString()) }
    var pickEnd by rememberSaveable { mutableStateOf(false) }
    var confirmExit by rememberSaveable { mutableStateOf(false) }
    val start = startText.takeIf(String::isNotEmpty)?.let(LocalDate::parse)
    val previous: () -> Unit = {
        if (step > 0) step--
        else if (initial != null) confirmExit = true
        else close()
    }
    val label = listOf("最近一次经期开始日", "周期长度", "经期持续天数")[step]
    EditorSheet(title, busy, step > 0 || (start != null && ongoing != null), previous,
        saveLabel = if (step == 2) finalLabel else "下一步", save = {
            if (step < 2) step++ else save(json("start" to startText, "end" to (if (ongoing == true) "" else endText),
                "cycle" to cycle, "duration" to duration, "ongoing" to ongoing, "reminder" to false))
        }, closeLabel = if (step == 0) "取消" else "上一步") {
        Text(label, style = MaterialTheme.typography.titleLarge)
        when (step) {
            0 -> {
                MonthCalendar(today, start, YearMonth.parse(monthText), emptySet(), null, max = today,
                    move = { monthText = it.toString() }) {
                    startText = it.toString()
                    if (endText.isNotEmpty() && endText < startText) endText = ""
                }
                if (start != null) {
                    Segments(listOf<Boolean?>(true, false), ongoing, { ongoing = it }, enabled = !busy) {
                        if (it == true) "还在经期" else "已结束"
                    }
                    if (ongoing == false) {
                        DetailButton("结束日（选填）", endText.takeIf(String::isNotBlank)?.let(LocalDate::parse)?.monthDayLabel().orEmpty(),
                            CalendarIcon, !busy) { pickEnd = true }
                        if (endText.isNotEmpty()) TextButton(onClick = { endText = "" }, enabled = !busy) { Text("清除结束日") }
                    }
                }
                if (invite != null) TextButton(onClick = invite, enabled = !busy) { Text("请伴侣代填") }
            }
            1 -> PeriodNumberWheel(17..60, cycle, "天", onChange = { cycle = it })
            2 -> PeriodNumberWheel(3..15, duration, "天", onChange = { duration = it })
        }
        if (initial != null) {
            val original = when (step) {
                0 -> initial.periodDate("start")?.monthDayLabel().orEmpty()
                1 -> "${initial.optInt("cycle")} 天"
                else -> "${initial.optInt("duration")} 天"
            }
            Text("伴侣填写 · $original", color = Muted)
        }
        error?.let { Text(it, color = Terracotta) }
        if (step > 0) TextButton(onClick = { confirmExit = true }, enabled = !busy,
            modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("退出") }
    }
    if (pickEnd) DateSheet("结束日", endText.takeIf(String::isNotBlank)?.let(LocalDate::parse) ?: today,
        max = today, onDismiss = { pickEnd = false }, min = start) { date ->
        endText = date.toString()
        pickEnd = false
    }
    if (confirmExit) ConfirmDialog(if (initial == null) "退出并放弃本次填写？" else "退出核对？", label = "退出",
        destructive = false, onDismiss = { confirmExit = false }, confirm = close)
}

@Composable
internal fun PeriodNumberWheel(range: IntRange, initial: Int, suffix: String, onChange: (Int) -> Unit) {
    val state = rememberLazyListState(initial.coerceIn(range) - range.first)
    val scope = rememberCoroutineScope()
    val centered by remember(state) {
        derivedStateOf {
            val layout = state.layoutInfo
            val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.let { range.first + it.index }
        }
    }
    val callback by rememberUpdatedState(onChange)
    LaunchedEffect(centered) { centered?.let(callback) }
    Box(Modifier.fillMaxWidth().height(240.dp)) {
        Box(Modifier.align(Alignment.Center).fillMaxWidth().height(48.dp).background(Blush, ControlShape))
        LazyColumn(state = state, flingBehavior = rememberSnapFlingBehavior(state),
            contentPadding = PaddingValues(vertical = 96.dp), modifier = Modifier.fillMaxSize()) {
            items(range.count()) { index ->
                val value = range.first + index
                Box(Modifier.fillMaxWidth().height(48.dp).semantics { selected = centered == value }
                    .clickable(role = Role.Button) { scope.launch { state.animateScrollToItem(index) } },
                    contentAlignment = Alignment.Center) {
                    Text("$value $suffix", color = if (centered == value) SelectedInk else Muted,
                        style = if (centered == value) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
internal fun PeriodNumberSheet(title: String, range: IntRange, initial: Int, suffix: String = "天",
                               close: () -> Unit, busy: Boolean = false, error: String? = null, save: (Int) -> Unit) {
    var value by rememberSaveable { mutableIntStateOf(initial.coerceIn(range)) }
    ActionSheet(close, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().padding(PageMargin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            PeriodNumberWheel(range, value, suffix) { value = it }
            error?.let { Text(it, color = Terracotta) }
            PrimaryButton(onClick = { save(value) }, modifier = Modifier.fillMaxWidth(), working = busy) { Text("确定") }
        }
    }
}

@Composable
internal fun PeriodSettingsPage(profile: JSONObject, sharingPage: Boolean, enabled: Boolean, sharing: Boolean,
                                revokePending: Boolean, busy: Boolean, error: String?, lead: Int,
                                reminderNotificationsEnabled: Boolean, openNotificationSettings: () -> Unit,
                                close: () -> Unit, showSharing: () -> Unit, show: (String) -> Unit,
                                update: (String, JSONObject) -> Unit, revoke: () -> Unit, reminder: (Boolean) -> Unit,
                                calendarPending: Boolean, changeCalendarSharing: (Boolean) -> Unit) {
    PanelSheet(if (sharingPage) "经期共享" else "经期设置", close, dismissEnabled = !busy) {
            LazyColumn(contentPadding = PaddingValues(PageMargin), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (sharingPage) {
                    item {
                        ToolCard {
                            Toggle("在共享日历显示经期", sharing && profile.optBoolean("calendarSharing") && !calendarPending,
                                sharing && enabled && !busy && !calendarPending, icon = CalendarIcon, changed = changeCalendarSharing)
                            Toggle("在日历显示爱爱", profile.optBoolean("showIntimacy"), !busy, icon = CoupleIcon) {
                                update("/settings", json("showIntimacy" to it))
                            }
                            if (calendarPending) Text("等待联网撤回", color = Muted)
                        }
                    }
                    item {
                        ToolCard {
                            val autoStart = profile.optBoolean("autoStart")
                            val autoEnd = profile.optBoolean("autoEnd")
                            fun save(start: Boolean, end: Boolean) = update("/sharing", json(
                                "sharing" to true, "autoStart" to start, "autoEnd" to end))
                            Toggle("与伴侣共享经期", sharing, !busy && !revokePending, icon = CoupleIcon) {
                                if (it) save(false, false) else revoke()
                            }
                            if (revokePending) Text("等待联网同步", color = Muted)
                            if (sharing) {
                                Toggle("经期开始通知", autoStart, !busy, icon = BellIcon) { save(it, autoEnd) }
                                Toggle("经期结束通知", autoEnd, !busy, icon = BellIcon) { save(autoStart, it) }
                                Toggle("允许伴侣自评", profile.optBoolean("allowPerformance"), !busy, icon = CoupleIcon) {
                                    update("/settings", json("allowPerformance" to it))
                                }
                            }
                        }
                    }
                    if (sharing) item {
                        ToolCard {
                            DetailButton("发送开通卡", "", ChatIcon, !busy) { show("opened") }
                            DetailButton("发起周期答题", "", ChatIcon, !busy) { show("quiz") }
                            DetailButton("选择记录发送", "", ShareIcon, !busy) { show("sharePicker") }
                        }
                    }
                } else {
                    if (enabled) {
                        item {
                            ToolCard {
                                DetailButton("周期长度", "${profile.optInt("cycle")} 天", enabled = !busy) { show("number:cycle") }
                                DetailButton("经期时长", "${profile.optInt("duration")} 天", enabled = !busy) { show("number:duration") }
                            }
                        }
                        item {
                            ToolCard {
                                val reminderConfigured = profile.optBoolean("reminder")
                                Toggle("预计经期提醒", reminderConfigured, !busy, icon = BellIcon, changed = reminder)
                                if (reminderConfigured && !reminderNotificationsEnabled) {
                                    DetailButton("打开系统通知设置", "通知未开启", enabled = !busy, open = openNotificationSettings)
                                }
                                if (reminderConfigured) DetailButton("提前提醒", if (lead == 0) "当天" else "$lead 天",
                                    enabled = !busy) { show("number:lead") }
                            }
                        }
                        item {
                            ToolCard {
                                val hasSharing = sharing || (profile.optBoolean("calendarSharing") && !calendarPending)
                                DetailButton("经期共享", if (hasSharing) "已开启" else "未开启", enabled = !busy, open = showSharing)
                            }
                        }
                    }
                    item { DetailButton("使用帮助", "", enabled = !busy) { show("guide") } }
                    item { DetailButton("意见反馈", "", enabled = !busy) { show("feedback") } }
                    if (enabled) item { TextButton(onClick = { show("disable") }, enabled = !busy) { Text("关闭经期日历", color = Terracotta) } }
                }
                error?.let { message -> item { Text(message, color = Terracotta) } }
            }
    }
}

@Composable
internal fun PeriodFeedbackForm(repo: CoupleRepository, close: () -> Unit, sent: () -> Unit) {
    val scope = rememberCoroutineScope()
    val id = rememberSaveable { newId() }
    var category by rememberSaveable { mutableStateOf("bug") }
    var body by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    var image by remember { mutableStateOf<Attachment?>(null) }
    val latestImage by rememberUpdatedState(image)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        onDispose { latestImage?.file?.delete() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !busy) {
            busy = true
            scope.launch {
                try {
                    error = attempt("无法添加这张图片") {
                        val selected = repo.stage(uri)
                        if (selected.file.length() > 5 * 1024 * 1024) {
                            selected.file.delete()
                            throw IllegalStateException()
                        }
                        image?.file?.delete()
                        image = selected
                    }
                } finally { busy = false }
            }
        }
    }
    EditorSheet("意见反馈", busy, body.isNotBlank(), close, saveLabel = "提交", save = {
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    error = attempt("提交失败，请重试") {
                        repo.submitPeriodFeedback(id, json("category" to category, "body" to body.trim(), "contact" to contact.trim()), image)
                        image?.file?.delete()
                        image = null
                        sent()
                    }
                } finally { busy = false }
            }
        }
    }) {
        val categories = linkedMapOf("bug" to "使用问题", "suggestion" to "功能建议", "other" to "其他")
        Segments(categories.keys.toList(), category, { category = it }, enabled = !busy) { categories.getValue(it) }
        OutlinedTextField(body, { if (it.codePointCount(0, it.length) <= 200) body = it }, Modifier.fillMaxWidth(),
            enabled = !busy, label = { Text("问题描述") }, minLines = 3, maxLines = 6,
            supportingText = { Text("${body.codePointCount(0, body.length)}/200") }, colors = fieldColors(), shape = ControlShape)
        OutlinedTextField(contact, { if (it.length <= 100) contact = it }, Modifier.fillMaxWidth(),
            enabled = !busy, label = { Text("联系方式（选填）") }, singleLine = true, colors = fieldColors(), shape = ControlShape)
        SecondaryButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = !busy) { Text(if (image == null) "添加图片" else "更换图片") }
        if (image != null) TextButton(onClick = { image?.file?.delete(); image = null }, enabled = !busy) { Text("移除图片") }
        error?.let { Text(it, color = Terracotta) }
    }
}

@Composable
internal fun PeriodEntryEditor(entry: CycleEntry?, today: LocalDate, busy: Boolean, error: String?, close: () -> Unit,
                               title: String = "经期记录", saveLabel: String = "保存", canSubmit: Boolean = true,
                               initial: LocalDate = today, endingOnly: Boolean = false, note: JSONObject? = null,
                               active: Boolean = false, proposal: Boolean = false,
                               conflict: (LocalDate, LocalDate?, Boolean) -> CycleEntry? = { _, _, _ -> null },
                               openConflict: ((CycleEntry) -> Unit)? = null,
                               save: (JSONObject) -> Unit) {
    var startText by rememberSaveable { mutableStateOf((entry?.start ?: initial).toString()) }
    var endText by rememberSaveable { mutableStateOf(entry?.end?.toString().orEmpty()) }
    var unknown by rememberSaveable { mutableStateOf(entry?.let { it.endUnknown || it.end == null && !active } ?: !endingOnly) }
    var flow by rememberSaveable { mutableStateOf(note?.optString("flow").orEmpty()) }
    var pain by rememberSaveable { mutableStateOf(note?.optString("pain").orEmpty()) }
    var picker by rememberSaveable { mutableStateOf("") }
    val start = LocalDate.parse(startText)
    val end = endText.takeIf(String::isNotEmpty)?.let(LocalDate::parse)
    val overlaps = conflict(start, end, unknown)
    val valid = (end == null && !endingOnly) || (end != null && end >= start)
    EditorSheet(title, busy, valid && canSubmit && overlaps == null, close, saveLabel,
        save = {
            val payload = json("start" to startText, "end" to endText, "endUnknown" to (end == null && unknown))
            if (!proposal && !endingOnly) {
                if (flow != note?.optString("flow").orEmpty()) payload.put("flow", flow)
                if (pain != note?.optString("pain").orEmpty()) payload.put("pain", pain)
            }
            save(payload)
        }) {
        if (endingOnly) Text("开始日 · ${start.monthDayLabel()}", color = Muted)
        else DetailButton("开始日", start.monthDayLabel(), CalendarIcon, !busy) { picker = "start" }
        DetailButton("结束日", end?.monthDayLabel().orEmpty(), CalendarIcon, !busy) { picker = "end" }
        if (!endingOnly && end != null) TextButton(enabled = !busy, onClick = { endText = ""; unknown = true }) { Text("清除结束日") }
        if (!endingOnly && end == null) Segments(listOf(true, false), unknown, { unknown = it }, enabled = !busy) {
            if (it) "结束日未知" else "仍在经期"
        }
        if (end != null && end < start) Text("结束日须晚于或等于开始日", color = Terracotta)
        if (overlaps != null) {
            Text("与 ${overlaps.start.monthDayLabel()} 开始的经期重叠", color = Terracotta)
            if (openConflict != null) TextButton(onClick = { openConflict(overlaps) }) { Text("修改已有记录") }
        }
        if (!proposal && !endingOnly) ToolCard {
            DetailButton("流量", flow.ifBlank { "未记录" }, PeriodIcon, !busy) { picker = "flow" }
            DetailButton("痛经", pain.ifBlank { "未记录" }, enabled = !busy) { picker = "pain" }
        }
        error?.let { Text(it, color = Terracotta) }
    }
    if (picker == "start" || picker == "end") DateSheet(if (picker == "start") "开始日" else "结束日",
        if (picker == "start") start else end ?: if (endingOnly) start else today, max = today,
        min = if (picker == "end") start else null, preselect = !endingOnly || end != null,
        onDismiss = { picker = "" }) {
        if (picker == "start") {
            startText = it.toString()
            if (end != null && end < it) endText = ""
        } else endText = it.toString()
        picker = ""
    }
    if (picker in listOf("flow", "pain")) PeriodFieldEditor(picker, if (picker == "flow") flow else pain, busy, error,
        title = periodDayFieldLabel(picker, actual = true), close = { picker = "" }) {
        if (picker == "flow") flow = it else pain = it
        picker = ""
    }
}

@Composable
internal fun PeriodSharePreview(note: JSONObject?, entry: CycleEntry?, enabled: Boolean, busy: Boolean,
                                error: String?, close: () -> Unit, send: (List<String>) -> Unit) {
    var included by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val fields = if (note == null) emptyMap() else noteFields.filterKeys { note.optString(it).isNotBlank() }
    val preview = fields.filterKeys { it in included }
    EditorSheet("发送记录", busy, enabled && (note == null || preview.isNotEmpty()), close,
        saveLabel = "发送", save = { send(preview.keys.toList()) }) {
        Column {
            val date = note?.periodDate("day") ?: entry?.start
            Text(date?.monthDayLabel().orEmpty() + (entry?.end?.let { " 至 ${it.monthDayLabel()}" } ?: ""),
                style = MaterialTheme.typography.titleLarge)
        }
        if (note != null) for ((key, label) in fields) {
            val checked = key in included
            Surface(shape = ControlShape, color = if (checked) Blush else Paper) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled && !busy, role = Role.Checkbox) {
                    included = if (it) included + key else included - key
                }, verticalAlignment = Alignment.CenterVertically) {
                    val value = note.optString(key)
                    PeriodGlyph(key, value)
                    Text(label, Modifier.weight(1f).padding(start = 8.dp))
                    Text(value, Modifier.weight(1f).padding(end = 10.dp), color = Muted, textAlign = TextAlign.End)
                    Checkbox(checked, onCheckedChange = null, enabled = enabled && !busy)
                }
            }
        }
        if (!enabled) Text("共享已停止", color = Muted)
        error?.let { Text(it, color = Terracotta) }
    }
}
