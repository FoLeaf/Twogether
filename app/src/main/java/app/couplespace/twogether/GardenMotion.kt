package app.couplespace.twogether

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import java.io.File
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.sin

// Top-level and sheet photos have different window origins. Use screen coordinates for both.
internal class PhotoAnchors {
    private val visible = mutableMapOf<File, MutableMap<Any, LayoutCoordinates>>()

    fun update(file: File, token: Any, coordinates: LayoutCoordinates) {
        visible.getOrPut(file) { linkedMapOf() }[token] = coordinates
    }

    fun remove(file: File, token: Any) {
        val entries = visible[file] ?: return
        entries.remove(token)
        if (entries.isEmpty()) visible.remove(file)
    }

    fun bounds(file: File): Rect? {
        val c = visible[file]?.values?.lastOrNull { it.isAttached } ?: return null
        val screen = c.localToScreen(Offset.Zero)
        if (!screen.isSpecified || c.size.width == 0 || c.size.height == 0) return null
        return Rect(screen, c.size.toSize())
    }
}

internal val LocalPhotoAnchors = staticCompositionLocalOf<PhotoAnchors> { error("Missing photo anchors") }

@Composable
internal fun Modifier.photoAnchor(file: File): Modifier {
    val anchors = LocalPhotoAnchors.current
    val token = remember(file) { Any() }
    DisposableEffect(file, token, anchors) { onDispose { anchors.remove(file, token) } }
    return onGloballyPositioned { anchors.update(file, token, it) }
}

@Composable
internal fun Modifier.photoFlight(file: File, fraction: () -> Float): Modifier {
    val anchors = LocalPhotoAnchors.current
    val start = remember(file) { anchors.bounds(file) }
    var topLeft by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { coords ->
        val origin = coords.localToScreen(Offset.Zero)
        if (origin.isSpecified) topLeft = origin
    }.graphicsLayer {
        val p = fraction()
        val center = start?.center?.minus(topLeft) ?: this.size.center
        val initial = if (start == null) .88f else max(start.width / size.width, start.height / size.height).coerceIn(.08f, 1f)
        translationX = (center.x - size.width / 2f) * (1f - p)
        translationY = (center.y - size.height / 2f) * (1f - p)
        scaleX = initial + (1f - initial) * p
        scaleY = scaleX
        alpha = (p * 3f).coerceAtMost(1f)
    }
}

@Composable
internal fun HugMoment(id: String, modifier: Modifier = Modifier, finished: () -> Unit) {
    val progress = remember(id) { Animatable(0f) }
    val onDone by rememberUpdatedState(finished)
    LaunchedEffect(id) {
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) {
            onDone()
            return@LaunchedEffect
        }
        progress.animateTo(1f, tween(190))
        delay(1550)
        progress.animateTo(0f, tween(200))
        onDone()
    }
    Box(modifier.graphicsLayer {
        alpha = progress.value
        translationY = 14.dp.toPx() * (1f - progress.value)
    }, contentAlignment = Alignment.Center) {
        GardenScene(Modifier.size(116.dp, 58.dp), active = true, greeting = id, compact = true)
    }
}

internal const val GardenHugMessage = "辛苦了，想给你一个抱抱。"

// Do not turn a refusal such as “不想抱抱” into an affectionate gesture.
internal fun isGardenHug(text: String): Boolean =
    text.trim().trimEnd('。', '！', '!') in setOf("抱抱", "给你一个抱抱", "隔空给你一个抱抱", GardenHugMessage.dropLast(1))

internal fun gardenHug(elapsed: Float): Float =
    if (elapsed in 0f..1.9f) sin(elapsed * Math.PI.toFloat() / 1.9f).coerceIn(0f, 1f) else 0f

internal fun pageDirection(from: Int, to: Int): Int = if (to > from) 1 else -1
