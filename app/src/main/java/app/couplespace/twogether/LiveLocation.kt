package app.couplespace.twogether

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume

private const val freshness = 30_000L
internal const val LocationHour = 60 * 60 * 1000L
private const val pointLifetime = 2 * LocationHour
private const val foregroundInterval = 12_000L

internal data class SharedPoint(val latitude: Double, val longitude: Double, val accuracy: Double,
                                val approximate: Boolean, val updated: Long, val freshUntil: Long)

internal data class PartnerLocation(val point: SharedPoint?)

internal data class LocationState(
    val enabled: Boolean = true,
    val authorized: Boolean = false,
    val background: Boolean = false,
    val own: SharedPoint? = null,
    val partner: PartnerLocation? = null,
    val error: String? = null,
) {
    val sharing get() = enabled && authorized
}

internal class LiveLocation(private val context: Context) {
    private val prefs = context.getSharedPreferences("location_sharing", Context.MODE_PRIVATE)
    private val work by lazy { WorkManager.getInstance(context) }
    private val fixLock = Mutex()
    private val api = PocketBase(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager = context.getSystemService(LocationManager::class.java)
    private val mutable = MutableStateFlow(LocationState())
    val state = mutable.asStateFlow()
    private var session: Session? = null
    private var sharing: Job? = null
    private var polling: Job? = null
    private var visibilityDeadline: Job? = null
    private var foreground = false
    private var activeId: String? = null
    private var startedId: String? = null

    private val Session.key get() = "$space-$id"
    private fun workName(member: Session) = "hourly-location-${member.key}"

    fun session(value: Session?) {
        val next = value?.takeIf { it.readyForSpace && it.space.isNotBlank() }
        val old = session
        if (old?.key == next?.key) {
            session = next
            return
        }
        if (old != null) {
            retire(old)
            prefs.edit().remove("authorized-${old.key}").apply()
        }
        polling?.cancel()
        polling = null
        clearPartner()
        session = next
        mutable.value = LocationState()
        refresh()
    }

    fun foreground(visible: Boolean) {
        foreground = visible
        refresh()
    }

    fun refreshPermissions() = refresh()

    fun setSharing(enabled: Boolean) {
        val member = session ?: return
        prefs.edit().putBoolean("enabled-${member.key}", enabled)
            .putBoolean("authorized-${member.key}", enabled && hasPermission()).apply()
        refresh()
    }

    fun backgroundAllowed() = hasPermission() &&
        (Build.VERSION.SDK_INT < 29 || permitted(Manifest.permission.ACCESS_BACKGROUND_LOCATION))

    private fun refresh() {
        val member = session ?: return
        val enabled = prefs.getBoolean("enabled-${member.key}", true)
        val authorized = prefs.getBoolean("authorized-${member.key}", false) && hasPermission()
        val background = backgroundAllowed()
        mutable.update { it.copy(enabled = enabled, authorized = authorized, background = background, error = null) }
        if (enabled && authorized) {
            val id = prefs.getString("id-${member.key}", null) ?: newId().also {
                prefs.edit().putString("id-${member.key}", it).apply()
            }
            activeId = id
            if (background) {
                val task = PeriodicWorkRequestBuilder<LocationWorker>(1, TimeUnit.HOURS)
                    .setInitialDelay(1, TimeUnit.HOURS)
                    .setInputData(workDataOf("id" to id))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                work.enqueueUniquePeriodicWork(workName(member), ExistingPeriodicWorkPolicy.KEEP, task)
            } else work.cancelUniqueWork(workName(member))
            if (foreground && sharing?.isActive != true) {
                sharing = scope.launch {
                    while (isActive && foreground && activeId == id) {
                        sync(id, background = false)
                        delay(foregroundInterval)
                    }
                }
            }
        } else retire(member)
        if (!foreground) {
            sharing?.cancel()
            sharing = null
        }
        refreshPolling()
    }

    private fun retire(member: Session) {
        sharing?.cancel()
        sharing = null
        activeId = null
        startedId = null
        mutable.update { it.copy(own = null) }
        work.cancelUniqueWork(workName(member))
        val id = prefs.getString("id-${member.key}", null) ?: return
        prefs.edit().remove("id-${member.key}").apply()
        scope.launch {
            val deadline = SystemClock.elapsedRealtime() + pointLifetime
            var backoff = 2000L
            do {
                try {
                    api.stopLocation(member, id)
                    return@launch
                } catch (error: ServerError) {
                    if (error.status < 500 && error.status != 429) return@launch
                } catch (_: IOException) { }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60000L)
            } while (SystemClock.elapsedRealtime() < deadline)
        }
    }

    fun hasPermission() = precise() || permitted(Manifest.permission.ACCESS_COARSE_LOCATION)
    private fun precise() = permitted(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun permitted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED


    private fun providers(fine: Boolean) = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        if (fine) add(LocationManager.GPS_PROVIDER)
        add(LocationManager.PASSIVE_PROVIDER)
    }.filter { it in manager.allProviders }

    @SuppressLint("MissingPermission")
    suspend fun currentPoint(): JSONObject {
        if (!hasPermission()) throw IOException("Location permission is unavailable")
        val fine = precise()
        val available = providers(fine).filter(manager::isProviderEnabled)
        val recent = available.mapNotNull(manager::getLastKnownLocation)
            .filter { it.hasAccuracy() && it.age in 0..10_000 }
            .minByOrNull { it.accuracy }
        val provider = available.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
        val place = recent ?: provider?.let {
            withTimeoutOrNull(15_000) {
                suspendCancellableCoroutine { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) {
                        continuation.resume(it)
                    }
                }
            }
        }
        val age = place?.age
        if (place == null || age == null || age !in 0L until freshness || !place.hasAccuracy() ||
            !hasPermission() || precise() != fine) throw IOException("No current location")
        return json("latitude" to place.latitude, "longitude" to place.longitude, "accuracy" to place.accuracy.toDouble(),
            "approximate" to !fine, "age" to age)
    }

    // One cancellable fix per tick. No listener or foreground location service survives it.
    suspend fun sync(id: String, background: Boolean): Boolean = fixLock.withLock {
        val member = session ?: return@withLock true
        fun allowed() = activeId == id && foreground != background && hasPermission() &&
            (!background || backgroundAllowed())
        if (!allowed()) return@withLock true
        try {
            if (!LocationManagerCompat.isLocationEnabled(manager)) throw IOException()
            val raw = currentPoint()
            if (!allowed()) return@withLock true
            val now = SystemClock.elapsedRealtime()
            val age = raw.getLong("age")
            val own = SharedPoint(raw.getDouble("latitude"), raw.getDouble("longitude"), raw.getDouble("accuracy"),
                raw.getBoolean("approximate"), System.currentTimeMillis() - age, now + pointLifetime - age)
            mutable.update { it.copy(own = own) }
            if (startedId != id) {
                api.startLocation(member, id)
                if (!allowed()) return@withLock true
                startedId = id
            }
            try {
                api.updateLocation(member, id, raw)
            } catch (error: ServerError) {
                if (error.status != 409 || !allowed()) throw error
                // PocketBase keeps the most recent coordinate in memory only.
                api.startLocation(member, id)
                if (allowed()) api.updateLocation(member, id, raw)
            }
            if (activeId == id) mutable.update { it.copy(error = null) }
            true
        } catch (_: SecurityException) {
            if (activeId == id) refresh()
            true
        } catch (_: IOException) {
            if (activeId == id) mutable.update {
                it.copy(error = if (!LocationManagerCompat.isLocationEnabled(manager)) "系统定位已关闭" else "位置更新失败，稍后重试",
                    own = it.own?.takeIf { point -> point.freshUntil > SystemClock.elapsedRealtime() })
            }
            false
        }
    }

    private fun refreshPolling() {
        if (!foreground || session == null) {
            polling?.cancel()
            polling = null
            clearPartner()
            return
        }
        if (polling?.isActive == true) return
        polling = scope.launch {
            while (isActive) {
                val member = session ?: break
                try {
                    val before = SystemClock.elapsedRealtime()
                    val response = api.partnerLocation(member)
                    if (foreground && session?.id == member.id && session?.space == member.space) {
                        displayPartner(response, before)
                    }
                } catch (error: ServerError) {
                    if (error.status == 401 || error.status == 403) clearPartner()
                } catch (_: IOException) { }
                delay(6_000)
            }
        }
    }

    private fun displayPartner(response: JSONObject, before: Long) {
        clearDeadline()
        if (!response.optBoolean("sharing")) { clearPartner(); return }
        val valid = response.optLong("validFor", freshness)
        val point = response.optJSONObject("point")?.let {
            SharedPoint(it.getDouble("latitude"), it.getDouble("longitude"), it.getDouble("accuracy"),
                it.getBoolean("approximate"), it.getLong("updated"), before + valid - it.getLong("age"))
        }?.takeIf { it.freshUntil > SystemClock.elapsedRealtime() }
        mutable.update { it.copy(partner = PartnerLocation(point)) }
        visibilityDeadline = scope.launch {
            val until = before + response.getLong("remaining")
            delay((minOf(point?.freshUntil ?: until, until) - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            mutable.update { it.copy(partner = null) }
        }
    }

    private fun clearDeadline() {
        visibilityDeadline?.cancel()
        visibilityDeadline = null
    }

    private fun clearPartner() {
        clearDeadline()
        mutable.update { if (it.partner != null) it.copy(partner = null) else it }
    }
}

private val Location.age get() = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000

internal class LocationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as CoupleApplication
        val id = inputData.getString("id") ?: return Result.failure()
        app.repository.state.first { it.ready }
        return withContext(Dispatchers.Main.immediate) {
            app.location.session(app.repository.state.value.session)
            if (app.location.sync(id, background = true)) Result.success() else Result.retry()
        }
    }
}
