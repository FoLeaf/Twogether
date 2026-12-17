package app.couplespace.twogether

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.geocoder.GeocodeSearch
import com.amap.api.services.geocoder.RegeocodeQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

internal fun JSONObject?.mapPoint(): GeoPoint? =
    if (this == null || !has("latitude") || !has("longitude")) null else GeoPoint(getDouble("latitude"), getDouble("longitude"))
internal fun GeoPoint.jsonPoint() = json("latitude" to latitude, "longitude" to longitude)

internal data class AlbumCity(val name: String, val center: GeoPoint, val media: List<JSONObject>) {
    val key get() = "$name:${center.latitude}:${center.longitude}"
}

internal fun albumCities(rows: List<JSONObject>): List<AlbumCity> {
    val groups = ArrayList<AlbumCity>()
    for (row in rows) {
        val name = row.optString("city").trim().takeIf(String::isNotEmpty) ?: continue
        val center = row.optJSONObject("cityCenter").mapPoint() ?: continue
        val same = groups.indexOfFirst { it.name.equals(name, ignoreCase = true) && it.center.distanceTo(center) < 30_000 }
        if (same == -1) groups.add(AlbumCity(name, center, listOf(row)))
        else groups[same] = groups[same].let { it.copy(media = it.media + row) }
    }
    return groups
}

private fun ExifInterface.coordinates(): GeoPoint? = latLong?.takeIf {
    it[0] in -90.0..90.0 && it[1] in -180.0..180.0
}?.let { GeoPoint(it[0], it[1]) }

internal data class PhotoMetadata(val point: GeoPoint?, val capturedAt: LocalDateTime?)

private val exifClock = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

internal fun exifCaptureTime(value: String?): LocalDateTime? = value?.let {
    runCatching { LocalDateTime.parse(it.trim(), exifClock) }.getOrNull()?.takeIf { time -> time.year > 0 }
}

internal fun File.photoMetadata(): PhotoMetadata {
    val exif = runCatching { ExifInterface(this) }.getOrNull()
    return PhotoMetadata(
        runCatching { exif?.coordinates() }.getOrNull(),
        exifCaptureTime(exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
    )
}

internal fun GeoPoint.photoPlace(context: Context): String? {
    if (!initializeMapIfAllowed(context)) return null
    val point = display(context)
    val query = RegeocodeQuery(LatLonPoint(point.latitude, point.longitude), 200f, GeocodeSearch.AMAP)
    val address = GeocodeSearch(context).getFromLocation(query) ?: return null
    val city = address.city.orEmpty().ifBlank { address.province.orEmpty() }
    val parts = listOfNotNull(readablePlace(city), readablePlace(address.district),
        readablePlace(address.streetNumber?.street) ?: readablePlace(address.township)).distinct()
    return if (parts.isEmpty()) readablePlace(address.formatAddress) else parts.joinToString(" · ")
}

internal fun readMediaLocation(context: Context, selected: Uri): GeoPoint? {
    if (Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(context,
            Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching {
        val media = if (selected.authority == MediaStore.AUTHORITY) selected
            else MediaStore.getMediaUri(context, selected) ?: return null
        context.contentResolver.openInputStream(MediaStore.setRequireOriginal(media))?.use { ExifInterface(it).coordinates() }
    }.getOrNull()
}

internal fun writeConfirmedPhotoGps(file: File, point: JSONObject) {
    val destination = point.mapPoint() ?: return
    val exif = ExifInterface(file)
    if (exif.latLong != null) return
    exif.setLatLong(destination.latitude, destination.longitude)
    exif.saveAttributes()
}

@Composable
internal fun AlbumLocationEditor(repo: CoupleRepository, data: ScreenData, row: JSONObject, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val original = row.optJSONObject("photoPoint").mapPoint()
    val saved = row.optJSONObject("confirmedPoint").mapPoint()
    var capture by remember(row.id, original) { mutableStateOf(original) }
    var target by remember(row.id) { mutableStateOf(saved) }
    var picking by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val hasLocation = saved != null || row.optJSONObject("cityCenter") != null
    fun action(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { attempt("位置未能更新，请重试", work)?.let { error = it } }
            finally { busy = false }
        }
    }
    EditorSheet(if (row.video) "视频位置" else "照片位置", busy, target != null && target != saved,
        close, error = error, save = {
            val chosen = target ?: return@EditorSheet
            action {
                val payload = if (chosen == capture) json("mode" to "photo", "photoPoint" to chosen.jsonPoint())
                    else json("mode" to "manual", "confirmedPoint" to chosen.jsonPoint())
                repo.albumLocation(row.id, payload)
                close()
            }
        }) {
        AlbumTile(repo, data, row, Modifier.fillMaxWidth().aspectRatio(2.4f).clip(Panel))
        ToolCard {
            val cached = repo.mediaFile("album", row, "photo")
            if (!row.video && (capture != null || cached != null)) {
                DetailButton("使用照片位置", when {
                    capture == null -> "读取位置"
                    target == capture -> "已选"
                    else -> ""
                }, PictureIcon, !busy) {
                    if (capture != null) target = capture
                    else action {
                        val file = cached ?: throw java.io.IOException()
                        val point = withContext(Dispatchers.IO) { file.photoMetadata().point }
                        if (point == null) {
                            error = "这张照片没有可读取的位置"
                        } else {
                            capture = point
                            target = point
                        }
                    }
                }
                HorizontalDivider(color = Line)
            }
            DetailButton("在地图上选点", if (target != null && target != capture) "已选" else "", enabled = !busy) {
                picking = true
            }
        }
        target?.let { selected ->
            key(selected) {
                PointMap(listOf(selected), Modifier.fillMaxWidth().height(168.dp).clip(Panel)) { picking = true }
            }
        }
        if (hasLocation) TextButton(enabled = !busy, onClick = { removing = true }) {
            Text("移除位置", color = Terracotta)
        }
    }
    if (picking) {
        var chosen by remember { mutableStateOf(target ?: capture) }
        FullPage(close = { picking = false }) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(systemInsets)) {
                Header("地图选点", back = { picking = false }, action = {
                    TextButton(enabled = chosen != null, onClick = {
                        target = chosen
                        error = null
                        picking = false
                    }) { Text("确认") }
                })
                PointMap(listOfNotNull(chosen), Modifier.weight(1f).fillMaxWidth()) { chosen = it }
            }
        }
    }
    if (removing) ConfirmDialog("从地图移除位置？", "移除", onDismiss = { removing = false }, working = busy, error = error) {
        action { repo.albumLocation(row.id, null); close() }
    }
}
