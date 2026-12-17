package app.couplespace.twogether

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun cameraName(make: String?, model: String?): String? {
    val brand = make?.trim().orEmpty()
    val device = model?.trim().orEmpty()
    return when {
        device.startsWith(brand, ignoreCase = true) -> device
        else -> "$brand $device".trim()
    }.ifBlank { null }
}

private fun decimal(n: Double, digits: Int = 2): String =
    String.format(Locale.ROOT, "%.${digits}f", n).trimEnd('0').trimEnd('.')

internal fun shutterLabel(seconds: Double): String? {
    if (!seconds.isFinite() || seconds <= 0) return null
    if (seconds < 1) {
        val inverse = 1 / seconds
        val denominator = inverse.roundToInt()
        if (denominator > 1 && abs(inverse - denominator) < .01) return "1/$denominator 秒"
        if (seconds < .001) return "1/${decimal(inverse)} 秒"
    }
    return "${decimal(seconds, 5)} 秒"
}

private data class PhotoInfo(
    val size: Long,
    val lines: List<Pair<String, String>>,
    val gps: GeoPoint?,
)

private fun readInfo(file: File, row: JSONObject): PhotoInfo {
    val exif = runCatching { ExifInterface(file) }.getOrNull()
    fun attr(tag: String) = runCatching { exif?.getAttribute(tag)?.trim() }.getOrNull()
        ?.takeUnless { it.isBlank() || it.equals("unknown", true) }
    fun number(tag: String) = runCatching { exif?.getAttributeDouble(tag, Double.NaN) }.getOrNull()
        ?.takeIf { it.isFinite() && it > 0 }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val date = exifCaptureTime(attr(ExifInterface.TAG_DATETIME_ORIGINAL))
        ?: albumCaptureTime(row.optString("capturedAt"))
    val fields = buildList {
        date?.let { add("拍摄时间" to it.format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm:ss"))) }
        cameraName(attr(ExifInterface.TAG_MAKE),attr(ExifInterface.TAG_MODEL))?.let { add("拍摄设备" to it) }
        attr(ExifInterface.TAG_LENS_MODEL)?.let { add("镜头" to it) }
        (number(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY) ?: number(ExifInterface.TAG_ISO_SPEED))
            ?.let { add("ISO" to it.roundToInt().toString()) }
        number(ExifInterface.TAG_EXPOSURE_TIME)?.let(::shutterLabel)?.let { add("快门时间" to it) }
        number(ExifInterface.TAG_F_NUMBER)?.let { add("光圈" to "ƒ/${decimal(it)}") }
        number(ExifInterface.TAG_FOCAL_LENGTH)?.let { add("焦距" to "${decimal(it)} mm") }
        number(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.let { add("等效焦距" to "${decimal(it)} mm") }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val rotated = exif?.rotationDegrees in listOf(90,270)
            val (w,h) = if (rotated) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
            add("分辨率" to "$w × $h")
        }
        bounds.outMimeType?.let { add("格式" to it.substringAfter('/').uppercase(Locale.ROOT)) }
    }
    val gps = if (row.optString("gpsSource") == "hidden") null else runCatching {
        exif?.latLong?.takeIf { it[0] in -90.0..90.0 && it[1] in -180.0..180.0 }
            ?.let { GeoPoint(it[0],it[1]) }
    }.getOrNull()
    return PhotoInfo(file.length(),fields,gps)
}

@Composable
internal fun PhotoInfoSheet(repo: CoupleRepository, row: JSONObject, location: String, uploader: String, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var info by remember(row.id, row.mediaKey) { mutableStateOf<PhotoInfo?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var address by remember(row.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(row.id,row.mediaKey,retry) {
        failed = false
        try {
            info = withContext(Dispatchers.IO) {
                readInfo(repo.albumImage(row,AlbumSize.ORIGINAL),row)
            }
        } catch (_: IOException) { failed = true }
          catch (_: IllegalArgumentException) { failed = true }
    }
    val point = info?.gps
    val samePlace = point != null && point == row.optJSONObject("confirmedPoint").mapPoint()
    LaunchedEffect(point, location, samePlace) {
        if (point != null) {
            address = if (samePlace && location.isNotBlank()) location else withContext(Dispatchers.IO) {
                runCatching { point.photoPlace(context) }.getOrNull() ?: point.offlinePlace(context)
            }
        }
    }
    PanelSheet("照片信息", close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=PageMargin)
            .padding(bottom=20.dp)) {
            @Composable fun Field(label: String, value: String) {
                Row(Modifier.fillMaxWidth().heightIn(min=44.dp).padding(vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(label,Modifier.width(96.dp),color=Muted)
                    Text(value,Modifier.weight(1f),textAlign=TextAlign.End)
                }
            }
            val details = info
            if (details == null) {
                if (failed) TextButton({ retry++ }) { Text("原图读取失败，重试") }
                else {
                    Text("正在读取原图…", color=Muted)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=12.dp))
                }
            } else {
                for ((label,value) in details.lines) Field(label,value)
                Field("文件大小", Formatter.formatFileSize(context,details.size))
                if (point != null) {
                    address?.let { Field("拍摄地点",it) }
                    Field("拍摄坐标",String.format(Locale.ROOT,"%.5f°, %.5f°",point.latitude,point.longitude))
                }
                if (details.lines.none { it.first in listOf("拍摄设备","镜头","快门时间","ISO","焦距","光圈") })
                    Text("原图未记录相机参数",Modifier.padding(vertical=8.dp),color=Muted)
                HorizontalDivider(color=Line)
            }
            if (location.isNotBlank() && (point == null || row.optJSONObject("confirmedPoint").mapPoint() != point))
                Field("相册位置",location)
            Field("上传者",uploader)
            recordCreatedAt(row.optString("created"))?.let {
                Field("上传时间",it.format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")))
            }
        }
    }
}
