package app.couplespace.twogether

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.*

@Composable
internal fun ShareComposer(repo: CoupleRepository, close: () -> Unit, sent: (String) -> Unit,
                           desktop: Boolean = false, reply: String = "", initialTarget: String = "letter",
                           scheduled: () -> Unit = close) {
    val data by repo.state.collectAsStateWithLifecycle()
    val owner = data.session?.id ?: return
    val days = remember(data.records, desktop) { if (desktop) data.widgetDays(LocalDate.now()) else emptyList() }
    var target by rememberSaveable { mutableStateOf(initialTarget) }
    val linked = days.find { it.key == target }
    val original = data.items("messages").find { it.id == reply && !it.optBoolean("recalled") && it.optString("owner") != owner }
    var picking by remember { mutableStateOf("") }
    var later by rememberSaveable { mutableStateOf(false) }
    var date by rememberSaveable { mutableStateOf((linked?.day?.takeIf { it > LocalDate.now() } ?: LocalDate.now().plusDays(1)).toString()) }
    var time by rememberSaveable { mutableStateOf("08:00") }
    val due = LocalDateTime.parse("${date}T$time").atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    var body by rememberSaveable { mutableStateOf("") }
    var photos by rememberSaveable(stateSaver = attachmentsSaver) { mutableStateOf(emptyList<Attachment>()) }
    var loading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val photo = photos.firstOrNull()
    val draftId = rememberSaveable(body, due, target) { newId() }
    val valid = (body.isNotBlank() || photo != null) && (!later || body.length <= 240) &&
        (target == "letter" || linked != null)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            loading = true
            scope.launch {
                try {
                    error = attempt("无法读取所选照片") {
                        val staged = repo.stage(uri)
                        photo?.file?.delete()
                        photos = listOf(staged)
                    }
                } finally { loading = false }
            }
        }
    }
    val dismiss = {
        photo?.file?.delete()
        close()
    }
    fun submit(toDesktop: Boolean) {
        if (sending || loading || !valid) return
        if (later && due <= System.currentTimeMillis()) {
            error = "请选择未来的投递时间"
            return
        }
        sending = true
        scope.launch {
            try {
                error = if (later) attempt("定时投递失败，请检查日期后重试") {
                    repo.letters(owner, "PUT", draftId, json("body" to body.trim(), "due" to due, "desktopTarget" to target))
                    scheduled()
                } else attempt("分享未能加入发送队列，请重试") {
                    val id = repo.enqueue("share", body.trim(), reply = original?.id.orEmpty(), file = photo,
                        desktopPhoto = toDesktop && photo != null,
                        desktopTarget = if (toDesktop && (desktop || photo == null)) target else "", expectedOwner = owner)
                    photos = emptyList()
                    sent(id)
                }
            } finally { sending = false }
        }
    }
    ActionSheet(onDismiss = dismiss, dismissEnabled = !loading && !sending) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(when {
                !desktop -> "分享"
                later -> "定时情书"
                original != null -> "写回信"
                else -> "给对方的短笺"
            }, style = MaterialTheme.typography.titleLarge)
            original?.optString("body")?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = LetterStyle, maxLines = 2, color = Muted, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            if (desktop && (days.isNotEmpty() || target != "letter")) {
                DetailButton("关联日子", (linked?.title ?: if (target == "letter") "不关联" else "重新选择").take(10),
                    CalendarIcon, enabled = !sending) { picking = "target" }
            }
            OutlinedTextField(body, { if (it.length <= 8000) body = it }, Modifier.fillMaxWidth(),
                isError = later && body.length > 240,
                label = { Text(if (later) "情书  ${body.length}/240" else "想说的话") }, maxLines = 4, enabled = !sending, shape = ControlShape, colors = fieldColors())
            if (photo != null) {
                Photo(photo.file, "选中的照片", Modifier.fillMaxWidth().height(144.dp))
                TextButton(enabled = !sending && !loading, onClick = {
                    photo.file.delete()
                    photos = emptyList()
                    error = null
                }) { Text("移除照片") }
            } else if (!later) {
                SecondaryButton(enabled = !loading && !sending, onClick = { picker.launch("image/*") }) {
                    Text(if (loading) "正在读取照片" else "添加照片")
                }
            }
            if (desktop && photo == null) {
                Toggle("定时投递", later, enabled = !loading && !sending, icon = CalendarIcon) { later = it; error = null }
                if (later) {
                    DetailButton("投递日期", date, enabled = !sending) { picking = "date" }
                    DetailButton("投递时间", time, enabled = !sending) { picking = "time" }
                }
            }
            error?.let { Text(it, color = Terracotta, style = MaterialTheme.typography.bodySmall) }
            if (!desktop && valid) {
                SecondaryButton(onClick = { submit(true) }, enabled = !loading && !sending, modifier = Modifier.fillMaxWidth()) {
                    Icon(PictureIcon, null)
                    Spacer(Modifier.width(8.dp))
                    Text("发到对方桌面")
                }
            }
            PrimaryButton(enabled = !loading && valid, working = sending,
                modifier = Modifier.fillMaxWidth(), onClick = { submit(desktop) }) {
                Icon(ChatIcon, null)
                Spacer(Modifier.width(8.dp))
                Text(if (later) "设定投递" else if (desktop) "发到对方桌面" else "发送到聊天")
            }
            TextButton(enabled = !loading && !sending, onClick = dismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("取消") }
        }
    }
    when (picking) {
        "target" -> WidgetDayPicker(days, "不关联", { picking = "" }) { key ->
            target = key.ifBlank { "letter" }
            days.find { it.key == key }?.day?.takeIf { it > LocalDate.now() }?.let { date = it.toString() }
            picking = ""
        }
        "date" -> DateSheet("投递日期", LocalDate.parse(date), min = LocalDate.now(), onDismiss = { picking = "" }) {
            date = it.toString()
            picking = ""
        }
        "time" -> EventTimeSheet("投递时间", time, { picking = "" }) { time = it; picking = "" }
    }
}
