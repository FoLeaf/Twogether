package app.couplespace.twogether

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.IOException

@Composable
internal fun AlbumOptions(values: List<String>, current: Int, choose: (Int) -> Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        values.forEachIndexed { index, text ->
            FilterChip(selected=current==index, onClick={choose(index)},label={Text(text)})
        }
    }
}

@Composable
internal fun AlbumSettings(repo: CoupleRepository, data: ScreenData, close: () -> Unit) {
    val modes = listOf("wifi","always","never")
    val limits = listOf(256,512,1024,2048)
    var mode by remember { mutableIntStateOf(modes.indexOf(repo.albumOption("auto")).coerceAtLeast(0)) }
    var sound by remember { mutableStateOf(repo.albumOption("sound") != "off") }
    var sort by remember { mutableIntStateOf(if (repo.albumOption("sort") == "upload") 1 else 0) }
    var limit by remember { mutableIntStateOf((repo.motionLimit() shr 20).toInt()) }
    val root = remember { repo.albumLocal().motionCache }
    var version by remember { mutableIntStateOf(0) }
    var size by remember { mutableLongStateOf(0L) }
    val pinned = remember(data.items("album"),version) { data.items("album").filter(repo::isOffline) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(version,limit) {
        size = withContext(Dispatchers.IO) {
            trimMediaCache(root,limit=repo.motionLimit())
            root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }
    PanelSheet("相册与存储",close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("实况自动播放")
            AlbumOptions(listOf("仅 Wi-Fi","始终","从不"),mode) {
                mode=it; repo.albumOption("auto",modes[it])
            }
            Toggle("手动播放声音",sound) { sound=it;repo.albumOption("sound",if(it) "on" else "off") }
            Text("相册排序")
            AlbumOptions(listOf("拍摄时间","上传时间"),sort) {
                sort=it; repo.albumOption("sort",if (it==1) "upload" else "capture")
            }
            Text("实况缓存上限")
            AlbumOptions(listOf("256 MiB","512 MiB","1 GiB","2 GiB"),limits.indexOf(limit)) {
                limit=limits[it];repo.albumOption("limit",limit.toString())
            }
            TextButton(enabled=size>0,onClick={
                scope.launch { withContext(Dispatchers.IO) { trimMediaCache(root,limit=0) };version++ }
            }) { Text("清理缓存  "+Formatter.formatShortFileSize(LocalContext.current,size)) }
            Text("离线保存  ${pinned.size} 项")
            pinned.forEach { row ->
                Row {
                    AlbumTile(repo,data,row,Modifier.size(56.dp))
                    TextButton(onClick={repo.unpinAlbum(row);version++}) { Text("移除离线副本") }
                }
            }
        }
    }
}

private suspend fun copyToFolder(context: Context, repo: CoupleRepository, row: JSONObject, tree: Uri) {
    val resolver = context.contentResolver
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    val file = repo.albumExport(row,"original")
    val mime = (imageExtensions + videoExtensions).entries.firstOrNull { it.value == file.extension }?.key
        ?: if (file.extension == "zip") "application/zip" else "application/octet-stream"
    val dest = DocumentsContract.createDocument(resolver,parent,mime,"${row.id}.${file.extension}") ?: throw IOException()
    try {
        file.inputStream().use { input -> (resolver.openOutputStream(dest) ?: throw IOException()).use { input.copyTo(it) } }
    } catch (e: Exception) {
        runCatching { DocumentsContract.deleteDocument(resolver,dest) }
        throw e
    } finally { if (file.parentFile == context.cacheDir) file.delete() }
}

@Composable
internal fun AlbumBatch(repo: CoupleRepository, rows: List<JSONObject>, owner: String?, exit: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val mine = rows.filter { it.optString("owner") == owner }
    var confirm by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun execute(selected: List<JSONObject>, action: suspend (JSONObject) -> Unit) {
        working=true
        scope.launch {
            try {
                var failures = 0
                for (row in selected) {
                    try { withContext(Dispatchers.IO) { action(row) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failures++ }
                }
                if (failures == 0) exit() else message="$failures 项未完成"
            } finally { working=false }
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) execute(rows) { copyToFolder(context,repo,it,tree) }
    }
    Column(Modifier.padding(horizontal=PageMargin)) {
        FlowRow {
            TextButton(enabled=!working,onClick=exit) { Text("取消 (${rows.size})") }
            TextButton(enabled=!working && rows.isNotEmpty(),onClick={folder.launch(null)}) { Text("保存") }
            TextButton(enabled=!working && rows.isNotEmpty(),onClick={execute(rows) { repo.pinAlbum(it) }}) { Text("离线") }
            if (mine.isNotEmpty()) TextButton(enabled=!working,onClick={confirm=true}) { Text("删除 (${mine.size})") }
        }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message,color=Terracotta)
    }
    if (confirm) ConfirmDialog("删除你上传的 ${mine.size} 项？",onDismiss={confirm=false}) {
        confirm=false
        execute(mine) { repo.remove("album",it.id) }
    }
}
