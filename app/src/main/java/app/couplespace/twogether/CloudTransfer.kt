package app.couplespace.twogether

import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal val cloudKinds = setOf("album", "messages", "journals", "checklist", "spaces")
internal fun JSONObject.refs() = optJSONArray("cloudMedia")?.objects().orEmpty()
internal val JSONObject.cloudName get() = "cloud_${id}.${getString("ext")}"
internal fun JSONObject.cloudRef(name: String) = refs().firstOrNull { it.cloudName == name }
internal fun JSONObject.variant(size: AlbumSize) = when (size) {
    AlbumSize.ORIGINAL -> id
    AlbumSize.TILE -> optString("tile")
    AlbumSize.PREVIEW -> optString("preview").ifEmpty { optString("tile") }
}
private fun AtomicFile.save(value: JSONObject) {
    val stream = startWrite()
    try {
        stream.write(value.toString().encodeToByteArray())
        finishWrite(stream)
    } catch (e: IOException) {
        failWrite(stream)
        throw e
    }
}

private fun AtomicFile.load(): JSONObject? {
    if (!baseFile.exists() && !File(baseFile.path + ".bak").exists()) return null
    return try { JSONObject(readFully().decodeToString()) } catch (e: JSONException) { throw IOException("Invalid checkpoint", e) }
}

// No business credentials, cookies or implicit redirects on the provider connection.
internal class CloudTransfer(private val api: PocketBase) {
    private val direct = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).callTimeout(3, TimeUnit.MINUTES).build()
    private val uploadGates = Array(32) { Mutex() }
    private val memory = Semaphore(1)
    private val partLocks = Array(32) { Mutex() }

    private suspend fun <T> direct(request: Request, block: (Response) -> T): T = coroutineScope {
        val call = direct.newCall(request)
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) throw CloudStatus(res.code)
                block(res)
            }
        } finally { guard.cancel() }
    }

    private class CloudStatus(val code: Int) : IOException("Cloud transfer HTTP $code")

    private suspend fun <T> retry(block: suspend () -> T): T {
        for (attempt in 0..2) {
            try { return block() } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (attempt == 2 || (e is ServerError && e.status < 500 && e.status != 429) ||
                    (e is CloudStatus && e.code !in listOf(401,403,408,429) && e.code < 500)) throw e
                delay(400L shl attempt)
            }
        }
        throw IOException()
    }

    // Checkpoint data is scoped to a member and a record. No key or signed URL is saved.
    suspend fun upload(session: Session, cache: LocalData, binding: String, source: Attachment,
                       progress: (Long, Long) -> Unit): JSONObject = withContext(Dispatchers.IO) {
        uploadGates[(binding.hashCode() and Int.MAX_VALUE) % uploadGates.size].withLock {
            val dir = cache.transfer(binding, source.file)
            val input = source.file
            val stamp = "${input.length()}-${input.lastModified()}"
            expectMedia(input.isFile && input.length() in 1..(if (binding.startsWith("album/")) MAX_MOTION_BYTES else MAX_RECORD_PHOTO_BYTES))
            if (File(dir, "source").takeIf { it.exists() }?.readText() != stamp) {
                dir.deleteRecursively()
                expectMedia(dir.mkdirs())
                File(dir,"source").writeText(stamp)
            }
            val media = json("ext" to input.extension.lowercase())
            try {
                if (!source.mime.startsWith("audio/")) {
                    val tile = File(dir,"tile.jpg")
                    val preview = File(dir,"preview.jpg")
                    if (!tile.isFile || (!source.mime.startsWith("video/") && !preview.isFile))
                        makeMediaPreviews(source, tile, preview, binding.startsWith("album/"))
                    media.put("tile", send(session, cache, binding, dir, "tile", tile, "image/jpeg") { _, _ -> })
                    if (preview.isFile) media.put("preview",
                        send(session, cache, binding, dir, "preview", preview, "image/jpeg") { _, _ -> })
                }
                media.put("id", send(session, cache, binding, dir, "original", input, source.mime, progress))
                media
            } catch (e: JSONException) { throw IOException("Invalid upload grant", e) }
        }
    }

    suspend fun uploadMotion(session: Session, cache: LocalData, binding: String, video: File): String {
        expectMedia(binding.startsWith("album/") && video.length() in 1..MAX_MOTION_BYTES)
        val dir = cache.transfer(binding, video)
        dir.mkdirs()
        return send(session, cache, binding, dir, "motion", video,
            if (video.extension == "mov") "video/quicktime" else "video/mp4") { _, _ -> }
    }

    private suspend fun prepare(session: Session, cache: LocalData, binding: String, file: File,
                                mime: String, encrypted: File): JSONObject {
        val key = MediaCipher.key()
        val md5 = MessageDigest.getInstance("MD5")
        val sha = MessageDigest.getInstance("SHA-256")
        val parts = JSONArray()
        try {
            RandomAccessFile(file, "r").use { input ->
                encrypted.outputStream().use { output ->
                    while (input.filePointer < input.length()) {
                        currentCoroutineContext().ensureActive()
                        cache.checkOpen()
                        val bytes = memory.withPermit {
                            val plain = ByteArray(minOf(input.length() - input.filePointer, CLOUD_PLAIN.toLong()).toInt())
                            input.readFully(plain)
                            MediaCipher.encrypt(plain, key)
                        }
                        md5.update(bytes)
                        sha.update(bytes)
                        parts.put(bytes.digest("MD5"))
                        output.write(bytes)
                    }
                    output.fd.sync()
                }
            }
            val size = encrypted.length()
            val manifest = json("mediaType" to mime, "bytes" to size, "partMD5" to parts, "shared" to true,
                "binding" to binding, "md5" to md5.digest().hex(), "sha256" to sha.digest().hex(),
                "key" to Base64.encodeToString(key, Base64.NO_WRAP))
            val created = api.storage(session, "", manifest)
            expectMedia(cloudId.matches(created.id) && created.getInt("partSize") == CLOUD_BLOCK)
            return json("id" to created.id, "bytes" to size, "parts" to parts, "next" to 0)
        } finally { key.fill(0) }
    }

    private suspend fun send(session: Session, cache: LocalData, binding: String, dir: File, part: String,
                             input: File, mime: String, progress: (Long, Long) -> Unit): String {
        val state = AtomicFile(File(dir, "$part.json"))
        val body = File(dir, "$part.cipher")
        for (cycle in 0..1) {
            cache.checkOpen()
            val saved = state.load() ?: prepare(session, cache, binding, input, mime, body).also {
                cache.checkOpen()
                state.save(it)
            }
            val id = saved.id
            val size = saved.getLong("bytes")
            val layout = CloudLayout(size)
            val hashes = saved.getJSONArray("parts")
            expectMedia(cloudId.matches(id) && hashes.length() == layout.count)
            if (saved.optBoolean("done")) {
                if (System.currentTimeMillis() - state.baseFile.lastModified() < 86400000L) return id
                try {
                    if (api.storage(session, "/$id", null).optString("state") == "ready") return id
                } catch (e: ServerError) { if (e.status !in setOf(404,410)) throw e }
                state.delete()
                continue
            }
            try {
                val start = saved.getInt("next")
                progress(minOf(start.toLong() * CLOUD_BLOCK, size), size)
                if (start < layout.count && body.length() != size) {
                    state.delete()
                    body.delete()
                    if (cycle == 0) continue
                    throw IOException("Checkpoint incomplete")
                }
                if (start < layout.count) RandomAccessFile(body, "r").use { file ->
                    for (i in start until layout.count) {
                        cache.checkOpen()
                        val range = layout.range(i)
                        val expected = hashes.getString(i)
                        memory.withPermit {
                            file.seek(range.first)
                            val bytes = ByteArray((range.last + 1 - range.first).toInt())
                            file.readFully(bytes)
                            if (!bytes.digest("MD5").equals(expected, true)) {
                                state.delete()
                                body.delete()
                                throw IOException("Invalid upload checkpoint")
                            }
                            retry {
                                val grant = api.storage(session, "/$id/parts/${i + 1}", json())
                                val headers = grant.getJSONObject("headers")
                                val request = Request.Builder().url(cloudEndpoint(grant.getString("url"))).put(bytes.toRequestBody())
                                for (name in headers.keys()) {
                                    expectMedia(name.lowercase() in setOf("authorization", "content-md5", "content-type",
                                        "date", "x-amz-limit", "x-amz-date"))
                                    request.header(name, headers.getString(name))
                                }
                                direct(request.build()) {
                                    expectMedia(it.header("ETag")?.trim('"').equals(expected, true))
                                }
                            }
                        }
                        cache.checkOpen()
                        state.save(saved.put("next", i + 1))
                        progress(range.last + 1, size)
                    }
                }
                val result = retry { api.storage(session, "/$id/complete", json()) }
                expectMedia(result.id == id && result.getString("state") == "ready")
                cache.checkOpen()
                state.save(saved.put("done", true))
                body.delete()
                return id
            } catch (e: ServerError) {
                if (cycle != 0 || e.status !in setOf(404,410)) throw e
                state.delete()
                body.delete()
            }
        }
        throw IOException()
    }

    internal inner class Reader(private val session: Session, private val cache: LocalData, private val id: String,
                                private val binding: String, private val folder: File, private val visible: () -> Boolean) {
        private var grant: JSONObject? = null
        fun validateAccess() {
            cache.checkOpen()
            if (!visible()) throw IOException("Media removed")
        }
        private suspend fun authorization(): JSONObject {
            validateAccess()
            expectMedia(cloudId.matches(id))
            return grant ?: api.storage(session, "/$id/download", json()).also {
                expectMedia(it.getInt("partSize") == CLOUD_BLOCK && it.getJSONObject("manifest").getString("binding") == binding)
                grant = it
            }
        }

        suspend fun layout(): CloudLayout = try {
            CloudLayout(authorization().getJSONObject("manifest").getLong("bytes"))
        } catch (e: JSONException) { throw IOException("Invalid manifest", e) }

        suspend fun chunk(index: Int, hash: MessageDigest? = null): ByteArray = try {
            val layout = layout()
            val range = layout.range(index)
            val tmp = File(folder, "$id.$index.part")
            val expected = authorization().getJSONObject("manifest").getJSONArray("partMD5").getString(index)
            partLocks[(tmp.hashCode() and Int.MAX_VALUE) % partLocks.size].withLock {
                memory.withPermit {
                    retry {
                        val auth = authorization()
                        if (tmp.isFile && tmp.length() != range.last - range.first + 1) tmp.delete()
                        val data = if (tmp.isFile) tmp.readBytes() else {
                            val request = Request.Builder().url(cloudEndpoint(auth.getString("url")))
                                .header("Accept-Encoding","identity").header("Range","bytes=${range.first}-${range.last}").build()
                            try {
                                direct(request) { res ->
                                    val body = res.body ?: throw IOException()
                                    expectMedia(layout.validResponse(index, res.code, body.contentLength(), res.header("Content-Range")))
                                    body.bytes()
                                }
                            } catch (e: IOException) { grant = null; throw e }
                        }
                        if (!data.digest("MD5").equals(expected,true)) {
                            tmp.delete()
                            grant = null
                            throw IOException("Corrupt media block")
                        }
                        val key = Base64.decode(auth.getString("key"), Base64.NO_WRAP)
                        val plain = try { MediaCipher.decrypt(data, key) } catch (e: IOException) {
                            tmp.delete()
                            grant = null
                            throw e
                        } finally { key.fill(0) }
                        cache.checkOpen()
                        if (!visible()) throw IOException("Media removed")
                        if (!tmp.exists()) cache.publishBlock(tmp, data) else tmp.setLastModified(System.currentTimeMillis())
                        hash?.update(data)
                        plain
                    }
                }
            }
        } catch (e: JSONException) { throw IOException("Invalid download grant",e) }
          catch (e: IllegalArgumentException) { throw IOException("Invalid media key",e) }

        suspend fun write(file: File) {
            val layout = layout()
            val hash = MessageDigest.getInstance("SHA-256")
            file.outputStream().use { out ->
                for (index in 0 until layout.count) out.write(chunk(index,hash))
            }
            expectMedia(hash.digest().hex() == authorization().optJSONObject("manifest")?.optString("sha256"))
        }
    }
}
