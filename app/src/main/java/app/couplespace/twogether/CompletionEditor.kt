package app.couplespace.twogether

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

@Composable
internal fun CompletionEditor(repo: CoupleRepository, data: ScreenData, item: JSONObject, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val alreadyCompleted = item.optBoolean("completed")
    var day by rememberSaveable(item.id) { mutableStateOf(item.optString("completionDay")) }
    var place by rememberSaveable(item.id) { mutableStateOf(item.optString("completionPlace")) }
    var notes by rememberSaveable(item.id) { mutableStateOf(item.optString("completionNotes")) }
    var kept by rememberSaveable(item.id) { mutableStateOf(item.optBoolean("completionKept")) }
    var staged by rememberSaveable(item.id, stateSaver = attachmentsSaver) { mutableStateOf(emptyList<Attachment>()) }
    var removeMedia by rememberSaveable(item.id) { mutableStateOf(false) }
    var selectingDate by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val media = staged.firstOrNull()?.file ?: if (removeMedia) null else mediaAt(repo, data, "checklist", item, "completionMedia",size=AlbumSize.TILE)
    val mediaExists = staged.isNotEmpty() || !removeMedia && item.filenames("completionMedia").isNotEmpty()

    fun process(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { error = attempt("完成记录未能更新，请重试", action) }
            finally { busy = false }
        }
    }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) process {
            val next = repo.stage(uri)
            staged.forEach { repo.discardMedia("checklist", item.id, it.file) }
            staged = listOf(next)
            removeMedia = false
        }
    }
    val video = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            error = null
            scope.launch {
                try {
                    val next = repo.stageVideo(uri)
                    staged.forEach { repo.discardMedia("checklist", item.id, it.file) }
                    staged = listOf(next)
                    removeMedia = false
                } catch (_: OversizeAlbumVideo) {
                    error = "视频超过 20 MiB"
                } catch (_: java.io.IOException) {
                    error = "无法读取视频"
                } finally {
                    busy = false
                }
            }
        }
    }

    EditorSheet("完成记录", busy, true, close = { staged.forEach { repo.discardMedia("checklist", item.id, it.file) }; close() },
        saveLabel = if (alreadyCompleted) "保存" else "标记完成", save = {
            process {
                val changes = json("completed" to true, "completionDay" to day, "completionPlace" to place.trim(),
                    "completionNotes" to notes.trim(), "completionKept" to kept)
                if (removeMedia && staged.isEmpty()) changes.put("completionMedia", "")
                repo.save("checklist", changes, item.id, field = "completionMedia", files = staged)
                close()
            }
        }) {
        ToolCard {
            Text("主题", style = MaterialTheme.typography.labelLarge, color = Muted)
            Text(item.optString("title"), style = MaterialTheme.typography.titleMedium)
        }
        DetailButton("日期", day.takeIf(String::isNotBlank)?.let { LocalDate.parse(it).monthDayLabel() }.orEmpty(), CalendarIcon,
            enabled = !busy) { selectingDate = true }
        if (day.isNotEmpty()) TextButton(enabled = !busy, onClick = { day = "" }) { Text("清除日期") }
        OutlinedTextField(place, { if (it.length <= 120) place = it }, Modifier.fillMaxWidth(),
            label = { Text("地点") }, leadingIcon = { Icon(Icons.Outlined.LocationOn, null) },
            colors = fieldColors(), shape = ControlShape, singleLine = true, enabled = !busy)
        OutlinedTextField(notes, { if (it.length <= 4000) notes = it }, Modifier.fillMaxWidth(),
            label = { Text("记一笔") }, colors = fieldColors(), shape = ControlShape, minLines = 2, maxLines = 5, enabled = !busy)
        if (media != null) CompletionMedia(media, Modifier.fillMaxWidth().height(136.dp)) { preview = true }
        else if (mediaExists) TextButton({ preview = true }) { Text("查看附件") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = { photo.launch("image/*") }) { Text("添加照片") }
            TextButton(enabled = !busy, onClick = { video.launch(arrayOf("video/*")) }) { Text("添加视频") }
            if (mediaExists) TextButton(enabled = !busy, onClick = {
                staged.forEach { repo.discardMedia("checklist", item.id, it.file) }
                staged = emptyList()
                removeMedia = true
            }) { Text("移除媒体") }
        }
        HorizontalDivider(color = Line)
        Toggle("收藏到回忆", kept, !busy) { kept = it }
        if (alreadyCompleted) TextButton(onClick = { deleting = true }, enabled = !busy) {
            Text("删除完成记录", color = Terracotta)
        }
        error?.let { Text(it, color = Terracotta) }
    }
    if (selectingDate) DateSheet("完成日期", day.takeIf(String::isNotBlank)?.let(LocalDate::parse) ?: LocalDate.now(),
        max = LocalDate.now(), onDismiss = { selectingDate = false }) { day = it.toString(); selectingDate = false }
    if (preview && staged.isEmpty()) {
        if (item.refs().isEmpty() && item.filenames("completionMedia").any(::isAlbumVideo)) {
            val local = mediaAt(repo,data,"checklist",item,"completionMedia")
            if (local != null) AlbumVideoViewer(local, { preview=false }, "完成视频")
            else FullPage({ preview=false }) { Header("正在加载视频", back={ preview=false }) }
        } else if (item.filenames("completionMedia").any(::isAlbumVideo)) {
            val source = remember(item.id,data.session?.id) {
                { repo.videoSource("checklist",item) ?: throw java.io.IOException() }
            }
            AlbumVideoViewer(repo.mediaFile("checklist",item,"completionMedia"), { preview=false }, "完成视频", source)
        } else CloudPhotoViewer(repo, data, "checklist", item, "completionMedia", 0, { preview = false })
    } else if (preview && media != null) {
        if (isAlbumVideo(media.name)) AlbumVideoViewer(media, close = { preview = false }, caption = "完成视频")
        else PhotoViewer(media, data.glass, close = { preview = false })
    }
    if (deleting) ConfirmDialog("删除完成记录？", onDismiss = { deleting = false }, working = busy, error = error) {
        process {
            repo.save("checklist", json("completed" to false), item.id)
            staged.forEach { repo.discardMedia("checklist", item.id, it.file) }
            close()
        }
    }
}

internal fun keptChecklistCompletions(rows: List<JSONObject>) = rows.asReversed()
    .filter { it.optBoolean("completed") && it.optBoolean("completionKept") }

@Composable
internal fun CompletionMemory(repo: CoupleRepository, data: ScreenData, item: JSONObject, open: () -> Unit) {
    Surface(shape = Panel, color = Paper) {
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open)) {
            mediaAt(repo, data, "checklist", item, "completionMedia",size=AlbumSize.TILE)?.let {
                CompletionMedia(it, Modifier.fillMaxWidth().aspectRatio(1.7f))
            }
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(item.optString("title"), style = MaterialTheme.typography.titleMedium)
                val date = item.optString("completionDay").takeIf(String::isNotBlank)?.let { LocalDate.parse(it).monthDayLabel() }
                val caption = listOfNotNull(date, item.optString("completionPlace").takeIf(String::isNotBlank)).joinToString(" · ")
                if (caption.isNotBlank()) Text(caption, color = Muted)
                item.optString("completionNotes").takeIf(String::isNotBlank)?.let { Text(it, maxLines = 3) }
            }
        }
    }
}

@Composable
private fun CompletionMedia(file: File, modifier: Modifier, open: (() -> Unit)? = null) {
    if (isAlbumVideo(file.name) && !file.name.startsWith("480x480f_")) AlbumVideoThumb(file, modifier, open)
    else Photo(file, "完成记录照片", modifier, onClick = open)
}
