package app.couplespace.twogether

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal val JSONObject.motionVideo: JSONObject? get() = optJSONObject("motion")?.optJSONObject("video")
internal val JSONObject.mediaKey get() = "${optInt("mediaRevision")}_${motionVideo?.id ?: "still"}"
internal data class MovieInfo(val duration: Long, val sound: Boolean)

internal fun movieInfo(file: File): MovieInfo {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(file.path)
        val ms = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        expectMedia(ms > 0 && reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
        return MovieInfo(ms, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
    } finally { reader.release() }
}

internal fun staticJpeg(input: File, output: File) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(input.path, bounds)
    expectMedia(bounds.outWidth.toLong() * bounds.outHeight in 1..(Runtime.getRuntime().maxMemory() / 7))
    val bitmap = BitmapFactory.decodeFile(input.path) ?: throw IOException()
    try {
        output.outputStream().use { expectMedia(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it)) }
    } finally { bitmap.recycle() }
    val orientation = runCatching { ExifInterface(input).getAttribute(ExifInterface.TAG_ORIENTATION) }.getOrNull()
    if (orientation != null) ExifInterface(output).apply {
        setAttribute(ExifInterface.TAG_ORIENTATION, orientation)
        saveAttributes()
    }
    expectMedia(MotionPhoto.inspect(output) == null)
}

private fun silence(input: File, output: File) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(input.path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it)
            .getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            if (format.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
            val index = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(index, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally { muxer.release() }
    } finally { extractor.release() }
    expectMedia(!movieInfo(output).sound)
}

internal data class AlbumItem(
    val id: String, val source: File, val mime: String, val uri: Uri? = null,
    val video: File? = null, val embedded: Boolean = false, val sound: Boolean = false,
    val keepMotion: Boolean = true, val keepSound: Boolean = true, val book: String? = null
) {
    val photo get() = mime.startsWith("image/")
    fun pack() = json("id" to id, "src" to source.name, "mime" to mime, "video" to video?.name,
        "embedded" to embedded, "sound" to sound, "live" to keepMotion, "audio" to keepSound)
        .apply { book?.let { put("book",it) } }
    fun pair(movie: File, embedded: Boolean = false): AlbumItem {
        expectMedia(photo && (embedded || source.length() + movie.length() <= MAX_MOTION_BYTES))
        return copy(video = movie, embedded = embedded, sound = movieInfo(movie).sound)
    }
    companion object {
        fun unpack(dir: File, obj: JSONObject) = AlbumItem(obj.id, File(dir, obj.getString("src")), obj.getString("mime"),
            video = if (obj.isNull("video")) null else File(dir, obj.getString("video")),
            embedded = obj.optBoolean("embedded"), sound = obj.optBoolean("sound"),
            keepMotion = obj.optBoolean("live"), keepSound = obj.optBoolean("audio"),
            book = obj.optString("book").ifBlank { null })
    }
}

internal data class PreparedAlbum(val media: Attachment, val movie: File?, val pair: Boolean, val key: String)

internal fun AlbumItem.prepare(space: String): PreparedAlbum {
    val dir = source.parentFile!!
    fun derived(ext: String, create: (File) -> Unit): File {
        val output = File(dir, "$id-clean.$ext")
        if (!output.exists()) {
            val temp = File(dir, "$id-temp.$ext")
            try { create(temp); expectMedia(temp.renameTo(output)) } finally { temp.delete() }
        }
        return output
    }
    val motion = video?.takeIf { keepMotion }
    val muted = motion != null && !keepSound
    val strip = video != null && (!keepMotion || muted)
    val still = if (strip) derived("jpg") { staticJpeg(source, it) } else source
    val movie = if (muted) derived("mp4") { silence(checkNotNull(motion), it) } else motion
    val pair = movie != null && (!embedded || muted)
    val size = still.length() + if (pair) movie!!.length() else 0L
    expectMedia(size in 1..when {
        movie != null -> MAX_MOTION_BYTES
        photo -> MAX_RECORD_PHOTO_BYTES
        else -> MAX_ATTACHMENT_BYTES
    })
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("$space/${if (movie == null) "single" else if (pair) "pair" else "embedded"}".encodeToByteArray())
    for (file in listOfNotNull(still, movie?.takeIf { pair })) {
        digest.update(ByteBuffer.allocate(8).putLong(file.length()).array())
        file.inputStream().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val n = input.read(bytes)
                if (n < 0) break
                digest.update(bytes, 0, n)
            }
        }
    }
    return PreparedAlbum(Attachment(still.name, if (strip) "image/jpeg" else mime, still), movie, pair, digest.digest().hex())
}

private val archiveMime = (imageExtensions + videoExtensions).entries.associate { it.value to it.key } +
    mapOf("jpeg" to "image/jpeg", "mov" to "video/quicktime")

internal fun importAlbum(context: Context, dir: File, sources: List<Uri>): Pair<List<AlbumItem>,Int> {
    val resolver = context.contentResolver
    val raw = mutableListOf<AlbumItem>()
    var failed = 0
    dir.mkdirs()
    fun copy(input: InputStream, mime: String, uri: Uri?, budget: Long = MAX_MOTION_BYTES) {
        val ext = imageExtensions[mime] ?: videoExtensions[mime] ?: throw IOException()
        val id = newId()
        val file = File(dir, "$id.$ext")
        try {
            file.outputStream().use { out ->
                val bytes = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    total += n
                    if (total > minOf(budget, MAX_MOTION_BYTES)) throw IOException()
                    out.write(bytes,0,n)
                }
                expectMedia(total > 0)
            }
            var item = AlbumItem(id, file, mime, uri)
            if (item.photo) {
                val slice = MotionPhoto.inspect(file)
                if (slice != null) {
                    val movie = File(dir, "$id-live." + if (slice.mov) "mov" else "mp4")
                    slice.extract(file, movie)
                    item = item.pair(movie, true)
                }
            }
            raw.add(item)
        } catch (e: Exception) { file.delete(); throw e }
    }
    for (uri in sources.distinct()) try {
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        val ext = name.substringAfterLast('.').lowercase()
        val mime = resolver.getType(uri)
        val input = resolver.openInputStream(uri) ?: throw IOException()
        input.use {
            if (ext in setOf("livp","zip") || mime == "application/zip") {
                ZipInputStream(it.buffered()).use { zip ->
                    var left = minOf(1024L shl 20, dir.usableSpace / 2)
                    var count = 0
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        expectMedia(++count <= 2048 && left > 0)
                        if (entry.isDirectory && entry.size == 0L) continue
                        // Names are never used as output paths. Account for skipped entries too.
                        val type = archiveMime[entry.name.substringAfterLast('.').lowercase()]
                        if (type == null || entry.name.startsWith("__MACOSX/")) {
                            val bytes = ByteArray(16384)
                            while (true) {
                                val n = zip.read(bytes)
                                if (n < 0) break
                                left -= n
                                expectMedia(left >= 0)
                            }
                        } else {
                            copy(zip,type,null,left)
                            left -= raw.last().source.length()
                        }
                    }
                }
            } else copy(it, archiveMime[ext] ?: mime ?: throw IOException(), uri)
        }
    } catch (_: Exception) { failed++ }

    val candidates = raw.filter { it.video == null && (it.photo || it.source.extension == "mov") }
        .associateWith { MotionPhoto.appleIds(it.source, !it.photo) }
    val paired = mutableSetOf<AlbumItem>()
    val items = raw.map { item ->
        if (!item.photo || item.video != null) return@map item
        val ids = candidates[item].orEmpty()
        val match = candidates.keys.singleOrNull { !it.photo && candidates.getValue(it).any(ids::contains) }
        if (match == null || candidates.keys.count { it.photo && candidates.getValue(it).any(candidates.getValue(match)::contains) } != 1)
            return@map item
        runCatching { item.pair(match.source) }.getOrNull()?.also { paired.add(match) } ?: item
    }
    return items.filterNot(paired::contains) to failed
}
