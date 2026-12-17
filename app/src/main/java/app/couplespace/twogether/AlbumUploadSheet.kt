package app.couplespace.twogether

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.*

@Composable
internal fun AlbumUploadSheet(repo: CoupleRepository, initial: List<AlbumItem>, bookId: String? = null, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<String?>(null) }
    val live = items.filter { it.video != null }
    val sounds = live.filter { it.keepMotion && it.sound }
    val movies = items.filter { it.mime == "video/quicktime" }
    val dir = initial.first().source.parentFile!!
    fun dismiss() {
        if (!busy) {
            dir.deleteRecursively()
            close()
        }
    }
    PanelSheet("已选择 ${items.size} 项", close = ::dismiss, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().padding(horizontal=PageMargin)) {
            LazyColumn(Modifier.weight(1f,fill=false)) {
                if (live.size > 1) item {
                    Toggle(if (live.map { it.keepMotion }.distinct().size > 1) "保留实况 · 部分" else "保留实况",
                        live.all { it.keepMotion },!busy) { checked -> items = items.map { it.copy(keepMotion=checked) } }
                    if (sounds.isNotEmpty()) Toggle(if (sounds.map { it.keepSound }.distinct().size > 1) "保留声音 · 部分" else "保留声音",
                        sounds.all { it.keepSound },!busy) { checked -> items = items.map { it.copy(keepSound=checked) } }
                }
                itemsIndexed(items, key={_,item -> item.id}) { index, item ->
                    fun change(new: AlbumItem) { items = items.map { if (it.id == item.id) new else it } }
                    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                        if (item.photo) AsyncImage(privatePhotoRequest(item.source),"照片 ${index+1}",
                            Modifier.size(80.dp),contentScale=ContentScale.Crop)
                        else AlbumVideoThumb(item.source,Modifier.size(80.dp))
                        Column(Modifier.weight(1f).padding(start=12.dp)) {
                            if (item.video != null) {
                                Toggle("保留实况",item.keepMotion,!busy) { change(item.copy(keepMotion=it)) }
                                if (item.keepMotion && item.sound) Toggle("保留声音",item.keepSound,!busy) {
                                    change(item.copy(keepSound=it))
                                }
                                if (!item.embedded) TextButton(enabled=!busy,onClick={
                                    change(item.copy(video=null,sound=false))
                                    items = items + AlbumItem(item.video.nameWithoutExtension,item.video,"video/quicktime")
                                }) { Text("取消配对") }
                            } else {
                                Text(if (item.photo) "照片 ${index+1}" else "视频 ${index+1}")
                                if (item.photo && movies.isNotEmpty()) {
                                    TextButton(enabled=!busy,onClick={ pairing = if (pairing == item.id) null else item.id }) { Text("配对视频") }
                                    if (pairing == item.id) movies.forEach { movie ->
                                        TextButton(enabled=!busy,onClick={
                                            busy = true
                                            scope.launch {
                                                try {
                                                    val paired = withContext(Dispatchers.IO) { item.pair(movie.source) }
                                                    change(paired)
                                                    items = items - movie
                                                    pairing = null
                                                    error = null
                                                } catch (_: Exception) { error = "无法配对，请检查视频和文件大小" }
                                                finally { busy = false }
                                            }
                                        }) { Text("视频 ${items.indexOf(movie)+1}") }
                                    }
                                }
                            }
                        }
                        if (items.size > 1) TextButton(enabled=!busy,onClick={items = items - item}) { Text("移除") }
                    }
                }
            }
            error?.let { Text(it,color=Terracotta) }
            PrimaryButton(enabled=!busy, modifier=Modifier.fillMaxWidth(), onClick={
                busy=true
                scope.launch {
                    try {
                        val oversized = items.firstOrNull { it.video == null &&
                            it.source.length() > if (it.photo) MAX_RECORD_PHOTO_BYTES else MAX_ATTACHMENT_BYTES }
                        if (oversized != null) {
                            error = if (oversized.photo) "普通照片超过 64 MiB" else "请单独选择超过 20 MiB 的视频进行压缩"
                        } else {
                            repo.albumTasks.submit(items,bookId)
                            close()
                        }
                    } catch (_: Exception) { error="无法加入上传队列，请重试" }
                    finally { busy=false }
                }
            }) { Text("上传 ${items.size} 项") }
        }
    }
}

@Composable
internal fun AlbumTaskBar(repo: CoupleRepository, status: BatchStatus) {
    val scope = rememberCoroutineScope()
    var details by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    if (status.count == 0) return
    val done = status.done == status.count
    if (done && status.skipped == 0) return
    val text = when {
        done -> "已上传 ${status.done-status.skipped} 项，跳过 ${status.skipped} 项重复内容"
        status.paused -> "已暂停"
        status.active -> "正在上传"
        status.failed > 0 -> "${status.failed} 项上传失败"
        else -> "等待上传"
    }
    Row(Modifier.fillMaxWidth().clickable(enabled=!done) {details = !details}.padding(vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(if (done) text else "$text  ${status.done} / ${status.count}",Modifier.weight(1f))
        if (!done) TextButton(onClick={scope.launch { repo.albumTasks.control(false,status.active) }}) {
            Text(if (status.active) "暂停" else if (status.failed > 0) "重试" else "继续")
        }
    }
    if (details && !done) {
        val progress by repo.uploads.collectAsState()
        LazyColumn(Modifier.heightIn(max=220.dp)) {
            items(status.details,key={it.id}) { entry ->
                val fraction = progress[entry.id]
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)) {
                    Text(entry.title,Modifier.weight(1f))
                    Text(if (fraction == null) entry.state else "${(fraction*100).toInt()}%",color=Muted)
                }
            }
        }
        TextButton(onClick={confirm=true}) { Text("取消上传",color=Terracotta) }
    }
    if (confirm) ConfirmDialog("取消未完成的上传？","取消上传",onDismiss={confirm=false}) {
        confirm=false
        scope.launch { repo.albumTasks.control(true,true) }
    }
}
