package app.couplespace.twogether

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal fun JSONObject.albumTime() = albumCaptureTime(optString("capturedAt")) ?: recordCreatedAt(optString("created"))
internal val JSONObject.video get() = filenames("photo").any(::isAlbumVideo)
internal data class AlbumSelection(val id: String, val ids: List<String>, val play: Boolean = false)
internal data class AlbumLoad(val file: File? = null, val failed: Boolean = false)

@Composable
internal fun albumLoad(repo: CoupleRepository, row: JSONObject, size: AlbumSize, connected: Boolean, retry: Int = 0): AlbumLoad {
    var result by remember(row.id, row.filenames("photo").firstOrNull(), size) { mutableStateOf(AlbumLoad()) }
    LaunchedEffect(row.id, row.filenames("photo").firstOrNull(), size, connected, retry) {
        if (result.file == null) {
            result = AlbumLoad()
            result = try { AlbumLoad(repo.albumImage(row, size)) } catch (_: IOException) { AlbumLoad(failed = true) }
        }
    }
    return result
}

@Composable
internal fun AlbumTile(repo: CoupleRepository, data: ScreenData, row: JSONObject, modifier: Modifier, plain: Boolean = false, open: (() -> Unit)? = null) {
    Box(modifier.background(Blush).then(if (open == null) Modifier else Modifier.clickable(onClick = open)),
        contentAlignment = Alignment.Center) {
        if (row.video) {
            val file = repo.mediaFile("album", row, "photo")
            if (row.refs().isNotEmpty()) {
                val poster = albumLoad(repo,row,AlbumSize.TILE,data.connected)
                poster.file?.let { AsyncImage(privatePhotoRequest(it), null, Modifier.matchParentSize(), contentScale=ContentScale.Crop) }
                if (!plain) Icon(Icons.Default.PlayArrow, "播放视频", Modifier.background(Color.Black.copy(.48f),CircleShape).padding(5.dp), tint=Color.White)
            } else if (file != null) AlbumVideoThumb(file, Modifier.matchParentSize())
            else Icon(Icons.Default.PlayArrow, "播放视频", tint = Muted)
        } else {
            val tile = albumLoad(repo, row, AlbumSize.TILE, data.connected)
            if (tile.file != null) AsyncImage(privatePhotoRequest(tile.file), recordDateLabel(row.albumTime()?.toLocalDate()) + "的照片",
                Modifier.matchParentSize().photoAnchor(tile.file), contentScale = ContentScale.Crop)
            else if (tile.failed) Icon(PictureIcon, "缩略图不可用", tint = Muted)
            if (!plain && row.motionVideo != null) LiveMark(Modifier.align(Alignment.TopStart).padding(5.dp))
        }
    }
}
