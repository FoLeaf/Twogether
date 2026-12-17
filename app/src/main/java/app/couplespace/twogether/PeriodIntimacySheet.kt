package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

private enum class IntimacyPanel { LIST, EDIT, DATE, HOUR, COUNT, SHARE, DELETE }

private fun JSONObject.intimacyHour(): Int? = if (isNull("hour")) null else getInt("hour")

@Composable
internal fun PeriodIntimacySheet(day: LocalDate, today: LocalDate, records: List<JSONObject>, sharing: Boolean,
                                 busy: Boolean, error: String?, close: () -> Unit, clearError: () -> Unit,
                                 save: (String, JSONObject) -> Unit, share: (String) -> Unit,
                                 delete: (String, () -> Unit) -> Unit) {
    var panel by rememberSaveable { mutableStateOf(if (records.isEmpty()) IntimacyPanel.EDIT else IntimacyPanel.LIST) }
    var id by rememberSaveable { mutableStateOf(newId()) }
    var date by rememberSaveable { mutableStateOf(day.toString()) }
    var hour by rememberSaveable { mutableStateOf<Int?>(null) }
    var count by rememberSaveable { mutableIntStateOf(1) }
    var measure by rememberSaveable { mutableStateOf<String?>(null) }
    var month by rememberSaveable { mutableStateOf(YearMonth.from(day).toString()) }
    var selection by rememberSaveable { mutableIntStateOf(0) }
    val record = records.firstOrNull { it.id == id }

    fun show(target: IntimacyPanel) {
        clearError()
        panel = target
    }
    fun edit(existing: JSONObject?) {
        id = existing?.id ?: newId()
        date = existing?.optString("day") ?: day.toString()
        hour = existing?.intimacyHour()
        count = existing?.optInt("count") ?: 1
        measure = existing?.optString("measure")?.takeIf { it in intimacyMeasures }
        show(IntimacyPanel.EDIT)
    }
    fun back() {
        when (panel) {
            IntimacyPanel.DATE, IntimacyPanel.HOUR, IntimacyPanel.COUNT -> show(IntimacyPanel.EDIT)
            IntimacyPanel.EDIT -> if (records.isEmpty()) close() else show(IntimacyPanel.LIST)
            IntimacyPanel.SHARE, IntimacyPanel.DELETE -> show(IntimacyPanel.LIST)
            IntimacyPanel.LIST -> close()
        }
    }

    ActionSheet(close, dismissEnabled = !busy) {
        key(panel) {
            if (panel == IntimacyPanel.LIST) {
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(PageMargin),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("爱爱", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                            TextButton(onClick = { edit(null) }, enabled = !busy) { Text("新增") }
                        }
                    }
                    if (records.isEmpty()) item { Text("当天暂无记录", color = Muted) }
                    items(records, key = { it.id }) { item ->
                        ToolCard {
                            val time = item.intimacyHour()?.let { "%02d:00 · ".format(it) }.orEmpty()
                            Text("$time${item.optInt("count")} 次", style = MaterialTheme.typography.titleMedium)
                            intimacyMeasures[item.optString("measure")]?.let { Text(it, color = Muted) }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { edit(item) }, enabled = !busy) { Text("编辑") }
                                if (sharing) TextButton(onClick = { id = item.id; show(IntimacyPanel.SHARE) }, enabled = !busy) {
                                    Text("发到聊天")
                                }
                                TextButton(onClick = { id = item.id; show(IntimacyPanel.DELETE) }, enabled = !busy) {
                                    Text("删除", color = Terracotta)
                                }
                            }
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val heading = when (panel) {
                        IntimacyPanel.EDIT -> if (record == null) "爱爱" else "编辑爱爱"
                        IntimacyPanel.DATE -> "日期"
                        IntimacyPanel.HOUR -> "时间"
                        IntimacyPanel.COUNT -> "次数"
                        IntimacyPanel.SHARE -> "发送爱爱记录"
                        IntimacyPanel.DELETE -> "删除这条爱爱记录？"
                        IntimacyPanel.LIST -> "爱爱"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (panel == IntimacyPanel.COUNT || panel == IntimacyPanel.EDIT)
                            Icon(Icons.Filled.Favorite, null, tint = Terracotta)
                        Text(heading, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    }
                    when (panel) {
                        IntimacyPanel.EDIT -> {
                            DetailButton("日期", LocalDate.parse(date).monthDayLabel(), CalendarIcon, !busy) {
                                month = YearMonth.from(LocalDate.parse(date)).toString()
                                show(IntimacyPanel.DATE)
                            }
                            val time = hour?.let { "%02d:00".format(it) } ?: "未填写"
                            DetailButton("时间", time, ClockIcon, !busy) {
                                selection = hour ?: LocalTime.now(beijingOffset).hour
                                show(IntimacyPanel.HOUR)
                            }
                            DetailButton("次数", "$count 次", Icons.Filled.Favorite, enabled = !busy) {
                                selection = count
                                show(IntimacyPanel.COUNT)
                            }
                            MeasureOptions(measure, !busy) { measure = it; clearError() }
                            error?.let { Text(it, color = Terracotta) }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SecondaryButton(onClick = ::back, modifier = Modifier.weight(1f), enabled = !busy) { Text("取消") }
                                PrimaryButton(onClick = {
                                    save(id, json("day" to date, "hour" to hour, "count" to count, "measure" to measure))
                                }, modifier = Modifier.weight(1f), working = busy) { Text("保存") }
                            }
                        }
                        IntimacyPanel.DATE -> {
                            MonthCalendar(today, LocalDate.parse(date), YearMonth.parse(month), emptySet(), null, max = today,
                                move = { month = it.toString() }, select = {
                                    date = it.toString()
                                    back()
                                })
                            TextButton(onClick = ::back) { Text("返回") }
                        }
                        IntimacyPanel.HOUR, IntimacyPanel.COUNT -> {
                            val pickingHour = panel == IntimacyPanel.HOUR
                            PeriodNumberWheel(if (pickingHour) 0..23 else 1..99, selection, if (pickingHour) "时" else "次") {
                                selection = it
                            }
                            if (pickingHour && hour != null) TextButton(onClick = { hour = null; back() }) {
                                Text("清除时间")
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SecondaryButton(onClick = ::back, modifier = Modifier.weight(1f)) { Text("取消") }
                                PrimaryButton(onClick = {
                                    if (pickingHour) hour = selection else count = selection
                                    back()
                                }, modifier = Modifier.weight(1f)) { Text("确定") }
                            }
                        }
                        IntimacyPanel.SHARE, IntimacyPanel.DELETE -> {
                            val sending = panel == IntimacyPanel.SHARE
                            if (sending) record?.periodDate("day")?.let { Text(it.monthDayLabel(), color = Muted) }
                            error?.let { Text(it, color = Terracotta) }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SecondaryButton(onClick = ::back, modifier = Modifier.weight(1f), enabled = !busy) { Text("取消") }
                                PrimaryButton(onClick = {
                                    if (sending) share(id) else delete(id) { show(IntimacyPanel.LIST) }
                                }, modifier = Modifier.weight(1f), working = busy, destructive = !sending,
                                    enabled = record != null && (!sending || sharing)) {
                                    Text(if (sending) "发送" else "删除")
                                }
                            }
                        }
                        IntimacyPanel.LIST -> Unit
                    }
                }
            }
        }
    }
}

@Composable
internal fun MeasureOptions(measure: String?, enabled: Boolean, choose: (String?) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Lock, null, Modifier.size(20.dp), tint = Rose)
        Text("避孕措施", style = MaterialTheme.typography.titleMedium)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in intimacyMeasures) {
            val selected = measure == value
            FilterChip(selected = selected, enabled = enabled, onClick = { choose(if (selected) null else value) },
                leadingIcon = if (!selected) null else ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }),
                label = { Text(label) })
        }
    }
}
