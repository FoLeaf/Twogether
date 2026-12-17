package app.couplespace.twogether

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun prefetchMedia(kind: String, name: String) = kind in setOf("portraits", "spaces") && name.isNotBlank()

internal enum class AlbumSize(val thumb: String?) { TILE("480x480f"), PREVIEW("1280x1280f"), ORIGINAL(null) }

internal enum class ChatConnection { CONNECTING, ONLINE, OFFLINE }

private val chatCollections = setOf("messages", "receipts")
private val otherCollections = collections.filterNot { it in chatCollections }.toSet()

internal data class ScreenData(
    val session: Session? = null,
    val ready: Boolean = false,
    val chatConnection: ChatConnection = ChatConnection.CONNECTING,
    val records: Map<String, List<JSONObject>> = emptyMap(),
    val pending: List<JSONObject> = emptyList(),
    val pairing: PairingState = PairingState(),
    val mediaVersion: Int = 0,
    val chatNotifications: Boolean = true,
    val dateNotifications: Boolean = true,
    val glass: Boolean = true,
) {
    val connected get() = chatConnection == ChatConnection.ONLINE
    fun items(kind: String) = records[kind].orEmpty()
}

internal class CoupleRepository(private val context: Context) {
    private val api = PocketBase(context)
    private val cloud = CloudTransfer(api)
    private val transferProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val uploads = transferProgress.asStateFlow()

    private suspend fun stageCloud(session: Session, cache: LocalData, kind: String, record: String,
                                   files: List<Attachment>): List<JSONObject> {
        if (files.isEmpty()) return emptyList()
        val binding = "$kind/$record"
        try {
            return files.mapIndexed { i, file ->
                if (local !== cache) throw IOException("Account changed")
                val result = cloud.upload(session, cache, binding, file) { done, total ->
                    transferProgress.update { it + (record to ((i + done.toFloat() / total) / files.size)) }
                }
                val target = cache.media(kind, record, result.cloudName)
                val dir = cache.transfer(binding, file.file)
                for ((input, dest) in listOf(file.file to target, File(dir,"tile.jpg") to File(target.parentFile, "480x480f_${target.name}"),
                    File(dir,"preview.jpg") to File(target.parentFile, "1280x1280f_${target.name}"))) {
                    if (input.isFile && !dest.isFile) {
                        val tmp = File.createTempFile("seed-", ".partial", context.cacheDir)
                        try {
                            input.copyTo(tmp, overwrite = true)
                            if (local === cache) cache.publishMedia(tmp, dest)
                        } catch (_: IOException) { /* The remotely committed object is authoritative. */ }
                        finally { tmp.delete() }
                    }
                }
                result
            }
        } finally { transferProgress.update { it - record } }
    }

    fun discardMedia(kind: String, record: String, source: File) {
        local?.let { releaseDraft(it, "$kind/$record", source) }
    }

    private fun releaseDraft(cache: LocalData, binding: String, source: File) {
        cache.transfer(binding, source).deleteRecursively()
        source.delete()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val authGate = Mutex()
    private val pairingGate = Mutex()
    private val sendGate = Mutex()
    private val pullGates = collections.associateWith { Mutex() }
    private val usageGate = Mutex()
    private val stepsGate = Mutex()
    private val outboxLock = Any()
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(ScreenData())
    val state = mutable.asStateFlow()
    val updates by lazy { AppUpdates(context, api, state) }
    @Volatile private var local: LocalData? = null
    private val chatWake = Channel<Unit>(Channel.CONFLATED)
    private val sendWake = Channel<Unit>(Channel.CONFLATED)
    @Volatile var chatVisible = false
        set(value) {
            field = value
            if (value) chatWake.trySend(Unit)
        }
    private var stream: Job? = null
    private var media: Job? = null
    private var lastAuthCheck = 0L
    @Volatile private var listening = false
    private val mediaSignal = MutableStateFlow(0L)

    init {
        scope.launch {
            for (ignored in sendWake) {
                try { sendPending() } catch (_: IOException) { }
            }
        }
        scope.launch {
            gate.withLock {
                val token = prefs.getString("token", null)
                val record = prefs.getString("member", null)
                if (token != null && record != null) install(Session(token, JSONObject(record)))
                else {
                    mutable.value = ScreenData(ready = true)
                }
            }
        }
    }

    private fun install(session: Session) {
        if (local == null) local = LocalData(context, session.id).also { it.pruneTransfers() }
        prefs.edit().putString("token", session.token).putString("member", session.member.toString()).apply()
        val cache = checkNotNull(local)
        cache.expireMoods(beijingToday())
        val records = if (!session.readyForSpace) mapOf("portraits" to cache.records("portraits").filter { it.id == session.id })
            else collections.associateWith { cache.records(it).sortedBy { row -> row.cursor } }
        mutable.value = ScreenData(session, ready = true, records = records,
            pending = if (!session.readyForSpace) emptyList() else cache.pending().map { it.display(session) },
            chatNotifications = cache.enabled("chat"), dateNotifications = cache.enabled("dates"), glass = cache.enabled("glass"))
        if (session.gender == Gender.MALE) {
            PeriodReminders.replace(context, "", 0)
            PeriodSharingSync.complete(context, session.id)
            PeriodSharingSync.complete(context, session.id, calendar = true)
        }
        if (session.readyForSpace) {
            scope.launch { runCatching { albumTasks.restore(session,cache) } }
            AlbumRecovery.schedule(context,session)
            scheduleReminderUpdates()
            if (PeriodSharingSync.pending(context, session.id)) PeriodSharingSync.request(context, session.id)
            if (PeriodSharingSync.pending(context, session.id, calendar = true))
                PeriodSharingSync.request(context, session.id, calendar = true)
            scheduleUsage()
            scheduleSteps()
            if (listening) connect()
        } else if (!session.mustChange && session.gender != null) {
            scope.launch {
                try {
                    val row = api.record(session, "portraits", session.id)
                    gate.withLock {
                        if (state.value.session !== session) return@launch
                        upsert("portraits", row)
                    }
                    downloadMissingMedia()
                } catch (_: IOException) { /* Keep the cached avatar offline. */ }
            }
        }
    }

    suspend fun login(identity: String, password: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val loggedIn = api.login(identity, password)
            if (!loggedIn.eligible) throw ServerError(403, "")
            install(loggedIn)
        }
    }

    suspend fun register(username: String, password: String, confirmation: String, invite: String, gender: Gender) =
        withContext(Dispatchers.IO) {
            gate.withLock {
                check(state.value.session == null)
                install(api.register(username, password, confirmation, invite, gender))
            }
        }

    suspend fun pairing(owner: String, action: String = "", value: String = "") = withContext(Dispatchers.IO) {
        pairingGate.withLock {
            val current = state.value.session?.takeIf {
                it.id == owner && !it.mustChange && it.gender != null && it.space.isBlank()
            } ?: return@withLock
            val response = try {
                api.pairing(current, action, value)
            } catch (e: ServerError) {
                if (e.status == 401) syncFailed(current, "pairing", e)
                throw e
            }
            val status = PairingState.from(response)
            gate.withLock apply@{
                val latest = state.value.session?.takeIf { it.token == current.token && it.space.isBlank() } ?: return@apply
                val space = response.getString("space")
                val stage = response.getString("stage")
                if (space.isNotBlank() || stage != latest.pairingStage) {
                    val member = JSONObject(latest.member.toString()).put("space", space).put("pairingStage", stage)
                    install(latest.copy(member = member))
                }
                mutable.update { it.copy(pairing = status) }
            }
        }
    }

    suspend fun changePassword(old: String, new: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val current = checkNotNull(state.value.session)
            install(api.password(current, old, new))
        }
    }

    suspend fun setGender(gender: Gender) = savePeriodPreferences(json("gender" to gender.value))

    suspend fun updateProfile(owner: String, name: String, photo: ByteArray?) = withContext(Dispatchers.IO) {
        authGate.withLock {
            val current = state.value.session?.takeIf { it.id == owner } ?: throw IOException()
            val row = api.updateProfile(current, name.trim().lowercase(), photo)
            gate.withLock {
                val latest = state.value.session?.takeIf { it.id == owner } ?: return@withContext
                val member = JSONObject(latest.member.toString()).put("username", name.trim().lowercase())
                    .put("displayName", row.getString("name"))
                prefs.edit { putString("member", member.toString()) }
                mutable.update { it.copy(session = latest.copy(member = member)) }
                upsert("portraits", row)
                mediaSignal.value++
            }
            if (!current.readyForSpace) downloadMissingMedia()
        }
    }

    private suspend fun savePeriodPreferences(fields: JSONObject) = withContext(Dispatchers.IO) {
        gate.withLock {
            val current = checkNotNull(state.value.session)
            val updated = api.periodPreferences(current, fields)
            if (!current.readyForSpace) install(updated)
            else {
                prefs.edit().putString("member", updated.member.toString()).apply()
                mutable.update { it.copy(session = updated) }
            }
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        gate.withLock {
            val owner = state.value.session?.id
            if (owner != null) {
                val settings = UsageSharing.local(context, owner)
                if (settings.active || UsageSharing.pending(context, owner).isNotEmpty()) {
                    UsageSharing.requestLogout(context, owner)
                    try { finishUsageLogout(owner) } catch (_: IOException) { }
                }
                UsageSharing.schedule(context, owner, periodic = false, immediate = UsageSharing.logoutPending(context, owner))
                if (StepsSharing.pending(context, owner) || StepsSharing.sharing(context, owner)) {
                    StepsSharing.stop(context, owner)
                    try { finishStepsLogout(owner) } catch (_: IOException) { }
                }
            }
            clearSession(erase = true)
        }
    }

    private fun clearSession(erase: Boolean) {
        state.value.session?.let { DesktopPhotos.clear(context, state.value, it.id) }
        state.value.session?.let {
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("album-history-${it.id}")
        }
        val connection = stream
        stream = null
        media?.cancel()
        media = null
        lastAuthCheck = 0L
        chatVisible = false
        prefs.edit().clear().apply()
        synchronized(outboxLock) {
            val cache = local
            local = null
            cache?.closeTransfers()
            if (erase) cache?.erase() else cache?.close()
            mutable.value = ScreenData(ready = true)
        }
        Reminders.replace(context, emptyList())
        PeriodReminders.replace(context, "", 0)
        Notices.clearChat(context)
        connection?.cancel()
    }

    fun listen(on: Boolean) {
        listening = on
        scope.launch {
            gate.withLock {
                if (listening) {
                    connect()
                    chatWake.trySend(Unit)
                } else {
                    stream?.cancel()
                    stream = null
                    media?.cancel()
                    media = null
                }
            }
        }
    }

    private fun connect() {
        if (stream?.isActive == true || state.value.session?.readyForSpace != true) return
        stream = scope.launch {
            val auxiliary = MutableStateFlow(otherCollections)
            val auxiliaryWake = Channel<Unit>(Channel.CONFLATED)
            launch {
                while (isActive) {
                    val targets = auxiliary.getAndUpdate { emptySet() }
                    if (targets.isNotEmpty() && pullCollections(targets) != null) {
                        auxiliary.update { it + targets }
                        withTimeoutOrNull(5_000) { auxiliaryWake.receive() }
                    } else {
                        auxiliaryWake.receive()
                    }
                }
            }
            launch {
                var retryDelay = 500L
                while (isActive) {
                    val session = state.value.session?.takeIf { it.readyForSpace } ?: break
                    try {
                        withTimeoutOrNull(60_000) {
                            api.events(session).collect { name ->
                                if (name.isEmpty()) {
                                    retryDelay = 500L
                                    chatWake.trySend(Unit)
                                    auxiliary.update { it + otherCollections }
                                    auxiliaryWake.trySend(Unit)
                                } else if (name in chatCollections) {
                                    chatWake.trySend(Unit)
                                } else if (name in otherCollections) {
                                    auxiliary.update { it + name }
                                    auxiliaryWake.trySend(Unit)
                                }
                            }
                        }
                    } catch (_: IOException) {
                        chatWake.trySend(Unit)
                    }
                    delay(retryDelay)
                    retryDelay = (retryDelay * 2).coerceAtMost(5_000L)
                }
            }
            launch {
                while (isActive) {
                    try { refreshSession() } catch (_: IOException) { }
                    delay(60_000)
                }
            }
            while (isActive) {
                pullCollections(chatCollections)
                if (state.value.pending.any { !it.optBoolean("failed") }) sendWake.trySend(Unit)
                val interval = if (chatVisible || !state.value.connected) 4_000L else 15_000L
                withTimeoutOrNull(interval) { chatWake.receive() }
            }
        }
        media = scope.launch {
            mediaSignal.collect { downloadMissingMedia() }
        }
    }

    suspend fun synchronize(changed: String? = null) = withContext(Dispatchers.IO) {
        if (changed == null) refreshSession()
        val failure = pullCollections(if (changed == null) collections else listOf(changed))
        if (changed == null || changed == "messages") sendPending()
        if (failure != null) throw failure
    }

    private suspend fun refreshSession() = authGate.withLock auth@{
        val current = gate.withLock {
            state.value.session?.takeIf { it.readyForSpace && System.currentTimeMillis() - lastAuthCheck >= 3_600_000L }
        } ?: return@auth
        val refreshed = try { api.refresh(current) } catch (error: IOException) {
            syncFailed(current, "session", error)
            throw error
        }
        gate.withLock {
            if (state.value.session !== current) return@withLock
            lastAuthCheck = System.currentTimeMillis()
            if (refreshed.space.isBlank() || refreshed.space != current.space) clearSession(erase = true)
            else if (!refreshed.readyForSpace) install(refreshed)
            else {
                prefs.edit().putString("token", refreshed.token).putString("member", refreshed.member.toString()).apply()
                mutable.update { it.copy(session = refreshed) }
            }
        }
    }

    private suspend fun pullCollections(kinds: Collection<String>): IOException? = coroutineScope {
        kinds.map { kind ->
            async {
                try {
                    pullCollection(kind)
                    null
                } catch (error: IOException) {
                    error
                }
            }
        }.awaitAll().filterNotNull().firstOrNull()
    }

    private data class Pull(val session: Session, val cache: LocalData, val rows: List<JSONObject>, val since: String?)

    private suspend fun pullCollection(kind: String) {
        val kindGate = pullGates.getValue(kind)
        kindGate.withLock {
            val incremental = kind in chatCollections
            while (true) {
                val pull = gate.withLock {
                    val session = state.value.session?.takeIf { it.readyForSpace }
                    val cache = local
                    if (session == null || cache == null) null
                    else Pull(session, cache, state.value.items(kind),
                        if (incremental) cache.get("${kind}Updated").takeIf(String::isNotBlank) else null)
                } ?: return
                val records = try { api.list(pull.session, kind, pull.since) } catch (error: IOException) {
                    // A client may be upgraded before its server. Keep existing collections available.
                    if (kind == "photo_books" && error is ServerError && error.status == 404) return
                    syncFailed(pull.session, kind, error)
                    throw error
                }
                val applied = gate.withLock {
                    if (local !== pull.cache || state.value.session?.readyForSpace != true) return
                    val current = state.value.items(kind)
                    if (!incremental && current !== pull.rows) false
                    else {
                        val rows = if (kind == "moods") records.filter { it.optString("day") == beijingToday() } else records
                        applyCollection(kind, pull, current, rows, incremental)
                        true
                    }
                }
                if (applied) return
            }
        }
    }

    private suspend fun syncFailed(session: Session, kind: String, error: IOException) {
        gate.withLock {
            if (state.value.session?.token != session.token) return
            if (error is ServerError && error.status == 401) clearSession(erase = false)
            else if (kind == "messages") mutable.update { it.copy(chatConnection = ChatConnection.OFFLINE) }
        }
    }

    private fun applyCollection(kind: String, pull: Pull, current: List<JSONObject>, rows: List<JSONObject>, incremental: Boolean) {
        val cache = pull.cache
        val fresh: List<JSONObject>
        val changes: List<JSONObject>
        if (incremental) {
            val byId = current.associateBy { it.id }.toMutableMap()
            changes = rows.filter { row ->
                val previous = byId[row.id]
                previous == null || (row.optString("updated") >= previous.optString("updated") && row.toString() != previous.toString())
            }
            changes.forEach { byId[it.id] = it }
            fresh = if (changes.isEmpty()) current else byId.values.sortedBy { it.cursor }
        } else {
            fresh = rows
            changes = rows
        }
        mediaFields[kind]?.let { field ->
            if (!incremental) {
                val newIds = fresh.mapTo(HashSet()) { it.id }
                current.filter { it.id !in newIds }.forEach { cache.clearMedia(kind, it.id) }
            }
            changes.forEach {
                cache.pruneMedia(kind, it.id, it.filenames(field))
                if (kind == "album") cache.pruneMotion(it)
            }
        }
        if (changes.isNotEmpty() || !incremental) cache.merge(kind, changes, replace = !incremental)
        if (incremental) {
            val key = "${kind}Updated"
            rows.maxOfOrNull { it.getString("updated") }?.let { if (it > cache.get(key)) cache.set(key, it) }
        }
        if (kind == "messages") notifyMessages(cache, pull.session, rows)
        mutable.update {
            it.copy(records = it.records + (kind to fresh),
                chatConnection = if (kind == "messages") ChatConnection.ONLINE else it.chatConnection)
        }
        if (kind == "dates") scheduleReminderUpdates()
        if (kind in mediaFields && changes.isNotEmpty()) mediaSignal.value++
    }

    private fun notifyMessages(cache: LocalData, session: Session, fetched: List<JSONObject>) {
        val previous = cache.get("chatNotificationCursor")
        val newest = fetched.maxOfOrNull { it.cursor }.orEmpty()
        if (newest > previous) cache.set("chatNotificationCursor", newest)
        if (state.value.chatNotifications) {
            fetched.filter { it.isShare && it.optBoolean("recalled") }.forEach { Notices.clearShare(context, it.id) }
            if (previous.isNotEmpty() && !chatVisible) {
                val incoming = fetched.filter {
                    it.cursor > previous && it.optString("owner") != session.id && !it.optBoolean("recalled")
                }
                val sender = state.value.items("portraits").firstOrNull { it.id != session.id }?.optString("name")
                val messages = incoming.filterNot { it.isShare }.sortedBy { it.cursor }
                if (messages.isNotEmpty()) Notices.newMessage(context, sender, messages)
                incoming.filter { it.isShare }.forEach { Notices.newShare(context, sender, it) }
            }
        }
        if (previous.isEmpty() && newest.isEmpty()) cache.set("chatNotificationCursor", "0")
    }

    private suspend fun sendPending() = sendGate.withLock drain@{
        val batch = gate.withLock {
            val session = state.value.session?.takeIf { it.readyForSpace }
            val cache = local
            if (session == null || cache == null) null else Triple(session, cache, cache.pending().filterNot { it.failed })
        } ?: return@drain
        val (session, cache, pendingMessages) = batch
        for (pending in pendingMessages) {
            if (local !== cache) break
            val sent = try {
                val content = json("id" to pending.id, "space" to session.space, "owner" to session.id,
                    "kind" to pending.kind, "body" to pending.body, "reply" to pending.reply, "desktopPhoto" to pending.desktopPhoto,
                    "desktopTarget" to pending.desktopTarget)
                try {
                    val added = stageCloud(session, cache, "messages", pending.id, listOfNotNull(pending.attachment))
                    if (added.isNotEmpty()) content.put("cloudMedia", JSONArray(added))
                    if (cache !== local) throw IOException("Account changed")
                    api.write(session, "messages", null, content).also { it.requireCloudRefs(added) }
                } catch (error: ServerError) {
                    if (error.status != 400) throw error
                    val existing = try { api.record(session, "messages", pending.id) } catch (lookup: ServerError) {
                        if (lookup.status == 404) throw error else throw lookup
                    }
                    if (existing.optString("owner") != session.id) throw error
                    existing
                }
            } catch (error: ServerError) {
                if (error.status >= 500 || error.status == 401 || error.status == 429) throw error
                null
            } catch (error: java.io.FileNotFoundException) {
                null
            }
            gate.withLock {
                if (local !== cache) return@drain
                synchronized(outboxLock) {
                    if (sent == null) cache.pending(pending.copy(failed = true))
                    else {
                        val cached = state.value.items("messages").firstOrNull { it.id == sent.id }
                        if (cached == null || cached.optString("updated") <= sent.optString("updated")) upsert("messages", sent)
                        cache.acknowledge(pending.id)
                        pending.attachment?.file?.let { releaseDraft(cache, "messages/${pending.id}", it) }
                    }
                    publishPending(cache, session)
                }
            }
        }
    }

    suspend fun enqueue(kind: String, body: String = "", reply: String = "", file: Attachment? = null, desktopPhoto: Boolean = false,
                        desktopTarget: String = "", expectedOwner: String? = null) =
        withContext(Dispatchers.IO) {
            val message = PendingMessage(newId(), kind, body, reply, file, desktopPhoto = desktopPhoto, desktopTarget = desktopTarget)
            synchronized(outboxLock) {
                val cache = checkNotNull(local)
                val session = checkNotNull(state.value.session)
                check(expectedOwner == null || session.id == expectedOwner)
                cache.pending(message)
                publishPending(cache, session)
            }
            transmitSoon()
            message.id
        }

    suspend fun letters(owner: String, method: String = "GET", id: String = "", fields: JSONObject? = null): JSONObject {
        val session = state.value.session?.takeIf { it.readyForSpace && it.id == owner } ?: throw IOException()
        return api.letters(session, method, id, fields)
    }

    suspend fun retry(id: String, discard: Boolean = false) = withContext(Dispatchers.IO) {
        synchronized(outboxLock) {
            val cache = checkNotNull(local)
            val session = checkNotNull(state.value.session)
            val pending = cache.pending().firstOrNull { it.id == id && it.failed } ?: return@withContext
            if (discard) {
                cache.acknowledge(id)
                pending.attachment?.file?.let { releaseDraft(cache, "messages/${pending.id}", it) }
            } else cache.pending(pending.copy(failed = false))
            publishPending(cache, session)
        }
        if (!discard) transmitSoon()
    }

    private fun publishPending(cache: LocalData, session: Session) {
        val pending = cache.pending().map { it.display(session) }
        mutable.update { it.copy(pending = pending) }
    }

    private fun transmitSoon() {
        sendWake.trySend(Unit)
    }

    private fun upsert(kind: String, record: JSONObject) {
        val cache = checkNotNull(local)
        cache.merge(kind, listOf(record))
        mediaFields[kind]?.let { cache.pruneMedia(kind, record.id, record.filenames(it)) }
        mutable.update { data -> data.copy(records = data.records +
            (kind to (data.items(kind).filterNot { it.id == record.id } + record).sortedBy { it.cursor })) }
    }

    private fun JSONObject.requireCloudRefs(added: List<JSONObject>) {
        if (added.isNotEmpty() && !refs().map { it.id }.containsAll(added.map { it.id }))
            throw IOException("Server did not retain media references")
    }

    suspend fun save(kind: String, values: JSONObject, id: String? = null, draftId: String? = null,
                     field: String? = null, files: List<Attachment> = emptyList()) = withContext(Dispatchers.IO) {
        val session = state.value.session ?: throw IOException()
        val cache = local ?: throw IOException()
        val recordId = id ?: draftId ?: newId()
        // The account gate must stay available to chat sync during large transfers.
        val added = if (kind in cloudKinds) stageCloud(session, cache, kind, recordId, files) else emptyList()
        gate.withLock {
            if (local !== cache || state.value.session?.space != session.space) throw IOException("Account changed")
            if (id == null) {
                values.put("space", session.space)
                if (kind in listOf("journals", "album", "photo_books")) values.put("owner", session.id)
                if (draftId != null || added.isNotEmpty()) values.put("id", recordId)
            }
            if (added.isNotEmpty()) {
                values.put("cloudMedia", JSONArray(added))
                if (kind == "spaces" || kind == "checklist") values.put(mediaFields.getValue(kind), "")
            } else if ((kind == "spaces" && values.has("cover")) ||
                kind == "checklist" && (values.has("completionMedia") || (values.has("completed") && !values.optBoolean("completed")))) {
                values.put("cloudMedia", JSONArray())
            }
            val record = try {
                if (kind == "journals" && id != null) updateJournal(session, id, values, added)
                else api.write(session, kind, id, values, field, if (added.isEmpty()) files else emptyList())
            } catch (error: ServerError) {
                if (error.status != 400 || id != null) throw error
                val template = values.optString("template")
                if (kind == "checklist" && template.isNotBlank()) {
                    api.list(session, kind).firstOrNull { it.optString("template") == template } ?: throw error
                } else {
                    draftId ?: throw error
                    val existing = try { api.record(session, kind, draftId) } catch (lookup: ServerError) {
                        if (lookup.status == 404) throw error else throw lookup
                    }
                    if (kind == "journals" && existing.optString("owner") == session.id)
                        updateJournal(session, draftId, json("body" to values.optString("body"), "day" to values.optString("day"), "place" to values.optString("place")), added)
                    else existing
                }
            }
            record.requireCloudRefs(added)
            if (kind == "spaces" && field == "cover" && record.filenames("cover").isEmpty()) throw IOException()
            upsert(kind, record)
            if (kind == "dates") scheduleReminderUpdates()
            if (kind in mediaFields) mediaSignal.value++
            files.forEach { releaseDraft(cache,"$kind/$recordId",it.file) }
        }
    }

    private suspend fun updateJournal(session: Session, id: String, values: JSONObject, added: List<JSONObject>): JSONObject {
        val current = api.record(session, "journals", id)
        val removing = values.optJSONArray("photos-")?.let { array -> List(array.length(), array::getString) }.orEmpty()
        val old = current.legacyNames("photos")
        val legacy = removing.filter { it in old }
        values.remove("photos-")
        if (legacy.isNotEmpty()) values.put("photos-", JSONArray(legacy))
        val refs = (current.refs().filterNot { it.cloudName in removing } + added).distinctBy { it.id }
        if (old.size - legacy.size + refs.size > 6) throw IOException("Too many photos")
        if (added.isNotEmpty() || removing.isNotEmpty()) values.put("cloudMedia", JSONArray(refs))
        return api.write(session, "journals", id, values)
    }

    suspend fun remove(kind: String, id: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val session = checkNotNull(state.value.session)
            val cache = checkNotNull(local)
            try {
                api.delete(session, kind, id)
            } catch (error: ServerError) {
                if (kind != "checklist" || error.status != 404) throw error
            }
            cache.remove(kind, id)
            mutable.update { it.copy(records = it.records + (kind to it.items(kind).filterNot { row -> row.id == id })) }
            if (kind == "dates") scheduleReminderUpdates()
        }
    }

    suspend fun writeSharedEvent(id: String, fields: JSONObject, delete: Boolean = false) = withContext(Dispatchers.IO) {
        gate.withLock {
            val session = checkNotNull(state.value.session)
            val record = api.sharedEvent(session, id, fields, delete)
            if (delete) {
                checkNotNull(local).remove("shared_events", id)
                mutable.update { data ->
                    data.copy(records = data.records + ("shared_events" to data.items("shared_events").filterNot { it.id == id }))
                }
            } else upsert("shared_events", record)
        }
    }

    fun calendarDrafts(owner: String) = calendarLocal(owner, "calendar_drafts")

    fun saveCalendarDraft(owner: String, key: String, draft: JSONObject?) {
        val cache = local?.takeIf { state.value.session?.id == owner } ?: return
        val drafts = calendarDrafts(owner) ?: JSONObject()
        if (draft == null) drafts.remove(key) else drafts.put(key, draft)
        cache.set("calendar_drafts", drafts.toString())
    }

    fun ownCalendarDates(owner: String) = calendarLocal(owner, "own_calendar_dates")

    private fun calendarLocal(owner: String, key: String) =
        local?.takeIf { state.value.session?.id == owner }?.get(key)
            ?.takeIf(String::isNotEmpty)?.let(::JSONObject)

    suspend fun sharedCalendarDates(owner: String): JSONObject = withContext(Dispatchers.IO) {
        val member = state.value.session?.takeIf { it.id == owner } ?: throw IOException("Session changed")
        if (isCalendarRevokePending(owner)) finishCalendarRevoke(owner)
        val dates = api.calendarDates(member)
        gate.withLock {
            if (state.value.session?.id != owner) throw IOException("Session changed")
            local?.set("own_calendar_dates", dates.optJSONObject("own")?.toString().orEmpty())
        }
        dates
    }

    fun isCalendarRevokePending(owner: String) = PeriodSharingSync.pending(context, owner, calendar = true)

    fun requestCalendarRevoke(owner: String) {
        if (state.value.session?.id == owner) PeriodSharingSync.request(context, owner, calendar = true)
    }

    suspend fun finishCalendarRevoke(owner: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val member = state.value.session?.takeIf { it.id == owner } ?: return@withLock
            if (isCalendarRevokePending(owner)) {
                api.calendarDates(member, sharing = false)
                PeriodSharingSync.complete(context, owner, calendar = true)
            }
        }
    }

    suspend fun grantCalendarSharing(owner: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val member = state.value.session?.takeIf { it.id == owner } ?: throw IOException("Session changed")
            if (isCalendarRevokePending(owner)) throw IOException("Revocation pending")
            api.calendarDates(member, sharing = true)
        }
    }

    suspend fun updateMood(day: String, mood: String?, status: String = "") = withContext(Dispatchers.IO) {
        gate.withLock {
            val session = checkNotNull(state.value.session)
            val cache = checkNotNull(local)
            if (mood == null) {
                api.clearMood(session, day)
                val removed = state.value.items("moods").filter { it.optString("owner") == session.id && it.optString("day") == day }
                removed.forEach { cache.remove("moods", it.id) }
                mutable.update { data -> data.copy(records = data.records + ("moods" to (data.items("moods") - removed.toSet()))) }
            } else {
                val record = api.publishMood(session, day, mood, status)
                if (record.optString("day") == beijingToday()) upsert("moods", record)
            }
        }
    }

    suspend fun expireMoods() = withContext(Dispatchers.IO) {
        gate.withLock {
            val day = beijingToday()
            local?.expireMoods(day)
            mutable.update { data ->
                if (data.items("moods").any { it.optString("day") != day })
                    data.copy(records = data.records + ("moods" to data.items("moods").filter { it.optString("day") == day }))
                else data
            }
        }
    }

    suspend fun recall(id: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val session = checkNotNull(state.value.session)
            api.action(session, "recall", id)
            upsert("messages", api.record(session, "messages", id))
        }
    }

    suspend fun react(id: String, emoji: String) = withContext(Dispatchers.IO) {
        pullGates.getValue("messages").withLock {
            gate.withLock {
                val session = checkNotNull(state.value.session)
                upsert("messages", api.react(session, id, emoji))
            }
        }
    }

    suspend fun markRead(ids: List<String>) = withContext(Dispatchers.IO) {
        val session = state.value.session ?: return@withContext
        for (batch in ids.chunked(40)) {
            if (state.value.session?.id != session.id) break
            api.read(session, batch)
            if (state.value.session?.id == session.id) {
                batch.forEach { Notices.clearShare(context, it) }
            }
        }
    }

    suspend fun exchangeLocation(id: String, method: String, point: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        if (method == "GET") {
            val member = checkNotNull(state.value.session)
            return@withContext api.exchangeLocation(member, id, method, point)
        }
        gate.withLock {
            val member = checkNotNull(state.value.session)
            val exchange = api.exchangeLocation(member, id, method, point)
            upsert("messages", api.record(member, "messages", id))
            exchange
        }
    }

    suspend fun calendar(method: String = "GET", path: String = "", body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        gate.withLock {
            val member = checkNotNull(state.value.session)
            if (PeriodSharingSync.pending(context, member.id)) finishPeriodRevoke(member)
            val result = api.calendar(member, method, path, body)
            val preferences = result.optJSONObject("profile")
            PeriodSharingSync.received(context, member.id, preferences?.optBoolean("sharing") == true)
            // Use the same next start for the ring and the local alarm, including with a legacy server.
            val projection = projectPeriod(result.periodEntries(), LocalDate.parse(beijingToday()), preferences?.optInt("cycle", 28) ?: 28)
            val day = projection?.forecast?.start?.toString().takeIf {
                preferences?.optBoolean("reminder") == true && !preferences.optBoolean("disabled")
            }.orEmpty()
            PeriodReminders.replace(context, day, preferences?.optInt("cycle") ?: 0, PeriodReminders.leadDays(context, member.id))
            result
        }
    }

    suspend fun periodActivity(method: String = "GET", path: String = "/activity", body: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val member = checkNotNull(state.value.session)
            if (PeriodSharingSync.pending(context, member.id)) finishPeriodRevoke(member.id)
            api.calendar(member, method, path, body)
        }

    suspend fun submitPeriodFeedback(id: String, details: JSONObject, image: Attachment?) = withContext(Dispatchers.IO) {
        val member = checkNotNull(state.value.session)
        val fields = details.put("id", id).put("owner", member.id)
        try {
            api.write(member, "period_feedback", null, fields, "image", listOfNotNull(image))
        } catch (failure: ServerError) {
            if (failure.status != 400) throw failure
            try {
                api.record(member, "period_feedback", id)
            } catch (_: ServerError) {
                throw failure
            }
        }
    }

    fun isPeriodSharingRevokePending(): Boolean =
        state.value.session?.let { PeriodSharingSync.pending(context, it.id) } == true

    fun wasPeriodSharingEnabled(): Boolean =
        state.value.session?.let { PeriodSharingSync.lastShared(context, it.id) } == true

    fun revokePeriodSharing() {
        state.value.session?.let { PeriodSharingSync.request(context, it.id) }
    }

    suspend fun finishPeriodRevoke(owner: String): Unit = withContext(Dispatchers.IO) {
        gate.withLock {
            val member = state.value.session?.takeIf { it.id == owner } ?: return@withLock
            if (PeriodSharingSync.pending(context, owner)) finishPeriodRevoke(member)
        }
    }

    private suspend fun finishPeriodRevoke(member: Session) {
        val pending = json("sharing" to false, "autoStart" to false, "autoEnd" to false)
        api.calendar(member, "PUT", "/sharing", pending)
        PeriodSharingSync.complete(context, member.id)
    }

    suspend fun periodCard(id: String, method: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        if (method == "GET") {
            val member = checkNotNull(state.value.session)
            if (PeriodSharingSync.pending(context, member.id)) finishPeriodRevoke(member.id)
            return@withContext api.calendar(member, method, "/card/$id", body)
        }
        gate.withLock {
            val member = checkNotNull(state.value.session)
            if (PeriodSharingSync.pending(context, member.id)) finishPeriodRevoke(member)
            val result = api.calendar(member, method, "/card/$id", body)
            result.optJSONObject("reminder")?.let {
                PeriodReminders.replace(context, it.optString("day"), it.optInt("cycle"), PeriodReminders.leadDays(context, member.id))
                result.remove("reminder")
            }
            upsert("messages", api.record(member, "messages", id))
            result
        }
    }

    fun localUsage(owner: String) = UsageSharing.local(context, owner)

    fun usagePending(owner: String) = UsageSharing.logoutPending(context, owner) || UsageSharing.pending(context, owner).isNotEmpty()

    fun stageUsage(owner: String, options: UsageOptions) {
        if (state.value.session?.id != owner || UsageSharing.logoutPending(context, owner)) return
        UsageSharing.stage(context, owner, options)
        UsageSharing.schedule(context, owner, periodic = options.active && UsageSharing.allowed(context))
    }

    fun scheduleUsage() {
        val owner = state.value.session?.takeIf { it.readyForSpace }?.id ?: return
        val settings = localUsage(owner)
        val granted = UsageSharing.allowed(context)
        if (!granted && settings.active) {
            UsageSharing.stage(context, owner, settings.copy(opens = false, duration = false), replace = true)
        }
        val active = granted && settings.active
        if (active || usagePending(owner)) UsageSharing.schedule(context, owner, periodic = active)
    }

    suspend fun usageTimeline(owner: String, preview: Boolean = false): JSONObject? = withContext(Dispatchers.IO) {
        usageGate.withLock {
            val member = state.value.session?.takeIf { it.id == owner } ?: return@withLock null
            val response = api.usage(member, "GET", if (preview) "/preview" else "")
            UsageSharing.received(context, owner, response.getJSONObject("own"))
            response.optJSONObject("partner")
        }
    }

    suspend fun syncUsage(owner: String): Unit = withContext(Dispatchers.IO) {
        usageGate.withLock {
            clearUsageAfterLogout(owner)
            val member = state.value.session?.takeIf { it.id == owner } ?: return@withLock
            val granted = UsageSharing.allowed(context)
            val local = localUsage(owner)
            if (!granted && local.active) {
                UsageSharing.stage(context, owner, local.copy(opens = false, duration = false), replace = true)
            }
            while (state.value.session?.id == owner) {
                val next = UsageSharing.pending(context, owner).firstOrNull() ?: break
                val offer = JSONObject(next.toString()).put("revokeKey", UsageSharing.key(context, owner))
                val response = api.usage(member, "PUT", body = offer)
                UsageSharing.received(context, owner, response.getJSONObject("own"), next)
            }
            if (!localUsage(owner).active) return@withLock
            val before = System.currentTimeMillis()
            val snapshot = api.usage(member, "GET", "/preview")
            val deviceNow = System.currentTimeMillis()
            val serverTime = snapshot.getLong("serverTime")
            val estimatedOffset = before + (deviceNow - before) / 2 - serverTime
            val deviceOffset = UsageSharing.deviceOffset(context, owner, estimatedOffset)
            val own = snapshot.getJSONObject("own")
            UsageSharing.received(context, owner, own)
            if (usagePending(owner)) return@withLock
            val confirmed = UsageOptions.parse(own)
            val now = deviceNow - deviceOffset
            val events = UsageSharing.events(context, owner, confirmed, now, deviceOffset) ?: return@withLock
            val batches = events.chunked(250).ifEmpty { listOf(emptyList()) }
            for (batch in batches) {
                if (usagePending(owner) || state.value.session?.id != owner || !UsageSharing.allowed(context)) return@withLock
                api.usage(member, "POST", "/events", json("version" to confirmed.version, "events" to JSONArray(batch)))
            }
            UsageSharing.scanned(context, owner, now)
        }
    }

    suspend fun finishUsageLogout(owner: String): Unit = withContext(Dispatchers.IO) {
        usageGate.withLock { clearUsageAfterLogout(owner) }
    }

    suspend fun questions(method: String = "GET", id: String? = null, body: JSONObject? = null): JSONObject {
        val member = checkNotNull(state.value.session)
        return api.questions(member, if (id == null) "" else "/$id", method, body)
    }

    suspend fun albumLocation(id: String, details: JSONObject?) = withContext(Dispatchers.IO) {
        gate.withLock {
            upsert("album", api.albumLocation(checkNotNull(state.value.session), id, details))
        }
    }

    fun scheduleSteps() {
        val owner = state.value.session?.takeIf { it.readyForSpace }?.id ?: return
        if (StepsSharing.sharing(context, owner) || StepsSharing.pending(context, owner)) StepsSharing.stop(context, owner)
    }

    suspend fun finishStepsLogout(owner: String): Unit = withContext(Dispatchers.IO) {
        stepsGate.withLock {
            if (!StepsSharing.pending(context, owner)) return@withLock
            api.revokeSteps(StepsSharing.key(context, owner))
            StepsSharing.received(context, owner, StepsSharing.goal(context, owner), false, stopConfirmed = true)
        }
    }

    private suspend fun clearUsageAfterLogout(owner: String) {
        if (!UsageSharing.logoutPending(context, owner)) return
        api.revokeUsage(UsageSharing.key(context, owner))
        UsageSharing.clearAfterLogout(context, owner)
    }

    suspend fun keepShare(id: String, keep: Boolean) = withContext(Dispatchers.IO) {
        gate.withLock {
            val record = api.keepShare(checkNotNull(state.value.session), id, keep)
            upsert("messages", record)
        }
    }

    fun mediaFile(kind: String, record: JSONObject, field: String, index: Int = 0): File? {
        if (record.optBoolean("recalled")) return null
        if (!record.isNull("localMedia")) return File(record.getString("localMedia"))
        val name = record.filenames(field).getOrNull(index) ?: return null
        return local?.media(kind, record.id, name)?.takeIf { it.isFile }
    }

    private val mediaLocks = Array(32) { Mutex() }
    private val tokenLock = Mutex()
    private var albumToken: Triple<String, Long, String>? = null

    private suspend fun albumToken(session: Session, refresh: Boolean = false) = tokenLock.withLock {
        val now = android.os.SystemClock.elapsedRealtime()
        albumToken?.takeIf { !refresh && it.first == session.token && it.second > now }?.third
            ?: api.fileToken(session).also { albumToken = Triple(session.token, now + 60_000L, it) }
    }

    private fun stillVisible(cache: LocalData, kind: String, id: String, name: String): Boolean =
        local === cache && state.value.items(kind).any { it.id == id && !it.optBoolean("recalled") &&
            name in it.filenames(mediaFields.getValue(kind)) }

    private fun reader(session: Session, cache: LocalData, kind: String, id: String, name: String, obj: String) =
        cloud.Reader(session, cache, obj, "$kind/$id", cache.media(kind, id, "parts_$name")) {
            stillVisible(cache,kind,id,name)
        }

    fun videoSource(kind: String, row: JSONObject): CloudVideoSource? {
        val session = state.value.session ?: return null
        val cache = local ?: return null
        val name = row.filenames(mediaFields.getValue(kind)).firstOrNull() ?: return null
        val ref = row.cloudRef(name) ?: return null
        return CloudVideoSource(reader(session,cache,kind,row.id,name,ref.id))
    }

    val albumTasks = AlbumTasks(context, this)
    private val movieLocks = Array(16) { Mutex() }
    fun albumLocal() = local ?: throw IOException("No account")
    fun albumOption(key: String) = local?.get("album.$key").orEmpty()
    fun albumOption(key: String, value: String) { local?.set("album.$key", value) }

    suspend fun publishAlbumItem(item: AlbumItem, space: String, point: JSONObject?, replace: JSONObject? = null,
                                 preparedItem: PreparedAlbum? = null): Boolean =
        withContext(Dispatchers.IO) {
            val session = state.value.session ?: throw IOException()
            val cache = albumLocal()
            expectMedia(space == session.space && item.source.canonicalFile.startsWith(cache.albumJobs.canonicalFile))
            val prepared = preparedItem ?: item.prepare(space)
            if (replace == null) {
                val original = state.value.items("album").firstOrNull { it.optString("contentKey") == prepared.key }
                if (original != null) {
                    item.book?.let { linkAlbumBook(it,original.id) }
                    return@withContext original.id == item.id
                }
            }
            if (prepared.movie != null || replace != null) api.checkMotion(session)
            val binding = "album/${item.id}"
            val fields = json("contentKey" to prepared.key)
            val media = prepared.media
            val movie = prepared.movie
            if (movie != null) {
                val info = movieInfo(movie)
                if (!item.keepSound) expectMedia(!info.sound)
                val objectId = cloud.uploadMotion(session, cache, binding, movie)
                fields.put("motion", json("source" to if (prepared.pair) "pair" else "embedded", "v" to 1,
                    "durationMs" to info.duration, "hasAudio" to info.sound,
                    "video" to json("id" to objectId, "ext" to movie.extension)))
            } else fields.put("motion", JSONObject.NULL)
            val ref = stageCloud(session, cache, "album", item.id, listOf(media)).single()
            fields.put("cloudMedia", JSONArray().put(ref))
            if (replace == null) {
                fields.put("space", space).put("owner", session.id).put("id", item.id)
                if (item.photo) {
                    val metadata = item.source.photoMetadata()
                    (metadata.point?.jsonPoint() ?: point)?.let { fields.put("photoPoint", it) }
                    metadata.capturedAt?.let { fields.put("capturedAt", it.format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME)) }
                }
            } else fields.put("expectedRevision", replace.optInt("mediaRevision"))
            gate.withLock {
                expectMedia(local === cache && state.value.session?.space == space)
                val result = try {
                    if (replace == null) api.write(session,"album",null,fields)
                    else api.replaceAlbumMedia(session,item.id,fields)
                } catch (e: IOException) {
                    val existing = api.list(session,"album").firstOrNull { it.optString("contentKey") == prepared.key } ?: throw e
                    if (existing.id != item.id) {
                        if (replace != null) throw e
                        return@withLock false
                    }
                    existing
                }
                result.requireCloudRefs(listOf(ref))
                expectMedia(result.motionVideo?.id == fields.motionVideo?.id)
                upsert("album",result)
                item.book?.let { linkAlbumBook(it,result.id) }
                cache.pruneMotion(result)
                mediaSignal.value++
                for (file in listOfNotNull(media.file,movie)) {
                    cache.transfer(binding,file).deleteRecursively()
                }
                true
            }
        }

    private suspend fun linkAlbumBook(bookId: String, photoId: String) {
        val book = state.value.items("photo_books").firstOrNull { it.id == bookId } ?: return
        if (book.optBoolean("favorite") || photoId in book.bookIds()) return
        val result = api.write(checkNotNull(state.value.session),"photo_books",bookId,json("photos+" to JSONArray().put(photoId)))
        upsert("photo_books",result)
    }

    private fun albumPath(row: JSONObject, pinned: Boolean): File {
        val cache = albumLocal()
        return File(if (pinned) cache.offline else cache.motionCache, "${row.id}/${row.mediaKey}")
    }

    fun offlineOriginal(row: JSONObject) = File(albumPath(row,true),"original").takeIf { it.isFile && isOffline(row) }

    fun isOffline(row: JSONObject) = local != null && File(albumPath(row,true),"done").exists()
    fun unpinAlbum(row: JSONObject) {
        albumPath(row,true).deleteRecursively()
        mutable.update { it.copy(mediaVersion = it.mediaVersion + 1) }
    }
    fun motionLimit() = (albumOption("limit").toLongOrNull() ?: 512L) shl 20

    private fun motionReader(row: JSONObject): CloudTransfer.Reader {
        val cache = albumLocal()
        val session = state.value.session ?: throw IOException()
        val obj = row.motionVideo?.id ?: throw IOException()
        return cloud.Reader(session, cache, obj, "album/${row.id}", cache.media("album",row.id,
            "parts_${row.filenames("photo").first()}")) {
            local === cache && state.value.session?.space == session.space &&
                state.value.items("album").any { it.id == row.id && it.mediaKey == row.mediaKey }
        }
    }

    suspend fun motionFile(row: JSONObject): File = withContext(Dispatchers.IO) {
        val cache = albumLocal()
        val v = row.motionVideo ?: throw IOException()
        val name = "live." + if (v.optString("ext") == "mov") "mov" else "mp4"
        movieLocks[row.id.hashCode() and 15].withLock {
            val reader = motionReader(row)
            reader.validateAccess()
            val pinned = File(albumPath(row,true),name)
            if (pinned.isFile) return@withLock pinned
            val target = File(albumPath(row,false),name)
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return@withLock target
            }
            val tmp = File.createTempFile("motion-", ".partial",context.cacheDir)
            try {
                reader.write(tmp)
                gate.withLock {
                    reader.validateAccess()
                    target.parentFile?.mkdirs()
                    expectMedia(tmp.renameTo(target))
                    trimMediaCache(cache.motionCache, target, motionLimit())
                }
                target
            } finally { tmp.delete() }
        }
    }

    suspend fun pinAlbum(row: JSONObject) = withContext(Dispatchers.IO) {
        val cache = albumLocal()
        if (isOffline(row)) return@withContext
        val dir = albumPath(row,true)
        val file = albumImage(row,if (row.video) AlbumSize.ORIGINAL else AlbumSize.PREVIEW)
        val tile = albumImage(row,AlbumSize.TILE)
        val motion = row.motionVideo?.let { motionFile(row) }
        val tmp = File(cache.offline, ".${newId()}")
        try {
            tmp.mkdirs()
            file.copyTo(File(tmp, if (row.video) "original" else "preview"))
            tile.copyTo(File(tmp,"tile"))
            motion?.copyTo(File(tmp,motion.name))
            gate.withLock {
                expectMedia(local === cache && state.value.items("album").any { it.id == row.id && it.mediaKey == row.mediaKey })
                File(tmp,"done").writeText("1")
                dir.parentFile?.mkdirs()
                if (!isOffline(row)) {
                    dir.deleteRecursively()
                    expectMedia(tmp.renameTo(dir))
                    mutable.update { it.copy(mediaVersion = it.mediaVersion + 1) }
                }
            }
        } finally { tmp.deleteRecursively() }
    }

    suspend fun claimLegacy(row: JSONObject, done: Boolean = false): String {
        val session = state.value.session ?: throw IOException()
        expectMedia(row.optString("owner") == session.id && session.space == row.optString("space"))
        return api.claimLegacy(session,row.id,done)
    }

    suspend fun reviseAlbum(row: JSONObject, toStill: Boolean): Boolean = withContext(Dispatchers.IO) {
        val session = state.value.session ?: throw IOException()
        expectMedia(session.id == row.optString("owner") && toStill == (row.motionVideo != null))
        val original = albumImage(row,AlbumSize.ORIGINAL)
        val slice = if (toStill) null else MotionPhoto.inspect(original) ?: return@withContext false
        val dir = File(albumLocal().albumJobs,"revision-${newId()}").apply { mkdirs() }
        try {
            val image = original.copyTo(File(dir,"${row.id}.${original.extension}"))
            val video = File(dir, if (slice?.mov == true) "live.mov" else "live.mp4")
            slice?.extract(image,video)
            val mime = imageExtensions.entries.firstOrNull { it.value == image.extension }?.key ?: "image/jpeg"
            publishAlbumItem(AlbumItem(row.id,image,mime,video=video,embedded=true,keepMotion=!toStill),session.space,null,row)
        } finally { dir.deleteRecursively() }
    }

    suspend fun albumExport(row: JSONObject, kind: String): File = withContext(Dispatchers.IO) {
        if (kind == "video") return@withContext motionFile(row)
        val original = albumImage(row,AlbumSize.ORIGINAL)
        if (kind == "motion" && row.optJSONObject("motion")?.optString("source") == "pair") {
            val mp4 = motionFile(row)
            val output = File.createTempFile("motion-", "MP.jpg",context.cacheDir)
            writeMotionJpeg(original,mp4,output)
            return@withContext output
        }
        if (kind == "still") {
            val file = File.createTempFile("photo-", ".jpg",context.cacheDir)
            staticJpeg(original,file)
            return@withContext file
        }
        if (row.optJSONObject("motion")?.optString("source") != "pair") return@withContext original
        val video = motionFile(row)
        val archive = File.createTempFile("live-", ".zip",context.cacheDir)
        ZipOutputStream(archive.outputStream().buffered()).use { zip ->
            for (file in listOf(original,video)) {
                zip.putNextEntry(ZipEntry("${row.id}.${file.extension}"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        archive
    }

    suspend fun albumOriginalBytes(row: JSONObject): Long? = withContext(Dispatchers.IO) {
        val session = state.value.session ?: return@withContext null
        val cache = local ?: return@withContext null
        val name = row.filenames("photo").firstOrNull() ?: return@withContext null
        if (!stillVisible(cache, "album", row.id, name)) return@withContext null
        val cached = cache.media("album", row.id, name).length()
        if (cached > 0) return@withContext cached
        val ref = row.cloudRef(name)
        val bytes = if (ref != null) {
            // The storage manifest describes encrypted blocks. A paired MOV is a separate object.
            val id = ref.id
            expectMedia(cloudId.matches(id))
            val metadata = api.storage(session, "/$id", null)
            val manifest = metadata.optJSONObject("manifest") ?: return@withContext null
            if (metadata.optString("state") != "ready" || metadata.optInt("partSize") != CLOUD_BLOCK ||
                manifest.optString("binding") != "album/${row.id}") return@withContext null
            CloudLayout(manifest.optLong("bytes")).clearBytes
        } else {
            try {
                api.legacyAlbumBytes(albumToken(session), row.id, name)
            } catch (e: ServerError) {
                if (e.status != 404) throw e
                api.legacyAlbumBytes(albumToken(session, refresh = true), row.id, name)
            }
        }
        bytes?.takeIf { stillVisible(cache, "album", row.id, name) }
    }

    suspend fun albumImage(row: JSONObject, size: AlbumSize): File =
        loadMedia("album",row,"photo",0,size)

    suspend fun loadMedia(kind: String, row: JSONObject, field: String, index: Int,
                          size: AlbumSize = AlbumSize.ORIGINAL): File = withContext(Dispatchers.IO) {
        val id = row.id
        val name = row.filenames(field).getOrNull(index) ?: throw IOException()
        val session = state.value.session ?: throw IOException()
        val cache = local ?: throw IOException()
        val ref = row.cloudRef(name)
        val resolution = if (ref == null && kind != "album") AlbumSize.ORIGINAL else size
        val file = cache.media(kind, id, resolution.thumb?.let { "${it}_$name" } ?: name)
        mediaLocks[(file.hashCode() and Int.MAX_VALUE) % mediaLocks.size].withLock {
            if (!stillVisible(cache,kind,id,name)) throw IOException("Media removed")
            if (kind == "album" && isOffline(row)) {
                val pinned = File(albumPath(row,true), resolution.name.lowercase())
                if (pinned.isFile) return@withLock pinned
            }
            if (file.isFile) {
                file.setLastModified(System.currentTimeMillis())
                return@withLock file
            }
            val resumeLegacy = ref == null && resolution == AlbumSize.ORIGINAL
            val tmp = if (resumeLegacy) File(cache.media(kind,id,"parts_$name"),"original.partial")
                      else File.createTempFile("media-", ".partial", context.cacheDir)
            try {
                if (ref != null) {
                    reader(session, cache, kind, id, name, ref.variant(resolution)).write(tmp)
                } else {
                    suspend fun fetch(refresh: Boolean) {
                        val token = albumToken(session, refresh)
                        if (resumeLegacy) api.legacyMedia(token,kind,id,name,tmp)
                        else tmp.outputStream().use { api.copyMedia(token, kind, id, name, it, resolution.thumb) }
                    }
                    try { fetch(false) } catch (error: ServerError) {
                        if (error.status != 404) throw error
                        fetch(true)
                    }
                }
                gate.withLock {
                    if (!stillVisible(cache,kind,id,name)) throw IOException("Media removed")
                    cache.publishMedia(tmp,file)
                    if (ref != null) {
                        val objectId = ref.variant(resolution)
                        cache.media(kind,id,"parts_$name").listFiles()?.filter {
                            it.name.startsWith("$objectId.") && it.name.endsWith(".part")
                        }?.forEach { it.delete() }
                    }
                }
                file
            } finally {
                if (!resumeLegacy || !stillVisible(cache,kind,id,name)) {
                    tmp.delete()
                    if (resumeLegacy) File(tmp.path+".etag").delete()
                }
            }
        }
    }

    suspend fun downloadWidgetPhoto() = downloadMissingMedia(desktopOnly = true)

    private suspend fun downloadMissingMedia(desktopOnly: Boolean = false) {
        val snapshot = state.value
        val session = snapshot.session ?: return
        val cache = local ?: return
        val today = LocalDate.now()
        val days = snapshot.widgetDays(today)
        val events = DateWidgets.ids(context, WidgetKind.COUNTDOWN).asList().mapNotNull { id ->
            val key = DateWidgets.choice(context, session.id, WidgetKind.COUNTDOWN, id)
            widgetDayChoice(days, false, key, today)?.key
        }.distinct()
        val desktop = (listOfNotNull(DesktopPhotos.latest(context, snapshot)) + events.mapNotNull { key ->
            DesktopPhotos.latest(context, snapshot) { it.optBoolean("desktopPhoto") && it.optString("desktopTarget") == key }
        }).filter { it.optBoolean("desktopPhoto") }.distinctBy { it.id }
        for ((kind, field) in mediaFields) {
            if (desktopOnly && kind != "messages") continue
            val records = if (kind == "messages") desktop else snapshot.items(kind)
            if (kind != "messages" && !prefetchMedia(kind,field)) continue
            for (record in records) {
                if (record.filenames(field).isEmpty() || mediaFile(kind, record,field) != null) continue
                try {
                    loadMedia(kind, record,field,0)
                    if (local === cache) mutable.update { it.copy(mediaVersion = it.mediaVersion + 1) }
                } catch (_: IOException) { /* Retry on the next sync. */ }
            }
        }
    }

    // Copy only the still preview. A journal has its own attachment lifetime and cloud reference.
    suspend fun journalPhotoCopy(row: JSONObject): Attachment = withContext(Dispatchers.IO) {
        val cache = checkNotNull(local)
        val preview = albumImage(row, AlbumSize.PREVIEW)
        val bitmap = android.graphics.BitmapFactory.decodeFile(preview.path) ?: throw IOException()
        val file = cache.journalImageFile()
        try {
            file.outputStream().use {
                if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 94, it)) throw IOException()
            }
            if (local !== cache || file.length() > MAX_RECORD_PHOTO_BYTES) throw IOException()
            Attachment(file.name, "image/jpeg", file)
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally { bitmap.recycle() }
    }

    suspend fun stageRecordPhoto(uri: Uri) = withContext(Dispatchers.IO) { checkNotNull(local).stageImage(uri, MAX_RECORD_PHOTO_BYTES) }

    suspend fun stage(uri: Uri) = withContext(Dispatchers.IO) { checkNotNull(local).stageImage(uri) }
    fun voiceFile() = checkNotNull(local).voiceFile()
    fun albumVideoFile() = checkNotNull(local).albumVideoFile()
    suspend fun stageVideo(uri: Uri) = withContext(Dispatchers.IO) { checkNotNull(local).stageVideo(uri) }

    fun albumDraft(): Pair<String, Attachment>? {
        val value = local?.get("albumDraft")?.takeIf(String::isNotBlank)?.let(::JSONObject) ?: return null
        val file = File(value.getString("path")).takeIf(File::isFile) ?: return null
        return value.getString("id") to Attachment(value.getString("name"), value.getString("mime"), file)
    }

    fun albumDraftPoint(id: String): GeoPoint? = local?.get("albumDraft")?.takeIf(String::isNotBlank)
        ?.let(::JSONObject)?.takeIf { it.optString("id") == id }?.optJSONObject("photoPoint").mapPoint()

    fun rememberAlbumDraft(id: String, media: Attachment, point: GeoPoint?) {
        checkNotNull(local).set("albumDraft", json("id" to id, "name" to media.name, "mime" to media.mime,
            "path" to media.file.path, "photoPoint" to point?.jsonPoint()).toString())
    }

    fun clearAlbumDraft() {
        val cache = local ?: return
        albumDraft()?.let { (id, media) -> cache.transfer("album/$id", media.file).deleteRecursively() }
        cache.set("albumDraft", "")
    }

    suspend fun setting(key: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        gate.withLock {
            checkNotNull(local).enabled(key, enabled)
            mutable.update { data -> when (key) {
                "chat" -> data.copy(chatNotifications = enabled)
                "dates" -> data.copy(dateNotifications = enabled)
                else -> data.copy(glass = enabled)
            } }
            if (key == "dates") scheduleReminderUpdates()
            if (key == "chat" && !enabled) Notices.clearChat(context)
        }
    }

    private fun scheduleReminderUpdates() {
        val data = state.value
        Reminders.replace(context, if (data.dateNotifications) data.items("dates") else emptyList())
    }

    suspend fun prepareExport(): File = withContext(Dispatchers.IO) {
        val session = checkNotNull(state.value.session)
        check(session.readyForSpace)
        val file = File.createTempFile("couple-", ".zip", context.cacheDir)
        try {
            val space = api.record(session, "spaces", session.space)
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                fun entry(path: String, data: ByteArray) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(data)
                    zip.closeEntry()
                }
                val questions = api.questions(session, "/export", "GET", null).getJSONArray("items")
                entry("questions.json", questions.toString(2).encodeToByteArray())
                var token = ""
                suspend fun copyMedia(kind: String, source: JSONObject, name: String, output: java.io.OutputStream) {
                    val record = source.id
                    val ref = source.cloudRef(name)
                    if (ref != null) {
                        val tmp = File.createTempFile("export-cloud-", ".partial",context.cacheDir)
                        try {
                            val cache = local ?: throw IOException()
                            cloud.Reader(session,cache,ref.id,"$kind/$record",cache.media(kind,record,"parts_$name")) {
                                local === cache
                            }.write(tmp)
                            tmp.inputStream().use { it.copyTo(output) }
                        } finally { tmp.delete() }
                        return
                    }
                    if (token.isEmpty()) token = api.fileToken(session)
                    try { api.copyMedia(token, kind, record, name, output) } catch (error: ServerError) {
                        if (error.status != 404) throw error
                        token = api.fileToken(session)
                        api.copyMedia(token, kind, record, name, output)
                    }
                }
                space.filenames("cover").firstOrNull()?.let { name ->
                    val path = "media/spaces/${space.id}/$name"
                    zip.putNextEntry(ZipEntry(path))
                    copyMedia("spaces", space, name, zip)
                    zip.closeEntry()
                    space.put("coverPath", path)
                }
                entry("space.json", space.toString(2).encodeToByteArray())
                val excludedMessages = HashSet<String>()
                for (kind in exportCollections) {
                    val records = try { api.list(session, kind) } catch (e: ServerError) {
                        if (kind == "photo_books" && e.status == 404) continue else throw e
                    }
                    val rows = when (kind) {
                        "messages" -> {
                            records.filter { it.optString("kind") == "period" }.mapTo(excludedMessages) { it.id }
                            records.filterNot { it.id in excludedMessages }.onEach {
                                if (it.optString("reply") in excludedMessages) it.put("reply", "")
                            }
                        }
                        "receipts" -> records.filterNot { it.optString("message") in excludedMessages }
                        else -> records
                    }
                    for (row in rows) {
                        val field = mediaFields[kind] ?: continue
                        val names = row.filenames(field)
                        if (kind == "album") row.put("mediaType", if (row.motionVideo != null) "motion" else if (names.any(::isAlbumVideo)) "video" else "photo")
                        val paths = names.map { name -> "media/$kind/${row.id}/$name" }
                        for ((index, name) in names.withIndex()) {
                            zip.putNextEntry(ZipEntry(paths[index]))
                            val extension = name.substringAfterLast('.', "").lowercase()
                            val point = row.optJSONObject("confirmedPoint")
                            if (kind == "album" && row.motionVideo == null && row.optString("gpsSource") == "absent" && point != null &&
                                extension in setOf("jpg", "jpeg", "png", "webp")) {
                                val copy = File.createTempFile("export-photo-", ".$extension", context.cacheDir)
                                try {
                                    copy.outputStream().use { copyMedia(kind, row, name, it) }
                                    writeConfirmedPhotoGps(copy, point)
                                    copy.inputStream().use { it.copyTo(zip) }
                                } finally {
                                    copy.delete()
                                }
                            } else copyMedia(kind, row, name, zip)
                            zip.closeEntry()
                        }
                        row.put("mediaPaths", JSONArray(paths))
                        if (kind == "album" && row.motionVideo != null) {
                            val video = motionFile(row)
                            val path = "media/album/${row.id}/${video.name}"
                            zip.putNextEntry(ZipEntry(path))
                            video.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                            row.put("motionPath",path)
                            entry("media/album/${row.id}/metadata.json", row.toString(2).encodeToByteArray())
                        }
                    }
                    entry("$kind.json", JSONArray(rows).toString(2).encodeToByteArray())
                    if (kind == "album") {
                        val footprints = albumCities(rows).map { city ->
                            json("city" to city.name, "center" to city.center.jsonPoint(),
                                "media" to JSONArray(city.media.map { it.id }))
                        }
                        entry("footprints.json", JSONArray(footprints).toString(2).encodeToByteArray())
                    }
                }
            }
            file
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    suspend fun saveExport(file: File, uri: Uri) = withContext(Dispatchers.IO) {
        try {
            file.inputStream().use { input ->
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
            }
        } finally {
            file.delete()
        }
    }
}
