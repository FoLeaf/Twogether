package app.couplespace.twogether

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun WidgetsScreen(repo: CoupleRepository, data: ScreenData, close: () -> Unit, openShare: (String) -> Unit) {
    val owner = data.session?.id ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    var paused by remember(owner) { mutableStateOf(DesktopPhotos.paused(context, owner)) }
    var updating by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by rememberSaveable(owner) { mutableStateOf(false) }
    var kind by rememberSaveable(owner) { mutableStateOf(WidgetKind.GARDEN) }
    var writing by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<Int?>(null) }
    var adding by rememberSaveable { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val days = remember(data.records, today) { data.widgetDays(today) }
    val dated = kind == WidgetKind.DATE || kind == WidgetKind.COUNTDOWN
    var previewSize by rememberSaveable(kind) { mutableIntStateOf(if (kind == WidgetKind.LETTER) 2 else 3) }
    val choices = days.filter { it.annual == (kind == WidgetKind.DATE) }
    val selected = remember(kind, revision) { DateWidgets.choice(context, owner, kind) }
    val card = remember(data, paused, revision, today, kind) { widgetCard(context, repo, data, kind, today, days, selected) }

    fun pin() {
        error = try {
            val provider = if (previewSize == 4) DateWidgets.miniProvider(kind) ?: kind.provider else kind.provider
            if (manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(ComponentName(context, provider), null, null)) null
            else if (android.os.Build.MANUFACTURER.lowercase() in setOf("oppo", "oneplus", "realme"))
                "长按桌面空白处，打开「卡片」或「插件」，在安卓小部件中查找「靠近点」"
            else "长按桌面空白处，在「小组件」中查找「靠近点」"
        } catch (_: IllegalStateException) { "桌面暂时无法添加小组件" }
          catch (_: SecurityException) { "请在系统设置中允许靠近点添加桌面小组件" }
    }

    PanelSheet("桌面小组件", close, action = {
        Row {
            TextButton(onClick = { pending = true }) { Text("待投递") }
            TextButton(onClick = { writing = if (dated) card.target else "letter" }) { Text("写信") }
        }
    }) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = PageMargin).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WidgetKind.entries.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { item ->
                        Surface(selected = item == kind, onClick = { kind = item; error = null },
                            shape = ControlShape, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            color = if (item == kind) Blush else Paper,
                            border = androidx.compose.foundation.BorderStroke(1.dp, if (item == kind) Rose else Line)) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(if (item == WidgetKind.LETTER) "短笺" else item.title,
                                    color = if (item == kind) SelectedInk else Ink, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            WidgetPreview(card, previewSize, dated) { previewSize = it; error = null }
            if (dated) {
                DetailButton("默认显示", if (selected.isBlank()) "最近的${kind.title}" else
                    choices.find { it.key == selected }?.title?.take(10) ?: "重新选择", CalendarIcon) { picking = 0 }
                if (choices.isNotEmpty()) {
                    DateWidgets.ids(context, kind).sorted().forEachIndexed { index, id ->
                        val key = remember(owner, kind, id, revision) { DateWidgets.choice(context, owner, kind, id) }
                        DetailButton("桌面${kind.title} ${index + 1}", if (key.isBlank()) "自动" else
                            choices.find { it.key == key }?.title?.take(9) ?: "重新选择") { picking = id }
                    }
                }
            }
            if (dated || kind == WidgetKind.AGENDA) {
                SecondaryButton(onClick = { adding = if (kind == WidgetKind.DATE) "date" else "new:${newId()}" },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (kind == WidgetKind.DATE) "新建纪念日" else "新建共同日程")
                }
            }
            if (card.shareId.isNotBlank()) {
                TextButton(onClick = { openShare(card.shareId) }) { Text("打开原消息") }
            }
            Toggle("暂停接收桌面分享", paused, !updating, icon = PictureIcon) { stop ->
                updating = true
                scope.launch {
                    try {
                        error = attempt("更新接收设置失败，请重试") {
                            if (!stop) repo.synchronize("messages")
                            DesktopPhotos.setPaused(context, repo.state.value, owner, stop)
                            paused = stop
                            revision++
                            DateWidgets.refresh(context)
                        }
                    } finally { updating = false }
                }
            }
            if (!paused && DesktopPhotos.latest(context, data) { true } != null) {
                TextButton(enabled = !updating, onClick = { clearing = true }) { Text("清空桌面分享", color = Terracotta) }
            }
        }
        error?.let { Text(it, Modifier.padding(horizontal = PageMargin), color = Terracotta) }
        PrimaryButton(onClick = ::pin, modifier = Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = 8.dp)) {
            Text("添加到桌面")
        }
    }
    if (pending) PanelSheet("待投递的信", { pending = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PendingLetters(repo, owner, revision)
        }
    }
    picking?.let { id ->
        WidgetDayPicker(choices, "自动显示最近的${kind.title}", { picking = null }) { key ->
            DateWidgets.choose(context, owner, kind, key, id)
            picking = null
            revision++
        }
    }
    if (adding == "date") DateEditor(repo, null) { adding = "" }
    else if (adding.isNotEmpty()) SharedEventSheet(repo, owner, adding, null, today.plusDays(1), data.connected) { adding = "" }
    if (clearing) ConfirmDialog("清空桌面上的短笺和照片？", "清空", { clearing = false }) {
        DesktopPhotos.clear(context, data, owner)
        DateWidgets.refresh(context)
        clearing = false
        revision++
    }
    writing?.let { target ->
        ShareComposer(repo, close = { writing = null }, sent = openShare, desktop = true, initialTarget = target,
            scheduled = { writing = null; revision++; pending = true })
    }
}

@Composable
private fun WidgetPreview(card: WidgetCard, size: Int, dated: Boolean, select: (Int) -> Unit) {
    val night = LocalNight.current
    val density = LocalDensity.current
    val dimensions = listOf(170 to 80, 170 to 170, 354 to 80, 354 to 170, 72 to 72)
    val (width, height) = dimensions[size]
    val frame = WidgetFrame(width, height, night, density.fontScale, mini = size == 4)
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, frame, card) {
        value = null
        value = withContext(Dispatchers.Default) { WidgetPainter(frame, card).render(density.density).asImageBitmap() }
    }
    Box(Modifier.fillMaxWidth().height(if (height > 100) 172.dp else 92.dp), contentAlignment = Alignment.Center) {
        image?.let { Image(it, card.description, Modifier.widthIn(max = width.dp).aspectRatio(width.toFloat() / height)) }
    }
    Segments(if (dated) listOf(4, 0, 1, 2, 3) else listOf(0, 1, 2, 3), size, select) {
        listOf("2×1", "2×2", "4×1", "4×2", "1×1")[it]
    }
}

@Composable
internal fun WidgetDayPicker(days: List<WidgetDay>, automatic: String, close: () -> Unit, select: (String) -> Unit) {
    PanelSheet("选择日子", close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(onClick = { select("") }, modifier = Modifier.fillMaxWidth()) { Text(automatic) }
            days.forEach { day ->
                DetailButton(day.title, day.day.toString()) { select(day.key) }
            }
        }
    }
}

@Composable
private fun PendingLetters(repo: CoupleRepository, owner: String, revision: Int) {
    var rows by remember(owner) { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var cancel by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(owner, revision, retry) {
        do {
            error = attempt("暂时无法读取待投递的信") { rows = repo.letters(owner).getJSONArray("items").objects() }
            if (rows.isNullOrEmpty() || error != null) break
            delay(30000)
        } while (true)
    }
    if (error != null) {
        TextButton(onClick = { retry++ }) { Text("加载失败，点击重试", color = Terracotta) }
    } else if (rows == null) CircularProgressIndicator()
    else if (rows!!.isEmpty()) Text("没有待投递的信", color = Muted)
    rows.orEmpty().forEach { row ->
        LetterCard {
            Text(Instant.ofEpochMilli(row.getLong("due")).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")), color = Muted)
            Text(row.getString("body"), style = LetterStyle, maxLines = 3, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { cancel = row.id }) { Text("取消投递", color = Terracotta) }
        }
    }
    cancel?.let { id ->
        ConfirmDialog("取消这封信的投递？", "取消投递", { cancel = null }, working = busy) {
            busy = true
            scope.launch {
                try {
                    error = attempt("取消失败，请刷新") { repo.letters(owner, "DELETE", id) }
                    cancel = null
                    if (error == null) retry++
                } finally { busy = false }
            }
        }
    }
}
