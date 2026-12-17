package app.couplespace.twogether

import android.app.AlarmManager
import android.app.ActivityOptions
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

internal class CoupleApplication : Application() {
    val repository by lazy { CoupleRepository(this) }
    val location by lazy { LiveLocation(this) }
    var foreground = false
        private set
    var serviceRunning = false
        private set

    override fun onCreate() {
        super.onCreate()
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            repository.state.map { it.session }.distinctUntilChanged().collect(location::session)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            repository.state.collect { if (it.ready) DateWidgets.render(this@CoupleApplication, repository) }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        DateWidgets.refresh(this)
    }

    fun foreground(value: Boolean) {
        foreground = value
        location.foreground(value)
        if (value) repository.scheduleUsage()
        if (value) repository.scheduleSteps()
        updateListener()
    }

    fun service(value: Boolean) {
        serviceRunning = value
        updateListener()
    }

    private fun updateListener() = repository.listen(foreground || serviceRunning)
}

internal object Notices {
    private const val CHAT = "chat"
    private const val DATES = "dates"
    private const val SYNC = "sync"
    private const val MESSAGE_ID = 70
    private const val SHARE_ID = 72
    const val SERVICE_ID = 71
    const val OPEN_CHAT = "app.couplespace.OPEN_CHAT"
    const val OPEN_SHARE = "app.couplespace.OPEN_SHARE"

    private fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(CHAT, "新消息", NotificationManager.IMPORTANCE_HIGH).apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC },
            NotificationChannel(DATES, "特别日提醒", NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE },
            NotificationChannel(SYNC, "后台连接", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        ))
    }

    @Suppress("DEPRECATION")
    private fun open(context: Context, chat: Boolean = false, shareId: String? = null): PendingIntent {
        val target = Intent(context, MainActivity::class.java).apply {
            if (shareId != null) {
                action = OPEN_SHARE
                data = android.net.Uri.Builder().scheme("twogether").authority("share").appendPath(shareId).build()
            } else if (chat) action = OPEN_CHAT
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val options = if (Build.VERSION.SDK_INT >= 35) ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle() else null
        return PendingIntent.getActivity(context, if (chat || shareId != null) 1 else 2, target,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, options)
    }

    private fun preview(row: JSONObject): String = row.optString("body").takeIf { it.isNotBlank() }
        ?: when (row.optString("kind")) {
            "image" -> "[图片]"
            "voice" -> "[语音]"
            "period" -> "[经期卡片]"
            "location_exchange" -> "[位置邀请]"
            "share" -> if (row.filenames("media").isNotEmpty()) "[分享照片]" else "[分享]"
            else -> "[消息]"
        }

    fun newMessage(context: Context, sender: String?, rows: List<JSONObject>) {
        val text = rows.joinToString("\n") { preview(it) }
        channels(context)
        val notification = NotificationCompat.Builder(context, CHAT).setSmallIcon(R.drawable.ic_couple_notice)
            .setContentTitle(sender ?: context.getString(R.string.app_name)).setContentText(preview(rows.last()))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context, chat = true)).build()
        post(context, MESSAGE_ID, notification)
    }

    fun newShare(context: Context, sender: String?, row: JSONObject) {
        val messageId = row.id
        val text = preview(row)
        channels(context)
        val notification = NotificationCompat.Builder(context, CHAT).setSmallIcon(R.drawable.ic_couple_notice)
            .setContentTitle(sender ?: context.getString(R.string.app_name)).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context, shareId = messageId)).build()
        post(context, SHARE_ID, notification, tag = messageId)
    }

    fun reminder(context: Context, record: JSONObject, date: LocalDate, today: LocalDate) {
        channels(context)
        val title = record.optString("title")
        val remaining = daysUntil(date, today)
        val label = if (record.optString("kind") == "birthday") "生日提醒" else "纪念日提醒"
        val notification = NotificationCompat.Builder(context, DATES).setSmallIcon(R.drawable.ic_couple_notice)
            .setContentTitle(label).setContentText(if (remaining <= 0) "今天是$title" else "$title 还有 $remaining 天")
            .setAutoCancel(true).setContentIntent(open(context)).build()
        post(context, record.id.hashCode(), notification)
    }

    fun service(context: Context): Notification {
        channels(context)
        return NotificationCompat.Builder(context, SYNC).setSmallIcon(R.drawable.ic_couple_notice)
            .setContentTitle("后台接收消息").setContentIntent(open(context)).setOngoing(true).build()
    }

    fun clearChat(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(MESSAGE_ID)
        manager.activeNotifications.filter { it.id == SHARE_ID }.forEach { manager.cancel(it.tag, it.id) }
    }

    fun clearMessage(context: Context) = NotificationManagerCompat.from(context).cancel(MESSAGE_ID)
    fun clearShare(context: Context, messageId: String) = NotificationManagerCompat.from(context).cancel(messageId, SHARE_ID)

    private fun post(context: Context, id: Int, notification: Notification, tag: String? = null) {
        val manager = NotificationManagerCompat.from(context)
        if (manager.areNotificationsEnabled()) {
            try { manager.notify(tag, id, notification) } catch (_: SecurityException) { }
        }
    }

    fun backgroundWork(context: Context, enabled: Boolean) {
        val work = WorkManager.getInstance(context)
        if (enabled) {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            work.enqueueUniquePeriodicWork("couple-sync", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build())
        } else work.cancelUniqueWork("couple-sync")
    }
}

internal class MessageService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(Notices.SERVICE_ID, Notices.service(this))
            (application as CoupleApplication).service(true)
        } catch (_: IllegalStateException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as CoupleApplication).service(false)
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }
    override fun onBind(intent: Intent?): IBinder? = null
}

internal class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val repository = (applicationContext as CoupleApplication).repository
        val data = repository.state.first { it.ready }
        if (data.session?.readyForSpace != true ||
            (!data.chatNotifications && !data.dateNotifications && !DateWidgets.installed(applicationContext))) return Result.success()
        return try {
            repository.synchronize()
            if (DateWidgets.installed(applicationContext)) repository.downloadWidgetPhoto()
            Result.success()
        } catch (error: ServerError) {
            if (error.status == 401) Result.success() else Result.retry()
        } catch (_: IOException) {
            Result.retry()
        }
    }
}

internal object Reminders {
    private const val ACTION = "app.couplespace.REMINDER"
    private fun prefs(context: Context) = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private fun alarm(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    @Synchronized fun replace(context: Context, records: List<JSONObject>) {
        val minimal = records.map {
            json("id" to it.id, "title" to it.getString("title"), "day" to it.getString("day"), "kind" to it.optString("kind"))
        }
        val value = JSONArray(minimal).toString()
        val prefs = prefs(context)
        if (value != prefs.getString("records", "[]")) {
            prefs.edit().putString("records", value).apply()
            refresh(context, deliver = false)
        }
    }

    @Synchronized fun refresh(context: Context, deliver: Boolean) {
        val prefs = prefs(context)
        val records = JSONArray(prefs.getString("records", "[]")).objects()
        val today = LocalDate.now()
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        var next = Long.MAX_VALUE
        for (record in records) {
            var occurrence = record.nextDate(today)
            val scheduled = occurrence.minusDays(3).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            val key = "fired-${record.id}"
            val fired = prefs.getString(key, null) == occurrence.toString()
            if (!fired && scheduled <= now && deliver) {
                Notices.reminder(context, record, occurrence, today)
                prefs.edit().putString(key, occurrence.toString()).apply()
            }
            if (fired || (scheduled <= now && deliver)) occurrence = record.nextDate(occurrence.plusDays(1))
            val nextTime = occurrence.minusDays(3).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            next = minOf(next, maxOf(now + 1000, nextTime))
        }
        val manager = context.getSystemService(AlarmManager::class.java)
        manager.cancel(alarm(context))
        if (next != Long.MAX_VALUE) manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm(context))
    }

    fun fired(intent: Intent) = intent.action == ACTION
}

internal class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Reminders.fired(intent)) {
            Reminders.refresh(context, true)
        } else if (intent.action == PeriodReminders.ACTION) {
            PeriodReminders.refresh(context, true)
        } else if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED)) {
            Reminders.refresh(context, false)
            PeriodReminders.refresh(context, false)
            DateWidgets.refresh(context)
        }
    }
}
