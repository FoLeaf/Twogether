package app.couplespace.twogether

import android.net.Uri
import androidx.core.net.toUri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal enum class RecordTab(val label: String, val collection: String, val addLabel: String) {
    JOURNAL("日记", "journals", "写日记"),
    ALBUM("图库", "album", "添加照片或视频"),
    BOOKS("精选集", "photo_books", "新建相簿"),
    DATES("特别日", "dates", "添加特别日"),
}

internal val attachmentsSaver = listSaver<List<Attachment>, String>(
    save = { attachments -> attachments.flatMap { listOf(it.name, it.mime, it.file.path) } },
    restore = { fields -> fields.chunked(3).map { Attachment(it[0], it[1], File(it[2])) } },
)

@Composable
internal fun RecordsScreen(repo: CoupleRepository, data: ScreenData, active: Boolean = true) {
    val owner = data.session?.id ?: return
    var selection by rememberSaveable { mutableStateOf(RecordTab.JOURNAL) }
    var linkDay by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var savedEntry by rememberSaveable { mutableStateOf<String?>(null) }
    var journalSource by rememberSaveable { mutableStateOf<String?>(null) }
    var journalDay by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var locate by remember { mutableStateOf<LocalDate?>(null) }
    var openJournal by rememberSaveable { mutableStateOf<String?>(null) }
    var journalDetail by rememberSaveable { mutableStateOf<String?>(null) }
    var openDate by rememberSaveable { mutableStateOf<String?>(null) }
    var browsing by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
    var albumView by remember { mutableStateOf<AlbumSelection?>(null) }
    var deleting by remember { mutableStateOf<Pair<RecordTab, JSONObject>?>(null) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    val restoredDraft = remember(owner) { repo.albumDraft() }
    var albumAttachments by rememberSaveable(stateSaver = attachmentsSaver) { mutableStateOf(listOfNotNull(restoredDraft?.second)) }
    var albumDraft by rememberSaveable { mutableStateOf(restoredDraft?.first ?: newId()) }
    var albumError by rememberSaveable { mutableStateOf<String?>(null) }
    val mediaPicker = rememberAlbumMediaPicker(repo)
    val context = LocalContext.current
    var uploading by remember { mutableStateOf(false) }
    var activeTransfer by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var paused by rememberSaveable { mutableStateOf(restoredDraft != null) }
    val scope = rememberCoroutineScope()
    val attachment = albumAttachments.firstOrNull()?.takeIf { it.file.isFile }
    suspend fun saveAlbum(media: Attachment, source: Uri? = null) {
        val metadata = if (!media.mime.startsWith("image/")) null else withContext(Dispatchers.IO) {
            val photo = media.file.photoMetadata()
            photo.copy(point = photo.point ?: source?.let { readMediaLocation(context, it) } ?: repo.albumDraftPoint(albumDraft))
        }
        repo.rememberAlbumDraft(albumDraft, media, metadata?.point)
        activeTransfer = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        paused = false
        albumError = null
        try {
            albumError = attempt("相册上传失败") {
                val fields = json().apply {
                    metadata?.point?.let { put("photoPoint", it.jsonPoint()) }
                    // Preserve the camera's local clock even when EXIF has no UTC offset.
                    metadata?.capturedAt?.let { put("capturedAt", it.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)) }
                }
                repo.save("album", fields, draftId = albumDraft, field = "photo", files = listOf(media))
                repo.clearAlbumDraft()
                albumAttachments = emptyList()
            }
        } finally { activeTransfer = null }
    }

    val tasks by repo.albumTasks.status.collectAsState()
    val controls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            if (selection == RecordTab.ALBUM) AlbumTaskBar(repo,tasks)
            if (selection == RecordTab.ALBUM && attachment == null) albumError?.let {
                Text(it, Modifier.padding(top = 8.dp), color = Terracotta)
            }
            if (selection == RecordTab.ALBUM) mediaPicker.error?.let {
                Text(it, Modifier.padding(top = 8.dp), color = Terracotta)
            }
            if (selection == RecordTab.ALBUM && attachment != null) {
                val progress by repo.uploads.collectAsState()
                PendingAlbumMedia(attachment, uploading, progress[albumDraft], albumError, paused, pause = {
                    paused = true
                    activeTransfer?.cancel()
                }, remove = {
                    repo.clearAlbumDraft()
                    attachment.file.delete()
                    albumAttachments = emptyList()
                    albumError = null
                }, retry = retry@{
                    if (uploading) return@retry
                    uploading = true
                    scope.launch {
                        try {
                            saveAlbum(attachment)
                        } finally {
                            uploading = false
                        }
                    }
                })
            }
        }
    }
    fun write(day: LocalDate? = null, photo: JSONObject? = null) {
        journalSource = photo?.takeUnless { it.video }?.id
        journalDay = day
        openJournal = "new"
    }
    RecordWorkspace(repo, data, selection, active, { selection = it }, locate, { locate = null },
        savedEntry = savedEntry, entryShown = { savedEntry = null },
        canAdd = tasks.done == tasks.count && !uploading && !mediaPicker.importing && attachment == null && mediaPicker.compressionUri == null,
        uploading = uploading,
        add = { mediaPicker.pick() },
        pending = controls,
        write = { write() }, journal = { journalDetail = it },
        browse = { id, index -> browsing = Triple("journals", id, index) },
        view = { albumView = it }, day = { linkDay = it },
        editDate = { openDate = it }, deleteDate = {
            deleteError = null
            deleting = RecordTab.DATES to it
        }, picker = mediaPicker)
    if (!active) return
    linkDay?.let { date ->
        LinkedRecordsSheet(repo, data, date, close = { linkDay = null },
            view = { linkDay = null; albumView = it },
            read = { linkDay = null; journalDetail = it },
            write = { linkDay = null; write(date) },
            locate = { linkDay = null; selection = RecordTab.ALBUM; locate = date })
    }
    journalDetail?.let { id ->
        data.items("journals").firstOrNull { it.id == id }?.let { journal ->
            val own = journal.optString("owner") == owner
            PanelSheet("日记", close = { journalDetail = null }, action = {
                        if (own) {
                            RecordMenu("日记操作", edit = { openJournal = id }) {
                                deleteError = null
                                deleting = RecordTab.JOURNAL to journal
                            }
                        }
            }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin).padding(bottom = 24.dp)) {
                    val day = journal.journalDate()
                    val count = data.items("album").count { it.albumTime()?.toLocalDate() == day }
                    if (day != null && count > 0) TextButton({
                        journalDetail = null
                        linkDay = day
                    }) { Icon(PictureIcon, null); Text(" 当天照片 · $count 项") }
                    JournalEntry(repo, data, journal) { index ->
                        browsing = Triple("journals", id, index)
                    }
                }
            }
        }
    }
    openJournal?.let { id ->
        val row = data.items("journals").firstOrNull { it.id == id }
        if (id == "new" || row != null) key(id) { JournalEditor(repo, data, row, journalDay, journalSource, onCreated = { entry ->
            selection = RecordTab.JOURNAL
            savedEntry = entry
        }) {
            openJournal = null
            journalDay = null
            journalSource = null
        } }
    }
    openDate?.let { id ->
        val row = data.items("dates").firstOrNull { it.id == id }
        if (id == "new" || row != null) key(id) { DateEditor(repo, row) { openDate = null } }
    }
    browsing?.let { (kind, id, index) ->
        val row = data.items(kind).firstOrNull { it.id == id }
        if (row != null) CloudPhotoViewer(repo,data,kind,row,mediaFields.getValue(kind),index,{ browsing=null })
    }
    albumView?.let { selection ->
        AlbumViewer(repo, data, selection, close = { albumView = null }, journal = { photo ->
            albumView = null
            val day = photo.albumTime()?.toLocalDate()
            val entries = data.items("journals").filter { day != null && it.journalDate() == day }
            when (entries.size) {
                0 -> write(day, photo)
                1 -> journalDetail = entries.first().id
                else -> linkDay = day
            }
        }, delete = {
            deleteError = null
            deleting = RecordTab.ALBUM to it
        })
    }
    deleting?.let { (tab, row) ->
        // The other member may have deleted the same date while confirmation was open.
        if (data.items(tab.collection).none { it.id == row.id }) {
            LaunchedEffect(tab, row.id) { deleting = null }
            return@let
        }
        val title = when (tab) {
            RecordTab.JOURNAL -> "删除这篇日记？"
            RecordTab.ALBUM -> if (row.filenames("photo").any(::isAlbumVideo)) "删除这段视频？" else "删除这张照片？"
            else -> "删除这个特别日？"
        }
        ConfirmDialog(title, onDismiss = { if (!removing) deleting = null }, working = removing, error = deleteError,
            darkBackdrop = tab == RecordTab.ALBUM && albumView != null) {
            removing = true
            scope.launch {
                try {
                    deleteError = attempt("删除失败，请重试") {
                        repo.remove(tab.collection, row.id)
                        if (tab == RecordTab.JOURNAL) journalDetail = null
                        if (tab == RecordTab.ALBUM) albumView = null
                        deleting = null
                    }
                } finally {
                    removing = false
                }
            }
        }
    }
    if (mediaPicker.compressionUri != null) {
        val preview = mediaPicker.compressed.firstOrNull()
        PanelSheet("压缩预览", close = { mediaPicker.clearCompression() }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (preview != null) {
                        AlbumVideoPlayer(preview.file, Modifier.fillMaxWidth().aspectRatio(1.65f).clip(Panel))
                        ToolCard {
                            for ((label, bytes) in listOf("原视频" to mediaPicker.originalSize, "压缩副本" to preview.file.length())) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, Modifier.weight(1f))
                                    Text(if (bytes >= 0) Formatter.formatShortFileSize(context, bytes) else "未知", color = Muted)
                                }
                                if (label == "原视频") HorizontalDivider(color = Line)
                            }
                        }
                        PrimaryButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            mediaPicker.compressed(repo)
                        }) { Text("确认上传") }
                    } else if (mediaPicker.compressionError == null) {
                        CircularProgressIndicator()
                        Text("正在压缩视频")
                    } else {
                        Text(mediaPicker.compressionError.orEmpty(), color = Terracotta)
                        PrimaryButton(onClick = { mediaPicker.retryCompression() }) { Text("重试") }
                    }
                    SecondaryButton(modifier = Modifier.fillMaxWidth(), onClick = { mediaPicker.clearCompression() }) { Text("取消") }
                }
        }
    }
}

@Composable
private fun PendingAlbumMedia(media: Attachment, uploading: Boolean, progress: Float?, error: String?, paused: Boolean, pause: () -> Unit, remove: () -> Unit, retry: () -> Unit) {
    val video = media.mime.startsWith("video/")
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = ControlShape, color = Blush) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (video) AlbumVideoThumb(media.file, Modifier.size(48.dp))
            else Photo(media.file, "待上传的照片", Modifier.size(48.dp))
            Text(
                if (uploading) progress?.let { "正在上传 ${(it * 100).toInt()}%" } ?: "正在准备…" else if (paused) "已暂停" else error ?: if (video) "视频待上传" else "照片待上传",
                Modifier.weight(1f).padding(horizontal = 8.dp),
                color = if (!uploading && error != null) Terracotta else Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            if (uploading) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                TextButton(onClick = pause, enabled = !paused && (progress ?: 0f) < 1f) { Text("暂停") }
            } else {
                SecondaryButton(onClick = retry) { Text(if (paused) "继续上传" else "重试") }
                IconButton(onClick = remove) { Icon(Icons.Default.Close, "移除待上传媒体") }
            }
        }
    }
}

@Composable
private fun RecordMenu(label: String, edit: () -> Unit, delete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, label) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, containerColor = Paper, shape = ControlShape) {
            DropdownMenuItem(
                text = { Text("编辑") },
                leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                onClick = { expanded = false; edit() },
            )
            HorizontalDivider(color = Line)
            DropdownMenuItem(
                text = { Text("删除", color = Terracotta) },
                leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = Terracotta) },
                onClick = { expanded = false; delete() },
            )
        }
    }
}

@Composable
private fun JournalEntry(
    repo: CoupleRepository,
    data: ScreenData,
    journal: JSONObject,
    view: (Int) -> Unit,
) {
    val own = journal.optString("owner") == data.session?.id
    val author = if (own) "我" else LocalPortraits.current.partner.name
    Column(Modifier.fillMaxWidth().padding(top=8.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            GardenAvatar(own,Modifier.size(36.dp))
            Text(author,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(recordDateLabel(journal.journalDate()),color=Muted,style=MaterialTheme.typography.labelLarge)
        }
        journal.optString("place").takeIf(String::isNotBlank)?.let { Text(it,color=Muted) }
        journal.optString("body").takeIf(String::isNotBlank)?.let { Text(it, style=LetterStyle) }
        for (indices in journal.filenames("photos").indices.toList().chunked(3)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                for (index in indices) JournalPhoto(repo,data,journal,index,Modifier.weight(1f)
                    .aspectRatio(1f).clip(RoundedCornerShape(9.dp)),view)
                repeat(3-indices.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun JournalPhoto(repo: CoupleRepository, data: ScreenData, row: JSONObject, index: Int, modifier: Modifier, view: ((Int) -> Unit)?) {
    val file = mediaAt(repo, data, "journals", row, "photos", index, AlbumSize.TILE)
    if (file != null) Photo(file, "日记图片 ${index + 1}", modifier, shape = androidx.compose.ui.graphics.RectangleShape,
        onClick = view?.let { open -> { open(index) } })
    else PendingPhoto(if (view != null) modifier.clickable { view(index) } else modifier)
}

@Composable
private fun PendingPhoto(modifier: Modifier) {
    Box(modifier.background(Blush, ControlShape), contentAlignment = Alignment.Center) {
        Text("图片待同步", color = Muted, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun JournalEditor(repo: CoupleRepository, data: ScreenData, journal: JSONObject?,
                          initialDay: LocalDate?, source: String?, onCreated: (String) -> Unit, close: () -> Unit) {
    var day by rememberSaveable { mutableStateOf(journal?.journalDate() ?: initialDay ?: LocalDate.now()) }
    var place by rememberSaveable { mutableStateOf(journal?.optString("place").orEmpty()) }
    var chooseDay by remember { mutableStateOf(false) }
    var chooseImages by remember { mutableStateOf(false) }
    var initialPhoto by rememberSaveable { mutableStateOf(source) }
    var body by rememberSaveable { mutableStateOf(journal?.optString("body").orEmpty()) }
    var removed by rememberSaveable { mutableStateOf<List<String>>(arrayListOf()) }
    var saved by remember { mutableStateOf(false) }
    var attachments by rememberSaveable(stateSaver = attachmentsSaver) { mutableStateOf(emptyList<Attachment>()) }
    var working by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf<String?>(null) }
    var uploadFailed by rememberSaveable { mutableStateOf(false) }
    var pickerError by rememberSaveable { mutableStateOf<String?>(null) }
    val draft = rememberSaveable { newId() }
    val scope = rememberCoroutineScope()
    val original = journal?.filenames("photos").orEmpty()
    val retained = original.indices.filter { original[it] !in removed }
    val available = (6 - retained.size - attachments.size).coerceAtLeast(0)
    val canSave = body.isNotBlank() || retained.isNotEmpty() || attachments.isNotEmpty()

    suspend fun addFromGallery(ids: List<String>) {
        working = true
        pickerError = null
        try {
            for (id in ids.take(available)) {
                val failure = attempt("照片无法读取，请重新选择") {
                    val row = data.items("album").firstOrNull { it.id == id } ?: throw IOException()
                    attachments = attachments + repo.journalPhotoCopy(row)
                }
                if (failure != null) pickerError = failure
            }
        } finally { working = false }
    }
    LaunchedEffect(Unit) {
        initialPhoto?.let { addFromGallery(listOf(it)); initialPhoto = null }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { picked ->
        if (picked.isNotEmpty()) {
            working = true
            scope.launch {
                try {
                    pickerError = null
                    for (uri in picked.take(available)) {
                        val failure = attempt("有图片无法读取，请重新添加") {
                            attachments = attachments + repo.stageRecordPhoto(uri)
                        }
                        if (failure != null) pickerError = failure
                    }
                } finally {
                    working = false
                }
            }
        }
    }
    val cancel: () -> Unit = {
        if (!working) { attachments.forEach { repo.discardMedia("journals", journal?.id ?: draft, it.file) }; close() }
    }
    fun saveJournal() {
        if (working || (body.isBlank() && retained.isEmpty() && attachments.isEmpty())) return
        val uploading = attachments.isNotEmpty()
        working = true
        saveError = null
        uploadFailed = false
        scope.launch {
            try {
                val failure = attempt(if (uploading) "图片上传失败" else "日记保存失败，请重试") {
                    val fields = json("body" to body.trim(), "day" to day.toString(), "place" to place.trim())
                    if (removed.isNotEmpty()) fields.put("photos-", JSONArray(removed))
                    repo.save("journals", fields, journal?.id, draft, if (journal == null) "photos" else "photos+", attachments)
                    saved = true
                }
                uploadFailed = failure != null && uploading
                saveError = failure
            } finally {
                working = false
            }
        }
    }
    EditorSheet(
        if (journal == null) "写日记" else "编辑日记",
        working = working || saved,
        canSave = canSave,
        close = cancel,
        onSaved = if (saved) ({ if (journal == null) onCreated(draft); close() }) else null,
        save = { saveJournal() },
    ) {
        val error = saveError
        if (working && attachments.isNotEmpty()) {
            val progress by repo.uploads.collectAsState()
            progress[journal?.id ?: draft]?.let { fraction ->
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (error != null && !uploadFailed) Text(error, color = Terracotta)
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton({ chooseDay = true }, enabled = !working) {
                Icon(CalendarIcon, null)
                Text(" " + day.longRecordDate())
            }
            OutlinedTextField(place,{ if(it.length <= 80) place=it },Modifier.weight(1f).widthIn(min=112.dp),
                enabled=!working, singleLine=true,placeholder={ Text("地点") },shape=ControlShape,
                colors=fieldColors())
        }
        OutlinedTextField(body, { if (it.length <= 20_000) body = it }, Modifier.fillMaxWidth(), enabled = !working,
            label = { Text("想记住的事") }, textStyle = LetterStyle, minLines = 3, maxLines = 8, colors = fieldColors(), shape = ControlShape)
        if (retained.isNotEmpty() || attachments.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val single = retained.size + attachments.size == 1
                    val columns = if (single || maxWidth < 208.dp) 1 else if (maxWidth >= 440.dp) 3 else 2
                    val tile = Modifier.width(((maxWidth - 8.dp * (columns - 1)) / columns).coerceAtMost(440.dp))
                        .aspectRatio(if (single) 1.6f else 1f)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        maxItemsInEachRow = columns) {
                        if (journal != null) for (index in retained) {
                            AttachmentTile(mediaAt(repo, data, "journals", journal, "photos", index, AlbumSize.TILE), "照片 ${index + 1}", tile, !working) {
                                removed = ArrayList(removed + original[index])
                            }
                        }
                        attachments.forEachIndexed { index, file ->
                            AttachmentTile(file.file, "新照片 ${index + 1}", tile, !working) {
                                repo.discardMedia("journals",journal?.id ?: draft,file.file)
                                attachments = attachments - file
                                if (attachments.isEmpty() && uploadFailed) {
                                    uploadFailed = false
                                    saveError = null
                                }
                            }
                        }
                    }
                }
                if (uploadFailed) Surface(Modifier.fillMaxWidth(), shape = ControlShape, color = Blush) {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(error ?: "图片上传失败", Modifier.weight(1f), color = Terracotta)
                        TextButton(onClick = ::saveJournal, enabled = !working && canSave) { Text("重试", color = Terracotta) }
                    }
                }
            }
        }
        if (available > 0) {
            SecondaryButton(onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth(), enabled = !working) {
                Icon(PictureIcon, null, Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("从设备添加图片")
            }
        }
        if (available > 0 && data.items("album").any { !it.video }) {
            TextButton({ chooseImages = true }, enabled = !working) { Text("从图库选择") }
        }
        pickerError?.let { Text(it, color = Terracotta) }
    }
    if (chooseDay) DateSheet("日记日期", day, max = LocalDate.now(), onDismiss = { chooseDay = false }) {
        day = it
        chooseDay = false
    }
    if (chooseImages) PickAlbumMedia(repo, data, data.items("album").filterNot { it.video },
        limit = available, close = { chooseImages = false }) { ids ->
        chooseImages = false
        scope.launch { addFromGallery(ids) }
    }
}

@Composable
private fun AttachmentTile(file: File?, label: String, modifier: Modifier, enabled: Boolean, remove: () -> Unit) {
    Box(modifier) {
        if (file != null) Photo(file, label, Modifier.matchParentSize())
        else PendingPhoto(Modifier.matchParentSize())
        IconButton(onClick = remove, modifier = Modifier.align(Alignment.TopEnd), enabled = enabled) {
            Surface(Modifier.size(32.dp), shape = CircleShape, color = Paper) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, "移除$label", Modifier.size(18.dp), tint = if (enabled) Ink else Muted)
                }
            }
        }
    }
}

@Composable
internal fun DateEditor(repo: CoupleRepository, row: JSONObject?, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf(row?.getString("title").orEmpty()) }
    var type by rememberSaveable { mutableStateOf(row?.getString("kind") ?: "anniversary") }
    var day by rememberSaveable { mutableStateOf(row?.getString("day") ?: LocalDate.now().toString()) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var choosingDate by rememberSaveable { mutableStateOf(false) }
    val draft = rememberSaveable { newId() }
    EditorSheet(if (row == null) "添加特别日" else "编辑特别日", working = working, canSave = title.isNotBlank(),
        close = { if (!working) close() }, save = {
            working = true
            error = ""
            scope.launch {
                try {
                    error = attempt("特别日保存失败，请重试") {
                        repo.save("dates", json("title" to title.trim(), "day" to day, "kind" to type), row?.id, draft)
                        close()
                    }.orEmpty()
                } finally {
                    working = false
                }
            }
        }) {
        OutlinedTextField(title, { if (it.length <= 80) title = it }, Modifier.fillMaxWidth(), enabled = !working,
            label = { Text("名称") }, singleLine = true, colors = fieldColors(), shape = ControlShape)
        Segments(listOf("anniversary", "birthday"), type, { type = it }, enabled = !working) {
            if (it == "birthday") "生日" else "纪念日"
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("日期", style = MaterialTheme.typography.labelLarge)
            SecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = !working, onClick = { choosingDate = true }) {
                Icon(CalendarIcon, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                val date = LocalDate.parse(day)
                Text("${date.year}年${date.monthValue}月${date.dayOfMonth}日", Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted)
            }
        }
        if (error.isNotEmpty()) Text(error, color = Terracotta)
        if (choosingDate) DateSheet("日期", LocalDate.parse(day), onDismiss = { choosingDate = false }) {
            day = it.toString()
            choosingDate = false
        }
    }
}

@Composable
internal fun mediaAt(repo: CoupleRepository, data: ScreenData, kind: String, record: JSONObject, field: String,
                     index: Int = 0, size: AlbumSize = AlbumSize.ORIGINAL, retry: Int = 0): File? {
    if (record.optBoolean("recalled")) return null
    if (!record.isNull("localMedia")) return repo.mediaFile(kind,record,field,index)
    val name = record.filenames(field).getOrNull(index) ?: return null
    val cached = repo.mediaFile(kind,record,field,index)
    if (cached != null && (size == AlbumSize.ORIGINAL || record.cloudRef(name) == null)) return cached
    if (size != AlbumSize.ORIGINAL && isAlbumVideo(name) && record.cloudRef(name) == null) return null
    var file by remember(data.session?.id,kind,record.id,name,size) { mutableStateOf<File?>(null) }
    LaunchedEffect(data.session?.id,kind,record.id,name,size,data.connected,retry) {
        if (file?.isFile != true) {
            file = try { repo.loadMedia(kind,record,field,index,size) } catch (_: IOException) { null }
        }
    }
    return file
}

internal fun recordCreatedAt(created: String, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime? = runCatching {
    val utc = LocalDateTime.parse(created.take(19).replace(' ', 'T'))
    utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime()
}.getOrNull()

internal fun recordDate(record: JSONObject): LocalDate? = recordCreatedAt(record.optString("created"))?.toLocalDate()

internal fun recordDateLabel(date: LocalDate?): String {
    if (date == null) return "日期未知"
    val year = if (date.year == LocalDate.now().year) "" else "${date.year}年"
    return "$year${date.monthValue}月${date.dayOfMonth}日"
}

@Composable
internal fun Photo(file: File, label: String, modifier: Modifier, shape: Shape = ControlShape, onClick: (() -> Unit)? = null) {
    AsyncImage(model = privatePhotoRequest(file), contentDescription = label,
        modifier = modifier.photoAnchor(file).clip(shape).then(if (onClick == null) Modifier else
            Modifier.clickable(onClickLabel = "打开照片", role = Role.Button, onClick = onClick)),
        contentScale = ContentScale.Crop)
}

@Composable
internal fun privatePhotoRequest(file: File, original: Boolean = false): ImageRequest {
    val context = LocalContext.current
    return remember(file, context, original) {
        ImageRequest.Builder(context).data(file).diskCachePolicy(coil.request.CachePolicy.DISABLED)
            .apply { if (original) size(4096, 4096).scale(coil.size.Scale.FIT) }.build()
    }
}

@Composable
internal fun PhotoViewer(file: File, glass: Boolean, close: () -> Unit, caption: String? = null) {
    var scale by remember(file) { mutableFloatStateOf(1f) }
    var offset by remember(file) { mutableStateOf(Offset.Zero) }
    val gestures = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 4f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    val flight = remember(file) { Animatable(0f) }
    var closing by remember(file) { mutableStateOf(false) }
    val finish by rememberUpdatedState(close)
    LaunchedEffect(file, closing) {
        flight.animateTo(if (closing) 0f else 1f, tween(if (closing) 205 else 280))
        if (closing) finish()
    }
    val dismiss = { closing = true }
    FullPage(dismiss, darkCanvas = true, transparent = true) {
        val backdrop = if (glass && android.os.Build.VERSION.SDK_INT >= 33) rememberLayerBackdrop() else null
        val source = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().then(source)) {
                Box(Modifier.matchParentSize().graphicsLayer { alpha = flight.value }.background(PhotoCanvas))
                AsyncImage(model = privatePhotoRequest(file), contentDescription = "查看照片",
                    modifier = Modifier.fillMaxSize().photoFlight(file) { flight.value }.transformable(gestures)
                        .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                    contentScale = ContentScale.Fit)
            }
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().graphicsLayer { alpha = flight.value }.background(Brush.verticalGradient(
                0f to PhotoCanvas.copy(alpha = 0.94f), 0.75f to PhotoCanvas.copy(alpha = 0.8f), 1f to Color.Transparent))) {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(systemInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = PageMargin).padding(top = 8.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = dismiss, modifier = Modifier.glassSurface(backdrop, tint = PhotoCanvas)) {
                        Icon(Icons.Default.Close, "关闭照片", tint = PhotoInk)
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (caption != null) Text(caption, color = PhotoInk, style = MaterialTheme.typography.labelLarge)
                    }
                    if (caption != null) Spacer(Modifier.width(48.dp))
                }
            }
        }
    }
}

@Composable
internal fun CloudPhotoViewer(repo: CoupleRepository, data: ScreenData, kind: String, row: JSONObject,
                             field: String, index: Int, close: () -> Unit, caption: String? = null) {
    var retry by remember(row.id, index) { mutableIntStateOf(0) }
    var result by remember(row.id, index, retry) { mutableStateOf(AlbumLoad()) }
    LaunchedEffect(row.id,index,retry,data.connected) {
        val pending = if (!row.isNull("localMedia")) repo.mediaFile(kind,row,field,index) else null
        result = try { AlbumLoad(pending ?: repo.loadMedia(kind,row,field,index)) }
            catch (_: IOException) { AlbumLoad(failed = true) }
    }
    val file = result.file
    if (file != null) PhotoViewer(file, data.glass, close = close, caption = caption)
    else FullPage(close) {
        Column {
            Header("照片", back=close)
            Box(Modifier.fillMaxSize(), contentAlignment=Alignment.Center) {
                if (result.failed) TextButton({ retry++ }) { Text("加载失败，重试") }
                else CircularProgressIndicator()
            }
        }
    }
}
