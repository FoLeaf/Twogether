package app.couplespace.twogether

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File

internal fun Context.albumWifi(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    return manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}

internal enum class MotionPlay { AUTO, TAP, HOLD }

@Composable
internal fun LiveMark(modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp).background(Color.Black.copy(.42f),CircleShape)
        .semantics { contentDescription="实况照片" }) {
        drawCircle(Color.White, size.minDimension * .37f,style=Stroke(1.dp.toPx()))
        drawCircle(Color.White, size.minDimension * .22f,style=Stroke(1.5.dp.toPx()))
        drawCircle(Color.White, size.minDimension * .07f)
    }
}

@Composable
internal fun ObserveAlbumFocus(stop: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentStop by rememberUpdatedState(stop)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_PAUSE) currentStop()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

private val convertLock = Mutex()

internal const val MOTION_RETURN_MS = 350
private const val MOTION_ENTER_MS = 280
private val MotionEnterEasing = CubicBezierEasing(.28f, .04f, .45f, 1f)

// Both layers use the same subtle scale change and the same centre.
internal fun motionScale(progress: Float) = 1f + .016f * progress

// Fill small camera crop differences. Don't trim a portrait video down to a
// landscape strip when the user manually pairs media of different shapes.
internal fun videoFit(videoAspect: Float, photoAspect: Float): Pair<Float, Float> {
    val ratio = videoAspect / photoAspect
    return when {
        ratio in 1f..1.1f -> ratio to 1f
        ratio in .91f..1f -> 1f to (1f / ratio)
        ratio > 1f -> 1f to (1f / ratio)
        else -> ratio to 1f
    }
}

@Composable
internal fun BoxScope.MotionOverlay(
    repo: CoupleRepository, row: JSONObject, playback: MotionPlay?, show: Boolean,
    photoAspect: Float, blend: Animatable<Float, AnimationVector1D>,
    change: (MotionPlay?) -> Unit, complete: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var sound by remember { mutableStateOf(repo.albumOption("sound") != "off") }
    var audible by remember(playback) { mutableStateOf(playback != MotionPlay.AUTO && sound) }
    val requested = playback != null
    val active by rememberUpdatedState(requested)
    var file by remember { mutableStateOf<File?>(null) }
    var converting by remember(requested) { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var waiting by remember(requested) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val onComplete by rememberUpdatedState(complete)
    val onChange by rememberUpdatedState(change)
    fun finish(ok: Boolean) {
        if (!active) return
        failed = !ok
        onComplete(ok)
    }
    LaunchedEffect(requested, converting) {
        if (!requested) return@LaunchedEffect
        failed = false
        if (file != null) return@LaunchedEffect
        blend.snapTo(0f)
        try {
            val stream = repo.motionFile(row)
            file = if (!converting) stream else convertLock.withLock {
                val compatible = File(stream.parentFile,"compatible.mp4")
                if (!compatible.isFile) {
                    val tmp = File(context.cacheDir,"compat-${newId()}.mp4")
                    try {
                        compressAlbumVideo(context,Uri.fromFile(stream),tmp)
                        expectMedia(compatible.parentFile?.exists() == true && tmp.renameTo(compatible))
                    } finally { tmp.delete() }
                }
                compatible
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { finish(false) }
    }
    LaunchedEffect(playback, ready) {
        if (playback == null || ready) return@LaunchedEffect
        delay(300)
        waiting = true
        if (playback == MotionPlay.AUTO) { delay(2900); finish(false) }
    }
    val source = file
    if (source != null) key(source) {
        val player = remember { ExoPlayer.Builder(context).build() }
        var aspect by remember { mutableFloatStateOf(0f) }
        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(size: VideoSize) {
                    if (size.height > 0 && size.width > 0) aspect = size.width.toFloat()*size.pixelWidthHeightRatio/size.height
                }
                override fun onRenderedFirstFrame() { if (active) { ready=true; waiting=false } }
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) finish(true) }
                override fun onPlayerError(error: PlaybackException) {
                    if (!active) return
                    if (!converting && error.errorCode in 3000..4999) {
                        file=null
                        ready=false
                        converting=true
                    } else finish(false)
                }
            }
            player.addListener(listener)
            player.volume = if (audible) 1f else 0f
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(source)))
            player.prepare()
            onDispose { player.removeListener(listener); player.release() }
        }
        LaunchedEffect(requested, audible) {
            player.volume = if (requested && audible) 1f else 0f
        }
        LaunchedEffect(requested, ready) {
            if (requested) {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
                if (ready) blend.animateTo(1f, tween(MOTION_ENTER_MS, easing = MotionEnterEasing))
            } else {
                // Pause immediately but leave the last decoded frame attached
                // until the still has fully replaced it. A replay cancels this exit.
                player.volume = 0f
                player.pause()
                if (blend.value > 0f)
                    blend.animateTo(0f, tween(MOTION_RETURN_MS, easing = FastOutSlowInEasing))
                ready = false
                file = null
            }
        }
        val viewport = photoAspect.takeIf { it > 0f } ?: aspect.takeIf { it > 0f } ?: 1f
        val fit = videoFit(aspect.takeIf { it > 0f } ?: viewport, viewport)
        Box(Modifier.align(Alignment.Center).aspectRatio(viewport)
            .graphicsLayer {
                alpha = blend.value
                scaleX = motionScale(blend.value)
                scaleY = scaleX
            }
            .clipToBounds().background(Linen)) {
            AndroidView(factory = { TextureView(it).also(player::setVideoTextureView) },
                modifier = Modifier.matchParentSize().graphicsLayer {
                    scaleX = fit.first
                    scaleY = fit.second
                })
        }
    }
    AnimatedVisibility(
        visible = show || requested, modifier = Modifier.align(Alignment.TopCenter),
        enter = fadeIn(tween(180)), exit = fadeOut(tween(140))
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.SpaceBetween) {
            val colors = ButtonDefaults.filledTonalButtonColors(containerColor=Color.Black.copy(.57f),contentColor=Color.White)
            FilledTonalButton({ onChange(if (playback == null) MotionPlay.TAP else null) },colors=colors) {
                Crossfade(waiting && !ready, animationSpec = tween(125), label = "实况加载") { loading ->
                    if (loading) CircularProgressIndicator(Modifier.size(20.dp),color=Color.White,strokeWidth=2.dp)
                    else LiveMark()
                }
                Spacer(Modifier.width(5.dp))
                val label = if (failed) "重试" else if (requested) "停止" else "实况"
                Crossfade(label, animationSpec = tween(190), label = "实况按钮") { Text(it) }
            }
            if (row.optJSONObject("motion")?.optBoolean("hasAudio") == true)
                FilledTonalButton({
                    audible = !audible
                    sound = audible
                    repo.albumOption("sound", if (sound) "on" else "off")
                }, colors=colors) {
                    Crossfade(audible, animationSpec = tween(190), label = "实况声音") { Text(if (it) "静音" else "开声") }
                }
        }
    }
}
