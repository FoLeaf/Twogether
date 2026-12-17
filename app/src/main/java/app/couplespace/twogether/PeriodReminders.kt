package app.couplespace.twogether

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.LocalDate

internal object PeriodReminders {
    const val OPEN_PERIOD = "app.couplespace.OPEN_PERIOD"
    const val ACTION = "app.couplespace.PERIOD_REMINDER"
    private const val CHANNEL = "personal_reminders"
    private const val NOTICE = 74

    private fun preferences(context: Context) = context.getSharedPreferences("period_reminder", Context.MODE_PRIVATE)

    private fun channelBlocked(context: Context) = context.getSystemService(NotificationManager::class.java)
        .getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE

    fun canNotify(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() && !channelBlocked(context)

    fun notificationSettingsIntent(context: Context): Intent {
        val route = if (NotificationManagerCompat.from(context).areNotificationsEnabled() && channelBlocked(context)) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        return route.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }

    fun leadDays(context: Context, owner: String) = preferences(context).getInt("lead-$owner", 1)

    fun setLeadDays(context: Context, owner: String, days: Int) {
        preferences(context).edit().putInt("lead-$owner", days.coerceIn(0, 7)).apply()
    }

    @Synchronized fun replace(context: Context, day: String, cycle: Int, lead: Int = 1) {
        val prefs = preferences(context)
        if (prefs.getBoolean("singleForecast", false) && prefs.getString("day", "").orEmpty() == day && prefs.getInt("cycle", 0) == cycle &&
            prefs.getInt("lead", 1) == lead) return
        prefs.edit().apply {
            putString("day", day)
            putInt("cycle", cycle)
            putInt("lead", lead)
            putBoolean("singleForecast", true)
            if (day.isEmpty()) remove("fired")
        }.apply()
        if (day.isEmpty()) context.getSystemService(NotificationManager::class.java).cancel(NOTICE)
        refresh(context, deliver = false)
    }

    @Synchronized fun refresh(context: Context, deliver: Boolean) {
        val prefs = preferences(context)
        val day = prefs.getString("day", "").orEmpty()
        val cycle = prefs.getInt("cycle", 0)
        val pending = PendingIntent.getBroadcast(context, 1, Intent(context, ReminderReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val alarm = context.getSystemService(AlarmManager::class.java)
        alarm.cancel(pending)
        if (day.isEmpty() || cycle < 1 || !canNotify(context)) return
        val now = System.currentTimeMillis()
        val today = LocalDate.parse(beijingToday())
        val next = LocalDate.parse(day)
        if (next < today || prefs.getString("fired", "") == day) return
        val lead = prefs.getInt("lead", 1).coerceIn(0, 7).coerceAtMost(cycle - 1)
        fun time(date: LocalDate) = date.minusDays(lead.toLong()).atTime(9, 0).toInstant(beijingOffset).toEpochMilli()
        if (deliver && time(next) <= now) {
            if (show(context)) prefs.edit().putString("fired", day).apply()
            return
        }
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(now + 1_000, time(next)), pending)
    }

    private fun show(context: Context): Boolean {
        if (!canNotify(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "个人提醒", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 3, Intent(context, MainActivity::class.java).setAction(OPEN_PERIOD)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return try {
            manager.notify(NOTICE, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_couple_notice)
                .setContentTitle(context.getString(R.string.app_name)).setContentText("你有一条提醒").setContentIntent(open).setAutoCancel(true).build())
            true
        } catch (_: SecurityException) { false }
    }
}
