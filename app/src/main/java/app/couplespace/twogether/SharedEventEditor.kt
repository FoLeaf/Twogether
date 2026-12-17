package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private val scheduleFields = listOf("startDay", "endDay", "startTime", "endTime", "zone")
private val eventFields = listOf("title", "place", "notes") + scheduleFields

private fun eventValues(source: JSONObject) = JSONObject().apply {
    eventFields.forEach { put(it, source.optString(it)) }
}

internal fun JSONObject.eventOn(day: LocalDate): Boolean {
    val date = day.toString()
    val start = getString("startDay")
    val end = getString("endDay")
    return date in start..end && (date != end || end == start || optString("endTime") != "00:00")
}

internal fun JSONObject.eventTiming(includeDates: Boolean = false): String {
    val from = LocalDate.parse(getString("startDay"))
    val through = LocalDate.parse(getString("endDay"))
    val startTime = optString("startTime")
    val endTime = optString("endTime")
    val fromDate = from.monthDayLabel().takeIf { includeDates || from != through }.orEmpty()
    val dateAndTime = if (from == through) {
        val times = if (startTime.isEmpty()) "全天" else listOf(startTime, endTime).filter(String::isNotEmpty).joinToString("–")
        listOf(fromDate, times).filter(String::isNotEmpty).joinToString(" ")
    } else {
        "$fromDate $startTime".trimEnd() + " 至 " + "${through.monthDayLabel()} $endTime".trimEnd()
    }
    val zone = optString("zone")
    return if (zone.isNotEmpty() && zone != ZoneId.systemDefault().id) "$dateAndTime · $zone" else dateAndTime
}

@Composable
internal fun SharedEventSheet(repo: CoupleRepository, owner: String, draftKey: String, row: JSONObject?,
                              day: LocalDate, online: Boolean, close: (LocalDate?) -> Unit) {
    val scope = rememberCoroutineScope()
    val cached = remember(draftKey) { repo.calendarDrafts(owner)?.optJSONObject(draftKey) }
    var id by rememberSaveable(draftKey) { mutableStateOf(cached?.optString("id") ?: row?.id ?: newId()) }
    var mutation by rememberSaveable(draftKey) { mutableStateOf(cached?.optString("mutation") ?: newId()) }
    var revision by rememberSaveable(draftKey) { mutableIntStateOf(cached?.optInt("revision") ?: row?.optInt("revision") ?: 0) }
    var baseText by rememberSaveable(draftKey) {
        mutableStateOf((cached?.optJSONObject("base") ?: row?.let(::eventValues) ?: JSONObject()).toString())
    }
    var valuesText by rememberSaveable(draftKey) {
        mutableStateOf((cached?.optJSONObject("fields") ?: row?.let(::eventValues)
            ?: eventValues(json("startDay" to day.toString(), "endDay" to day.toString()))).toString())
    }
    val values = remember(valuesText) { JSONObject(valuesText) }
    val start = LocalDate.parse(values.getString("startDay"))
    val end = LocalDate.parse(values.getString("endDay"))
    val startTime = values.getString("startTime")
    val endTime = values.getString("endTime")
    var dateField by rememberSaveable { mutableStateOf("") }
    var timeField by rememberSaveable { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var incomingText by rememberSaveable { mutableStateOf<String?>(null) }
    var deleted by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable(draftKey) {
        mutableStateOf(start != end || values.getString("place").isNotEmpty() || values.getString("notes").isNotEmpty())
    }

    fun keep() = repo.saveCalendarDraft(owner, draftKey, json("id" to id, "mutation" to mutation, "revision" to revision,
        "base" to JSONObject(baseText), "fields" to JSONObject(valuesText)))

    fun change(vararg fields: Pair<String, String>) {
        valuesText = JSONObject(valuesText).apply { fields.forEach { (key, value) -> put(key, value) } }.toString()
        mutation = newId()
        error = null
        keep()
    }

    fun send(remove: Boolean = false) {
        working = true
        error = null
        if (!remove) keep()
        scope.launch {
            try {
                val payload = if (remove) json("revision" to revision)
                    else JSONObject(valuesText).put("revision", revision).put("mutation", mutation)
                repo.writeSharedEvent(id, payload, delete = remove)
                repo.saveCalendarDraft(owner, draftKey, null)
                close(start)
            } catch (failure: ServerError) {
                confirming = ""
                when (failure.status) {
                    409 -> incomingText = JSONObject(failure.detail).getJSONObject("current").toString()
                    404, 410 -> deleted = true
                    else -> error = if (remove) "删除失败，请重试" else "保存失败，草稿已保留"
                }
            } catch (_: IOException) {
                error = if (remove) "连接失败，请联网后重试" else "连接失败，草稿已保留"
            } finally {
                working = false
            }
        }
    }

    val timeError = start == end && endTime.isNotEmpty() && endTime <= startTime
    val valid = values.getString("title").isNotBlank() && !timeError
    EditorSheet(
        title = if (revision > 0) "编辑日程" else "添加日程",
        close = { close(null) }, working = working, closeLabel = "关闭",
        canSave = incomingText == null && !deleted && (!online || valid),
        saveLabel = if (online) "保存" else "保存草稿", error = error.takeIf { confirming.isEmpty() },
        save = {
            if (online) send() else {
                keep()
                close(start)
            }
        },
    ) {
        val focus = LocalFocusManager.current
        incomingText?.let { incoming ->
            val latest = JSONObject(incoming)
            ToolCard {
                Text("对方已修改这条日程", style = MaterialTheme.typography.titleMedium)
                Text(latest.getString("title"))
                Text(latest.eventTiming(includeDates = true), color = Muted)
                latest.optString("place").takeIf(String::isNotEmpty)?.let { Text(it) }
                latest.optString("notes").takeIf(String::isNotEmpty)?.let { Text(it) }
                SecondaryButton(onClick = {
                    val previous = JSONObject(baseText)
                    val merged = eventValues(latest)
                    val changed = eventFields.filter { previous.optString(it) != values.getString(it) }
                    val kept = if (changed.any { it in scheduleFields }) changed + scheduleFields else changed
                    kept.distinct().forEach { merged.put(it, values.getString(it)) }
                    valuesText = merged.toString()
                    baseText = eventValues(latest).toString()
                    revision = latest.getInt("revision")
                    mutation = newId()
                    incomingText = null
                    keep()
                }) { Text("合并并核对") }
            }
        }
        if (deleted) {
            ToolCard {
                Text("这条日程已删除")
                SecondaryButton(onClick = {
                    id = newId()
                    revision = 0
                    baseText = "{}"
                    mutation = newId()
                    deleted = false
                    keep()
                }) { Text("另存为新日程") }
            }
        }
        EventTextField("标题", values.getString("title"), 80, working) { change("title" to it) }
        DetailButton(if (expanded || start != end) "开始日期" else "日期", start.monthDayLabel(), CalendarIcon, !working) {
            focus.clearFocus()
            dateField = "startDay"
        }
        Toggle("全天", startTime.isEmpty(), !working) { allDay ->
            if (allDay) change("startTime" to "", "endTime" to "", "zone" to "")
            else change("startTime" to "09:00", "zone" to ZoneId.systemDefault().id)
        }
        if (startTime.isNotEmpty()) {
            DetailButton("开始时间", startTime, ClockIcon, !working) {
                focus.clearFocus()
                timeField = "startTime"
            }
            DetailButton("结束时间", endTime.ifEmpty { "添加" }, ClockIcon, !working) {
                focus.clearFocus()
                timeField = "endTime"
            }
            if (timeError) Text("结束时间须晚于开始时间", color = Terracotta)
            if (endTime.isNotEmpty()) TextButton(onClick = { change("endTime" to "") }, enabled = !working) {
                Text("清除结束时间")
            }
            values.getString("zone").takeIf { it != ZoneId.systemDefault().id }?.let { Text(it, color = Muted) }
        }
        TextButton(onClick = { expanded = !expanded }, enabled = !working) {
            Text(if (expanded) "收起选项" else "更多选项")
            Spacer(Modifier.width(4.dp))
            Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp))
        }
        if (expanded || start != end) {
            DetailButton("结束日期", end.monthDayLabel(), CalendarIcon, !working) {
                focus.clearFocus()
                dateField = "endDay"
            }
        }
        if (expanded) {
            EventTextField("地点", values.getString("place"), 160, working) { change("place" to it) }
            EventTextField("备注", values.getString("notes"), 2000, working, singleLine = false) { change("notes" to it) }
        }
        if (revision > 0 && online && incomingText == null && !deleted) {
            TextButton(onClick = { error = null; confirming = "delete" }, enabled = !working) {
                Text("删除日程", color = Terracotta)
            }
        }
        if ((cached != null || expanded) && repo.calendarDrafts(owner)?.has(draftKey) == true) {
            TextButton(onClick = { error = null; confirming = "discard" }, enabled = !working) {
                Text("丢弃草稿", color = Terracotta)
            }
        }
    }
    if (dateField.isNotEmpty()) {
        val starts = dateField == "startDay"
        DateSheet(if (starts) "开始日期" else "结束日期", if (starts) start else end,
            min = if (starts) null else start, onDismiss = { dateField = "" }) {
            if (starts) {
                val updatedEnd = if (start == end) it else maxOf(it, end)
                change("startDay" to it.toString(), "endDay" to updatedEnd.toString())
            } else change("endDay" to it.toString())
            dateField = ""
        }
    }
    if (timeField.isNotEmpty()) key(timeField) {
        val field = timeField
        val initial = if (field == "startTime") startTime else endTime.ifEmpty { startTime }
        EventTimeSheet(if (field == "startTime") "开始时间" else "结束时间", initial,
            close = { timeField = "" }) { time ->
            change(field to time)
            timeField = ""
        }
    }
    if (confirming.isNotEmpty()) {
        val remove = confirming == "delete"
        ConfirmDialog(if (remove) "删除这条共同日程？" else "丢弃这个草稿？",
            label = if (remove) "删除" else "丢弃", working = working, error = error,
            onDismiss = { confirming = ""; error = null }) {
            if (remove) send(remove = true) else {
                repo.saveCalendarDraft(owner, draftKey, null)
                close(null)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventTimeSheet(title: String, initial: String, close: () -> Unit, save: (String) -> Unit) {
    val state = rememberTimePickerState(initial.substringBefore(':').toInt(), initial.substringAfter(':').toInt(), true)
    var typing by rememberSaveable { mutableStateOf(false) }
    var hour by rememberSaveable { mutableStateOf(initial.substringBefore(':')) }
    var minute by rememberSaveable { mutableStateOf(initial.substringAfter(':')) }
    val enteredHour = hour.toIntOrNull()?.takeIf { it in 0..23 }
    val enteredMinute = minute.toIntOrNull()?.takeIf { it in 0..59 }
    val validInput = enteredHour != null && enteredMinute != null
    EditorSheet(title, working = false, canSave = !typing || validInput, close = close, saveLabel = "确定", save = {
        val selectedHour = if (typing) checkNotNull(enteredHour) else state.hour
        val selectedMinute = if (typing) checkNotNull(enteredMinute) else state.minute
        save(String.format(Locale.ROOT, "%02d:%02d", selectedHour, selectedMinute))
    }) {
        val focus = LocalFocusManager.current
        TextButton(onClick = {
            focus.clearFocus()
            if (typing) {
                enteredHour?.let { state.hour = it }
                enteredMinute?.let { state.minute = it }
            } else {
                hour = state.hour.toString().padStart(2, '0')
                minute = state.minute.toString().padStart(2, '0')
            }
            typing = !typing
        }) { Text(if (typing) "使用表盘" else "输入时间") }
        if (typing) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(hour, { if (it.length <= 2 && it.all(Char::isDigit)) hour = it },
                    Modifier.weight(1f), label = { Text("小时") }, singleLine = true,
                    isError = hour.isNotEmpty() && enteredHour == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors())
                OutlinedTextField(minute, { if (it.length <= 2 && it.all(Char::isDigit)) minute = it },
                    Modifier.weight(1f), label = { Text("分钟") }, singleLine = true,
                    isError = minute.isNotEmpty() && enteredMinute == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors())
            }
        } else TimePicker(state, Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun EventTextField(label: String, value: String, limit: Int, working: Boolean,
                           singleLine: Boolean = true, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= limit) change(it) }, Modifier.fillMaxWidth(), enabled = !working,
        label = { Text(label) }, singleLine = singleLine, colors = fieldColors(), shape = ControlShape)
}
