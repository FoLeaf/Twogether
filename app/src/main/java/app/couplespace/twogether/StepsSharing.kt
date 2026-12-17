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
import java.io.IOException

// Upgrade path for installations that previously scheduled Health Connect uploads.
internal object StepsSharing {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private fun prefs(context: Context, owner: String) = context.getSharedPreferences("steps_$owner", Context.MODE_PRIVATE)

    fun goal(context: Context, owner: String) = prefs(context, owner).getInt("goal", 0)
    fun sharing(context: Context, owner: String) = prefs(context, owner).getBoolean("sharing", false)
    fun pending(context: Context, owner: String) = prefs(context, owner).getBoolean("pendingStop", false)

    @Synchronized fun key(context: Context, owner: String): String {
        val store = prefs(context, owner)
        return store.getString("revokeKey", null) ?: newSharingRevocationKey().also { store.edit().putString("revokeKey", it).apply() }
    }

    fun received(context: Context, owner: String, goal: Int, sharing: Boolean, stopConfirmed: Boolean = false) {
        prefs(context, owner).edit().apply {
            putInt("goal", goal)
            putBoolean("sharing", sharing)
            if (stopConfirmed) remove("pendingStop")
        }.apply()
    }

    fun stop(context: Context, owner: String) {
        prefs(context, owner).edit().putBoolean("pendingStop", true).apply()
        schedule(context, owner)
    }

    fun schedule(context: Context, owner: String) {
        val manager = WorkManager.getInstance(context)
        val data = workDataOf("owner" to owner)
        manager.cancelUniqueWork("steps-repeat-$owner")
        manager.enqueueUniqueWork("steps-now-$owner", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<StepsWorker>().setConstraints(online).setInputData(data).build())
    }
}

internal class StepsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        val app = applicationContext as CoupleApplication
        val repo = app.repository
        return try {
            WorkManager.getInstance(applicationContext).cancelUniqueWork("steps-repeat-$owner")
            repo.finishStepsLogout(owner)
            Result.success()
        } catch (error: ServerError) {
            if (error.status == 401 || error.status == 403) Result.failure() else Result.retry()
        } catch (_: IOException) {
            Result.retry()
        }
    }
}
