package app.couplespace.twogether

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.edit
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

internal object DesktopPhotos {
    const val OPEN_WIDGETS = "app.couplespace.twogether.OPEN_WIDGETS"
    private fun prefs(context: Context) = context.getSharedPreferences("desktop-photos", Context.MODE_PRIVATE)

    fun paused(context: Context, owner: String) = prefs(context).getBoolean("paused-$owner", false)

    fun setPaused(context: Context, data: ScreenData, owner: String, value: Boolean) {
        clear(context, data, owner)
        prefs(context).edit { putBoolean("paused-$owner", value) }
    }

    fun clear(context: Context, data: ScreenData, owner: String) {
        incoming(data, owner).firstOrNull()?.let { latest ->
            prefs(context).edit { putString("through-$owner", latest.cursor) }
        }
    }

    private fun incoming(data: ScreenData, owner: String) = data.items("messages").asReversed().asSequence().filter {
        it.isShare && it.optString("owner") != owner &&
            (it.optBoolean("desktopPhoto") || it.optString("desktopTarget").isNotBlank())
    }

    // Select before testing recall. A withdrawn note must not surface an older private one.
    fun latest(context: Context, data: ScreenData, accepts: (JSONObject) -> Boolean = { it.optBoolean("desktopPhoto") }): JSONObject? {
        val owner = data.session?.takeIf { it.readyForSpace }?.id ?: return null
        if (paused(context, owner)) return null
        val through = prefs(context).getString("through-$owner", "").orEmpty()
        return incoming(data, owner).firstOrNull(accepts)?.takeIf { it.cursor > through && !it.optBoolean("recalled") }
    }

    fun decode(file: File): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 960) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(file.path, options)
    }
}

internal fun widgetCard(context: Context, repo: CoupleRepository, data: ScreenData, kind: WidgetKind,
                        today: LocalDate, days: List<WidgetDay>, key: String = ""): WidgetCard {
    val owner = data.session?.takeIf { it.readyForSpace }?.id ?: return WidgetCard(kind, kind.title, "打开应用")
    val paused = DesktopPhotos.paused(context, owner)
    val partner = data.items("portraits").firstOrNull { it.id != owner }
    val base = WidgetCard(kind, kind.title, today = today, owner = owner, paused = paused,
        partnerAvatar = partner?.takeUnless { paused }?.let { repo.mediaFile("portraits", it, "avatar") },
        partnerBear = partner?.optBoolean("bear") ?: (data.session?.gender == Gender.FEMALE))
    fun WidgetCard.withNote(row: JSONObject?, includePhoto: Boolean = false): WidgetCard {
        if (row == null) return this
        return copy(note = row.optString("body").trim(), shareId = row.id,
            hug = row.optString("desktopTarget") == "hug" && recordDate(row) == today,
            photo = if (includePhoto && row.optBoolean("desktopPhoto")) repo.mediaFile("messages", row, "media") else null)
    }
    val letter = DesktopPhotos.latest(context, data) { it.optString("desktopTarget").isNotBlank() }
    return when (kind) {
        WidgetKind.GARDEN -> {
            val start = data.items("spaces").firstOrNull()?.optString("started")?.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
            val anniversary = start != null && start < today && java.time.MonthDay.from(start).atYear(today.year) == today
            val card = when {
                start == null -> base.copy(main = "设置开始日")
                start > today -> base.copy(title = "距相恋开始", main = "还有 ${daysUntil(start, today)} 天")
                else -> base.copy(title = if (anniversary) "相恋${today.year - start.year}周年" else "在一起的第",
                    main = "${relationshipDays(start, today)} 天", detail = "${start.toString().replace('-', '.')} 起", celebrate = anniversary)
            }
            card.withNote(letter)
        }
        WidgetKind.LETTER -> base.copy(title = when {
            paused -> "接收已暂停"
            letter == null -> "给对方写封信"
            letter.optString("desktopTarget") == "hug" -> "收到一个抱抱"
            else -> "给你的短笺"
        }).withNote(letter)
        WidgetKind.PHOTO -> {
            val latest = DesktopPhotos.latest(context, data)
            base.copy(title = when {
                paused -> "接收已暂停"
                latest == null -> "分享一张照片"
                else -> "对方的照片"
            }).withNote(latest, true)
        }
        WidgetKind.AGENDA -> {
            val next = days.filter { it.last >= today }.take(2)
            base.copy(title = next.firstOrNull()?.title ?: "添加共同日程", agenda = next, day = next.firstOrNull()?.day,
                main = next.firstOrNull()?.stage(today).orEmpty(), detail = next.firstOrNull()?.detail(today).orEmpty())
        }
        WidgetKind.DATE, WidgetKind.COUNTDOWN -> {
            val selected = widgetDayChoice(days, kind == WidgetKind.DATE, key, today)
                ?: return base.copy(main = if (key.isNotBlank()) "重新选择" else "添加${kind.title}")
            val note = DesktopPhotos.latest(context, data) { it.optString("desktopTarget") == selected.key }
            val elapsed = today > selected.last
            val photo = if (elapsed) DesktopPhotos.latest(context, data) {
                it.optBoolean("desktopPhoto") && it.optString("desktopTarget") == selected.key
            } else null
            val years = selected.yearsYesterday(today)
            base.copy(title = selected.title, main = if (years != null) "已满${years}年" else selected.stage(today),
                detail = if (years != null) "下次 ${selected.day}" else selected.detail(today),
                target = selected.key, day = selected.day, celebrate = selected.day == today)
                .withNote(photo ?: note, elapsed).let { card ->
                    if (photo != null && note != null && note.cursor > photo.cursor && note.optString("body").isNotBlank())
                        card.copy(note = note.optString("body"), shareId = note.id) else card
                }
        }
    }
}

internal class DesktopPhotoWidget : GardenWidgetProvider()
