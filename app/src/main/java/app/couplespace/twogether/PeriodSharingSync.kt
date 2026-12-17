package app.couplespace.twogether

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first
import java.io.IOException

internal object PeriodSharingSync {
    private fun prefs(context: Context) = context.getSharedPreferences("period_revoke", Context.MODE_PRIVATE)

    private fun key(owner: String, calendar: Boolean) = if (calendar) "calendar_$owner" else owner

    fun pending(context: Context, owner: String, calendar: Boolean = false) =
        prefs(context).getBoolean(key(owner, calendar), false)
    fun lastShared(context: Context, owner: String) = prefs(context).getBoolean("shared_$owner", false)
    fun received(context: Context, owner: String, sharing: Boolean) =
        prefs(context).edit().putBoolean("shared_$owner", sharing).apply()

    fun request(context: Context, owner: String, calendar: Boolean = false) {
        val key = key(owner, calendar)
        prefs(context).edit().putBoolean(key, true).apply()
        val work = OneTimeWorkRequestBuilder<PeriodRevokeWorker>()
            .setInputData(workDataOf("owner" to owner, "calendar" to calendar))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("period-revoke-$key", ExistingWorkPolicy.KEEP, work)
    }

    fun complete(context: Context, owner: String, calendar: Boolean = false) {
        prefs(context).edit().remove(key(owner, calendar)).apply {
            if (!calendar) remove("shared_$owner")
        }.apply()
    }
}

internal class PeriodRevokeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        val repository = (applicationContext as CoupleApplication).repository
        if (repository.state.first { it.ready }.session?.id != owner) return Result.success()
        return try {
            if (inputData.getBoolean("calendar", false)) repository.finishCalendarRevoke(owner)
            else repository.finishPeriodRevoke(owner)
            Result.success()
        } catch (error: ServerError) {
            if (error.status in listOf(401, 403)) Result.failure() else Result.retry()
        } catch (_: IOException) {
            Result.retry()
        }
    }
}
