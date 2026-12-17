package app.couplespace.twogether

import android.graphics.Bitmap
import androidx.compose.animation.core.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import android.graphics.drawable.BitmapDrawable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
private fun CoupleSignature(active: Boolean) {
    val pair = LocalPortraits.current
    val beat = remember { Animatable(1f) }
    LaunchedEffect(active) {
        beat.snapTo(1f)
        if (!active) return@LaunchedEffect
        val motion = currentCoroutineContext()[MotionDurationScale]
        snapshotFlow { motion?.scaleFactor ?: 1f }.collectLatest { speed ->
            beat.snapTo(1f)
            if (speed <= 0f) return@collectLatest
            while (true) {
                beat.animateTo(1.19f, tween(145))
                beat.animateTo(1f, tween(135))
                beat.animateTo(1.1f, tween(110))
                beat.animateTo(1f, tween(210))
                kotlinx.coroutines.delay(960L)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(pair.me.name, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.size(30.dp).graphicsLayer { scaleX = beat.value; scaleY = scaleX },
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Favorite, null, Modifier.size(30.dp), tint = Color(0xFFFFB1B0))
            Icon(Icons.Filled.Favorite, "相爱", Modifier.size(21.dp), tint = Color(0xFFD84968))
        }
        Text(pair.partner.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun RelationshipHeader(
    photo: Any?, start: LocalDate?, today: LocalDate, modifier: Modifier, short: Boolean,
    active: Boolean = false, anniversary: Boolean = false, greeting: String? = null,
    changeCover: (() -> Unit)? = null,
) {
    val caption: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)
            .padding(top = if (short) 6.dp else 12.dp, bottom = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            CoupleSignature(active)
            if (start == null) {
                Text("我们的第一天", Modifier.padding(top = 12.dp), style = LetterStyle)
                Text("开始日待设置", style = MaterialTheme.typography.labelMedium)
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val number = relationshipDays(start, today).toString()
                    val density = LocalDensity.current
                    val available = with(density) { (maxWidth - 18.dp).toSp().value }
                    val unitSize = minOf(17f, available / 10f)
                    val size = minOf(if (short) 42f else 54f, (available - 4 * unitSize) / (.66f * number.length))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("在一起", style = MaterialTheme.typography.titleMedium, fontSize = unitSize.sp)
                        Text(number, fontWeight = FontWeight.ExtraBold, fontSize = size.sp, lineHeight = (size + 6).sp,
                            letterSpacing = (-1).sp, color = if (photo == null) Rose else Color.White, maxLines = 1)
                        Text("天", style = MaterialTheme.typography.titleMedium, fontSize = unitSize.sp)
                    }
                }
                Text(start.format(DateTimeFormatter.ofPattern("yyyy.MM.dd")) + " 起",
                    modifier = Modifier.background(if (photo == null) Paper.copy(alpha = .74f) else Color.Black.copy(alpha = .24f),
                        CircleShape).padding(horizontal = 12.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    Box(modifier.clip(Panel)) {
        if (photo == null) {
            GardenScene(Modifier.fillMaxSize(), active, anniversary, greeting, header = caption)
        } else {
            val context = LocalContext.current
            val request = remember(photo, context) {
                ImageRequest.Builder(context).data(photo).diskCachePolicy(CachePolicy.DISABLED).build()
            }
            AsyncImage(request, "共同背景", Modifier.matchParentSize().background(PhotoCanvas),
                contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color.Black.copy(alpha = .63f), .45f to Color.Black.copy(alpha = .55f),
                1f to Color.Transparent)))
            CompositionLocalProvider(LocalContentColor provides Color.White, content = caption)
        }
        if (changeCover != null) {
            IconButton(onClick = changeCover, modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp)) {
                Box(Modifier.size(33.dp).background(Paper.copy(alpha = .92f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(PictureIcon, "更换恋爱天数背景", Modifier.size(19.dp), tint = SelectedInk)
                }
            }
        }
    }
}

@Composable
internal fun SharedCoverSheet(repo: CoupleRepository, data: ScreenData, space: JSONObject,
                              start: LocalDate?, today: LocalDate, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val current = mediaAt(repo, data, "spaces", space, "cover")
    val hasCover = space.filenames("cover").isNotEmpty()
    val album = data.items("album")
    val photos = remember(album) {
        album.asReversed().filter { row -> row.filenames("photo").any { !isAlbumVideo(it) } }
    }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy = reading || saving || saved

    fun choose(source: Any) {
        if (busy) return
        reading = true
        error = null
        scope.launch {
            try {
                val request = ImageRequest.Builder(context).data(source).allowHardware(false)
                    .size(1600, 1600).scale(Scale.FIT)
                    .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
                val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap
                if (bitmap == null) error = "没能读取这张照片，请换一张"
                else {
                    preview = bitmap
                    restoring = false
                }
            } finally {
                reading = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(::choose) }
    fun save() {
        if (busy || (!restoring && preview == null)) return
        val bitmap = preview
        saving = true
        error = null
        scope.launch {
            try {
                if (restoring) {
                    repo.save("spaces", json("cover" to ""), space.id)
                } else withContext(Dispatchers.IO) {
                    // Only the rendered pixels are shared. Keep the source file and its EXIF data out of the upload.
                    val file = File.createTempFile("cover-", ".jpg", context.cacheDir)
                    try {
                        file.outputStream().buffered().use {
                            if (!checkNotNull(bitmap).compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException()
                        }
                        repo.save("spaces", json(), space.id, field = "cover",
                            files = listOf(Attachment("cover.jpg", "image/jpeg", file)))
                    } finally {
                        file.delete()
                    }
                }
                saved = true
            } catch (_: IOException) {
                error = "背景没能同步，请检查网络后重试"
            } catch (_: IllegalStateException) {
                error = "请重新登录后再试"
            } finally {
                saving = false
            }
        }
    }
    ActionSheet(onDismiss = close, dismissEnabled = !busy, onSaved = if (saved) close else null) {
        val dismiss = LocalSheetDismiss.current
        Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin).padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("恋爱天数背景", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = dismiss, enabled = !busy) { Text("取消") }
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                RelationshipHeader(if (restoring) null else preview ?: current, start, today,
                    Modifier.fillMaxWidth().height(250.dp), short = true, active = true)
                if (photos.isNotEmpty()) {
                    Text("共同相册", style = MaterialTheme.typography.titleMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(photos, key = { it.id }) { row ->
                            AlbumTile(repo, data, row, Modifier.size(74.dp).clip(ControlShape)) {
                                if (!busy) scope.launch {
                                    reading = true
                                    val file = try { repo.albumImage(row, AlbumSize.PREVIEW) }
                                        catch (_: IOException) { error = "照片加载失败"; null }
                                    reading = false
                                    if (file != null) choose(file)
                                }
                            }
                        }
                    }
                }
                if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Terracotta) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.weight(1f), enabled = !busy) { Text("从手机选照片") }
                    if (hasCover || preview != null) {
                        TextButton(onClick = { preview = null; restoring = hasCover; error = null }, enabled = !busy && !restoring) {
                            Text(if (hasCover) "恢复花园" else "取消选择")
                        }
                    }
                }
            }
            if (restoring || preview != null) {
                PrimaryButton(onClick = ::save, modifier = Modifier.fillMaxWidth(), enabled = !busy, working = saving) {
                    Text(if (restoring) "双方首页恢复花园" else "设为两人的背景")
                }
            }
        }
    }
}
