package app.couplespace.twogether

import android.content.Context
import androidx.core.content.edit
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class GardenMode(val label: String) {
    SYSTEM("跟随系统"), DAY("白天"), NIGHT("夜间")
}

internal class GardenPreferences(private val context: Context) {
    private val prefs = context.getSharedPreferences("garden_appearance", Context.MODE_PRIVATE)
    var mode by mutableStateOf(GardenMode.entries.find { it.name == prefs.getString("mode", null) } ?: GardenMode.SYSTEM)
        private set

    fun select(next: GardenMode) {
        mode = next
        prefs.edit { putString("mode", next.name) }
        DateWidgets.refresh(context)
    }
}

internal val LocalGarden = staticCompositionLocalOf<GardenPreferences> { error("Missing garden preferences") }
internal val LocalNight = compositionLocalOf { false }
internal val LocalDusk = compositionLocalOf { 0f }
internal val LetterStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(
    fontFamily = FontFamily.Serif, fontSize = 19.sp, lineHeight = 30.sp, letterSpacing = 0.5.sp,
)

@Composable
internal fun GardenAppearance(content: @Composable (ColorScheme) -> Unit) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { GardenPreferences(context) }
    val night = when (preferences.mode) {
        GardenMode.SYSTEM -> isSystemInDarkTheme()
        GardenMode.DAY -> false
        GardenMode.NIGHT -> true
    }
    val dusk by animateFloatAsState(if (night) 1f else 0f, tween(360), label = "Garden dusk")
    val scheme = remember(dusk) { gardenColors(dusk) }
    CompositionLocalProvider(LocalGarden provides preferences, LocalNight provides night, LocalDusk provides dusk) {
        content(scheme)
    }
}

internal fun gardenColors(dusk: Float): ColorScheme {
    fun tone(day: Long, night: Long) = lerp(Color(day), Color(night), dusk)
    val dark = dusk >= .5f
    val accent = tone(0xFF285F41, 0xFFFFDA9C)
    val onAccent = if (dark) Color(0xFF322037) else Color.White
    val tint = tone(0xFFE3EFD4, 0xFF434267)
    val selected = if (dark) Color(0xFFFFE1AB) else Color(0xFF204D33)
    val surface = tone(0xFFFFFEF7, 0xFF2A2C4B)
    val background = tone(0xFFF6F8EE, 0xFF191C36)
    val ink = if (dark) Color(0xFFFFF6E7) else Color(0xFF213E31)
    val muted = if (dark) Color(0xFFD0CCE2) else Color(0xFF52634F)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val warm = tone(0xFFFFEAD4, 0xFF513D50)
    return base.copy(
        primary = accent, onPrimary = onAccent, primaryContainer = tint, onPrimaryContainer = selected,
        secondary = accent, onSecondary = onAccent, secondaryContainer = tint, onSecondaryContainer = selected,
        tertiary = tone(0xFF904123, 0xFFFFC69F), onTertiary = onAccent, tertiaryContainer = warm,
        onTertiaryContainer = if (dark) Color(0xFFFFDDC5) else Color(0xFF773910),
        background = background, onBackground = ink, surface = surface, onSurface = ink,
        surfaceVariant = tone(0xFFE5EADF, 0xFF383955), onSurfaceVariant = muted, surfaceTint = accent,
        outline = tone(0xFF74816F, 0xFFAAA5C2), outlineVariant = tone(0xFFD9E2CE, 0xFF515373),
        surfaceContainerLowest = background, surfaceContainerLow = surface, surfaceContainer = surface,
        surfaceContainerHigh = surface, surfaceContainerHighest = tint,
        error = if (dark) Color(0xFFFFAFA9) else Color(0xFFA23832), onError = onAccent,
        inverseSurface = ink, inverseOnSurface = background, inversePrimary = tint,
    )
}

@Composable
internal fun LetterCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val dusk = LocalDusk.current
    val stripe = lerp(Color(0xFF79A383), Color(0xFFB09BDE), dusk)
    Surface(modifier.fillMaxWidth(), shape = Panel, color = Paper, contentColor = Ink, shadowElevation = 1.dp) {
        Column(Modifier.drawBehind {
            val step = 20.dp.toPx()
            var x = 0f
            while (x < size.width + step) {
                drawLine(if ((x / step + .5f).toInt() % 2 == 0) stripe else Color(0xFFEB9E79),
                    Offset(x, 6.dp.toPx()), Offset(x + 6.dp.toPx(), -4.dp.toPx()), 10.dp.toPx())
                x += step
            }
        }.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

internal fun Modifier.selectionTrack(index: Int, count: Int, color: Color) = composed {
    val position = animateFloatAsState(index.coerceAtLeast(0).toFloat(), tween(250), label = "Selection")
    drawBehind {
        if (index >= 0 && count > 0) {
            val width = size.width / count
            val slot = if (layoutDirection == LayoutDirection.Rtl) count - 1 - position.value else position.value
            drawRoundRect(color, Offset(width * slot, 0f), Size(width, size.height), CornerRadius(size.height / 2))
        }
    }
}

// This runs on entry only. A refresh never restarts an animation or recreates a screen.
internal fun Modifier.gardenEntry(key: Any, direction: Int = 1, distance: Int = 22, duration: Int = 230) = composed {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(duration)) }
    graphicsLayer {
        alpha = .2f + .8f * progress.value
        translationX = direction * distance.dp.toPx() * (1f - progress.value)
    }
}

@Composable
internal fun gardenProgress(value: Float): State<Float> =
    animateFloatAsState(value.coerceIn(0f, 1f), tween(350), label = "Shared progress")
