package app.couplespace.twogether

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.amap.api.maps.model.CircleOptions
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.IOException

internal data class MapPlace(val point: GeoPoint, val title: String, val city: String, val photos: List<JSONObject>,
                             val pin: JSONObject? = null, val address: String = "")

private fun mapPlaces(album: List<JSONObject>, pins: List<JSONObject>): List<MapPlace> {
    val byId = album.associateBy { it.id }
    val tagged = album.asReversed().groupBy { it.optJSONObject("confirmedPoint").mapPoint() }
    val saved = pins.asReversed().mapNotNull { pin ->
        val point = pin.mapPoint() ?: return@mapNotNull null
        MapPlace(point, pin.optString("title"), pin.optString("city"), pin.filenames("photos").mapNotNull { byId[it] },
            pin, pin.optString("address"))
    }
    return saved + tagged.mapNotNull { (point, items) ->
        if (point == null) return@mapNotNull null
        val city = items.first().optString("city")
        MapPlace(point, city.ifBlank { recordDateLabel(recordDate(items.first())) }, city, items)
    }
}

internal fun mapOverview(bubbles: List<GeoPoint>, avatars: List<GeoPoint>): List<GeoPoint> =
    (bubbles + avatars).distinct()

private val avatarSize = 48.dp
private val bubbleWidth = 60.dp
private val bubbleHeight = 65.dp

internal fun placeAvatar(preferred: IntRect, obstacles: List<IntRect>, viewport: IntRect): IntRect {
    if (!viewport.contains(preferred.center)) return preferred
    val hits = obstacles.filter(preferred::overlaps)
    if (hits.isEmpty()) return preferred
    // Keep the bubble tip on its location. Move the avatar the shortest clear distance.
    return listOf(
        IntOffset(0, hits.maxOf { it.bottom } - preferred.top),
        IntOffset(0, hits.minOf { it.top } - preferred.bottom),
        IntOffset(hits.minOf { it.left } - preferred.right, 0),
        IntOffset(hits.maxOf { it.right } - preferred.left, 0)
    ).sortedBy { kotlin.math.abs(it.x) + kotlin.math.abs(it.y) }
        .map { preferred.translate(it) }
        .firstOrNull { candidate ->
            candidate.left >= viewport.left && candidate.right <= viewport.right &&
                candidate.top >= viewport.top && candidate.bottom <= viewport.bottom &&
                obstacles.none(candidate::overlaps)
        } ?: preferred
}

internal fun nearbyAvatarShifts(mineX: Int, peerX: Int, width: Int, size: Int, margin: Int): Pair<Int, Int> {
    // Keep the pair together at either edge without pinning off-screen locations during a pan.
    val middle = (mineX + peerX) / 2
    val inset = size + margin
    val split = if (mineX in 0..width && peerX in 0..width && width >= 2 * inset)
        middle.coerceIn(inset, width - inset) else middle
    val left = split - size + size / 2
    val right = split + size / 2
    return if (mineX <= peerX) (left - mineX) to (right - peerX)
        else (right - mineX) to (left - peerX)
}

@Composable
internal fun HomeMap(repo: CoupleRepository, data: ScreenData, location: LiveLocation, state: LocationState,
                     modifier: Modifier, open: () -> Unit) {
    val album = data.items("album")
    val pins = data.items("map_pins")
    val groups = remember(album, pins) { mapPlaces(album, pins).groupBy { it.point } }
    val mine = state.own
    val peer = state.partner?.point
    val bounds = mapOverview(groups.keys.toList(), listOfNotNull(mine?.geo(), peer?.geo()))
    var selected by remember { mutableStateOf<GeoPoint?>(null) }
    var editing by remember { mutableStateOf<MapPlace?>(null) }
    var viewer by remember { mutableStateOf<AlbumSelection?>(null) }
    var sharing by remember { mutableStateOf(false) }
    Surface(modifier, shape = Panel, color = Paper, border = BorderStroke(1.dp, Line)) {
        Column {
            MapSurface(Modifier.fillMaxWidth().height(188.dp).clipToBounds(), bounds, overview = true) { camera ->
                Box(Modifier.matchParentSize().clickable(onClickLabel = "展开地图", onClick = open))
                PlaceMarkers(camera, repo, data, groups, mine, peer) { selected = it }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable(onClick = open),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text("双人地图", style = MaterialTheme.typography.titleMedium)
                        val label = when {
                            peer != null && mine != null -> "相距约 " + formatDistance(mine.geo().distanceTo(peer.geo())) + " · " + peer.updatedLabel()
                            peer != null -> "伴侣位置 · ${peer.updatedLabel()} 更新"
                            state.partner != null -> "等待伴侣更新位置"
                            groups.isNotEmpty() -> "${groups.size} 个地点"
                            else -> "伴侣未共享位置"
                        }
                        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "展开双人地图", tint = Muted)
                }
                TextButton({ sharing = true }) {
                    Text(when {
                        !state.enabled -> "已关闭"
                        !state.authorized -> "授权共享"
                        state.error != null -> "更新失败"
                        else -> "共享中"
                    })
                }
            }
        }
    }
    if (sharing) PanelSheet("位置共享", { sharing = false }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = 12.dp)) { SharingControls(location, state) }
    }
    selected?.let { point ->
        val group = groups[point].orEmpty()
        if (group.isNotEmpty()) PlaceDetails(repo, data, group, { selected = null }, { editing = it }, { viewer = it })
        else LaunchedEffect(point) { selected = null }
    }
    editing?.let { place -> PlaceEditor(repo, data, place, { editing = null }) { editing = null; selected = null } }
    viewer?.let { AlbumViewer(repo, data, it, close = { viewer = null }) }
}

@Composable
private fun BoxScope.PlaceMarkers(camera: MapCamera, repo: CoupleRepository, data: ScreenData,
                                  groups: Map<GeoPoint, List<MapPlace>>, mine: SharedPoint?, peer: SharedPoint?,
                                  select: (GeoPoint) -> Unit) {
    val context = LocalContext.current
    val projected = remember(groups, context) { groups.mapValues { it.key.display(context) } }
    val frame = camera.frame
    BoxWithConstraints(Modifier.matchParentSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val visible = remember(projected, frame, width, height) {
            projected.mapNotNull { (point, position) ->
                val xy = camera.map.projection.toScreenLocation(position) ?: return@mapNotNull null
                if (xy.x !in 0..width || xy.y !in 0..height) null else point to IntOffset(xy.x, xy.y)
            }
        }
        val bubbleSize = with(LocalDensity.current) { IntSize(bubbleWidth.roundToPx(), bubbleHeight.roundToPx()) }
        val anchor = IntOffset(bubbleSize.width / 2, bubbleSize.height)
        for ((point, offset) in visible) key(point) {
            val group = groups.getValue(point)
            val photos = remember(group) { group.flatMap { it.photos }.distinctBy { it.id }.sortedBy { it.video } }
            Box(Modifier.offset { offset - anchor }.size(bubbleWidth, bubbleHeight).clickable { select(point) },
                contentAlignment = Alignment.TopCenter) {
                Box(Modifier.align(Alignment.BottomCenter).offset(y = (-3).dp).size(14.dp).rotate(45f).background(Paper))
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(15.dp)).background(Paper).padding(3.dp),
                    contentAlignment = Alignment.Center) {
                    if (photos.isEmpty()) Icon(Icons.Outlined.LocationOn, group.first().title, tint = Rose)
                    else AlbumTile(repo, data, photos.first(), Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)))
                }
                if (photos.size > 1) Text(photos.size.toString(), Modifier.align(Alignment.TopEnd)
                    .background(Rose, CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium)
            }
        }
        val size = with(LocalDensity.current) { avatarSize.roundToPx() }
        val margin = with(LocalDensity.current) { 8.dp.roundToPx() }
        val minePosition = remember(mine) { mine?.geo()?.display(context) }
        val peerPosition = remember(peer) { peer?.geo()?.display(context) }
        val positions = remember(minePosition, peerPosition, frame, width, height, size, margin, visible, bubbleSize) {
            val projection = camera.map.projection
            val a = minePosition?.let(projection::toScreenLocation)
            val b = peerPosition?.let(projection::toScreenLocation)
            val shifts = if (a != null && b != null && kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) < size)
                nearbyAvatarShifts(a.x, b.x, width, size, margin)
            else 0 to 0
            fun avatar(xy: android.graphics.Point, dx: Int) =
                IntRect(IntOffset(xy.x + dx - size / 2, xy.y - size / 2), IntSize(size, size))
            val bubbles = visible.map { IntRect(it.second - anchor, bubbleSize) }
            val viewport = IntRect(margin, margin, width - margin, height - margin)
            val other = b?.let { avatar(it, shifts.second) }
            val first = a?.let { placeAvatar(avatar(it, shifts.first), bubbles + listOfNotNull(other), viewport) }
            val second = other?.let { placeAvatar(it, bubbles + listOfNotNull(first), viewport) }
            first?.topLeft to second?.topLeft
        }
        if (mine != null) AvatarPin(camera, mine, true, positions.first)
        if (peer != null) AvatarPin(camera, peer, false, positions.second)
    }
}

@Composable
internal fun CoupleMap(repo: CoupleRepository, data: ScreenData, location: LiveLocation, state: LocationState,
                       resumed: Boolean, modifier: Modifier) {
    val album = data.items("album")
    val pins = data.items("map_pins")
    val places = remember(album, pins) { mapPlaces(album, pins) }
    val cities = remember(places) { places.map { it.city }.filter(String::isNotBlank).distinct().sorted() }
    var selected by remember { mutableStateOf<GeoPoint?>(null) }
    var editing by remember { mutableStateOf<MapPlace?>(null) }
    var filter by remember { mutableStateOf("") }
    var listing by remember { mutableStateOf(false) }
    var mapReady by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf<AlbumSelection?>(null) }
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fix by remember { mutableStateOf<SharedPoint?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { granted -> granted }) locating = true else error = "定位需要位置权限"
    }
    LaunchedEffect(fix, resumed) {
        val current = fix ?: return@LaunchedEffect
        if (resumed) delay((current.freshUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        fix = null
    }
    val mine = if (resumed) state.own ?: fix else null
    val peer = state.partner?.point
    val groups = remember(places, filter) {
        places.filter { filter.isBlank() || it.pin?.optString("category") == filter }.groupBy { it.point }
    }
    val avatars = listOfNotNull(mine?.geo(), peer?.geo())
    val overview = mapOverview(groups.keys.toList(), avatars)
    Column(modifier) {
        MapSurface(Modifier.weight(1f).fillMaxWidth().clipToBounds(), overview,
            longPress = { editing = MapPlace(it, "", "", emptyList()) }) { camera ->
            LaunchedEffect(camera, filter, groups.keys) { camera.fit(overview) }
            DisposableEffect(camera) {
                mapReady = true
                onDispose { mapReady = false }
            }
            LaunchedEffect(locating, resumed) {
                if (!locating || !resumed) return@LaunchedEffect
                error = null
                try {
                    val raw = location.currentPoint()
                    val now = SystemClock.elapsedRealtime()
                    val point = SharedPoint(raw.getDouble("latitude"), raw.getDouble("longitude"),
                        raw.getDouble("accuracy"), raw.getBoolean("approximate"), System.currentTimeMillis(),
                        now + 30000 - raw.getLong("age"))
                    fix = point
                    camera.focus(point.geo(), if (point.approximate) 12f else 16f)
                } catch (_: IOException) { error = "定位失败，请重试" }
                catch (_: SecurityException) { error = "定位权限已关闭" }
                finally { locating = false }
            }
            PlaceMarkers(camera, repo, data, groups, mine, peer) { selected = it }
            val context = LocalContext.current
            Row(Modifier.align(Alignment.TopCenter).padding(10.dp).background(Paper, CircleShape)
                .horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                for ((value, label) in listOf("" to "全部", "food" to "美食", "travel" to "旅行")) {
                    TextButton({ filter = value }, modifier = if (value == filter) Modifier.background(Blush, CircleShape) else Modifier) { Text(label) }
                }
                IconButton({ searching = true }) { Icon(Icons.Default.Search, "搜索地点") }
                IconButton({ editing = MapPlace(camera.map.cameraPosition.target.gps(context), "", "", emptyList()) }) {
                    Icon(Icons.Default.Add, "在地图中心打卡")
                }
            }
            Column(Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton({ camera.fit(overview) }) { Icon(CoupleIcon, "查看全部点位") }
                FilledTonalIconButton({
                    when {
                        state.own != null -> camera.focus(state.own.geo(), if (state.own.approximate) 12f else 16f)
                        location.hasPermission() -> locating = true
                        else -> permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                }, enabled = !locating) {
                    if (locating) CircularProgressIndicator(Modifier.size(20.dp))
                    else Icon(Icons.Outlined.LocationOn, "定位自己")
                }
            }
            if (searching) PlaceSearch({ searching = false }) {
                searching = false
                camera.focus(it.point)
                editing = it
            }
            if (listing) PanelSheet("点亮 ${cities.size} 座城市", { listing = false }) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(places.sortedBy { it.city }) { place ->
                        ListItem(headlineContent = { Text(place.title) },
                            supportingContent = { Text(listOf(place.city.takeUnless { it == place.title }, place.pin?.optString("day"),
                                "${place.photos.size} 项影像").filterNotNull().filter(String::isNotBlank).joinToString(" · ")) },
                            modifier = Modifier.clickable {
                                filter = ""
                                listing = false
                                camera.focus(place.point)
                                selected = place.point
                            })
                    }
                }
            }
            if (peer != null) TextButton({ camera.focus(peer.geo(), if (peer.approximate) 12f else 16f) },
                Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).background(Paper, CircleShape)) {
                Text((if (peer.approximate) "伴侣大致位置" else "定位伴侣") + " · " + peer.updatedLabel())
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = PageMargin), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ listing = true }, enabled = mapReady && places.isNotEmpty()) { Text("${cities.size} 座城市 · ${places.size} 个地点") }
            Spacer(Modifier.weight(1f))
            Text(error ?: if (peer == null) (if (state.partner == null) "对方未共享位置" else "等待对方定位") else if (mine == null) "对方共享中"
                else "相距约 " + formatDistance(mine.geo().distanceTo(peer.geo())),
                color = if (error == null) Muted else Terracotta, style = MaterialTheme.typography.labelMedium)
        }
    }
    selected?.let { point ->
        val group = groups[point].orEmpty()
        if (group.isNotEmpty()) PlaceDetails(repo, data, group, { selected = null }, { editing = it }, { viewer = it })
        else LaunchedEffect(point) { selected = null }
    }
    editing?.let { place -> PlaceEditor(repo, data, place, { editing = null }) { editing = null; selected = null; filter = "" } }
    viewer?.let { AlbumViewer(repo, data, it, close = { viewer = null }) }
}

private fun formatDistance(metres: Double) = if (metres < 1000) "${metres.toInt()} 米" else "%.1f 公里".format(metres / 1000)

@Composable
internal fun AvatarPin(camera: MapCamera, point: SharedPoint, own: Boolean, topLeft: IntOffset? = null) {
    val context = LocalContext.current
    val position = remember(point.latitude, point.longitude) { point.geo().display(context) }
    val outline = if (own) Rose else Terracotta
    if (point.approximate) DisposableEffect(camera, position, point.accuracy, outline) {
        val circle = camera.map.addCircle(CircleOptions().center(position).radius(point.accuracy)
            .strokeColor(outline.toArgb()).strokeWidth(2f).fillColor(outline.copy(.16f).toArgb()))
        onDispose { circle?.remove() }
    }
    val radius = with(LocalDensity.current) { avatarSize.roundToPx() / 2 }
    val offset = topLeft ?: remember(camera, position, camera.frame, radius) {
        camera.map.projection.toScreenLocation(position)?.let { IntOffset(it.x - radius, it.y - radius) }
    } ?: return
    GardenAvatar(own, Modifier.offset { offset }.size(avatarSize)
        .semantics { contentDescription = if (own) "我的位置" else "伴侣位置" }
        .background(Paper, CircleShape).border(3.dp, outline, CircleShape).padding(5.dp))
}
