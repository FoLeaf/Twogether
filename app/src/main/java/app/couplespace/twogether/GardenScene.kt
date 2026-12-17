package app.couplespace.twogether

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.*

private fun path(data: String) = PathParser().parsePathString(data).toPath()

// Paths share a 360-unit illustration canvas. Heads rotate around the neck, independently of the paws.
private object Art {
    val cloud = path("M-22 158q23-20 37 1t33 6q14-4 20 12H-22ZM260 143q12-18 26-11q14-37 42-6q23-2 32 17Z")
    val distance = path("M0 190Q35 169 68 197T181 220Q289 148 360 186V360H0Z")
    val slope = path("M0 191Q56 175 111 220T236 231Q309 191 360 210V360H0Z")
    val lawn = path("M0 241Q40 207 128 238T276 221Q332 224 360 210V360H0Z")
    val leaves = path("M62 279Q-21 257-3 221q35 2 43 32Q26 204 49 210T62 279M310 272Q289 208 319 213q17 3-2 43 32-58 51-31T310 272")
    val front = path("M0 286Q34 266 106 296T244 287Q321 247 360 277V360H0Z")
    val edge = path("M0 320q87-47 182-13t178-8v61H0Z")
    val rabbit = path("M-31 44q-12-34 4-42Q-62-12-37-43q-14-41 0-47t23 35l15-1q9-48 27-40 13 8-6 46Q55-21 29 0q13 13 11 44Z")
    val ear = path("M-32-78l5 16M16-65l5-17")
    val sweater = path("M-34 4Q0 10 31-1L41 49h-79Z")
    val stripes = path("M-35 16l66-6m-65 18 70-6")
    val smile = path("M0-23q3 6 6 0")
    val bear = path("M-37 45q-5-32 10-44-31-14-12-48-15-19 3-26 11-4 17 10 19-6 37 0 13-16 25-5 8 7-1 21Q62-10 29 2q18 16 10 43Z")
    val nose = path("M-9-21h8l-4 4Z")
    val muzzle = path("M-11-15q5 5 6-2 1 7 6 2")
    val overalls = path("M-24 3l-5-5-7 6-5 41h82L35 6l-9-6-4 5-2 9h-42Z")
    val pocket = path("M-20 25h35q-2 26-35 0")
    val paws = path("M149 268q11-9 21 6 4 14-15 11M192 270q-10-10-21 4-6 15 14 11")
    val heart = path("M0 12C-38-11-10-24 0-6C10-24 38-11 0 12Z")
    val moon = path("M-7-22A23 23 0 1 0 21 7Q-4 9-7-22Z")
    val cup = path("M2 9h37v19q-2 12-18 12T2 28Z")
    val handle = path("M36 12Q58 4 50 25q-4 6-16 4")
    val steam = path("M14 2q-7-5 0-13m12 12q-7-6 0-11")
    val bearArm = path("M216 266q-16 22-31 13-6-10 4-16l20-6")
    val rabbitArm = path("M136 273q13-15 20-9t1 11l-14 9")
    val ink = Color(0xFF51372C)
    val outline = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
}

private fun DrawScope.paintPart(path: Path, fill: Color) {
    drawPath(path, fill)
    drawPath(path, Art.ink, style = Art.outline)
}

private fun DrawScope.companionFace(bear: Boolean, blink: Float) {
    if (bear) {
        paintPart(Art.bear, Color(0xFFC78B56))
        drawOval(Color(0xFFFFE2B3), Offset(-20f, -29f), Size(30f, 24f))
        drawPath(Art.nose, Art.ink)
        drawPath(Art.muzzle, Art.ink, style = Art.outline)
        paintPart(Art.overalls, Color(0xFF7BA4A0))
        paintPart(Art.pocket, Color(0xFFA8C8BD))
    } else {
        paintPart(Art.rabbit, Color(0xFFFFF9E7))
        drawPath(Art.ear, Color(0xFFEFB095), style = Stroke(6f, cap = StrokeCap.Round))
        drawPath(Art.smile, Art.ink, style = Art.outline)
        paintPart(Art.sweater, Color(0xFFEB8556))
        drawPath(Art.stripes, Color(0xFFFFF2CE), style = Stroke(5f))
    }
    for (side in -1..1 step 2) {
        val x = if (bear) -6f + side * 15 else 2f + side * 13
        val y = if (bear) -31f else -29f
        val half = (1f - blink) * 2f
        drawLine(Art.ink, Offset(x - blink * 3, y - half), Offset(x + blink * 3, y + half), 3f, StrokeCap.Round)
        val cheek = x + side * 9
        drawLine(Color(0xFFF5A68D), Offset(cheek - 2, y + 9), Offset(cheek + 2, y + 9), 6f, StrokeCap.Round)
    }
}

@Composable
internal fun GardenAvatar(own: Boolean, modifier: Modifier = Modifier) {
    val person = if (own) LocalPortraits.current.me else LocalPortraits.current.partner
    if (person.photo != null) {
        coil.compose.AsyncImage(person.photo, person.name, modifier.clip(CircleShape),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        return
    }
    Canvas(modifier.clip(CircleShape).background(if (person.bear) Color(0xFFF8DCAC) else Color(0xFFDCECC6))) {
        translate(size.width / 2, size.height * .86f) {
            scale(size.minDimension / 120f, pivot = Offset.Zero) { companionFace(person.bear, 0f) }
        }
    }
}

private fun DrawScope.flower(x: Float, y: Float, radius: Float, sway: Float, dusk: Float) {
    translate(x, y) {
        rotate(sway, Offset(0f, radius * 2)) {
            repeat(7) {
                rotate(it * 360f / 7, Offset.Zero) {
                    drawOval(lerp(Color(0xFFFFFDF2), Color(0xFFFFDFAC), dusk),
                        Offset(-.32f * radius, -radius), Size(.64f * radius, radius))
                }
            }
            drawCircle(Color(0xFFFFAB38), .36f * radius, Offset.Zero)
        }
    }
}

private fun DrawScope.sky(t: Float, dusk: Float, garden: Boolean = false) {
    val sun = Offset((if (garden) 324f else 300f) + sin(t * .3f) * 5, 113f + cos(t * .3f) * 3)
    if (!garden) drawCircle(Color(0xFFFFCE92), 34f, sun, alpha = .13f * dusk)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF6C7), Color(0xFFFFAE63)), sun - Offset(7f, 8f), 31f), 21f, sun, alpha = if (garden) 1f - dusk else 1f)
    if (garden && dusk > 0f) translate(sun.x, sun.y) { drawPath(Art.moon, Color(0xFFFFDA9C), alpha = dusk) }
    if (dusk < 1f) translate(sin(t * .32f) * 14f, 0f) {
        drawPath(Art.cloud, Color(0xFFFFFDF1), alpha = 1f - dusk)
    }
    if (dusk > 0f) {
        repeat(37) { i ->
            val x = ((i * 191 + i * i * 13) % 360).toFloat()
            val y = ((i * i * 11 + i * 17) % 105 + 82).toFloat()
            if (x !in 105f..250f) drawCircle(Color(0xFFFFE7BF), if (i % 3 == 0) 1.7f else 1f,
                Offset(x, y), alpha = dusk * (.6f + .39f * sin(t * 1.5f + i)))
        }
        if (!garden) rotate(-17f, Offset(291f, 139f)) {
            drawOval(Color(0xFFF1D8FA), Offset(15f, 117f), Size(375f, 128f), alpha = .38f * dusk, style = Stroke(1f))
        }
    }
}

// Shared with the period assistant. Keep the header clear of the moving characters.
private fun DrawScope.periodMeadow(t: Float, care: Boolean) {
    val bob = sin(t * 1.7f) * 1.3f
    if (care) {
        translate(120f, 277f + bob) {
            rotate(6f, Offset.Zero) { scale(.83f, Offset.Zero) { companionFace(false, blinkAt(t, 4.5f, 2.1f)) } }
        }
        translate(227f, 260f - bob) {
            rotate(-8f, Offset.Zero) { companionFace(true, blinkAt(t, 5.2f, 3.5f)) }
        }
        translate(150f, 249f) {
            scale(.84f, Offset.Zero) {
                paintPart(Art.handle, Color(0xFFFFE8C0))
                paintPart(Art.cup, Color(0xFFF8AC73))
                translate(21f, 23f) { scale(.44f, Offset.Zero) { drawPath(Art.heart, Color(0xFFFFF9E7)) } }
                translate(0f, bob) { drawPath(Art.steam, Color(0xFFFFFDF4), style = Art.outline) }
            }
        }
        paintPart(Art.bearArm, Color(0xFFCA915E))
        paintPart(Art.rabbitArm, Color(0xFFFFF4DB))
        translate(163f, 194f + bob) { scale(.72f, Offset.Zero) { drawPath(Art.heart, Color(0xFFF47F60)) } }
    } else {
        translate(37f, 57f) {
            scale(.8f, Offset.Zero) {
                translate(125f, 276f + bob) {
                    rotate(-7f, Offset.Zero) { companionFace(false, blinkAt(t, 4.5f, 2.1f)) }
                }
                translate(227f, 272f - bob) {
                    rotate(6f, Offset.Zero) { companionFace(true, blinkAt(t, 5.2f, 3.5f)) }
                }
                translate(6f, 14f) { paintPart(Art.paws, Color(0xFFFFE8C5)) }
                translate(178f, 204f + bob * 2) { drawPath(Art.heart, Color(0xFFF47F60)) }
            }
        }
    }
}

private fun blinkAt(t: Float, length: Float, at: Float) = (1f - abs(t % length - at) * 8f).coerceAtLeast(0f)

private fun DrawScope.together(t: Float, pulse: Float) {
    val hug = pulse.coerceIn(0f, 1f)
    translate(125f + 12 * hug, 276f - 5 * hug + 1.55f * sin(t * 2)) {
        rotate(-7f + 10f * hug, Offset.Zero) { companionFace(false, max(hug, blinkAt(t, 4.5f, 2.1f))) }
    }
    translate(227f - 12 * hug, 272f + 1.8f * sin(t * 1.65f)) {
        rotate(6f - 9f * hug, Offset.Zero) { companionFace(true, max(hug, blinkAt(t, 5.2f, 3.5f))) }
    }
    translate(6f, 14f - 8 * hug) { paintPart(Art.paws, Color(0xFFFFE8C5)) }
    translate(178f, 206f - hug * 26 + 2 * sin(t * 2)) {
        scale(.85f + hug * .32f, pivot = Offset.Zero) { drawPath(Art.heart, Color(0xFFF47F60)) }
    }
}

private fun DrawScope.meadow(t: Float, dusk: Float, pulse: Float, anniversary: Boolean, compactScene: Boolean, period: PeriodMode?) {
    val stretch = if (period != null) max(1f, size.width / 360f / min(size.width / 360f, 1.dp.toPx())) else max(1f, size.width / 360f * (if (compactScene) 190f else 265f) / size.height)
    scale(stretch, 1f, Offset(180f, 0f)) {
        if (period == PeriodMode.CARE) scale(-1f, 1f, Offset(180f, 0f)) { sky(t, dusk, true) }
        else sky(t, dusk, period != null)
        drawPath(Art.distance, lerp(Color(0xFFB4D88E), Color(0xFF716798), dusk))
        drawPath(Art.slope, lerp(Color(0xFF93C67B), Color(0xFF514E79), dusk))
        drawPath(Art.lawn, lerp(Color(0xFF70A961), Color(0xFF403B63), dusk))
        drawPath(Art.leaves, lerp(Color(0xFF467440), Color(0xFF312C52), dusk))
    }
    if (period != null) periodMeadow(t, period == PeriodMode.CARE) else together(t, pulse)
    scale(stretch, 1f, Offset(180f, 0f)) {
        drawPath(Art.front, lerp(Color(0xFFC7E291), Color(0xFF564F7E), dusk))
        drawPath(Art.edge, lerp(Color(0xFFE4EFB9), Color(0xFF363655), dusk))
    }
    val breeze = sin(t * 1.7f) * 6
    flower(26f, 266f, 11f, breeze, dusk)
    flower(64f, 298f, 14f, -breeze, dusk)
    flower(295f, 285f, 13f, breeze, dusk)
    flower(339f, 258f, 9f, breeze, dusk)
    flower(120f, 317f, 8f, breeze, dusk)
    flower(253f, 310f, 7f, -breeze, dusk)
    flower(321f, 318f, 6f, breeze, dusk)
    if (anniversary) repeat(8) { i ->
        val bloom = ((t - i * .15f) * 2).coerceIn(.01f, 1f)
        flower(16f + 46f * i, 302f + i % 2 * 12, bloom * 10, breeze, dusk)
    }
}

internal fun gardenSky(care: Boolean, dusk: Float) =
    lerp(if (care) Color(0xFFFFE8CF) else Color(0xFFCBEAF2), Color(0xFF302C54), dusk)

@Composable
internal fun GardenScene(
    modifier: Modifier, active: Boolean, anniversary: Boolean = false, greeting: String? = null,
    compact: Boolean = false, period: PeriodMode? = null, petal: Boolean = false, header: @Composable () -> Unit = {},
) {
    var time by remember { mutableFloatStateOf(0f) }
    var greetingTime by remember { mutableFloatStateOf(-10f) }
    val focused = LocalWindowInfo.current.isWindowFocused
    val dusk = LocalDusk.current
    val care = period == PeriodMode.CARE
    val sky = gardenSky(care, dusk)
    val horizon = lerp(if (care) Color(0xFFFFF6D9) else Color(0xFFFFFACE), if (care) Color(0xFF674765) else Color(0xFF524471), dusk)
    LaunchedEffect(greeting) { if (greeting != null) greetingTime = time }
    LaunchedEffect(active, focused) {
        if (!active || !focused) return@LaunchedEffect
        val motion = currentCoroutineContext()[MotionDurationScale]
        snapshotFlow { motion?.scaleFactor ?: 1f }.collectLatest { speed ->
            if (speed <= 0f) {
                time = 6f
                greetingTime = -10f
                return@collectLatest
            }
            var last = withFrameMillis { it }
            while (true) {
                val now = withFrameMillis { it }
                if (now - last >= 32L) {
                    time += (now - last).coerceAtMost(80L) / (1000f * speed)
                    last = now
                }
            }
        }
    }
    val surface = when {
        petal -> modifier.clipToBounds()
        period == null -> modifier.clip(Panel).background(Brush.verticalGradient(listOf(sky, horizon)))
        else -> modifier.clipToBounds().background(Brush.verticalGradient(listOf(sky, horizon)))
    }
    Box(surface,
        contentAlignment = Alignment.TopCenter) {
        Canvas(Modifier.matchParentSize()) {
            if (petal) {
                val k = size.width / 360f
                translate(0f, size.height - 318f * k) {
                    scale(k, pivot = Offset.Zero) {
                        translate(0f, 33f) { sky(time, dusk, true) }
                        drawPath(Art.distance, lerp(Color(0xFFB4D88E), Color(0xFF716798), dusk))
                        drawPath(Art.slope, lerp(Color(0xFF93C67B), Color(0xFF514E79), dusk))
                        drawPath(Art.lawn, lerp(Color(0xFF70A961), Color(0xFF403B63), dusk))
                        drawPath(Art.leaves, lerp(Color(0xFF467440), Color(0xFF312C52), dusk))
                        together(time, 0f)
                        drawPath(Art.front, lerp(Color(0xFFC7E291), Color(0xFF564F7E), dusk))
                        drawPath(Art.edge, lerp(Color(0xFFE4EFB9), Color(0xFF363655), dusk))
                        flower(69f, 270f, 14f, 0f, dusk)
                        flower(285f, 268f, 13f, 0f, dusk)
                        flower(245f, 311f, 10f, 0f, dusk)
                        flower(123f, 315f, 9f, 0f, dusk)
                    }
                }
                return@Canvas
            }
            if (period != null) {
                val k = min(size.width / 360f, 1.dp.toPx())
                translate((size.width - 360f * k) / 2f, size.height - 349f * .87f * k) {
                    scale(k, k * .87f, Offset.Zero) {
                        meadow(time, dusk, 0f, false, compact, period)
                    }
                }
                return@Canvas
            }
            val h = if (compact) 190f else 265f
            val k = min(size.width / 360f, size.height / h)
            val elapsed = time - greetingTime
            val hug = gardenHug(elapsed)
            translate((size.width - 360f * k) / 2f, size.height - (if (compact) 335f else 326f) * k) {
                scale(k, pivot = Offset.Zero) { meadow(time, dusk, hug, anniversary, compact, null) }
            }
        }
        header()
    }
}

@Composable
internal fun SkyIcon(night: Boolean) {
    val color = Rose
    val label = if (night) "切换到白天" else "切换到夜间"
    Canvas(Modifier.size(23.dp).semantics { contentDescription = label }) {
        val r = size.width / 2
        if (night) {
            drawCircle(color, r * .45f, style = Stroke(1.8.dp.toPx()))
            repeat(8) { rotate(it * 45f) {
                drawLine(color, Offset(r, 0f), Offset(r, r * .22f), 1.8.dp.toPx(), StrokeCap.Round)
            } }
        } else {
            val moon = Path().apply {
                moveTo(.84f * r, .1f * r)
                cubicTo(-.5f * r, .4f * r, .18f * r, 2.65f * r, 1.87f * r, 1.22f * r)
                quadraticTo(.65f * r, 1.36f * r, .84f * r, .1f * r)
            }
            drawPath(moon, color, style = Stroke(1.8.dp.toPx(), join = StrokeJoin.Round))
            drawCircle(color, .13f * r, Offset(1.48f * r, .51f * r))
        }
    }
}

private val envelopeBack = path("M83 47L149 6Q158 1 168 6L244 47V129H83Z")
private val envelopeFlap = path("M83 47l80 52 81-52v82H83Z")
private val envelopeFront = path("M83 129l75-49q6-4 12 0l74 49Z")
private val horizon = path("M0 66Q45 32 108 66T270 62T354 66V160H0Z")
private val woods = path("M0 78Q53 55 144 87T326 68V154H0Z")
private val trail = path("M190 70Q100 85 183 101T202 165H91Q241 133 162 110T190 70")
private val trees = path("M50 22l-36 90h72ZM94 47l-22 61h44ZM275 32l-29 79h58Z")

@Composable
internal fun GardenBanner(letter: Boolean) {
    val dusk = LocalDusk.current
    val sky = lerp(Color(0xFFCBEAF2), Color(0xFF302C54), dusk)
    val base = lerp(Color(0xFFFFFACE), Color(0xFF524471), dusk)
    Canvas(Modifier.fillMaxWidth().height(138.dp).clip(Panel).background(Brush.verticalGradient(listOf(sky, base)))) {
        if (letter) {
            val k = min(size.height / 154f, size.width / 326f)
            translate((size.width - 326f * k) / 2, 0f) {
                scale(k, pivot = Offset.Zero) {
                    rotate(-9f, Offset(169f, 81f)) {
                        drawPath(envelopeBack, Color(0xFFD39D61))
                        drawRect(Color(0xFFFFFEF3), Offset(94f, 23f), Size(136f, 95f))
                        for (y in listOf(40f, 54f, 68f)) drawLine(Color(0xFFDBCEB4), Offset(109f, y), Offset(200f, y), 3f)
                        drawPath(envelopeFlap, Color(0xFFF4CA85))
                        drawPath(envelopeFront, Color(0xFFFFDCA3))
                        translate(164f, 87f) { drawPath(Art.heart, Color(0xFFD85E4A)) }
                    }
                    flower(48f, 111f, 18f, 0f, dusk)
                    flower(270f, 49f, 14f, 0f, dusk)
                }
            }
        } else {
            drawCircle(Color(0xFFFFDA8C), size.height * .15f, Offset(size.width * .72f, size.height * .27f))
            scale(size.width / 326f, size.height / 154f, Offset.Zero) {
                drawPath(horizon, lerp(Color(0xFFB7DA86), Color(0xFF7E72A9), dusk))
                drawPath(woods, lerp(Color(0xFF78AE6E), Color(0xFF424267), dusk))
                drawPath(trail, Color(0xFFF5DA9C))
                drawPath(trees, lerp(Color(0xFF3E7651), Color(0xFF36324E), dusk))
                flower(29f, 132f, 11f, 0f, dusk)
                flower(98f, 118f, 9f, 0f, dusk)
                flower(278f, 121f, 12f, 0f, dusk)
            }
        }
    }
}


// The launcher takes a static snapshot. Reuse the same paths and expressions as the live header.
internal fun DrawScope.widgetPair(x: Float, y: Float, factor: Float, hug: Boolean) {
    translate(x, y) {
        scale(factor, Offset.Zero) {
            translate(if (hug) -40f else -51f, 0f) {
                rotate(if (hug) 4f else -7f, Offset.Zero) { companionFace(false, if (hug) 1f else 0f) }
            }
            translate(if (hug) 40f else 51f, -3f) {
                rotate(if (hug) -5f else 6f, Offset.Zero) { companionFace(true, if (hug) 1f else 0f) }
            }
            translate(-170f, -262f) { paintPart(Art.paws, Color(0xFFFFE8C5)) }
            translate(if (hug) 8f else 0f, if (hug) -88f else -76f) {
                scale(.78f, Offset.Zero) { drawPath(Art.heart, Color(0xFFF47F60)) }
            }
        }
    }
}

internal fun DrawScope.widgetStamp(x: Float, y: Float, factor: Float, bear: Boolean) {
    translate(x, y) { scale(factor, Offset.Zero) { companionFace(bear, 0f) } }
}

internal fun DrawScope.widgetMeadow(width: Float, height: Float, x: Float, y: Float, factor: Float,
                                    hug: Boolean, celebrate: Boolean, night: Boolean) {
    val dusk = if (night) 1f else 0f
    val hill = min(1.5f, height / 174f)
    val k = width / 360f
    translate(0f, height - 213f * hill) {
        scale(k, hill * .95f, Offset.Zero) {
            drawPath(Art.distance, lerp(Color(0xFFB4D88E), Color(0xFF716798), dusk))
            drawPath(Art.slope, lerp(Color(0xFF93C67B), Color(0xFF514E79), dusk))
            drawPath(Art.lawn, lerp(Color(0xFF70A961), Color(0xFF403B63), dusk))
        }
    }
    widgetPair(x, y, factor, hug || celebrate)
    val front = hill * .59f
    translate(0f, height - 327f * front) {
        scale(k, front, Offset.Zero) {
            drawPath(Art.front, lerp(Color(0xFFC7E291), Color(0xFF564F7E), dusk))
            drawPath(Art.edge, lerp(Color(0xFFE4EFB9), Color(0xFF363655), dusk))
        }
    }
    val count = if (celebrate) 10 else if (width < 220f) 4 else 6
    repeat(count) { i ->
        flower(width * (.06f + .88f * i / (count - 1)), height - (if (i % 2 == 0) 15f else 7f) * hill,
            (if (i % 3 == 0) 8f else 5f) * hill, i * 10f, dusk)
    }
}
