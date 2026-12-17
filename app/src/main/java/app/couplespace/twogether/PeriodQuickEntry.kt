package app.couplespace.twogether

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.LocalDate

@Composable
internal fun PeriodQuickEntry(
    day: LocalDate, today: LocalDate, note: JSONObject?, inPeriod: Boolean, focus: String,
    busy: Boolean, error: String?, close: () -> Unit, delete: () -> Unit,
    records: List<JSONObject>, manage: () -> Unit, combined: Boolean,
    save: (Map<String, String>, JSONObject?) -> Unit,
) {
    // Save the baseline as well as the draft so a retry never overwrites untouched fields.
    val initial = rememberSaveable(day.toString()) {
        HashMap(noteFields.keys.associateWith { note?.optString(it).orEmpty() })
    }
    var edits by rememberSaveable(day.toString()) { mutableStateOf<Map<String, String>>(initial) }
    var more by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    val fields = periodQuickFields(inPeriod, initial["flow"].orEmpty())
    val changes = periodChanges(initial, edits)
    var count by rememberSaveable { mutableIntStateOf(0) }
    var hour by rememberSaveable { mutableStateOf<Int?>(null) }
    var measure by rememberSaveable { mutableStateOf<String?>(null) }
    val id = rememberSaveable { newId() }
    val empty = edits.values.all { it.isBlank() } && count == 0
    EditorSheet(if (day == today) "今天 · ${day.monthDayLabel()}" else day.monthDayLabel(),
        busy, changes.isNotEmpty() || count > 0, close, saveLabel = "保存记录", closeLabel = "关闭",
        save = {
            if (empty) confirming = true
            else save(changes, if (count == 0) null else json("id" to id, "count" to count, "hour" to hour, "measure" to measure))
        }, error = error) {
        fun update(field: String, value: String) {
            edits = edits + (field to if (edits[field] == value) "" else value)
        }
        for (field in fields) {
            QuickOptions(field, edits[field].orEmpty(), inPeriod, focus == field, !busy) { update(field, it) }
            if (field != fields.last()) HorizontalDivider(color = Line)
        }
        HorizontalDivider(color = Line)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Favorite, null, Modifier.size(22.dp), tint = Terracotta)
            Text("爱爱", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
            if (records.isNotEmpty() || !combined) TextButton(enabled = !busy, onClick = manage) {
                Text(if (records.isEmpty()) "添加记录" else "已记录 ${records.sumOf { it.optInt("count") }} 次 · 管理")
            }
        }
        if (combined && records.isEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (n in 1..4) FilterChip(selected = if (n == 4) count >= n else count == n,
                    onClick = { count = if (n == count || n == 4 && count > 4) 0 else n },
                    enabled = !busy, label = { Text(if (n == 4) "4+" else "$n 次") },
                    leadingIcon = { Icon(Icons.Filled.Favorite, null, Modifier.size(16.dp), tint = Terracotta) })
            }
            if (count > 0) {
                if (count >= 4) PeriodNumberWheel(4..99, count, "次") { count = it }
                var pickingHour by rememberSaveable { mutableStateOf(false) }
                DetailButton("时间", hour?.let { "%02d:00".format(it) } ?: "选填", ClockIcon, !busy) {
                    pickingHour = !pickingHour
                }
                if (pickingHour) {
                    PeriodNumberWheel(0..23, hour ?: java.time.LocalTime.now(beijingOffset).hour, "时") { hour = it }
                    TextButton(onClick = { hour = null; pickingHour = false }, enabled = !busy) { Text("清除时间") }
                }
                MeasureOptions(measure, !busy) { measure = it }
            }
        }
        TextButton(onClick = { more = !more }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
            Text("更多记录", Modifier.weight(1f))
            Icon(if (more) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
        }
        if (more) {
            QuickOptions("spotting", edits["spotting"].orEmpty(), inPeriod, false, !busy) { update("spotting", it) }
            if (inPeriod || initial["performance"].orEmpty().isNotBlank()) {
                QuickOptions("performance", edits["performance"].orEmpty(), inPeriod, false, !busy) { update("performance", it) }
            }
            if (note != null) TextButton(onClick = { confirming = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("删除当天身体记录", color = Terracotta)
            }
        }
    }
    if (confirming) ConfirmDialog(if (records.isEmpty()) "删除当天身体记录？" else "删除当天身体记录？爱爱记录会保留。", onDismiss = { confirming = false }, working = busy, error = error, confirm = delete)
}

@Composable
private fun QuickOptions(field: String, current: String, inPeriod: Boolean, focused: Boolean,
                         enabled: Boolean, choose: (String) -> Unit) {
    val options = periodLevels.getValue(field)
    Text(periodDayFieldLabel(field, inPeriod), color = if (focused) Rose else Ink, style = MaterialTheme.typography.titleMedium)
    if (current.isNotBlank() && current !in options) {
        TextButton(onClick = { choose(current) }, enabled = enabled) { Text("已有记录 · $current　清除") }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (option in options) {
            val active = current == option
            Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(ControlShape)
                .then(if (active) Modifier.background(Blush).border(1.5.dp, Rose, ControlShape) else Modifier)
                .clickable(enabled = enabled, role = Role.Checkbox) { choose(option) }
                .semantics { selected = active }.padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                PeriodGlyph(field, option, 36.dp)
                Text(option, fontSize = 13.sp, lineHeight = 19.sp, color = if (active) SelectedInk else Muted,
                    textAlign = TextAlign.Center, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}
