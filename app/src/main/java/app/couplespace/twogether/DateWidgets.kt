package app.couplespace.twogether

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.time.LocalDate

internal object DateWidgets {
    const val OPEN_HOME = "app.couplespace.twogether.OPEN_HOME"
    const val HUG = "app.couplespace.twogether.WIDGET_HUG"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val last = mutableMapOf<Int, Pair<WidgetFrame, WidgetCard>>()
    private fun prefs(context: Context) = context.getSharedPreferences("widget-picks", Context.MODE_PRIVATE)

    fun miniProvider(kind: WidgetKind): Class<*>? = when (kind) {
        WidgetKind.DATE -> MiniAnniversaryWidget::class.java
        WidgetKind.COUNTDOWN -> MiniCountdownWidget::class.java
        else -> null
    }

    fun ids(context: Context, kind: WidgetKind): IntArray {
        val manager = AppWidgetManager.getInstance(context)
        val normal = manager.getAppWidgetIds(ComponentName(context, kind.provider))
        val mini = miniProvider(kind) ?: return normal
        return normal + manager.getAppWidgetIds(ComponentName(context, mini))
    }

    fun installed(context: Context) = WidgetKind.entries.any { ids(context, it).isNotEmpty() }

    fun choice(context: Context, owner: String, kind: WidgetKind, id: Int = 0): String {
        val key = "$owner-${kind.name}"
        val store = prefs(context)
        return store.getString("$key-$id", store.getString("$key-0", "")).orEmpty()
    }

    fun choose(context: Context, owner: String, kind: WidgetKind, key: String, id: Int = 0) {
        prefs(context).edit { putString("$owner-${kind.name}-$id", key) }
        refresh(context)
    }

    fun refresh(context: Context) {
        val app = context.applicationContext as CoupleApplication
        scope.launch {
            app.repository.state.first { it.ready }
            render(app, app.repository, true)
        }
    }

    @Synchronized
    fun render(context: Context, repo: CoupleRepository, force: Boolean = false) {
        val data = repo.state.value
        if (!data.ready) return
        val manager = AppWidgetManager.getInstance(context)
        val installed = WidgetKind.entries.flatMap { kind -> ids(context, kind).map { it to kind } }
        last.keys.retainAll(installed.map { it.first }.toSet())
        if (installed.isEmpty()) return
        val today = LocalDate.now()
        val days by lazy { data.widgetDays(today) }
        val config = context.resources.configuration
        val night = when (GardenPreferences(context).mode) {
            GardenMode.DAY -> false
            GardenMode.NIGHT -> true
            GardenMode.SYSTEM -> config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        for ((id, kind) in installed) {
            val owner = data.session?.id.orEmpty()
            val key = choice(context, owner, kind, id)
            if (owner.isNotBlank() && kind in setOf(WidgetKind.DATE, WidgetKind.COUNTDOWN)) {
                val setting = "$owner-${kind.name}-$id"
                val store = prefs(context)
                if (!store.contains(setting)) store.edit { putString(setting, key) }
            }
            val opts = manager.getAppWidgetOptions(id)
            val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
            val width = opts.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val height = opts.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            val square = kind == WidgetKind.DATE || kind == WidgetKind.COUNTDOWN
            val mini = square && manager.getAppWidgetInfo(id)?.provider?.className == miniProvider(kind)?.name
            val frame = if (mini) WidgetFrame(72, 72, night, config.fontScale, mini = true)
            else WidgetFrame((width.takeIf { it > 0 } ?: if (square) 160 else 320).coerceIn(110, 700),
                (height.takeIf { it > 0 } ?: if (kind == WidgetKind.LETTER) 76 else 158).coerceIn(48, 480), night, config.fontScale)
            val card = widgetCard(context, repo, data, kind, today, days, key)
            if (!force && last[id] == (frame to card)) continue
            if (repo.state.value.session?.id != data.session?.id) return
            try {
                manager.updateAppWidget(id, views(context, id, frame, card))
                last[id] = frame to card
            } catch (e: RuntimeException) {
                last.remove(id)
                android.util.Log.w("GardenWidget", "Launcher update failed for $kind", e)
            }
        }
    }

    internal fun views(ctx: Context, id: Int, frame: WidgetFrame, card: WidgetCard): RemoteViews {
        val view = RemoteViews(ctx.packageName, R.layout.garden_widget)
        view.setImageViewBitmap(R.id.widget_art, WidgetPainter(frame, card).render(ctx.resources.displayMetrics.density))
        fun link(slot: Int, label: String, route: String, value: String = "") {
            val hug = route == "hug"
            val intent = Intent(ctx, if (hug) RelationshipWidget::class.java else MainActivity::class.java)
                .setAction(if (hug) HUG else DesktopPhotos.OPEN_WIDGETS)
                .setData(Uri.Builder().scheme("garden").authority(route).appendPath(id.toString())
                    .appendQueryParameter("owner", card.owner).appendQueryParameter("value", value)
                    .appendQueryParameter("target", card.target).build())
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pending = if (hug) PendingIntent.getBroadcast(ctx, id, intent, flags)
                else PendingIntent.getActivity(ctx, id, intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), flags)
            view.setViewVisibility(slot, View.VISIBLE)
            view.setContentDescription(slot, label)
            view.setOnClickPendingIntent(slot, pending)
        }
        val label = card.description
        when {
            card.owner.isEmpty() -> link(R.id.widget_open, label, "manage")
            card.kind == WidgetKind.GARDEN -> {
                link(R.id.widget_open, label, "home")
                link(R.id.widget_hug, "送一个抱抱", "hug")
            }
            card.paused && card.kind in setOf(WidgetKind.LETTER, WidgetKind.PHOTO) -> link(R.id.widget_open, label, "manage")
            card.kind == WidgetKind.LETTER -> link(R.id.widget_open, "$label，写回信", "write", card.shareId)
            card.kind == WidgetKind.PHOTO && card.shareId.isNotEmpty() -> link(R.id.widget_open, label, "share", card.shareId)
            card.kind == WidgetKind.PHOTO -> link(R.id.widget_open, label, "photo")
            card.photo != null && !frame.mini -> link(R.id.widget_open, label, "share", card.shareId)
            card.day != null -> {
                link(R.id.widget_open, label, "calendar", card.day.toString())
                val second = card.agenda.getOrNull(1)
                if (frame.dual && second != null) link(R.id.widget_second,
                    "${second.title}，${second.detail(card.today)}，${second.stage(card.today)}", "calendar", second.day.toString())
            }
            else -> link(R.id.widget_open, label, "manage")
        }
        if (frame.footer(card)) link(R.id.widget_reply, card.note.ifBlank { "写短笺" } + "，写信", "write", card.shareId)
        return view
    }

    @Synchronized
    fun removed(ctx: Context, ids: IntArray) {
        val store = prefs(ctx)
        store.edit {
            for (id in ids) {
                last.remove(id)
                store.all.keys.filter { it.endsWith("-$id") }.forEach { remove(it) }
            }
        }
    }
}

internal open class GardenWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext as CoupleApplication
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val data = app.repository.state.first { it.ready }
                DateWidgets.render(app, app.repository, true)
                if (data.session?.readyForSpace == true) Notices.backgroundWork(app, true)
            } finally { pending.finish() }
        }
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) =
        onUpdate(context, manager, intArrayOf(id))
    override fun onDeleted(context: Context, ids: IntArray) = DateWidgets.removed(context, ids)
}

internal class RelationshipWidget : GardenWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DateWidgets.HUG) return super.onReceive(context, intent)
        val app = context.applicationContext as CoupleApplication
        val owner = intent.data?.getQueryParameter("owner") ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val repo = app.repository
                val session = repo.state.first { it.ready }.session
                if (session?.id != owner || !session.readyForSpace) return@launch
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastTap < 1500) return@launch
                lastTap = now
                repo.enqueue("share", GardenHugMessage, desktopTarget = "hug", expectedOwner = owner)
                Toast.makeText(app, "抱抱已加入发送队列", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(app, "抱抱发送失败，请重试", Toast.LENGTH_SHORT).show()
            } finally { pending.finish() }
        }
    }
    companion object { private var lastTap = -1500L }
}

internal class AnniversaryWidget : GardenWidgetProvider()
internal class CountdownWidget : GardenWidgetProvider()
internal class MiniAnniversaryWidget : GardenWidgetProvider()
internal class MiniCountdownWidget : GardenWidgetProvider()
internal class AgendaWidget : GardenWidgetProvider()
internal class LetterWidget : GardenWidgetProvider()
