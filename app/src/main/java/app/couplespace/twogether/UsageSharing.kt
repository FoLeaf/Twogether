package app.couplespace.twogether

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal data class UsageApp(val name: String, val label: String, val openSince: Long = 0, val durationSince: Long = 0)

internal data class UsageOptions(
    val apps: List<UsageApp> = emptyList(), val opens: Boolean = false, val duration: Boolean = false, val version: Int = 0,
) {
    val active get() = apps.isNotEmpty() && (opens || duration)
    fun json() = json(
        "apps" to JSONArray(apps.map {
            json("package" to it.name, "label" to it.label, "openSince" to it.openSince, "durationSince" to it.durationSince)
        }),
        "opens" to opens, "duration" to duration, "version" to version,
    )

    companion object {
        fun parse(value: JSONObject?) = UsageOptions(
            apps = value?.optJSONArray("apps")?.objects().orEmpty().map {
                UsageApp(it.getString("package"), it.getString("label"), it.optLong("openSince"), it.optLong("durationSince"))
            },
            opens = value?.optBoolean("opens") == true, duration = value?.optBoolean("duration") == true,
            version = value?.optInt("version") ?: 0,
        )
    }
}

internal object UsageSharing {
    private const val MERGE_GAP = 2_000L
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private fun prefs(context: Context, owner: String) = context.getSharedPreferences("usage_$owner", Context.MODE_PRIVATE)

    fun allowed(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    @Suppress("DEPRECATION")
    fun installed(context: Context): List<UsageApp> {
        val manager = context.packageManager
        return manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .distinctBy { it.activityInfo.packageName }
            .map {
                val name = it.activityInfo.packageName
                UsageApp(name, it.loadLabel(manager).toString().trim().ifBlank { name }.take(80))
            }
            .sortedBy { it.label.lowercase() }
    }

    @Synchronized fun pending(context: Context, owner: String): List<JSONObject> =
        JSONArray(prefs(context, owner).getString("pending", "[]")).objects()

    @Synchronized fun local(context: Context, owner: String): UsageOptions {
        val store = prefs(context, owner)
        return UsageOptions.parse(pending(context, owner).lastOrNull() ?: JSONObject(store.getString("own", "{}").orEmpty()))
    }

    @Synchronized fun stage(context: Context, owner: String, options: UsageOptions, replace: Boolean = false) {
        val queued = if (replace) emptyList() else pending(context, owner)
        val value = options.json()
        if (queued.lastOrNull()?.toString() == value.toString()) return
        prefs(context, owner).edit().putString("pending", JSONArray(queued + value).toString()).apply()
    }

    @Synchronized fun received(context: Context, owner: String, own: JSONObject, sent: JSONObject? = null) {
        val queued = pending(context, owner)
        val remaining = if (sent != null && queued.firstOrNull()?.toString() == sent.toString()) queued.drop(1) else queued
        prefs(context, owner).edit().putString("own", own.toString()).putString("pending", JSONArray(remaining).toString()).apply()
    }

    fun schedule(context: Context, owner: String, periodic: Boolean, immediate: Boolean = true) {
        val manager = WorkManager.getInstance(context)
        val data = workDataOf("owner" to owner)
        if (periodic) manager.enqueueUniquePeriodicWork("usage-repeat-$owner", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UsageWorker>(15, TimeUnit.MINUTES).setInputData(data).setConstraints(online).build())
        else manager.cancelUniqueWork("usage-repeat-$owner")
        if (immediate) manager.enqueueUniqueWork("usage-now-$owner", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<UsageWorker>().setInputData(data).setConstraints(online).build())
    }

    @Synchronized fun key(context: Context, owner: String): String {
        val store = prefs(context, owner)
        val saved = store.getString("revokeKey", null)
        if (saved != null) return saved
        val key = newSharingRevocationKey()
        store.edit().putString("revokeKey", key).apply()
        return key
    }

    fun requestLogout(context: Context, owner: String) {
        prefs(context, owner).edit().putBoolean("logoutPending", true).apply()
    }

    fun logoutPending(context: Context, owner: String) = prefs(context, owner).getBoolean("logoutPending", false)

    @Synchronized fun clearAfterLogout(context: Context, owner: String) {
        prefs(context, owner).edit().clear().apply()
    }

    private data class Session(val start: Long, var ended: Long = 0, val activities: MutableSet<String> = HashSet())

    fun events(context: Context, owner: String, options: UsageOptions, now: Long, deviceOffset: Long): List<JSONObject>? {
        if (!allowed(context) || !options.active) return null
        val scopes = options.apps.associateBy { it.name }
        val since = scopes.values.flatMap { listOf(it.openSince, it.durationSince) }.filter { it > 0 }.minOrNull() ?: return null
        val cutoff = Instant.ofEpochMilli(now).atOffset(beijingOffset).toLocalDate().minusDays(6)
            .atStartOfDay().toInstant(beijingOffset).toEpochMilli()
        val first = maxOf(since, cutoff)
        if (first > now) return emptyList()
        val lastSync = prefs(context, owner).getLong("serverScan", 0)
        val manager = context.getSystemService(UsageStatsManager::class.java)
        val stream = if (Build.VERSION.SDK_INT >= 35) {
            manager.queryEvents(UsageEventsQuery.Builder(first + deviceOffset, now + deviceOffset)
                .setEventTypes(UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_PAUSED).build())
        } else manager.queryEvents(first + deviceOffset, now + deviceOffset)
        if (stream == null) return null
        val sessions = HashMap<String, Session>()
        val result = ArrayList<JSONObject>()
        val event = UsageEvents.Event()
        fun collect(name: String, session: Session, switchedAway: Boolean = false) {
            val app = scopes.getValue(name)
            if (app.openSince > 0 && session.start >= app.openSince && session.start > lastSync - MERGE_GAP) {
                result.add(json("package" to name, "kind" to "open", "start" to session.start, "end" to session.start))
            }
            if (app.durationSince == 0L || session.ended <= maxOf(lastSync - MERGE_GAP, session.start) ||
                !switchedAway && now - session.ended < MERGE_GAP) return
            var start = maxOf(session.start, app.durationSince)
            while (start < session.ended) {
                val day = Instant.ofEpochMilli(start).atOffset(beijingOffset).toLocalDate()
                val boundary = day.plusDays(1).atStartOfDay().toInstant(beijingOffset).toEpochMilli()
                val end = minOf(boundary, session.ended)
                result.add(json("package" to name, "kind" to "duration", "start" to start, "end" to end))
                start = end
            }
        }
        while (stream.hasNextEvent() && stream.getNextEvent(event)) {
            val name = event.packageName
            val observedAt = event.timeStamp - deviceOffset
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                // A different foreground app ends a pending interval. Its identity is never shared or stored.
                val iter = sessions.iterator()
                while (iter.hasNext()) {
                    val (activeApp, previous) = iter.next()
                    if (activeApp != name && previous.ended > 0) {
                        collect(activeApp, previous, switchedAway = true)
                        iter.remove()
                    }
                }
            }
            if (name !in scopes) continue
            val existing = sessions[name]
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    val continuing = existing != null && (existing.ended == 0L || observedAt - existing.ended <= MERGE_GAP)
                    if (!continuing && existing != null) collect(name, existing)
                    val current = if (continuing) checkNotNull(existing) else Session(observedAt)
                    current.ended = 0
                    current.activities.add(event.className.orEmpty())
                    sessions[name] = current
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> if (existing != null && existing.ended == 0L) {
                    existing.activities.remove(event.className.orEmpty())
                    if (existing.activities.isEmpty()) existing.ended = observedAt
                }
            }
        }
        sessions.forEach { (name, session) -> collect(name, session) }
        return result.sortedBy { it.getLong("start") }
    }

    fun scanned(context: Context, owner: String, now: Long) {
        prefs(context, owner).edit().putLong("serverScan", now).apply()
    }

    fun deviceOffset(context: Context, owner: String, estimated: Long): Long {
        val store = prefs(context, owner)
        val previous = store.getLong("deviceOffset", estimated)
        val offset = if (kotlin.math.abs(previous - estimated) <= 2_000) previous else estimated
        store.edit().putLong("deviceOffset", offset).apply()
        return offset
    }
}

internal fun newSharingRevocationKey(): String = ByteArray(32).also(SecureRandom()::nextBytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

internal class UsageWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        val repository = (applicationContext as CoupleApplication).repository
        val account = repository.state.first { it.ready }.session?.id
        return try {
            if (account == owner) repository.syncUsage(owner)
            else repository.finishUsageLogout(owner)
            Result.success()
        } catch (error: ServerError) {
            if (error.status == 401 || error.status == 403) Result.failure() else Result.retry()
        } catch (_: IOException) {
            Result.retry()
        }
    }
}
