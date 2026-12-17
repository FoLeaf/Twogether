package app.couplespace.twogether

import android.content.Context
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

internal val exportCollections = listOf("messages", "receipts", "journals", "album", "photo_books", "dates", "checklist", "shared_events", "map_pins")
internal val collections = listOf("spaces", "portraits") + exportCollections + listOf("moods")
internal val mediaFields = mapOf("portraits" to "avatar", "spaces" to "cover", "messages" to "media", "journals" to "photos", "album" to "photo", "checklist" to "completionMedia")
internal fun json(vararg values: Pair<String, Any?>) = JSONObject(mapOf(*values))
internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }
internal val JSONObject.id get() = getString("id")
internal val JSONObject.cursor get() = "${optString("created")} $id"
internal val JSONObject.isShare get() = optString("kind") == "share"
internal fun JSONObject.legacyNames(field: String): List<String> = optJSONArray(field)?.let { array ->
    List(array.length()) { array.getString(it) }
} ?: listOfNotNull(optString(field).takeIf { it.isNotEmpty() })

internal fun JSONObject.filenames(field: String): List<String> = legacyNames(field) +
    if (field in setOf("media","photo","photos","completionMedia","cover")) refs().map { it.cloudName } else emptyList()

internal data class Session(val token: String, val member: JSONObject) {
    val id get() = member.id
    val space get() = member.optString("space")
    val mustChange get() = member.optBoolean("mustChange")
    val gender get() = Gender.entries.firstOrNull { it.value == member.optString("gender") }
    val periodMode get() = if (gender == Gender.FEMALE) PeriodMode.COMPLETE else PeriodMode.CARE
    val pairingStage get() = member.optString("pairingStage")
    val eligible get() = space.isNotBlank() || pairingStage in setOf("start", "skipped")
    val readyForSpace get() = !mustChange && gender != null && space.isNotBlank()
}

internal data class Attachment(val name: String, val mime: String, val file: File)
internal class ServerError(val status: Int, val detail: String) : IOException("HTTP $status")

internal class PocketBase(context: Context) {
    private val endpoint = BuildConfig.SERVER_URL.toHttpUrl()
    private val network = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .apply { if (endpoint.isHttps && BuildConfig.ENABLE_DNS_FALLBACK) dns(AlphaDns(context, endpoint.host)) }
        .callTimeout(90, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val uploads = network.newBuilder().callTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(60, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val realtime = network.newBuilder().callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.MINUTES).build()
    private val synchronization = network.newBuilder().connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS).build()
    private val updates = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .readTimeout(40, TimeUnit.SECONDS).build()
    private val live = network.newBuilder().callTimeout(5, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun login(identity: String, password: String): Session {
        val value = request("collections/members/auth-with-password", "POST",
            body = json("identity" to identity.trim().lowercase(), "password" to password))
        return Session(value.getString("token"), value.getJSONObject("record"))
    }

    suspend fun register(username: String, password: String, confirmation: String, invite: String, gender: Gender): Session {
        val response = request("couple/register", "POST", body = json(
            "username" to username.trim().lowercase(), "password" to password,
            "passwordConfirm" to confirmation, "inviteCode" to invite.trim(), "gender" to gender.value,
        ))
        return Session(response.getString("token"), response.getJSONObject("record"))
    }

    suspend fun updateProfile(session: Session, name: String, photo: ByteArray?): JSONObject {
        val fields = json("username" to name)
        val entity = photo?.let {
            MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("username", name)
                .addFormDataPart("avatar", "avatar.jpg", it.toRequestBody("image/jpeg".toMediaType())).build()
        }
        return request("couple/profile", "PUT", session, fields, entity)
    }

    suspend fun pairing(session: Session, action: String, value: String): JSONObject {
        val fields = when (action) {
            "" -> null
            "invite" -> json("action" to action, "uid" to value)
            else -> json("action" to action, "requestId" to value)
        }
        return request("couple/pairing", if (fields == null) "GET" else "POST", session, fields, client = synchronization)
    }

    suspend fun refresh(session: Session): Session {
        val value = request("collections/members/auth-refresh", "POST", session, json(), client = synchronization)
        return Session(value.getString("token"), value.getJSONObject("record"))
    }

    suspend fun password(session: Session, old: String, new: String): Session {
        return try {
            val result = request("couple/password", "POST", session, json("oldPassword" to old, "password" to new))
            Session(result.getString("token"), JSONObject(session.member.toString()).put("mustChange", false))
        } catch (error: ServerError) {
            if (error.status != 400 && error.status != 401) throw error
            try { login(session.member.optString("username").ifBlank { session.member.optString("email") }, new) } catch (_: ServerError) { throw error }
        }
    }

    suspend fun list(session: Session, collection: String, updated: String? = null): List<JSONObject> {
        val rows = LinkedHashMap<String, JSONObject>()
        val timeField = if (updated == null) "created" else "updated"
        var after: JSONObject? = null
        do {
            val target = url("collections/$collection/records").newBuilder().addQueryParameter("perPage", "200")
                .addQueryParameter("sort", "$timeField,id").addQueryParameter("skipTotal", "true")
            val cursorFilter = after?.let {
                val time = it.getString(timeField)
                "$timeField > '$time' || ($timeField = '$time' && id > '${it.id}')"
            } ?: updated?.takeIf(String::isNotBlank)?.let { "updated >= '$it'" }
            val filter = if (collection == "shared_events")
                listOfNotNull("deleted = false", cursorFilter?.let { "($it)" }).joinToString(" && ")
            else cursorFilter
            if (filter != null) target.addQueryParameter("filter", filter)
            val client = if (collection == "messages" || collection == "receipts") synchronization else network
            val result = request("collections/$collection/records", session = session, target = target.build(), client = client)
            val page = result.getJSONArray("items").objects()
            page.forEach { rows[it.id] = it }
            after = page.lastOrNull()
        } while (page.size == 200)
        return rows.values.toList()
    }

    suspend fun write(session: Session, collection: String, id: String?, fields: JSONObject,
                      fileField: String? = null, files: List<Attachment> = emptyList()): JSONObject {
        val entity = if (files.isEmpty() || fileField == null) null else MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("@jsonPayload", fields.toString()).apply {
                files.forEach { addFormDataPart(fileField, it.name, it.file.asRequestBody(it.mime.toMediaType())) }
            }.build()
        val path = "collections/$collection/records" + (id?.let { "/$it" } ?: "")
        return request(path, if (id == null) "POST" else "PATCH", session, fields, entity, client = if (entity == null) network else uploads)
    }

    suspend fun record(session: Session, collection: String, id: String) =
        request("collections/$collection/records/$id", session = session)

    suspend fun delete(session: Session, collection: String, id: String) {
        request("collections/$collection/records/$id", "DELETE", session)
    }

    suspend fun claimLegacy(session: Session, id: String, done: Boolean) =
        request("couple/album-motion/$id/scan", "POST", session, json("done" to done)).getString("state")

    suspend fun checkMotion(session: Session) {
        expectMedia(request("couple/album-motion", session = session).optInt("version") == 1)
    }

    suspend fun replaceAlbumMedia(session: Session, id: String, fields: JSONObject) =
        request("couple/album-motion/$id", "PUT", session, fields)

    suspend fun action(session: Session, action: String, id: String) {
        request("couple/$action/$id", "POST", session, json())
    }

    suspend fun read(session: Session, ids: List<String>) {
        request("couple/read", "POST", session, json("ids" to JSONArray(ids)), client = synchronization)
    }

    suspend fun keepShare(session: Session, id: String, keep: Boolean) =
        request("couple/share/$id/keep", if (keep) "PUT" else "DELETE", session, if (keep) json() else null)

    suspend fun react(session: Session, id: String, emoji: String) =
        request("couple/reaction/$id", "PUT", session, json("emoji" to emoji))

    suspend fun publishMood(session: Session, day: String, mood: String, status: String) =
        request("couple/mood", "PUT", session, json("day" to day, "mood" to mood, "status" to status))

    suspend fun clearMood(session: Session, day: String) {
        request("couple/mood/$day", "DELETE", session)
    }

    suspend fun partnerLocation(session: Session) = liveRequest(session, "GET")
    suspend fun startLocation(session: Session, id: String) = liveRequest(session, "POST", id, json("continuous" to true))
    suspend fun updateLocation(session: Session, id: String, point: JSONObject) = liveRequest(session, "PUT", id, point)
    suspend fun stopLocation(session: Session, id: String) = liveRequest(session, "DELETE", id)

    suspend fun exchangeLocation(session: Session, id: String, method: String, point: JSONObject? = null) =
        request("couple/location-exchange/$id", method, session, point)

    suspend fun calendar(session: Session, method: String, path: String, body: JSONObject?) =
        request("couple/period$path", method, session, body)

    suspend fun calendarDates(session: Session, sharing: Boolean? = null) =
        request("couple/period/calendar", if (sharing == null) "GET" else "PUT", session,
            sharing?.let { json("sharing" to it) }, client = live)

    suspend fun letters(session: Session, method: String, id: String, fields: JSONObject?) =
        request(if (id.isBlank()) "couple/letters" else "couple/letters/$id", method, session, fields)

    suspend fun sharedEvent(session: Session, id: String, fields: JSONObject, delete: Boolean = false) =
        request("couple/shared-events/$id", if (delete) "DELETE" else "PUT", session, fields)

    suspend fun periodPreferences(session: Session, fields: JSONObject): Session {
        val updated = request("couple/period-preferences", "PUT", session, fields)
        val member = JSONObject(session.member.toString())
            .put("gender", updated.getString("gender"))
            .put("periodMode", updated.getString("periodMode"))
        return session.copy(member = member)
    }

    suspend fun usage(session: Session, method: String, path: String = "", body: JSONObject? = null) =
        withContext(Dispatchers.IO) {
            execute(url("couple/usage$path"), method, session, body?.toString()?.toRequestBody(jsonType), live)
        }

    suspend fun revokeUsage(key: String) = withContext(Dispatchers.IO) {
        execute(url("couple/usage/revoke"), "POST", null, json("key" to key).toString().toRequestBody(jsonType), live)
    }

    suspend fun questions(session: Session, path: String, method: String, body: JSONObject?) =
        request("couple/questions$path", method, session, body)

    suspend fun albumLocation(session: Session, id: String, details: JSONObject?) =
        request("couple/album-location/$id", if (details == null) "DELETE" else "PUT", session, details)

    suspend fun revokeSteps(key: String) = withContext(Dispatchers.IO) {
        execute(url("couple/steps/revoke"), "POST", null, json("key" to key).toString().toRequestBody(jsonType), live)
    }

    private suspend fun liveRequest(session: Session, method: String, id: String? = null, body: JSONObject? = null) =
        withContext(Dispatchers.IO) {
            val target = if (id == null) "couple/location" else "couple/location/$id"
            execute(url(target), method, session, body?.toString()?.toRequestBody(jsonType), live)
        }

    suspend fun storage(session: Session, path: String, body: JSONObject?): JSONObject =
        request("storage/v1/objects$path", if (body == null) "GET" else "POST", session, body)

    suspend fun fileToken(session: Session) = request("files/token", "POST", session, json()).getString("token")

    // Read only the original file's headers. Never fetch the body to populate the button.
    suspend fun legacyAlbumBytes(token: String, id: String, name: String): Long? {
        val target = url("files/album/$id").newBuilder().addPathSegment(name)
            .addQueryParameter("token", token).build()
        val request = Request.Builder().url(target).header("Accept-Encoding", "identity").head().build()
        return mediaRequest(synchronization, request) { response ->
            if (!response.isSuccessful) throw ServerError(response.code, "")
            response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
        }
    }

    suspend fun copyMedia(token: String, collection: String, id: String, name: String, output: OutputStream,
                          thumb: String? = null) = withContext(Dispatchers.IO) {
        val target = url("files/$collection/$id").newBuilder().addPathSegment(name).addQueryParameter("token", token)
            .apply { if (thumb != null) addQueryParameter("thumb", thumb) }.build()
        network.newCall(Request.Builder().url(target).build()).execute().use { response ->
            if (!response.isSuccessful) throw ServerError(response.code, "")
            if (thumb != null && response.header("Content-Disposition")?.contains("${thumb}_$name") != true) throw IOException("Missing thumbnail")
            response.body!!.byteStream().copyTo(output)
        }
    }

    // Some PocketBase installations omit ETag. For immutable legacy file names,
    // compare an overlapping tail before appending a range without a strong validator.
    suspend fun legacyMedia(token: String, collection: String, id: String, name: String, partial: File) {
        val target = url("files/$collection/$id").newBuilder().addPathSegment(name)
            .addQueryParameter("token", token).build()
        partial.parentFile?.mkdirs()
        val validator = File(partial.path + ".etag")
        for (attempt in 0..1) {
            val tag = validator.takeIf { it.isFile }?.readText()?.takeIf { it.matches(Regex("\"[!#-~]+\"")) }
            val saved = partial.length()
            val offset = if (tag == null) (saved - 4096).coerceAtLeast(0) else saved
            val request = Request.Builder().url(target).header("Accept-Encoding", "identity")
                .apply {
                    if (offset > 0) {
                        header("Range", "bytes=$offset-")
                        if (tag != null) header("If-Range", tag)
                    }
                }.build()
            val completed = mediaRequest(network, request) { res ->
                if (res.code == 416 && offset > 0) return@mediaRequest false
                if (res.code != 200 && res.code != 206) throw ServerError(res.code, "")
                val body = res.body ?: throw IOException()
                val count = body.contentLength()
                val append = res.code == 206
                val start = if (append) offset else 0L
                val received = res.header("ETag")
                if (append && (offset == 0L || (tag != null && tag != received) || count <= 0 ||
                    res.header("Content-Range") != "bytes $offset-${offset+count-1}/${offset+count}")) return@mediaRequest false
                expectMedia(res.header("Content-Encoding").let { it == null || it == "identity" })
                if (!append) {
                    partial.delete()
                    validator.delete()
                    if (received != null) validator.writeText(received)
                }
                val input = body.byteStream()
                if (append && saved > offset) {
                    val tail = ByteArray((saved - offset).toInt())
                    java.io.RandomAccessFile(partial,"r").use { it.seek(offset); it.readFully(tail) }
                    val overlap = ByteArray(tail.size)
                    if (count < tail.size) return@mediaRequest false
                    java.io.DataInputStream(input).readFully(overlap)
                    if (!tail.contentEquals(overlap)) return@mediaRequest false
                }
                val written = java.io.FileOutputStream(partial,append).use { out -> input.copyTo(out) }
                expectMedia((if (append) saved else 0L) + written == partial.length() && partial.length() > 0 &&
                    (count < 0 || partial.length() == start + count))
                validator.delete()
                true
            }
            if (completed) return
            validator.delete()
            partial.delete()
        }
        throw IOException("Unexpected media range")
    }

    fun events(session: Session) = callbackFlow {
        val subscribed = CompletableDeferred<Unit>()
        val handshake = launch {
            if (withTimeoutOrNull(8_000) { subscribed.await() } == null) {
                close(IOException("Realtime subscription timed out."))
            }
        }
        val stream = EventSources.createFactory(realtime).newEventSource(Request.Builder().url(url("realtime")).build(),
            object : EventSourceListener() {
                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    if (type != "PB_CONNECT") {
                        trySend(type.orEmpty().substringBefore('/'))
                        return
                    }
                    try {
                        val payload = json("clientId" to JSONObject(data).getString("clientId"),
                            "subscriptions" to JSONArray(collections.map { "$it/*" }))
                        execute(url("realtime"), "POST", session, payload.toString().toRequestBody(jsonType), synchronization)
                        subscribed.complete(Unit)
                        trySend("")
                    } catch (error: Exception) {
                        close(if (error is IOException) error else IOException("Realtime subscription failed.", error))
                    }
                }

                override fun onClosed(eventSource: EventSource) { close() }
                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    close(t as? IOException ?: response?.let { ServerError(it.code, "") }
                        ?: IOException("Realtime connection failed.", t))
                }
            })
        awaitClose {
            handshake.cancel()
            stream.cancel()
        }
    }

    private fun url(path: String) = endpoint.newBuilder().addPathSegment("api").addPathSegments(path).build()

    suspend fun latestUpdate(session: Session): OtaRelease? = mediaRequest(synchronization,
        updateMetadata(session, "couple/updates/latest")) { response ->
        when (response.code) {
            204 -> null
            200 -> OtaRelease.parse(response.body?.string().orEmpty())
            else -> throw ServerError(response.code, "")
        }
    }

    private fun updateMetadata(session: Session, path: String) = Request.Builder().url(url(path))
        .header("Authorization", session.token).header("Accept-Encoding", "identity")
        .header("Cache-Control", "no-cache").build()

    suspend fun <T> downloadUpdate(session: Session, release: OtaRelease, offset: Long, etag: String?,
                                   consume: (Response) -> T): T {
        // Acquire a fresh grant on resume. Never forward member credentials to the file host.
        for (attempt in 0..1) {
            val request = mediaRequest(network, updateMetadata(session, "storage/v1/ota/${release.versionCode}")) { res ->
                if (res.code != 200) throw ServerError(res.code, "")
                try {
                    val grant = JSONObject(res.body?.string().orEmpty())
                    if (grant.getLong("versionCode") != release.versionCode ||
                        grant.getLong("sizeBytes") != release.sizeBytes ||
                        grant.getString("sha256") != release.sha256) throw ServerError(404, "")
                    otaCloudRequest(grant.getString("url"), offset, etag)
                } catch (error: org.json.JSONException) {
                    throw IOException("Invalid OTA grant")
                }
            }
            try {
                return mediaRequest(updates, request) { res ->
                    if (res.code == 401 || res.code == 403) throw ExpiredGrant()
                    consume(res)
                }
            } catch (error: ExpiredGrant) {
                if (attempt == 1) throw error
            }
        }
        throw ExpiredGrant()
    }

    private class ExpiredGrant : IOException("OTA grant expired")

    private suspend fun <T> mediaRequest(client: OkHttpClient, request: Request, consume: (Response) -> T): T =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val call = client.newCall(request)
                val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                try { call.execute().use(consume) } finally { cancellation.cancel() }
            }
        }

    private suspend fun request(path: String, method: String = "GET", session: Session? = null,
                                body: JSONObject? = null, entity: RequestBody? = null, target: okhttp3.HttpUrl = url(path),
                                client: OkHttpClient = network) =
        withContext(Dispatchers.IO) { execute(target, method, session, entity ?: body?.toString()?.toRequestBody(jsonType), client) }

    private fun execute(target: okhttp3.HttpUrl, method: String, session: Session?, body: RequestBody?,
                        client: OkHttpClient = network): JSONObject {
        val request = Request.Builder().url(target).method(method, body).apply {
            if (session != null) header("Authorization", session.token)
        }.build()
        return client.newCall(request).execute().use { response ->
            val result = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ServerError(response.code, result)
            if (result.isBlank()) JSONObject() else JSONObject(result)
        }
    }
}
