package app.couplespace.twogether

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal data class UploadDetail(val id: String, val title: String, val state: String)
internal data class BatchStatus(val count: Int = 0, val done: Int = 0, val skipped: Int = 0,
    val failed: Int = 0, val paused: Boolean = false, val active: Boolean = false, val details: List<UploadDetail> = emptyList())

internal class AlbumTasks(private val context: Context, private val repo: CoupleRepository) {
    val status = MutableStateFlow(BatchStatus())
    private val gate = Mutex()
    private val executor = Mutex()
    private val prepareLock = Semaphore(1)
    private fun name(session: Session) = "album-${session.id}-${session.space}"
    private fun queue(cache: LocalData) = AtomicFile(File(cache.albumJobs,"queue.json"))
    private fun load(cache: LocalData): JSONObject? {
        if (!queue(cache).baseFile.exists()) return null
        return JSONObject(queue(cache).readFully().decodeToString())
    }
    private fun update(cache: LocalData, value: JSONObject) {
        cache.checkOpen()
        val file = queue(cache)
        val out = file.startWrite()
        try {
            out.write(value.toString().encodeToByteArray())
            file.finishWrite(out)
        } catch (e: IOException) { file.failWrite(out); throw e }
        val items = value.getJSONArray("items").objects()
        status.value = BatchStatus(items.size,items.count { it.optBoolean("done") },
            items.count { it.optBoolean("skipped") },items.count { it.optBoolean("failed") },
            value.optBoolean("paused"), value.optBoolean("active"), items.mapIndexed { index,item ->
                val label = when {
                    !item.isNull("video") && item.optBoolean("live") -> "实况"
                    item.optString("mime").startsWith("video/") -> "视频"
                    else -> "照片"
                }
                val message = when {
                    item.optBoolean("skipped") -> "已跳过"
                    item.optBoolean("done") -> "已上传"
                    item.optBoolean("failed") -> "失败"
                    value.optBoolean("paused") -> "已暂停"
                    else -> "等待上传"
                }
                UploadDetail(item.id,"$label ${index+1}",message)
            })
    }

    private fun schedule(session: Session) {
        val work = OneTimeWorkRequestBuilder<AlbumWorker>()
            .setInputData(workDataOf("owner" to session.id, "space" to session.space))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(session), ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    }

    suspend fun restore(session: Session, cache: LocalData) = gate.withLock {
        if (repo.state.value.session?.id != session.id) return@withLock
        val value = load(cache)
        if (value == null || value.optString("space") != session.space) status.value = BatchStatus()
        else {
            update(cache,value)
            if (!status.value.paused && status.value.failed == 0) schedule(session)
        }
    }

    suspend fun submit(items: List<AlbumItem>, bookId: String? = null) = withContext(Dispatchers.IO) {
        gate.withLock {
            val session = repo.state.value.session ?: throw IOException()
            val cache = repo.albumLocal()
            val dir = items.first().source.parentFile!!
            expectMedia(dir.parentFile == cache.albumJobs && load(cache) == null)
            val list = JSONArray()
            for (item in items) {
                val obj = item.pack()
                bookId?.let { obj.put("book",it) }
                if (item.photo) item.uri?.let { readMediaLocation(context,it) }?.let { obj.put("point",it.jsonPoint()) }
                list.put(obj)
            }
            update(cache,json("items" to list,"space" to session.space,"dir" to dir.name))
            schedule(session)
        }
    }

    suspend fun control(cancel: Boolean, pause: Boolean) = withContext(Dispatchers.IO) {
        val session = repo.state.value.session ?: return@withContext
        val cache = repo.albumLocal()
        gate.withLock {
            val value = load(cache) ?: return@withLock
            value.put("paused",pause || cancel).put("active",false)
            if (!pause && !cancel) value.getJSONArray("items").objects().forEach { it.remove("failed") }
            update(cache,value)
            if (cancel || pause) WorkManager.getInstance(context).cancelUniqueWork(name(session))
            else schedule(session)
        }
        if (cancel) executor.withLock {
            gate.withLock {
                val value = load(cache) ?: return@withLock
                val dir = File(cache.albumJobs,value.getString("dir"))
                for (item in value.getJSONArray("items").objects()) {
                    for (file in dir.listFiles().orEmpty().filter { it.name.startsWith(item.id) || it.name == item.optString("video") })
                        cache.transfer("album/${item.id}",file).deleteRecursively()
                }
                dir.deleteRecursively()
                queue(cache).delete()
                status.value = BatchStatus()
            }
        }
    }

    suspend fun execute(session: Session): Boolean = executor.withLock {
        val cache = repo.albumLocal()
        val state = gate.withLock {
            load(cache)?.takeIf { !it.optBoolean("paused") && it.optString("space") == session.space }
                ?.also { update(cache,it.put("active",true)) }
        } ?: return@withLock true
        val dir = File(cache.albumJobs,state.getString("dir"))
        val items = state.getJSONArray("items").objects()
        val pending = items.filterNot { it.optBoolean("done") }
        val tasks = kotlinx.coroutines.channels.Channel<JSONObject>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        pending.forEach { tasks.trySend(it) }
        tasks.close()
        coroutineScope {
            repeat(2) {
                launch {
                    for (obj in tasks) {
                        ensureActive()
                        val result = try {
                            val item = AlbumItem.unpack(dir,obj)
                            val prepared = prepareLock.withPermit { item.prepare(session.space) }
                            repo.publishAlbumItem(item,session.space,obj.optJSONObject("point"),preparedItem=prepared)
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                        gate.withLock {
                            ensureActive()
                            val current = load(cache) ?: return@launch
                            if (current.optBoolean("paused") || current.optString("dir") != dir.name) return@launch
                            obj.put("done",result != null).put("failed",result == null).put("skipped",result == false)
                            update(cache,state)
                        }
                    }
                }
            }
        }
        gate.withLock {
            if (load(cache)?.optBoolean("paused") != false) return@withLock true
            update(cache,state.put("active",false))
            if (items.all { it.optBoolean("done") }) {
                queue(cache).delete()
                dir.deleteRecursively()
                true
            } else false
        }
    }
}

internal class AlbumWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = (applicationContext as CoupleApplication).repository
        val session = repo.state.first { it.ready }.session
        if (session == null || session.id != inputData.getString("owner") || session.space != inputData.getString("space"))
            return@withContext Result.success()
        try {
            if (repo.albumTasks.execute(session) || runAttemptCount >= 2) Result.success() else Result.retry()
        } catch (_: IOException) { Result.retry() }
    }
}
