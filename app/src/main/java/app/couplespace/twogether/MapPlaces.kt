package app.couplespace.twogether

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.amap.api.maps.model.LatLng
import com.amap.api.services.core.AMapException
import com.amap.api.services.poisearch.PoiSearchV2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.LocalDate

@Composable
internal fun PlaceSearch(close: () -> Unit, choose: (MapPlace) -> Unit) {
    val context = LocalContext.current.applicationContext
    var keyword by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<MapPlace>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    PanelSheet("搜索地点", close) {
        Row(Modifier.padding(horizontal = PageMargin), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(keyword, { keyword = it }, Modifier.weight(1f), enabled = !busy, singleLine = true,
                label = { Text("店名或景点") }, colors = fieldColors(), shape = ControlShape)
            TextButton({
                busy = true
                error = null
                results = emptyList()
                scope.launch {
                    try {
                        results = withContext(Dispatchers.IO) {
                            PoiSearchV2(context, PoiSearchV2.Query(keyword.trim(), "", "")).searchPOI()?.pois.orEmpty().mapNotNull { poi ->
                                val point = poi.latLonPoint ?: return@mapNotNull null
                                MapPlace(LatLng(point.latitude, point.longitude).gps(context), poi.title.orEmpty(),
                                    poi.cityName.orEmpty(), emptyList(), address = poi.snippet.orEmpty())
                            }
                        }
                        if (results.isEmpty()) error = "未找到地点"
                    } catch (_: AMapException) { error = "地点搜索失败，请重试" }
                    finally { busy = false }
                }
            }, enabled = !busy && keyword.isNotBlank()) { Text("搜索") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, Modifier.padding(PageMargin), color = Terracotta) }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(results) { item ->
                ListItem(headlineContent = { Text(item.title) }, supportingContent = { Text(item.city + item.address) },
                    modifier = Modifier.clickable { choose(item) })
            }
        }
    }
}

@Composable
internal fun PlaceDetails(repo: CoupleRepository, data: ScreenData, places: List<MapPlace>, close: () -> Unit,
                          edit: (MapPlace) -> Unit, view: (AlbumSelection) -> Unit) {
    val photos = places.flatMap { it.photos }.distinctBy { it.id }
    PanelSheet(places.first().title, close) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(PageMargin),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(places.filter { it.pin != null }) { place ->
                val pin = checkNotNull(place.pin)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (place != places.first()) Text(place.title, style = MaterialTheme.typography.titleMedium)
                        Text(listOfNotNull(if (pin.optString("category") == "food") "美食" else "旅行", pin.optString("day"),
                            pin.optInt("rating").takeIf { it > 0 }?.let { "$it 星" }).joinToString(" · "), color = Muted)
                        if (place.address.isNotBlank()) Text(place.address)
                        if (pin.optString("notes").isNotBlank()) Text(pin.optString("notes"), style = LetterStyle)
                    }
                    IconButton({ edit(place) }) { Icon(Icons.Outlined.Edit, "编辑地点") }
                }
            }
            items(photos.chunked(3)) { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(3) { i ->
                        val tile = Modifier.weight(1f).aspectRatio(1f).clip(ControlShape)
                        val row = group.getOrNull(i)
                        if (row == null) Spacer(tile)
                        else AlbumTile(repo, data, row, tile) { view(AlbumSelection(row.id, photos.map { it.id })) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaceEditor(repo: CoupleRepository, data: ScreenData, place: MapPlace, close: () -> Unit, saved: () -> Unit) {
    val pin = place.pin
    var title by remember { mutableStateOf(place.title.take(100)) }
    var city by remember { mutableStateOf(place.city.take(100)) }
    var address by remember { mutableStateOf(place.address.take(200)) }
    var category by remember { mutableStateOf(pin?.optString("category") ?: "travel") }
    var rating by remember { mutableIntStateOf(pin?.optInt("rating") ?: 0) }
    var notes by remember { mutableStateOf(pin?.optString("notes").orEmpty()) }
    var day by remember { mutableStateOf(pin?.let { LocalDate.parse(it.getString("day")) } ?: LocalDate.now()) }
    var choosingDay by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf(place.photos.map { it.id }) }
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val draft = remember { newId() }
    val album = data.items("album")
    fun submit(remove: Boolean) {
        busy = true
        scope.launch {
            try {
                error = attempt("地点未能更新，请重试") {
                    if (remove) repo.remove("map_pins", checkNotNull(pin).id)
                    else repo.save("map_pins", place.point.jsonPoint().apply {
                        put("title", title.trim())
                        put("city", city.trim())
                        put("address", address.trim())
                        put("day", day.toString())
                        put("category", category)
                        put("rating", rating)
                        put("notes", notes.trim())
                        put("photos", JSONArray(photos.filter { id -> album.any { it.id == id } }))
                    }, id = pin?.id, draftId = draft)
                    saved()
                }
            } finally { busy = false }
        }
    }
    EditorSheet(if (pin == null) "添加地点" else "编辑地点", busy, title.isNotBlank(), close,
        save = { submit(false) }, error = error) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(category == "travel", { category = "travel" }, { Text("旅行") })
            FilterChip(category == "food", { category = "food" }, { Text("美食") })
            TextButton({ choosingDay = true }) { Text(day.toString()) }
        }
        OutlinedTextField(title, { if (it.length <= 100) title = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("地点名称") }, colors = fieldColors(), shape = ControlShape)
        OutlinedTextField(city, { if (it.length <= 100) city = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("城市") }, colors = fieldColors(), shape = ControlShape)
        OutlinedTextField(address, { if (it.length <= 200) address = it }, Modifier.fillMaxWidth(),
            label = { Text("详细地址") }, colors = fieldColors(), shape = ControlShape)
        if (album.isNotEmpty()) {
            Text("相册 · 已选 ${photos.size} 项", style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(album.asReversed(), key = { it.id }) { row ->
                    val selected = row.id in photos
                    Box(Modifier.size(80.dp).clip(ControlShape).clickable(enabled = selected || photos.size < 9) {
                        photos = if (selected) photos - row.id else photos + row.id
                    }) {
                        AlbumTile(repo, data, row, Modifier.matchParentSize())
                        if (selected) Icon(Icons.Default.Check, "已选择", Modifier.align(Alignment.TopEnd)
                            .background(Blush, CircleShape), tint = SelectedInk)
                    }
                }
            }
        }
        Row {
            for (star in 1..5) IconButton({ rating = if (rating == star) 0 else star }) {
                Icon(Icons.Default.Star, "$star 星", tint = if (star <= rating) Rose else Line)
            }
        }
        OutlinedTextField(notes, { if (it.length <= 2000) notes = it }, Modifier.fillMaxWidth(), minLines = 2,
            label = { Text("评价或故事") }, colors = fieldColors(), shape = ControlShape)
        if (pin != null) TextButton({ confirming = true }, enabled = !busy) { Text("删除地点", color = Terracotta) }
    }
    if (choosingDay) DateSheet("打卡日期", day, onDismiss = { choosingDay = false }) { day = it; choosingDay = false }
    if (confirming) ConfirmDialog("从双人地图删除「$title」？", onDismiss = { confirming = false }, working = busy, error = error) {
        submit(true)
    }
}
