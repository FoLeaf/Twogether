package app.couplespace.twogether

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private fun artPath(data: String) = PathParser().parsePathString(data).toPath()

private val drop = artPath("M22 3Q18 11 10 20C-8 47 53 47 34 20Q27 12 22 3Z")
private val reflection = artPath("M13 25q-2 6 4 8")
private val waves = listOf("M5 23h10l5-6 6 10 4-4h9", "M4 23h9l5-12 6 23 5-15 3 4h8").map(::artPath)
private val mouths = listOf("M16 30q6-9 12 0", "M18 28q4-4 8 0", "M18 27h8", "M17 25q5 8 10 0", "M16 24q6 12 12 0Z").map(::artPath)
private val eyes = listOf("M15 18v2m14-2v2", "M12 20q3-6 6 0m8 0q3-6 6 0").map(::artPath)
private val dropColors = listOf(0xFFFFDFCD, 0xFFFFB8A3, 0xFFFB957A, 0xFFEF7658, 0xFFCA5648)
private val painColors = listOf(0xFFD5E8BA, 0xFFFFEAB0, 0xFFFFD491, 0xFFFFB996, 0xFFF49B84)
private val moodColors = listOf(0xFFACCBD6, 0xFFC8DCC8, 0xFFFFDE9C, 0xFFFFCE75, 0xFFFFBC65)
private val brown = Color(0xFF623F2E)
private val outline = Stroke(2.2f, cap = StrokeCap.Round)

@Composable
internal fun PeriodGlyph(field: String, value: String, size: Dp = 34.dp) {
    val index = periodLevels.getValue(field).indexOf(value)
    val level = if (index < 0) 2 else index
    Canvas(Modifier.size(size).alpha(if (index < 0) .52f else 1f)) {
        scale(this.size.minDimension / 44, Offset.Zero) {
            when (field) {
                "spotting" -> {
                    drawCircle(Color(0xFFFFE4DC), 19f, Offset(22f, 22f))
                    if (level == 0) drawLine(brown, Offset(14f, 22f), Offset(30f, 22f), 3f, StrokeCap.Round)
                    else {
                        drawCircle(Color(0xFFBC545C), 2.8f + level, Offset(18f, 22f))
                        if (level >= 2) drawCircle(Color(0xFFCC6871), 3.8f, Offset(28f, 15f))
                        if (level >= 3) drawCircle(Color(0xFFD87B79), 4.5f, Offset(28f, 29f))
                    }
                }
                "flow" -> scale(.6f + .1f * level, Offset(22f, 40f)) {
                    drawPath(drop, Color(dropColors[level]))
                    drawPath(drop, Color(0xFF944637), style = outline)
                    drawPath(reflection, Color(0xFFFFF8E9), style = Stroke(3f, cap = StrokeCap.Round))
                }
                "pain" -> {
                    drawCircle(Color(painColors[level]), 18f, Offset(22f, 22f))
                    scale(.62f + .1f * level, Offset(22f, 22f)) {
                        drawPath(waves[if (level == 0) 0 else 1], Color(0xFF934F28), style = outline)
                    }
                }
                "mood", "performance" -> {
                    drawCircle(brown, 19f, Offset(22f, 22f))
                    drawCircle(Color(moodColors[level]), 17f, Offset(22f, 22f))
                    for (x in listOf(11f, 33f)) drawCircle(Color(0xFFF39876), 3f, Offset(x, 25f))
                    drawPath(eyes[if (level == 4) 1 else 0], brown, style = outline)
                    drawPath(mouths[level], brown, style = outline)
                    if (level == 0) drawCircle(Color(0xFF599EC6), 2.6f, Offset(14f, 24f))
                }
            }
        }
    }
}

private val warmCup = artPath("M5 15h27v13q-2 11-13 11T5 28Z")
private val handle = artPath("M30 17Q46 12 39 26q-2 4-11 4")
private val steam = artPath("M13 10q-4-4 0-7m9 7q-4-4 0-7")
private val heart = artPath("M0 12C-38-11-10-24 0-6C10-24 38-11 0 12Z")
private val arms = artPath("M4 34q-5-15 8-6l6 3q6 8-7 8ZM40 34q5-15-8-6l-6 3q-6 8 7 8Z")
private val bag = artPath("M11 13h22l3 26H8ZM16 14q0-17 12 0")

@Composable
internal fun CareGlyph(label: String, size: Dp) {
    val ink = Muted
    Canvas(Modifier.size(size)) {
        scale(this.size.minDimension / 44, Offset.Zero) {
            fun part(path: androidx.compose.ui.graphics.Path, fill: Color) {
                drawPath(path, fill)
                drawPath(path, brown, style = outline)
            }
            when (label) {
                "热饮" -> {
                    part(handle, Color(0xFFFFE8C0))
                    part(warmCup, Color(0xFFEFA975))
                    drawPath(steam, ink, style = outline)
                    translate(18f, 26f) { scale(.32f, Offset.Zero) { drawPath(heart, Color(0xFFFFF9E7)) } }
                }
                "抱抱" -> {
                    translate(22f, 22f) { part(heart, Color(0xFFF88872)) }
                    part(arms, Color(0xFFFFF2CF))
                }
                else -> {
                    part(bag, Color(0xFFB9D99A))
                    repeat(7) {
                        val a = it * 2.0 * Math.PI / 7
                        drawCircle(Color.White, 3.5f, Offset(22f + 5f * kotlin.math.cos(a).toFloat(), 27f + 5f * kotlin.math.sin(a).toFloat()))
                    }
                    drawCircle(Color(0xFFFFAB38), 3f, Offset(22f, 27f))
                }
            }
        }
    }
}
