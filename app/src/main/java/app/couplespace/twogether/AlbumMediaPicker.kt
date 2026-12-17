package app.couplespace.twogether

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope

internal class AlbumMediaPicker {
    var importing by mutableStateOf(false)
        private set
    var items by mutableStateOf(emptyList<AlbumItem>())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var compressionUri by mutableStateOf<String?>(null)
        private set
    var originalSize by mutableStateOf(-1L)
        private set
    var compressionAttempt by mutableStateOf(0)
        private set
    var compressed by mutableStateOf(emptyList<Attachment>())
        private set
    var compressionError by mutableStateOf<String?>(null)
        private set
    private var bookId by mutableStateOf<String?>(null)
    private var askedLocation by mutableStateOf(false)
    val photoOnly get() = bookId != null
    fun pick(book: JSONObject? = null) {
        if (importing || items.isNotEmpty() || compressionUri != null) return
        bookId = book?.takeUnless { it.optBoolean("favorite") }?.id
        onPick()
    }

    var onPick: () -> Unit = {}
    var onLocationPermission: () -> Unit = {}

    fun selected(uris: List<Uri>, context: Context, repo: CoupleRepository, scope: CoroutineScope) {
        if (uris.isEmpty()) return
        importing = true
        error = null
        scope.launch {
            val dir = try { File(repo.albumLocal().albumJobs,newId()) }
                catch (_: IOException) { importing = false; error = "无法读取所选媒体"; return@launch }
            try {
                val single = uris.singleOrNull()
                if (single != null && context.contentResolver.getType(single)?.startsWith("video/") == true) {
                    originalSize = withContext(Dispatchers.IO) { mediaSize(context,single) }
                    if (originalSize > MAX_ATTACHMENT_BYTES) {
                        compressionUri = single.toString()
                        compressionError = null
                        return@launch
                    }
                }
                val (imported, failed) = withContext(Dispatchers.IO) { importAlbum(context,dir,uris) }
                if (imported.isEmpty()) {
                    dir.deleteRecursively()
                    error = "未找到可上传的照片或视频"
                } else {
                    if (failed > 0) error = "$failed 项无法读取，请检查格式或大小"
                    items = imported
                    if (imported.any { it.photo } && Build.VERSION.SDK_INT >= 29 && !askedLocation &&
                        ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        askedLocation = true
                        onLocationPermission()
                    }
                }
            } catch (_: IOException) { error = "无法读取所选媒体" }
            catch (_: SecurityException) { error = "无法访问所选媒体" }
            finally { importing = false }
        }
    }

    fun discardImport() {
        if (items.isEmpty()) return
        items.first().source.parentFile?.deleteRecursively()
        items = emptyList()
    }

    fun submitted() {
        items = emptyList()
    }

    fun clearCompression(discard: Boolean = true) {
        if (discard) compressed.forEach { it.file.delete() }
        compressionUri = null
        originalSize = -1L
        compressed = emptyList()
        compressionError = null
    }

    fun retryCompression() {
        compressionError = null
        compressionAttempt++
    }

    suspend fun prepareCompression(context: Context, repo: CoupleRepository) {
        val source = compressionUri ?: return
        if (compressed.isNotEmpty()) return
        val failure = attempt("视频压缩失败，请重试") {
            compressed = listOf(compressAlbumVideo(context,source.toUri(),repo.albumVideoFile()))
        }
        compressionError = failure?.let { "视频压缩失败，请重试" }
    }

    fun compressed(repo: CoupleRepository) {
        val preview = compressed.firstOrNull() ?: return
        val dir = File(repo.albumLocal().albumJobs,newId()).apply { mkdirs() }
        val file = File(dir,"${newId()}.mp4")
        if (!preview.file.renameTo(file)) preview.file.copyTo(file).also { preview.file.delete() }
        clearCompression(discard = false)
        items = listOf(AlbumItem(newId(),file,"video/mp4"))
    }

    fun destination(repo: CoupleRepository, openBook: JSONObject?): String? {
        if (openBook == null) return null
        return bookId?.takeIf { it == openBook.id }
    }

    fun destination(repo: CoupleRepository): String? {
        val id = bookId ?: return null
        val book = repo.state.value.items("photo_books").firstOrNull { it.id == id } ?: return null
        return if (book.optBoolean("favorite")) null else id
    }
}

private fun mediaSize(context: Context, uri: Uri) = context.contentResolver.query(
    uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use {
    if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
} ?: -1L

@Composable
internal fun rememberAlbumMediaPicker(repo: CoupleRepository): AlbumMediaPicker {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = remember { AlbumMediaPicker() }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val select = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        picker.selected(it,context,repo,scope)
    }
    androidx.compose.runtime.SideEffect {
        picker.onPick = {
            select.launch(PickVisualMediaRequest(if (picker.photoOnly) ActivityResultContracts.PickVisualMedia.ImageOnly
                else ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }
        picker.onLocationPermission = { location.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }
    }
    LaunchedEffect(picker.compressionUri,picker.compressionAttempt) {
        picker.prepareCompression(context,repo)
    }
    return picker
}
