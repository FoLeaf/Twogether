package app.couplespace.twogether

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val usageTimeFormat = DateTimeFormatter.ofPattern("HH:mm")
private val usageDraftSaver = Saver<UsageOptions?, String>(
    save = { it?.json()?.toString() },
    restore = { UsageOptions.parse(JSONObject(it)) },
)
private fun Long.chinaTime() = Instant.ofEpochMilli(this).atOffset(beijingOffset)
private fun Long.clockLabel() = chinaTime().format(usageTimeFormat)

private fun usageLine(record: JSONObject): String {
    if (record.getString("kind") == "open") return "打开应用"
    val start = record.getLong("start")
    val end = record.getLong("end")
    val seconds = (end - start) / 1_000
    val length = if (seconds < 60) "$seconds 秒" else "${seconds / 60} 分钟"
    return "${start.clockLabel()}–${end.clockLabel()} · 使用 $length"
}

@Composable
internal fun UsagePreview(repo: CoupleRepository, owner: String, connected: Boolean) {
    var records by remember(owner) { mutableStateOf<List<JSONObject>>(emptyList()) }
    LaunchedEffect(owner, connected) {
        records = emptyList()
        while (connected) {
            var latest: List<JSONObject> = emptyList()
            attempt("用机预览未能更新") { latest = repo.usageTimeline(owner, preview = true)?.optJSONArray("events")?.objects().orEmpty() }
            records = latest
            delay(15_000)
        }
    }
    if (connected && records.isNotEmpty()) {
        HorizontalDivider(color = Line)
        Text("最近打开", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge, color = Ink)
        records.forEach { record ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val time = if (record.getString("kind") == "open") record.getLong("start") else record.getLong("end")
                Text(time.clockLabel(), color = Muted)
                Text(record.getString("label"), Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun UsageScreen(repo: CoupleRepository, owner: String, resumed: Boolean, back: () -> Unit) {
    val context = LocalContext.current
    var settings by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(owner, stateSaver = usageDraftSaver) { mutableStateOf<UsageOptions?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedDay by rememberSaveable { mutableStateOf<String?>(null) }
    var apps by remember(owner) { mutableStateOf<List<UsageApp>?>(null) }
    var options by remember(owner) { mutableStateOf(repo.localUsage(owner)) }
    var pending by remember(owner) { mutableStateOf(repo.usagePending(owner)) }
    var stopping by rememberSaveable(owner) { mutableStateOf(false) }
    var partner by remember(owner) { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var permissionError by remember { mutableStateOf<String?>(null) }
    var granted by remember { mutableStateOf(UsageSharing.allowed(context)) }
    val closeSettings = { settings = false; draft = null; query = "" }

    LaunchedEffect(resumed, owner) {
        if (!resumed) {
            partner = null
            return@LaunchedEffect
        }
        granted = UsageSharing.allowed(context)
        repo.scheduleUsage()
        apps = withContext(Dispatchers.IO) { UsageSharing.installed(context) }
        do {
            loadError = attempt("用机记录未能更新") { partner = repo.usageTimeline(owner) }
            if (loadError != null) partner = null
            options = repo.localUsage(owner)
            pending = repo.usagePending(owner)
            loading = false
            delay(if (pending) 3_000 else 10_000)
        } while (true)
    }

    fun submit(updated: UsageOptions) {
        stopping = options.active && !updated.active
        repo.stageUsage(owner, updated)
        options = repo.localUsage(owner)
        pending = repo.usagePending(owner)
        draft = null
    }

    ActionSheet(onDismiss = { if (settings) closeSettings() else back() }) {
        Column(Modifier.fillMaxWidth().then(if (settings) Modifier.imePadding() else Modifier)) {
            if (settings) {
                Header("分享设置", back = closeSettings)
                val defaultSelection = if (options.version == 0 && options.apps.isEmpty()) {
                    options.copy(apps = apps.orEmpty())
                } else options
                val selection = draft ?: defaultSelection
                val selected = selection.apps.mapTo(HashSet()) { it.name }
                val choices = (apps.orEmpty() + selection.apps).distinctBy { it.name }
                    .filter { it.label.contains(query, ignoreCase = true) || it.name.contains(query, ignoreCase = true) }
                val unselectedResults = choices.filterNot { it.name in selected }
                val changed = selection.opens != options.opens || selection.duration != options.duration ||
                    selected != options.apps.mapTo(HashSet()) { it.name }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(PageMargin),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        DetailButton("使用情况访问", if (granted) "已授权" else "未授权", PhoneIcon) {
                            permissionError = try {
                                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                null
                            } catch (_: ActivityNotFoundException) {
                                "无法打开使用情况访问设置"
                            }
                        }
                    }
                    permissionError?.let { message -> item { Text(message, color = Terracotta) } }
                    if (granted && apps != null && !loading) {
                        item {
                            ToolCard {
                                Toggle("打开应用", selection.opens) { draft = selection.copy(opens = it) }
                                HorizontalDivider(color = Line)
                                Toggle("使用时长", selection.duration) { draft = selection.copy(duration = it) }
                            }
                        }
                    }
                    if (pending) item {
                        ToolCard(color = Blush) {
                            if (stopping && !options.active) Text("本机已停止分享", style = MaterialTheme.typography.titleMedium)
                            Text("等待联网同步", color = Muted)
                        }
                    }
                    if (granted && (apps == null || loading)) item { CircularProgressIndicator() }
                    if (granted && apps != null && !loading) {
                        item {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(query, { query = it }, Modifier.weight(1f), label = { Text("搜索应用") },
                                    leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = ControlShape, colors = fieldColors())
                                TextButton(enabled = unselectedResults.isNotEmpty(), onClick = {
                                    draft = selection.copy(apps = selection.apps + unselectedResults)
                                }) { Text("全选") }
                            }
                            Text("已选 ${selected.size} 个应用", Modifier.padding(top = 8.dp), color = Muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (choices.isEmpty()) item { Text("未找到应用", color = Muted) }
                        items(choices, key = { it.name }) { app ->
                            val checked = app.name in selected
                            ToolCard {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .toggleable(checked, role = Role.Checkbox) { add ->
                                        val updated = if (add) selection.apps + app else selection.apps.filterNot { it.name == app.name }
                                        draft = selection.copy(apps = updated)
                                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ToolIcon(PhoneIcon)
                                    Text(app.label, Modifier.weight(1f))
                                    Checkbox(checked, onCheckedChange = null)
                                }
                            }
                        }
                    }
                }
                if (granted || options.active) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (options.active) SecondaryButton(
                            onClick = { submit(options.copy(opens = false, duration = false)) },
                            modifier = Modifier.weight(1f), destructive = true,
                        ) { Text("停止共享") }
                        if (granted) PrimaryButton(onClick = { submit(selection) }, enabled = !loading && selection.active && changed,
                            modifier = Modifier.weight(1f)) { Text(if (options.active) "保存共享范围" else "开始共享") }
                    }
                }
            } else {
                Header("屏幕时光", back = LocalSheetDismiss.current) {
                    TextButton(onClick = { settings = true }) { Text("分享设置") }
                }
                val today = LocalDate.parse(beijingToday())
                val day = selectedDay?.let(LocalDate::parse)?.coerceIn(today.minusDays(6), today) ?: today
                val timeline = partner
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(PageMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { Text("对方的屏幕时光", style = MaterialTheme.typography.titleLarge) }
                    when {
                        loading -> item { CircularProgressIndicator() }
                        loadError != null -> item { ToolCard { Text(loadError.orEmpty(), color = Terracotta) } }
                        timeline == null -> item {
                            ToolCard {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ToolIcon(PhoneIcon)
                                    Text("对方未共享用机记录", color = Muted)
                                }
                            }
                        }
                        else -> {
                            val last = timeline.optLong("updated")
                            if (last > 0) item { Text("更新于 ${last.chinaTime().toLocalDate().monthDayLabel()} ${last.clockLabel()}", color = Muted) }
                            item {
                                ToolCard {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(enabled = day > today.minusDays(6), onClick = { selectedDay = day.minusDays(1).toString() }) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "前一天")
                                        }
                                        Text(day.monthDayLabel(), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            style = MaterialTheme.typography.titleMedium)
                                        IconButton(enabled = day < today, onClick = { selectedDay = day.plusDays(1).toString() }) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "后一天")
                                        }
                                    }
                                }
                            }
                            val rows = timeline.optJSONArray("events")?.objects().orEmpty().filter { record ->
                                val moment = if (record.getString("kind") == "open") record.getLong("start") else record.getLong("end")
                                moment.chinaTime().toLocalDate() == day
                            }
                            if (rows.isEmpty()) item { Text("当天暂无用机记录", color = Muted) }
                            items(rows, key = { it.id }) { record ->
                                val moment = if (record.getString("kind") == "open") record.getLong("start") else record.getLong("end")
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(moment.clockLabel(), color = Muted)
                                    ToolIcon(PhoneIcon)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(record.getString("label"), style = MaterialTheme.typography.titleMedium)
                                        Text(usageLine(record), color = Muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                HorizontalDivider(Modifier.padding(top = 8.dp), color = Line)
                            }
                        }
                    }
                }
            }
        }
    }
}
