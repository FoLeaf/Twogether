package app.couplespace.twogether

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
internal fun AlbumVideoThumb(file: File, modifier: Modifier, open: (() -> Unit)? = null) {
    val preview by produceState<Pair<android.graphics.Bitmap?, Long?>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            val decoder = MediaMetadataRetriever()
            try {
                decoder.setDataSource(file.path)
                val duration = decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                val frame = if (android.os.Build.VERSION.SDK_INT >= 27) {
                    decoder.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 240)
                } else decoder.frameAtTime
                frame to duration
            } catch (_: RuntimeException) {
                null
            } finally {
                runCatching { decoder.release() }
            }
        }
    }
    Box(modifier.then(if (open != null) Modifier.clickable(onClickLabel = "播放相册视频", onClick = open) else Modifier)
        .background(Blush), contentAlignment = Alignment.Center) {
        preview?.first?.let { Image(it.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
        Icon(Icons.Default.PlayArrow, "视频", Modifier.size(36.dp).background(PhotoCanvas.copy(alpha = 0.76f), CircleShape)
            .padding(6.dp), tint = Color.White)
        preview?.second?.let { duration ->
            val seconds = duration / 1000
            Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}",
                Modifier.align(Alignment.BottomEnd).padding(4.dp).background(PhotoCanvas.copy(alpha = 0.86f), CircleShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp), color = PhotoInk, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun AlbumVideoViewer(file: File?, close: () -> Unit, caption: String? = null, cloud: (() -> CloudVideoSource)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    FullPage(close, darkCanvas = true) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(systemInsets)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.Default.Close, "关闭视频", tint = PhotoInk) }
                Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    if (caption != null) Text(caption, color = PhotoInk, style = MaterialTheme.typography.labelLarge)
                }
                actions()
            }
            AlbumVideoPlayer(file, Modifier.weight(1f).fillMaxWidth(), cloud)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun AlbumVideoPlayer(file: File?, modifier: Modifier, cloud: (() -> CloudVideoSource)? = null) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var failed by remember(file) { mutableStateOf(false) }
    val player = remember(file, cloud) {
        ExoPlayer.Builder(context).build().apply {
            if (file != null) setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            else if (cloud != null) {
                val source = ProgressiveMediaSource.Factory { cloud() }
                setMediaSource(source.createMediaSource(MediaItem.fromUri("twogether://private/video")))
            }
        }
    }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = true }
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        player.addListener(listener)
        player.prepare()
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    Box(modifier.background(PhotoCanvas)) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { viewContext ->
            PlayerView(viewContext).apply {
                setShowNextButton(false)
                setShowPreviousButton(false)
            }
        }, onRelease = { it.player = null }, update = { it.player = player })
        if (failed) Surface(Modifier.align(Alignment.Center), shape = ControlShape, color = Paper) {
            TextButton(onClick = { failed = false; player.prepare(); player.play() }) { Text("播放失败，重试") }
        }
    }
}

@OptIn(UnstableApi::class)
internal suspend fun compressAlbumVideo(context: Context, source: Uri, output: File): Attachment {
    val details = withContext(Dispatchers.IO) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, source)
            val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (duration == null || duration <= 0 || height == null || height < 2) throw IOException("Invalid video")
            duration to height
        } catch (error: RuntimeException) {
            throw IOException("Video could not be read", error)
        } finally {
            runCatching { reader.release() }
        }
    }
    val (duration, height) = details
    val bitrate = ((MAX_ATTACHMENT_BYTES * 7_000) / duration - 96_000).coerceIn(96_000, 5_000_000).toInt()
    try {
        for ((targetHeight, targetBitrate) in listOf(minOf(height, 720) to bitrate, minOf(height, 480) to bitrate * 3 / 5)) {
            output.delete()
            transformVideo(context, source, output, targetHeight / 2 * 2, targetBitrate)
            if (output.length() in 1..MAX_ATTACHMENT_BYTES) {
                return Attachment("${output.nameWithoutExtension}_video.mp4", "video/mp4", output)
            }
        }
        throw IOException("Compressed video still exceeds size limit")
    } catch (error: Exception) {
        output.delete()
        throw error
    }
}

@OptIn(UnstableApi::class)
private suspend fun transformVideo(context: Context, source: Uri, output: File, height: Int, bitrate: Int) =
    withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val encoder = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(64_000).build())
                .build()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoder)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (continuation.isActive) continuation.resumeWithException(IOException("Video conversion failed", exportException))
                    }
                }).build()
            continuation.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { transformer.cancel() } }
            val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(height))))
                .build()
            transformer.start(item, output.absolutePath)
        }
    }
