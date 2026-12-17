package app.couplespace.twogether

import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import androidx.core.graphics.withRotation
import androidx.core.graphics.withClip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.*

internal data class WidgetFrame(val width: Int, val height: Int, val night: Boolean, val font: Float = 1f, val mini: Boolean = false) {
    val wide get() = width >= 250
    val tall get() = height >= 124
    fun footer(card: WidgetCard) = wide && height >= 154 && card.kind in setOf(WidgetKind.GARDEN, WidgetKind.DATE, WidgetKind.COUNTDOWN) &&
        card.owner.isNotBlank() && card.photo == null && (card.kind == WidgetKind.GARDEN || card.day != null)
    val dual get() = height >= 116
}

internal class WidgetPainter(private val frame: WidgetFrame, private val card: WidgetCard) {
    private val w = frame.width.toFloat()
    private val h = frame.height.toFloat()
    private val night = frame.night
    private val scheme = gardenColors(if (night) 1f else 0f)
    private val ink = scheme.onSurface.toArgb()
    private val muted = scheme.onSurfaceVariant.toArgb()
    private val paper = scheme.surface.toArgb()
    private val green = scheme.primary.toArgb()
    private val warm = scheme.tertiary.toArgb()
    private val accent = if (card.kind == WidgetKind.COUNTDOWN) warm else green
    private val p = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private lateinit var canvas: Canvas
    private val pad = min(20f, w * .082f)
    private val foot = frame.footer(card)
    private val sceneH = if (foot) h - 50 else h

    fun render(density: Float): Bitmap {
        // Bound binder payload even on high-density tablets.
        val ratio = minOf(density, 3f, sqrt(325000f / (w * h)))
        val out = createBitmap((w * ratio).roundToInt(), (h * ratio).roundToInt(), Bitmap.Config.ARGB_8888)
        canvas = Canvas(out)
        canvas.scale(out.width / w, out.height / h)
        val bounds = RectF(0f, 0f, w, h)
        val radius = min(22f, h * .28f)
        canvas.clipPath(Path().apply { addRoundRect(bounds, radius, radius, Path.Direction.CW) })
        canvas.drawColor(paper)
        if (frame.mini) {
            gradient(h, scheme.primaryContainer.toArgb(), paper)
            val headline = card.main.removePrefix("还有 ").replace(" ", "").replace("就在今天", "今天")
                .replace("就在明天", "明天").replace("明天见", "明天").replace("已过去", "过").removeSuffix("快乐")
            text(card.title, w / 2, h * .29f, 12f, ink, w - 10, center = true)
            text(headline, w / 2, h * .64f, min(21f, 63f / headline.length.coerceAtLeast(1)), accent, w - 6, true, true)
            return out
        }
        val image = card.photo?.let(DesktopPhotos::decode)
        when {
            image != null -> photo(image)
            card.kind == WidgetKind.LETTER || card.kind == WidgetKind.PHOTO -> letter()
            card.kind == WidgetKind.AGENDA && card.agenda.isNotEmpty() -> agenda()
            else -> landscape()
        }
        return out
    }

    private fun text(value: String, x: Float, y: Float, size: Float, color: Int, width: Float,
                     bold: Boolean = false, center: Boolean = false, serif: Boolean = false) {
        if (width < 1f || value.isBlank()) return
        p.color = color
        p.typeface = Typeface.create(if (serif) "serif" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        p.textSize = size * frame.font.coerceIn(.93f, 1.22f)
        val clean = value.replace('\n', ' ').trim()
        if (p.measureText(clean) > width) p.textSize = max(size * .86f, p.textSize * width / p.measureText(clean))
        val label = TextUtils.ellipsize(clean, p, width, TextUtils.TruncateAt.END).toString()
        canvas.drawText(label, if (center) x - p.measureText(label) / 2 else x,
            y - (p.ascent() + p.descent()) / 2, p)
    }

    private fun illustration(paint: CanvasDrawScope.() -> Unit) {
        val scope = CanvasDrawScope()
        scope.draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas), Size(w, h)) { scope.paint() }
    }

    private fun gradient(height: Float, from: Int, to: Int) {
        p.shader = LinearGradient(0f, 0f, 0f, height, from, to, Shader.TileMode.CLAMP)
        p.alpha = 255
        canvas.drawRect(0f, 0f, w, height, p)
        p.shader = null
    }

    private fun landscape() {
        val trip = card.kind == WidgetKind.COUNTDOWN
        val stack = frame.tall && !frame.wide
        val compact = sceneH < 96f
        val top = if (night) 0xff302c54 else if (trip || card.celebrate) 0xffffe4ca else 0xffcbeaf2
        gradient(sceneH, top.toInt(), if (night) 0xff524471.toInt() else 0xfffff9d9.toInt())
        val factor = if (stack) min(w / 230f, sceneH * .31f / 120f)
            else min(w * .45f / 205f, sceneH * .81f / 130f)
        val cx = if (stack) w / 2 else min(w * .76f, w - factor * 109f - 5f)
        val cy = sceneH * (if (stack) .83f else .745f)
        val sunX = w - min(38f, w * .12f)
        val sunY = if (stack) sceneH * .64f else sceneH * .17f
        val sun = min(if (stack) 12f else 18f, sceneH * .105f)
        if (night) {
            repeat(20) { i ->
                p.color = 0x99ffedba.toInt()
                canvas.drawCircle(w * (.58f + (i * 17 % 39) / 100f), sceneH * ((i * i * 13 % 70) / 100f), .9f, p)
            }
        }
        p.shader = RadialGradient(sunX - 3, sunY - 3, sun * 1.5f, 0xfffff6c7.toInt(), 0xffffad5d.toInt(), Shader.TileMode.CLAMP)
        p.alpha = 255
        canvas.drawCircle(sunX, sunY, sun, p)
        p.shader = null
        if (!night && sceneH >= 72) {
            p.color = 0xfffffdf1.toInt()
            canvas.drawOval(sunX - sun * 1.3f, sunY + sun * .6f, sunX + sun * 2.3f, sunY + sun * 1.5f, p)
            canvas.drawCircle(sunX + sun * .35f, sunY + sun * .77f, sun * .68f, p)
        }
        if (trip && !card.hug) sea(cx, cy, factor)
        else illustration { widgetMeadow(w, sceneH, cx, cy, factor, card.hug, card.celebrate, night) }
        val max = if (stack) w - pad * 2 else cx - factor * 105f - pad - 3f
        val x = if (stack) w / 2 else pad
        val showDetail = !compact && card.detail.isNotBlank()
        val area = if (stack) sceneH * .525f else sceneH * .73f
        val titleSize = min(if (frame.wide) 17f else 15f, area * .29f)
        text(card.title, x, area * (if (showDetail) .25f else .33f), titleSize, ink, max, true, stack)
        val value = card.main
        val mid = area * (if (showDetail) .56f else .77f)
        val number = Regex("^(还有 )?([0-9]+) 天$").matchEntire(value)
        if (number != null && (max < 66f || number.groupValues[2].length >= 4 && max < 110f)) {
            val digits = number.groupValues[2]
            val short = (if (number.groupValues[1].isEmpty()) "" else "还剩") + digits + "天"
            p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = min(area * .4f, 19f) * frame.font.coerceIn(.93f, 1.1f)
            p.textSize *= min(1f, (max - 1) / p.measureText(short))
            p.color = accent
            canvas.drawText(short, x, mid - (p.ascent() + p.descent()) / 2, p)
        } else if (number != null) {
            val prefix = number.groupValues[1]
            val count = number.groupValues[2]
            val unit = min(16f, min(area * .23f, max * .145f))
            val digit = min(area * (if (showDetail) .39f else .44f),
                (max - unit * (if (prefix.isEmpty()) 1.5f else 3.8f)) / (count.length * .63f)).coerceAtLeast(12f)
            val start = if (stack) x - (unit * (if (prefix.isEmpty()) 1.4f else 3.8f) + count.length * digit * .59f) / 2 else x
            val baseline = mid + (digit - unit) * .28f
            if (prefix.isNotEmpty()) text("还有", start, baseline, unit, ink, unit * 2.15f)
            val left = start + if (prefix.isEmpty()) 0f else unit * 2.34f
            val length = count.length * digit * .63f + 1.5f
            text(count, left, mid, digit, accent, length, true)
            text("天", left + length + 1, baseline, unit, ink, unit * 1.3f, true)
        } else text(value, x, mid, min(if (frame.wide) 27f else 21f, area * .31f), accent, max, true, stack)
        if (showDetail) text(card.detail, x, area * .86f, min(13f, area * .155f), ink, max, center = stack)
        if (foot) {
            p.color = paper
            canvas.drawRect(0f, sceneH, w, h, p)
            avatar(28f, h - 25)
            text(card.note.ifBlank { "写张短笺给对方" }, 52f, h - 25, 15.5f, ink, w - 110, serif = true)
            reply(w - 30f, h - 25)
        }
    }

    private fun sea(x: Float, y: Float, k: Float) {
        val horizon = y - k * 6f
        p.color = if (night) 0xff405374.toInt() else 0xff86c5cc.toInt()
        canvas.drawRect(0f, horizon, w, sceneH, p)
        p.color = 0xffffdead.toInt()
        for (i in 0..3) {
            val wave = w * .88f - 7f + (i % 2) * 4f
            val level = horizon + (i + 1) * sceneH * .042f
            canvas.drawRect(wave, level, wave + 15 - i * 2, level + 1.4f, p)
        }
        canvas.withSave {
            p.color = if (night) 0xff75618c.toInt() else 0xffffdfac.toInt()
            canvas.drawPath(Path().apply {
                moveTo(0f, sceneH * .9f); quadTo(w * .34f, sceneH * .84f, w * .6f, sceneH * .95f)
                quadTo(w * .83f, sceneH, w, sceneH * .91f); lineTo(w, sceneH); lineTo(0f, sceneH); close()
            }, p)
            canvas.translate(x, y)
            canvas.scale(k, k)
            fun part(shape: String, color: Long) {
                p.color = color.toInt()
                canvas.drawPath(androidx.core.graphics.PathParser.createPathFromPathData(shape), p)
            }
            part("M-50 -10H50L31 10H-28Z", 0xffb55535)
            part("M-4 -92L-44 -16H-4Z", 0xfffffef7)
            part("M2 -70L37 -16H2Z", 0xfff79d64)
            part("M-3 -94L25 -86L-3 -78Z", 0xffdc543d)
        }
    }

    private fun stamp(x: Float, y: Float) {
        canvas.withRotation(8f, x, y) {
            p.color = if (night) 0xffb09bde.toInt() else 0xff79a383.toInt()
            canvas.drawRect(x - 23, y - 26, x + 23, y + 26, p)
            p.color = paper
            for (i in -3..3) {
                for (side in listOf(-1, 1)) {
                    canvas.drawCircle(x + i * 7, y + side * 26, 1.7f, p)
                    canvas.drawCircle(x + side * 23, y + i * 7, 1.7f, p)
                }
            }
            canvas.clipRect(x - 19, y - 22, x + 19, y + 22)
            portrait(x, y, 22f)
        }
    }

    private fun avatar(x: Float, y: Float) {
        canvas.withClip(Path().apply { addCircle(x, y, 15f, Path.Direction.CW) }) {
            portrait(x, y, 15f)
        }
    }

    private fun portrait(x: Float, y: Float, radius: Float) {
        val photo = card.partnerAvatar?.let(DesktopPhotos::decode)
        if (photo != null) {
            canvas.drawBitmap(photo, null, RectF(x - radius, y - radius, x + radius, y + radius), p)
        } else {
            canvas.drawColor(if (card.partnerBear) 0xfff8dcac.toInt() else 0xffdeefc2.toInt())
            illustration { widgetStamp(x, y + radius * .68f, radius / 60f, card.partnerBear) }
        }
    }

    private fun reply(x: Float, y: Float) {
        p.color = scheme.primaryContainer.toArgb()
        canvas.drawCircle(x, y, 17f, p)
        p.color = green
        p.strokeWidth = 2f
        p.style = Paint.Style.STROKE
        canvas.drawPath(Path().apply {
            moveTo(x + 8, y + 6); quadTo(x + 7, y - 2, x, y - 2)
            lineTo(x - 8, y - 2); moveTo(x - 3, y - 7); lineTo(x - 8, y - 2); lineTo(x - 3, y + 3)
        }, p)
        p.style = Paint.Style.FILL
    }

    private fun letter() {
        for (i in 0..(w / 18).toInt()) {
            p.color = if (i % 2 == 1) 0xffeb9e79.toInt() else if (night) 0xffb09bde.toInt() else 0xff79a383.toInt()
            canvas.drawPath(Path().apply {
                val x = i * 18f
                moveTo(x, 0f); lineTo(x - 4, 7f); lineTo(x + 5, 7f); lineTo(x + 9, 0f); close()
            }, p)
        }
        val center = min(33f, max(19f, h * .37f))
        val hasText = card.note.isNotBlank()
        val showReply = frame.tall && card.kind == WidgetKind.LETTER && card.owner.isNotBlank() && !card.paused
        val max = w - pad * 2 - if (frame.wide) 58f else 0f
        if (frame.wide) {
            if (frame.tall) stamp(w - 41, 43f) else avatar(w - 34, center)
            if (showReply) {
                p.color = green
                canvas.drawRoundRect(w - 121, h - 51, w - 15, h - 11, 20f, 20f, p)
                text(if (card.shareId.isBlank()) "写短笺" else "写回信", w - 68, h - 31, 15f, scheme.onPrimary.toArgb(), 90f, true, true)
            }
        }
        text(card.title, pad, if (hasText) center else h / 2, if (h < 68) 13f else 16f, ink, max, true)
        if (!hasText) return
        val size = if (frame.tall) 18f else min(16f, h * .24f)
        p.typeface = Typeface.SERIF
        p.textSize = size * frame.font.coerceIn(.93f, 1.22f)
        val clean = card.note.replace('\n', ' ')
        val bottom = if (frame.wide && card.kind == WidgetKind.LETTER) 62f else 12f
        val count = if (frame.tall) ((h - center - bottom) / (size * 1.55f)).toInt().coerceIn(1, 4) else 1
        var rest = clean
        for (i in 1..count) {
            val len = if (i == count) rest.length else p.breakText(rest, true, max, null)
            text(rest.take(len), pad, if (frame.tall) center + i * size * 1.55f else h * .75f, size, ink, max, serif = true)
            rest = rest.drop(len)
            if (rest.isBlank()) break
        }
    }

    private fun photo(image: Bitmap) {
        val k = max(w / image.width, h / image.height)
        val dx = (w - image.width * k) / 2
        val dy = (h - image.height * k) / 2
        p.alpha = 255
        canvas.drawBitmap(image, null, RectF(dx, dy, w - dx, h - dy), p)
        if (card.note.isNotBlank() || card.kind == WidgetKind.COUNTDOWN) {
            gradient(h, 0x00000000, 0xca10141e.toInt())
            if (card.kind == WidgetKind.COUNTDOWN) text("${card.main} · ${card.title}", pad,
                if (frame.tall && card.note.isNotBlank()) h - 55 else h - 24, 16f, Color.WHITE, w - 2 * pad, true)
            if (card.kind == WidgetKind.PHOTO || frame.tall)
                text(card.note, pad, h - 23, 17f, Color.WHITE, w - 2 * pad, serif = true)
        }
    }

    private fun agenda() {
        val entries = card.agenda.take(if (frame.dual) 2 else 1)
        val row = h / entries.size
        entries.forEachIndexed { index, day ->
            val cy = row * (index + .5f)
            val color = if (day.annual) warm else green
            val box = min(54f, row - 12)
            if (index > 0) {
                p.color = scheme.outlineVariant.toArgb()
                canvas.drawRect(pad, row, w - pad, row + 1, p)
            }
            if (frame.wide) {
                p.color = (if (day.annual) scheme.tertiaryContainer else scheme.primaryContainer).toArgb()
                canvas.drawRoundRect(pad, cy - box / 2, pad + box, cy + box / 2, 14f, 14f, p)
                text("${day.day.monthValue}月", pad + box / 2, cy - 11, 12f, color, box, true, true)
                text(day.day.dayOfMonth.toString(), pad + box / 2, cy + 9, 22f, color, box, true, true)
            }
            val x = pad + if (frame.wide) box + 12 else 0f
            val max = w - pad - x
            val value = when {
                day.day == card.today -> "今天"
                w < 145 && day.day > card.today -> "${day.distance(card.today)}天"
                else -> day.stage(card.today)
            }
            text(day.title, x, cy - 11, 16f, ink, max, true)
            val right = min(84f, max * (if (w < 145) .45f else .55f))
            val detail = if (frame.wide) day.timing.ifBlank { "周" + "一二三四五六日"[day.day.dayOfWeek.value - 1] } else "${day.day.monthValue}/${day.day.dayOfMonth}"
            text(detail, x, cy + 11, 13f, muted, max - right - 2)
            text(value, w - pad - right / 2, cy + 11, if (w < 136) 12f else 15f, color, right, true, true)
        }
    }
}
