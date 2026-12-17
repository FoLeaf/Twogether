package app.couplespace.twogether

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class AlbumRecovery(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = (applicationContext as CoupleApplication).repository
        val data = repo.state.first { it.ready }
        val session = data.session ?: return@withContext Result.success()
        if (session.id != inputData.getString("owner") || session.space != inputData.getString("space"))
            return@withContext Result.success()
        val candidates = data.items("album").filter { row ->
            row.optString("owner") == session.id && !row.video && row.motionVideo == null &&
                row.optInt("mediaRevision") == 0 && row.optString("contentKey").isEmpty() &&
                repo.albumOption("checked.1.${row.id}") != row.filenames("photo").firstOrNull()
        }.sortedByDescending { repo.mediaFile("album",it,"photo") != null }
        for (row in candidates.take(8)) {
            if (isStopped || !applicationContext.albumWifi() || repo.albumTasks.status.value.active) break
            val name = row.filenames("photo").firstOrNull() ?: continue
            try {
                val claim = repo.claimLegacy(row)
                if (claim == "done") repo.albumOption("checked.1.${row.id}",name)
                if (claim != "claimed") continue
                if (!repo.reviseAlbum(row,false)) {
                    repo.claimLegacy(row,true)
                    repo.albumOption("checked.1.${row.id}",name)
                }
            } catch (e: IOException) {
                if (e is ServerError && e.status == 404) break
            } catch (_: RuntimeException) {
                if (isStopped) break
            }
        }
        Result.success()
    }

    companion object {
        fun schedule(context: Context, session: Session) {
            val job = PeriodicWorkRequestBuilder<AlbumRecovery>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("owner" to session.id,"space" to session.space)).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("album-history-${session.id}",
                ExistingPeriodicWorkPolicy.UPDATE,job)
        }
    }
}
