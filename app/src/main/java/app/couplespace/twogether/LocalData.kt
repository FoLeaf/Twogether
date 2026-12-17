package app.couplespace.twogether

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

internal fun newId() = UUID.randomUUID().toString().replace("-", "").take(15)
internal val beijingOffset: ZoneOffset = ZoneOffset.ofHours(8)
internal fun beijingToday() = LocalDate.now(beijingOffset).toString()
internal const val MAX_RECORD_PHOTO_BYTES = 64L * 1024 * 1024
internal class OversizeRecordPhoto : IOException()
internal const val MAX_ATTACHMENT_BYTES = 20L * 1024 * 1024
internal val imageExtensions = mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif",
    "image/heic" to "heic", "image/heif" to "heif", "image/avif" to "avif")
internal val videoExtensions = mapOf("video/mp4" to "mp4", "video/webm" to "webm", "video/quicktime" to "mov", "video/3gpp" to "3gp")
internal fun isAlbumVideo(name: String) = name.substringAfterLast('.', "").lowercase() in videoExtensions.values
internal class OversizeAlbumVideo : IOException("Video exceeds size limit")

internal data class PendingMessage(val id: String, val kind: String, val body: String, val reply: String,
                                   val attachment: Attachment? = null, val failed: Boolean = false, val desktopPhoto: Boolean = false,
                                   val desktopTarget: String = "") {
    fun pack() = json("id" to id, "kind" to kind, "body" to body, "reply" to reply, "failed" to failed,
        "file" to attachment?.file?.path, "name" to attachment?.name, "mime" to attachment?.mime, "desktopPhoto" to desktopPhoto,
        "desktopTarget" to desktopTarget)

    fun display(session: Session) = json("id" to id, "owner" to session.id, "kind" to kind, "body" to body,
        "reply" to reply, "pending" to true, "failed" to failed, "localMedia" to attachment?.file?.path)

    companion object {
        fun unpack(value: JSONObject) = with(value) {
            PendingMessage(id, getString("kind"), getString("body"), optString("reply"),
                if (isNull("file")) null else Attachment(getString("name"), getString("mime"), File(getString("file"))),
                optBoolean("failed"), optBoolean("desktopPhoto"), optString("desktopTarget"))
        }
    }
}

internal class LocalData(private val context: Context, private val id: String) :
    SQLiteOpenHelper(context, "space-$id.db", null, 1) {

    private val folder = File(context.filesDir, "space-$id")
    @Volatile private var invalid = false
    private val cached = File(folder, "media")
    fun checkOpen() { if (invalid) throw IOException("Storage closed") }
    fun pruneTransfers() {
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        File(folder, "transfers").listFiles()?.filter { it.lastModified() in 1 until cutoff }?.forEach { it.deleteRecursively() }
        cached.walkTopDown().filter { it.isFile && it.name.endsWith(".writing") }.forEach { it.delete() }
        trimMediaCache(cached)
    }
    fun transfer(binding: String, file: File): File {
        val identity = (binding + "/" + file.name).encodeToByteArray().digest("SHA-256")
        return File(folder, "transfers/$identity")
    }
    @Synchronized fun publishBlock(file: File, bytes: ByteArray) {
        checkOpen()
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".writing")
        try {
            temporary.writeBytes(bytes)
            expectMedia(temporary.renameTo(file))
            trimMediaCache(cached, file)
        } finally { temporary.delete() }
    }
    @Synchronized fun publishMedia(tmp: File, file: File) {
        checkOpen()
        file.parentFile?.mkdirs()
        expectMedia(tmp.renameTo(file))
        trimMediaCache(cached, file)
    }
    @Synchronized fun closeTransfers() { invalid = true }
    private val prefs = context.getSharedPreferences("space-$id", Context.MODE_PRIVATE)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE records (kind TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY (kind,id))")
        db.execSQL("CREATE TABLE outbox (id TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun records(kind: String): List<JSONObject> = readableDatabase.query("records", arrayOf("payload"), "kind=?", arrayOf(kind), null, null, null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(JSONObject(cursor.getString(0))) }
    }

    fun pending(): List<PendingMessage> = readableDatabase.query("outbox", arrayOf("payload"), null, null, null, null, "rowid").use { cursor ->
        buildList { while (cursor.moveToNext()) add(PendingMessage.unpack(JSONObject(cursor.getString(0)))) }
    }

    fun pending(message: PendingMessage) {
        val values = ContentValues().apply { put("id", message.id); put("payload", message.pack().toString()) }
        val db = writableDatabase
        if (db.update("outbox", values, "id=?", arrayOf(message.id)) == 0) db.insertOrThrow("outbox", null, values)
    }

    fun acknowledge(id: String) { writableDatabase.delete("outbox", "id=?", arrayOf(id)) }

    fun merge(kind: String, records: List<JSONObject>, replace: Boolean = false) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (replace) db.delete("records", "kind=?", arrayOf(kind))
            records.forEach { record ->
                val values = ContentValues().apply { put("kind", kind); put("id", record.id); put("payload", record.toString()) }
                db.insertWithOnConflict("records", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun remove(kind: String, id: String) {
        writableDatabase.delete("records", "kind=? AND id=?", arrayOf(kind, id))
        clearMedia(kind, id)
    }

    fun expireMoods(day: String) {
        records("moods").filter { it.optString("day") != day }.forEach { remove("moods", it.id) }
    }

    fun get(key: String) = prefs.getString(key, "").orEmpty()
    fun set(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    fun enabled(key: String) = prefs.getBoolean(key, true)
    fun enabled(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }

    fun media(kind: String, record: String, filename: String): File {
        require(listOf(kind,record,filename).all { it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it })
        return File(cached,"$kind/$record/$filename")
    }
    fun clearMedia(kind: String, record: String) {
        File(folder, "media/$kind/$record").deleteRecursively()
        if (kind == "album") {
            File(motionCache, record).deleteRecursively()
            File(offline, record).deleteRecursively()
        }
    }
    fun pruneMedia(kind: String, record: String, filenames: List<String>) {
        File(folder, "media/$kind/$record").listFiles()?.forEach { if (it.name !in filenames && !it.name.endsWith(".writing") && !(filenames.any { name ->
            it.name == "480x480f_$name" || it.name == "1280x1280f_$name" || it.name == "parts_$name"
        })) it.deleteRecursively() }
    }

    val motionCache = File(folder, "motion")
    val offline = File(folder, "offline")
    val albumJobs = File(folder, "album-jobs")

    fun pruneMotion(row: JSONObject) {
        val version = row.mediaKey
        for (root in listOf(motionCache, offline))
            File(root, row.id).listFiles()?.filter { it.name != version }?.forEach { it.deleteRecursively() }
    }

    private fun attachmentFile(extension: String) =
        File(folder, "attachments/${newId()}.$extension").also { it.parentFile?.mkdirs() }

    fun voiceFile() = attachmentFile("m4a")
    fun journalImageFile() = attachmentFile("jpg")
    fun albumVideoFile() = attachmentFile("mp4")

    fun stageImage(uri: Uri, limit: Long = MAX_ATTACHMENT_BYTES) = stage(uri, imageExtensions, "photo", limit) {
        if (limit == MAX_RECORD_PHOTO_BYTES) OversizeRecordPhoto() else IOException("Image exceeds size limit")
    }
    fun stageVideo(uri: Uri) = stage(uri, videoExtensions, "video", MAX_ATTACHMENT_BYTES, ::OversizeAlbumVideo)

    private fun stage(uri: Uri, extensions: Map<String, String>, defaultName: String, limit: Long, sizeError: () -> IOException): Attachment {
        val resolver = context.contentResolver
        val original = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (!it.moveToFirst()) null else {
                val size = it.getColumnIndex(OpenableColumns.SIZE)
                if (size >= 0 && it.getLong(size) > limit) throw sizeError()
                val name = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (name >= 0) it.getString(name) else null
            }
        }.orEmpty().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val mime = resolver.getType(uri) ?: throw IOException("Media type unavailable")
        val extension = extensions[mime] ?: throw IOException("Unsupported media")
        val baseName = original.substringBeforeLast('.', original).take(90).ifBlank { defaultName }
        val file = attachmentFile(extension)
        try {
            (resolver.openInputStream(uri) ?: throw IOException("Media cannot be opened")).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        output.write(buffer, 0, size)
                        if (file.length() > limit) throw sizeError()
                    }
                }
            }
            if (file.length() == 0L) throw IOException("Empty media")
            return Attachment("${file.nameWithoutExtension}_$baseName.$extension", mime, file)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    @Synchronized fun erase() {
        invalid = true
        close()
        context.deleteDatabase("space-$id.db")
        folder.deleteRecursively()
        prefs.edit().clear().apply()
    }
}

internal fun JSONObject.nextDate(from: LocalDate): LocalDate {
    val date = LocalDate.parse(getString("day"))
    val anniversary = if (date.isAfter(from)) date else MonthDay.from(date).atYear(from.year)
    return if (anniversary.isBefore(from)) MonthDay.from(date).atYear(from.year + 1) else anniversary
}

internal fun nearestAnniversary(dates: List<JSONObject>, today: LocalDate) =
    dates.filter { it.optString("kind") == "anniversary" }.minByOrNull { it.nextDate(today) }

internal fun daysUntil(date: LocalDate, today: LocalDate) = ChronoUnit.DAYS.between(today, date)
internal fun relationshipDays(start: LocalDate, today: LocalDate) = (daysUntil(today, start) + 1).coerceAtLeast(0)
