package app.couplespace.twogether

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun AlbumViewer(repo: CoupleRepository, data: ScreenData, selection: AlbumSelection, close: () -> Unit,
                         journal: ((JSONObject) -> Unit)? = null, delete: ((JSONObject) -> Unit)? = null) {
    val album = data.items("album")
    val rows = remember(album, selection) {
        val byId = album.associateBy { it.id }
        val initial = byId[selection.id]
        if (initial?.video == true) listOf(initial)
        else selection.ids.mapNotNull { byId[it] }.filterNot { it.video }
    }
    if (rows.isEmpty()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    var editing by remember { mutableStateOf<String?>(null) }
    val first = rows.first()
    if (first.video) {
        val source: (() -> CloudVideoSource)? = remember(first.id, data.session?.id) {
            if (first.refs().isEmpty()) null else { { repo.videoSource("album", first) ?: throw IOException() } }
        }
        val cached = repo.mediaFile("album",first,"photo") ?: repo.offlineOriginal(first)
        var retry by remember(first.id) { mutableIntStateOf(0) }
        val legacy = if (source == null && cached == null) albumLoad(repo, first, AlbumSize.ORIGINAL, data.connected, retry) else null
        val file = cached ?: legacy?.file
        var links by remember { mutableStateOf(false) }
        if (file != null || source != null) AlbumVideoViewer(file, close, recordDateLabel(recordDate(first)), source) {
            if (journal != null) Box {
                IconButton({links=true}) { Icon(Icons.Default.MoreVert, "视频操作", tint=PhotoInk) }
                DropdownMenu(links,{links=false}) { ViewerLinks(repo,data,first,journal) { links=false } }
            }
            IconButton({ editing = first.id }) { Icon(Icons.Outlined.LocationOn, "视频位置", tint = PhotoInk) }
            if (delete != null && first.optString("owner") == data.session?.id)
                IconButton({ delete(first) }) { Icon(Icons.Outlined.Delete, "删除视频", tint = PhotoInk) }
        } else FullPage(close) {
            Column {
                Header("视频", back = close)
                Box(Modifier.fillMaxSize(),contentAlignment = Alignment.Center) {
                    if (legacy?.failed == true) TextButton({ retry++ }) { Text("加载失败，重试") }
                    else CircularProgressIndicator()
                }
            }
        }
    } else {
        PhotoPages(repo, data, rows, selection, close, delete, journal) { editing = it }
    }
    editing?.let { id ->
        rows.firstOrNull { it.id == id }?.let { row ->
            AlbumLocationEditor(repo, data, row, close = { editing = null })
        }
    }
}

internal fun albumPhotoSize(photoId: String, requestedId: String?) =
    if (requestedId == photoId) AlbumSize.ORIGINAL else AlbumSize.PREVIEW

private val photoClock = DateTimeFormatter.ofPattern(" HH:mm", Locale.ROOT)

internal fun albumCaptureTime(value: String): LocalDateTime? =
    if (value.isBlank()) null else runCatching { LocalDateTime.parse(value) }.getOrNull()?.takeIf { it.year > 0 }

internal fun photoTimeLabel(capturedAt: LocalDateTime?, uploadedAt: LocalDateTime?): String {
    val time = capturedAt ?: uploadedAt ?: return "日期未知"
    return recordDateLabel(time.toLocalDate()) + time.format(photoClock)
}

internal fun originalPhotoLabel(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "查看原图"
    // Decimal units match Android's file-size field in PhotoInfoSheet.
    val size = when {
        bytes < 1_000 -> "${bytes}B"
        bytes < 999_500 -> "${(bytes + 500) / 1000}K"
        else -> String.format(Locale.ROOT, "%.1f", bytes / 1_000_000.0).removeSuffix(".0") + "M"
    }
    return "查看原图($size)"
}

@Composable
private fun photoLocation(row: JSONObject, scrolling: Boolean): String {
    val city = readablePlace(row.optString("city"))
    val point = row.optJSONObject("confirmedPoint").mapPoint()
        ?: row.optJSONObject("cityCenter").mapPoint()
        ?: row.optJSONObject("photoPoint").takeUnless { row.optString("gpsSource") == "hidden" }.mapPoint()
    val places = remember { mutableStateMapOf<GeoPoint, String>() }
    val resolved = remember { mutableSetOf<GeoPoint>() }
    val context = LocalContext.current.applicationContext
    LaunchedEffect(point, scrolling, city) {
        if (point == null || scrolling || point in resolved) return@LaunchedEffect
        if (city == null && point !in places) {
            withContext(Dispatchers.IO) { point.offlinePlace(context) }?.let { places[point] = it }
        }
        delay(300)
        val address = withContext(Dispatchers.IO) {
            runCatching { readablePlace(point.photoPlace(context)) }.getOrNull()
        }
        if (address != null) {
            places[point] = address
            resolved.add(point)
        }
    }
    return point?.let { places[it] } ?: city.orEmpty()
}

@Composable
internal fun PhotoHeading(location: String, uploader: String, timestamp: String, modifier: Modifier = Modifier) {
    val credit = "由${uploader}上传"
    val place = readablePlace(location)
    Column(modifier.background(Paper, RoundedCornerShape(24.dp)).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(place ?: credit, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
            style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Text(timestamp, color = Muted, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            if (place != null) Text(credit, color = Muted, style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
    }
}

// During Live playback the bars retain their measured slots. Only an explicit
// tap to toggle immersive viewing changes the size of the photo viewport.
private fun Modifier.albumBar(space: State<Float>, opacity: State<Float>, top: Boolean) =
    layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val height = (child.height * space.value).roundToInt()
        layout(child.width, height) {
            if (height > 0 && opacity.value > 0f) {
                child.placeWithLayer(0, if (top) height - child.height else 0) {
                    alpha = opacity.value
                    translationY = (if (top) -8.dp.toPx() else 8.dp.toPx()) * (1f - alpha)
                }
            }
        }
    }

@Composable
private fun PhotoPages(repo: CoupleRepository, data: ScreenData, rows: List<JSONObject>, selection: AlbumSelection,
                       close: () -> Unit, delete: ((JSONObject) -> Unit)?, journal: ((JSONObject) -> Unit)?, locate: (String) -> Unit) {
    val pager = rememberPagerState(rows.indexOfFirst { it.id == selection.id }.coerceAtLeast(0)) { rows.size }
    val index = pager.currentPage.coerceIn(rows.indices)
    val row = rows[index]
    val people = LocalPortraits.current
    val uploader = if (row.optString("owner") == data.session?.id) people.me.name else people.partner.name
    val location = photoLocation(row, pager.isScrollInProgress)
    var playing by remember { mutableStateOf(selection.play) }
    var requestedId by remember(row.id) { mutableStateOf<String?>(null) }
    var retry by remember(row.id) { mutableIntStateOf(0) }
    var controls by remember { mutableStateOf(true) }
    var details by remember(row.id) { mutableStateOf(false) }
    var menu by remember(row.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var live by remember(row.id,row.mediaKey) { mutableStateOf<MotionPlay?>(null) }
    var played by remember(row.id,row.mediaKey) { mutableStateOf(false) }
    var finished by remember(row.id,row.mediaKey) { mutableStateOf(false) }
    var confirmStatic by remember { mutableStateOf<JSONObject?>(null) }
    var pinned by remember(row.id,row.mediaKey) { mutableStateOf(repo.isOffline(row)) }
    var saving by remember { mutableStateOf<File?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val file = saving
        if (file != null) scope.launch {
            try {
                if (uri != null) saveError = attempt("保存失败，请重试") {
                    withContext(Dispatchers.IO) {
                        file.inputStream().use { input ->
                            (context.contentResolver.openOutputStream(uri) ?: throw IOException()).use { input.copyTo(it) }
                        }
                    }
                }
            } catch (_: SecurityException) { saveError = "无法写入所选位置" }
            finally { if (file.parentFile == context.cacheDir) file.delete() }
        }
        saving = null
    }
    val resolution = albumPhotoSize(row.id, requestedId)
    val original = resolution == AlbumSize.ORIGINAL
    val loaded = albumLoad(repo, row, resolution, data.connected, retry)
    val capturedAt = remember(row) { albumCaptureTime(row.optString("capturedAt")) }
    var cachedTime by remember(row.id) { mutableStateOf<LocalDateTime?>(null) }
    val originalFile = if (original) loaded.file else null
    LaunchedEffect(row.id, capturedAt, originalFile) {
        if (capturedAt == null && cachedTime == null) {
            // Older rows have no capture time. Never fetch the original just for EXIF.
            cachedTime = withContext(Dispatchers.IO) {
                (originalFile ?: repo.mediaFile("album", row, "photo"))?.photoMetadata()?.capturedAt
            }
        }
    }
    val timestamp = remember(row, cachedTime) {
        photoTimeLabel(capturedAt ?: cachedTime, recordCreatedAt(row.optString("created")))
    }
    val flight = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(closing) {
        flight.animateTo(if (closing) 0f else 1f, tween(if (closing) 190 else 260))
        if (closing) close()
    }
    val scrolling = pager.isScrollInProgress
    val sizes = remember(data.session?.id) { mutableStateMapOf<Pair<String, String>, Long>() }
    val sizeKey = row.id to row.filenames("photo").firstOrNull().orEmpty()
    LaunchedEffect(sizeKey, scrolling, data.connected, originalFile) {
        if (scrolling || sizes.containsKey(sizeKey)) return@LaunchedEffect
        if (originalFile == null) delay(170)
        val bytes = try {
            repo.albumOriginalBytes(row)
        } catch (_: IOException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
        if (bytes != null) sizes[sizeKey] = bytes
    }
    val originalLabel = if (original) "返回预览" else originalPhotoLabel(sizes[sizeKey])
    val moving = row.motionVideo != null
    var focus by remember { mutableStateOf(false) }
    ObserveAlbumFocus { live = null; playing = false }
    LaunchedEffect(row.id,row.mediaKey,scrolling,closing,focus) {
        if (scrolling || closing || !focus) {
            live = null
            return@LaunchedEffect
        }
        // Let the opening photo finish its flight before revealing the video.
        delay(if (flight.isRunning) 270 else 160)
        val wifi = context.albumWifi()
        val mode = repo.albumOption("auto")
        if (moving && !played && !menu && (mode == "always" || (mode != "never" && wifi)) &&
            android.animation.ValueAnimator.areAnimatorsEnabled()) {
            played = true
            live = MotionPlay.AUTO
        }
        if (wifi && mode != "never") {
            val step = if (pager.lastScrolledBackward) -1 else 1
            for (offset in if (playing) listOf(1) else listOf(step,step*2,-step)) {
                val next = rows.getOrNull(index+offset) ?: continue
                if (!context.albumWifi()) break
                if (next.motionVideo != null) try { repo.motionFile(next) } catch (_: IOException) { }
            }
        }
    }
    LaunchedEffect(playing, pager.settledPage, loaded, menu, live, finished,scrolling,focus) {
        if (playing && !menu && !scrolling && focus && live == null && (finished || loaded.file != null || loaded.failed)) {
            delay(if (finished) MOTION_RETURN_MS + 80L else 3200L)
            if (pager.settledPage >= rows.lastIndex) playing = false
            else pager.animateScrollToPage(pager.settledPage + 1)
        }
    }
    if (details) PhotoInfoSheet(repo, row, location, uploader, close = { details = false })
    confirmStatic?.let { target ->
        ConfirmDialog("转为静态照片并移除视频和声音？","转为静态照片",onDismiss={confirmStatic=null}) {
            confirmStatic=null
            scope.launch { saveError = attempt("转换失败") { repo.reviseAlbum(target,true) } }
        }
    }
    val motionBlend = remember(row.id, row.mediaKey, scrolling, closing, focus) { Animatable(0f) }
    val showingVideo by remember(motionBlend) { derivedStateOf { motionBlend.value > 0f } }
    val showBars = controls && !(showingVideo && live != null)
    val barSpace = animateFloatAsState(if (controls) 1f else 0f,
        tween(240, easing = FastOutSlowInEasing), label = "照片显示区域")
    val barOpacity = animateFloatAsState(if (showBars) 1f else 0f,
        tween(if (showBars) 265 else 215), label = "照片工具栏")
    FullPage({ closing = true }) {
        // The dialog owns window focus while the host activity is underneath.
        val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
        SideEffect { focus = focused }
        Column(Modifier.fillMaxSize().windowInsetsPadding(systemInsets)) {
            Row(Modifier.fillMaxWidth().albumBar(barSpace, barOpacity, top = true).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ closing = true }, Modifier.background(Paper, CircleShape)) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "返回相册")
                }
                PhotoHeading(location, uploader, timestamp, Modifier.weight(1f))
                IconButton({ playing=false; live=null; details=true }, Modifier.background(Paper, CircleShape)) {
                    Icon(Icons.Outlined.Info, "照片信息")
                }
                Box {
                    IconButton({ menu = true; playing = false }, Modifier.background(Paper, CircleShape)) {
                        Icon(Icons.Default.MoreVert, "照片操作")
                    }
                    DropdownMenu(menu, { menu = false }) {
                        if (journal != null) {
                            DropdownMenuItem(text={Text("照片位置")},onClick={menu=false;locate(row.id)})
                            if (rows.size > 1) DropdownMenuItem(text={Text("播放照片")},onClick={
                                menu=false
                                if(index==rows.lastIndex) scope.launch { pager.scrollToPage(0) }
                                playing=true
                            })
                            if (delete!=null && row.optString("owner")==data.session?.id)
                                DropdownMenuItem(text={Text("删除照片",color=Terracotta)},onClick={menu=false;delete(row)})
                        }
                        fun export(kind: String) {
                            menu=false
                            scope.launch {
                                saveError = attempt("导出失败") {
                                    val result = repo.albumExport(row,kind)
                                    saving=result
                                    save.launch(if (kind == "motion") "${row.id}MP.${result.extension}" else result.name)
                                }
                            }
                        }
                        if (moving) {
                            if (row.optJSONObject("motion")?.optString("source") == "embedded" ||
                                row.motionVideo?.optString("ext") == "mp4")
                                DropdownMenuItem(text={Text("保存实况照片")},onClick={export("motion")})
                            DropdownMenuItem(text={Text("保存静态照片")},onClick={export("still")})
                            DropdownMenuItem(text={Text("保存为视频")},onClick={export("video")})
                        }
                        DropdownMenuItem(text={Text(if (moving) "导出原始文件" else "保存原图")},onClick={export("original")})
                        if (journal == null || selection.play) DropdownMenuItem(text={Text(if (pinned) "取消离线保存" else "离线保存")},onClick={
                            menu=false
                            scope.launch { saveError=attempt("离线保存失败") {
                                if (pinned) repo.unpinAlbum(row) else repo.pinAlbum(row)
                                pinned = repo.isOffline(row)
                            } }
                        })
                        if (moving && row.optString("owner")==data.session?.id)
                            DropdownMenuItem(text={Text("转为静态照片")},onClick={menu=false;confirmStatic=row})
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { rows[it].id }) { page ->
                val current = rows[page]
                val tile = albumLoad(repo, current, AlbumSize.TILE, data.connected)
                // Keep a page's decoded layers mounted across the pager midpoint. Only the
                // active page requests a preview. Neighbours prepare their thumbnails.
                var preview by remember(current.id,current.mediaKey) { mutableStateOf<File?>(null) }
                var full by remember(current.id,current.mediaKey) { mutableStateOf<File?>(null) }
                val active = page == index
                val ready = if (active) loaded.file else null
                val settled = !scrolling && pager.settledPage == page
                SideEffect {
                    if (ready != null) {
                        if (original) full = ready else preview = ready
                    }
                    if (!scrolling && (!settled || !original)) full = null
                }
                var photoAspect by remember(current.id, current.mediaKey) { mutableFloatStateOf(0f) }
                var scale by remember(current.id) { mutableFloatStateOf(1f) }
                var pan by remember(current.id) { mutableStateOf(Offset.Zero) }
                LaunchedEffect(scale,page == index) {
                    if (page == index && shouldLoadOriginal(scale) && !original) requestedId=current.id
                }
                LaunchedEffect(pager.settledPage) { if (pager.settledPage != page) { scale = 1f; pan = Offset.Zero } }
                val transform = rememberTransformableState { zoom, delta, _ ->
                    playing = false
                    played = true
                    live = null
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    pan = if (scale == 1f) Offset.Zero else pan + delta
                }
                Box(Modifier.fillMaxSize().clipToBounds().pointerInput(current.id,current.mediaKey,page == index) {
                    detectTapGestures(onTap = {
                        if (live != null) live=null else controls = !controls
                        playing=false
                        played=true
                    }, onPress = {
                        try { tryAwaitRelease() } finally { if (live == MotionPlay.HOLD) live=null }
                    }, onLongPress = if (current.motionVideo == null) null else { _ ->
                        scale=1f
                        pan=Offset.Zero
                        playing=false
                        played=true
                        live=MotionPlay.HOLD
                    }, onDoubleTap = {
                        live=null; played=true
                        scale = if (scale > 1f) 1f else 2.5f
                        pan = Offset.Zero
                        playing = false
                    })
                }.transformable(transform, canPan = { scale > 1f }), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize()
                        .then(if (tile.file != null) Modifier.photoFlight(tile.file) { flight.value } else Modifier)
                        .graphicsLayer {
                            val lift = if (page == index) motionScale(motionBlend.value) else 1f
                            scaleX = scale * lift
                            scaleY = scaleX
                            val limitX = size.width * (scale - 1f) / 2
                            val limitY = size.height * (scale - 1f) / 2
                            translationX = pan.x.coerceIn(-limitX, limitX)
                            translationY = pan.y.coerceIn(-limitY, limitY)
                        }) {
                        @Composable
                        fun Layer(file: File?, originalLayer: Boolean = false, description: String? = null) {
                            if (file == null) return
                            AsyncImage(privatePhotoRequest(file, originalLayer), description, Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit, onSuccess = { result ->
                                    val drawable = result.result.drawable
                                    if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0)
                                        photoAspect = drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight
                                })
                        }
                        Layer(tile.file, description = "相册照片 ${page + 1} / ${rows.size}")
                        Layer(preview)
                        Layer(full, originalLayer = true)
                    }
                    if (page == index && moving && !scrolling && !closing && focus) key(current.id,current.mediaKey) {
                        MotionOverlay(repo, current, live, controls, photoAspect, motionBlend, change={
                            playing=false
                            played=true
                            if (it != null) { scale=1f; pan=Offset.Zero }
                            live=it
                        },complete={ success ->
                            if (live == MotionPlay.AUTO) finished=success
                            live=null
                        })
                    }
                    if (active && !scrolling && loaded.file == null && live == null && (loaded.failed || original || tile.file == null)) {
                        if (loaded.failed) FilledTonalButton({ retry++ }) { Text(if (original) "原图加载失败，重试" else "预览图加载失败，重试") }
                        else CircularProgressIndicator(Modifier.size(32.dp))
                    }
                }
            }
                if (showBars && journal != null && !playing && !selection.play) {
                    FilledTonalButton(onClick = {
                        requestedId = if (original) null else row.id
                    }, modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 6.dp)
                        .heightIn(min = 48.dp), enabled = !scrolling,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Paper, contentColor = Rose)) {
                        Text(originalLabel)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().albumBar(barSpace, barOpacity, top = false)) {
                saveError?.let { Text(it, color = Terracotta) }
                if (rows.size > 1) {
                    val strip = rememberLazyListState()
                    val half = with(LocalDensity.current) { 24.dp.roundToPx() }
                    LaunchedEffect(index) { strip.animateScrollToItem(index, -strip.layoutInfo.viewportSize.width / 2 + half) }
                    LazyRow(Modifier.fillMaxWidth().padding(top = 6.dp), state = strip, horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)) {
                        items(rows, key = { it.id }) { item ->
                            val shape = RoundedCornerShape(7.dp)
                            AlbumTile(repo, data, item, Modifier.size(48.dp).clip(shape)
                                .then(if (item.id == row.id) Modifier.border(3.dp, Rose, shape) else Modifier)) {
                                playing = false
                                scope.launch { pager.scrollToPage(rows.indexOf(item)) }
                            }
                        }
                    }
                }
                if (journal != null && !playing && !selection.play) {
                    PhotoActions(repo,data,row,journal)
                } else Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ playing = false; requestedId = if (original) null else row.id },
                        Modifier.background(Paper, CircleShape)) { Text(originalLabel) }
                    Row(Modifier.background(Paper, CircleShape), verticalAlignment = Alignment.CenterVertically) {
                        if (rows.size > 1) IconButton({
                            if (!playing && index == rows.lastIndex) scope.launch { pager.scrollToPage(0) }
                            playing = !playing
                        }) {
                            if (playing) Text("暂停", style = MaterialTheme.typography.labelLarge)
                            else Icon(Icons.Default.PlayArrow, "播放照片")
                        }
                        IconButton({ playing = false; locate(row.id) }) {
                            Icon(Icons.Outlined.LocationOn, "照片位置")
                        }
                    }
                    if (delete != null && row.optString("owner") == data.session?.id)
                        IconButton({ playing = false; delete(row) }, Modifier.background(Paper, CircleShape)) {
                            Icon(Icons.Outlined.Delete, "删除照片", tint = Terracotta)
                        }
                    else Spacer(Modifier.size(48.dp))
                }
            }
        }
    }
}
