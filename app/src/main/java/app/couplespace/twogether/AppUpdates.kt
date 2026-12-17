package app.couplespace.twogether

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class UpdatePhase { CHECKING, CURRENT, FAILED, OFFER, DOWNLOADING, VERIFYING, CANCELING }

internal data class UpdatePrompt(
    val phase: UpdatePhase,
    val release: OtaRelease? = null,
    val received: Long = 0,
    val message: String? = null,
)

internal class AppUpdates(context: Context, private val api: PocketBase, private val account: StateFlow<ScreenData>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val files = OtaPackage(context, api)
    private val storage = Mutex()
    private val preferences = context.getSharedPreferences("ota", Context.MODE_PRIVATE)
    private val mutablePrompt = MutableStateFlow<UpdatePrompt?>(null)
    val prompt = mutablePrompt.asStateFlow()
    private var task: Job? = null
    private var foreground = false
    private var triedAutoCheck = false

    init {
        scope.launch {
            account.filter { it.ready }.map { member(it)?.id }.distinctUntilChanged().collect { owner ->
                task?.cancel()
                mutablePrompt.value = null
                storage.withLock { withContext(Dispatchers.IO) { files.reconcile(owner) } }
                checkAutomatically()
            }
        }
    }

    fun foreground(visible: Boolean) {
        foreground = visible
        if (visible) checkAutomatically()
        else if (prompt.value?.phase == UpdatePhase.DOWNLOADING) {
            task?.cancel()
            mutablePrompt.update { it?.copy(phase = UpdatePhase.OFFER, message = "下载已暂停") }
        }
    }

    private fun checkAutomatically() {
        if (!foreground || triedAutoCheck || task?.isActive == true || prompt.value != null) return
        val session = member() ?: return
        triedAutoCheck = true
        val now = System.currentTimeMillis()
        if (now - preferences.getLong("lastCheck", 0) < TimeUnit.HOURS.toMillis(24)) return
        task = scope.launch {
            withContext(Dispatchers.IO) { preferences.edit().putLong("lastCheck", now).commit() }
            try {
                val offer = currentOffer(session)
                val version = offer.release?.versionCode ?: return@launch
                if (foreground && member()?.id == session.id && version > preferences.getLong("lastPrompted", 0)) {
                    preferences.edit().putLong("lastPrompted", version).apply()
                    mutablePrompt.value = offer
                }
            } catch (_: IOException) {
                // Automatic checks have no failure prompt.
            }
        }
    }

    fun check() {
        if (prompt.value != null && task?.isActive == true) return
        val session = member() ?: return
        task?.cancel()
        mutablePrompt.value = UpdatePrompt(UpdatePhase.CHECKING)
        task = scope.launch {
            mutablePrompt.value = try {
                currentOffer(session)
            } catch (_: IOException) {
                UpdatePrompt(UpdatePhase.FAILED, message = "检查更新失败，请重试")
            }
        }
    }

    private suspend fun currentOffer(session: Session): UpdatePrompt {
        return offer(session, latestCompatible(session))
    }

    private suspend fun latestCompatible(session: Session) =
        api.latestUpdate(session)?.takeIf { it.versionCode > files.installedVersion }

    private suspend fun offer(session: Session, release: OtaRelease?, message: String? = null): UpdatePrompt {
        val bytes = storage.withLock {
            withContext(Dispatchers.IO) { files.reconcile(session.id, release, checked = true) }
        }
        return if (release == null) UpdatePrompt(UpdatePhase.CURRENT, message = message)
        else UpdatePrompt(UpdatePhase.OFFER, release, bytes, message)
    }

    fun dismiss() {
        if (prompt.value?.phase in listOf(UpdatePhase.VERIFYING, UpdatePhase.CANCELING)) return
        task?.cancel()
        mutablePrompt.value = null
    }

    fun download() {
        val current = prompt.value?.takeIf { it.phase == UpdatePhase.OFFER } ?: return
        val release = current.release ?: return
        val session = member() ?: return
        if (!foreground || task?.isActive == true || current.received == release.sizeBytes) return
        mutablePrompt.value = current.copy(phase = UpdatePhase.DOWNLOADING, message = null)
        task = scope.launch {
            try {
                storage.withLock {
                    files.download(session, release) { bytes ->
                        mutablePrompt.update {
                            if (it?.phase == UpdatePhase.DOWNLOADING) it.copy(received = bytes) else it
                        }
                    }
                }
                mutablePrompt.value = current.copy(received = release.sizeBytes, message = null)
            } catch (error: IOException) {
                mutablePrompt.value = if (error is ServerError && error.status == 404) {
                    clearDownload()
                    try {
                        val latest = latestCompatible(session)
                        if (latest != null && release.sameApk(latest)) offer(session, latest, "下载失败，请重试")
                        else offer(session, latest, RELEASE_CHANGED)
                    } catch (_: IOException) {
                        UpdatePrompt(UpdatePhase.FAILED, message = "该版本已不可下载，请重新检查")
                    }
                } else offer(session, release, "下载失败，请重试")
            }
        }
    }

    fun cancelDownload() {
        val current = prompt.value ?: return
        if (current.phase !in listOf(UpdatePhase.OFFER, UpdatePhase.DOWNLOADING)) return
        task?.cancel()
        mutablePrompt.value = current.copy(phase = UpdatePhase.CANCELING)
        task = scope.launch {
            clearDownload()
            mutablePrompt.value = current.copy(phase = UpdatePhase.OFFER, received = 0, message = null)
        }
    }

    fun install(handOff: (File) -> Boolean) {
        val current = prompt.value?.takeIf { it.phase == UpdatePhase.OFFER && it.complete } ?: return
        val session = member() ?: return
        if (!foreground || task?.isActive == true) return
        mutablePrompt.value = current.copy(phase = UpdatePhase.VERIFYING, message = null)
        task = scope.launch { mutablePrompt.value = verifyAndInstall(session, current, handOff) }
    }

    suspend fun sourceSettingsReturned(version: Long, authorized: Boolean, handOff: (File) -> Boolean) {
        val session = member(account.first { it.ready }) ?: return
        val current = prompt.value
        if (current?.release?.versionCode == version && current.complete) {
            if (authorized) install(handOff) else authorizationDenied()
            return
        }
        if (!foreground || version <= files.installedVersion) return
        task?.cancel()
        mutablePrompt.value = UpdatePrompt(UpdatePhase.CHECKING)
        task = scope.launch {
            mutablePrompt.value = try {
                val restored = currentOffer(session)
                when {
                    restored.release?.versionCode != version -> restored.copy(message = RELEASE_CHANGED)
                    !authorized -> restored.copy(message = SOURCE_DENIED)
                    !restored.complete -> restored
                    else -> {
                        mutablePrompt.value = restored.copy(phase = UpdatePhase.VERIFYING)
                        verifyAndInstall(session, restored, handOff)
                    }
                }
            } catch (_: IOException) {
                UpdatePrompt(UpdatePhase.FAILED, message = "暂时无法安装，请重新检查")
            }
        }
    }

    private suspend fun verifyAndInstall(session: Session, current: UpdatePrompt, handOff: (File) -> Boolean): UpdatePrompt {
        val release = checkNotNull(current.release)
        return try {
            val apk = storage.withLock { files.verifiedFile(session.id, release) }
            val latest = latestCompatible(session)
            when {
                latest == null || !release.sameApk(latest) -> offer(session, latest, RELEASE_CHANGED)
                foreground && member()?.id == session.id && handOff(apk) -> current.copy(message = null)
                else -> current.copy(message = "未打开安装器，请重试")
            }
        } catch (_: InvalidOtaPackage) {
            clearDownload()
            current.copy(received = 0, message = "安装包校验失败，请重新下载")
        } catch (_: IOException) {
            current.copy(message = "暂时无法安装，请重试")
        }
    }

    private suspend fun clearDownload() {
        storage.withLock { withContext(Dispatchers.IO) { files.clear() } }
    }

    fun authorizationDenied() {
        mutablePrompt.update { it?.copy(message = SOURCE_DENIED) }
    }

    private fun member(data: ScreenData = account.value) =
        data.session?.takeIf { !it.mustChange && it.gender != null && it.eligible }
}

internal val UpdatePrompt.complete get() = release?.sizeBytes == received
private const val SOURCE_DENIED = "未授权安装，请授权后重试"
private const val RELEASE_CHANGED = "该版本已撤回或替换"
