package app.couplespace.twogether

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal data class MotionSlice(val offset: Long, val length: Long, val mov: Boolean) {
    fun extract(source: File, target: File) {
        RandomAccessFile(source, "r").use { input ->
            if (offset < 0 || length <= 0 || offset > input.length() - length) throw IOException("Bad video range")
            input.seek(offset)
            target.outputStream().use { out ->
                val buffer = ByteArray(65536)
                var left = length
                while (left > 0) {
                    val size = minOf(left, buffer.size.toLong()).toInt()
                    input.readFully(buffer, 0, size)
                    out.write(buffer, 0, size)
                    left -= size
                }
            }
        }
    }
}

// As in MotionCraft's LivePhotoDetector, check both container metadata and
// vendor trailers. Validate embedded ISO BMFF box lengths before extraction.
internal object MotionPhoto {
    private fun RandomAccessFile.ascii(at: Long, n: Int): String {
        seek(at)
        val bytes = ByteArray(minOf(n.toLong(), length() - at).toInt())
        readFully(bytes)
        return String(bytes, Charsets.ISO_8859_1)
    }

    fun inspect(file: File): MotionSlice? = RandomAccessFile(file, "r").use { f ->
        if (f.length() !in 32..MAX_MOTION_BYTES) return null
        val head = f.ascii(0, 256 * 1024)
        val jpeg = head.startsWith("\u00ff\u00d8")
        if (!jpeg && !head.startsWith("ftyp", 4)) return null
        val tail = f.ascii(maxOf(0, f.length() - 65536), 65536)
        val marked = listOf("MotionPhoto", "MicroVideo", "Oplus_", "LivePhoto", "Camera:MovingPhoto")
            .any { head.contains(it, true) } ||
            listOf("SEFT","cameralbum!","vivoMediaExtInfo","LIVE_").any { it in tail }
        var at = 4L
        var candidates = 0
        while (at < f.length() - 8) {
            val part = f.ascii(at, 128 * 1024)
            var i = part.indexOf("ftyp")
            while (i >= 0) {
                val start = at + i - 4
                if (start >= 8 && (marked || f.ascii(start-4,4) == "mpvd" ||
                        f.ascii(start-2,2) == "\u00ff\u00d9" || (start >= 16 && f.ascii(start-16,16) == "MotionPhoto_Data"))) {
                    if (++candidates > 32) return null
                    movie(f, start)?.let { return it }
                }
                i = part.indexOf("ftyp", i + 4)
            }
            at += part.length - 3
        }
        null
    }

    private fun movie(f: RandomAccessFile, start: Long): MotionSlice? {
        var p = start
        var data = false
        var video = false
        var mov = false
        for (index in 0..2047) {
            if (p > f.length()-8) break
            f.seek(p)
            val small = f.readInt().toLong() and 0xffffffffL
            val type = f.ascii(p + 4, 4)
            if (index == 0 && type != "ftyp") return null
            if (type !in setOf("ftyp","wide","free","skip","mdat","moov","moof","sidx","styp","uuid","mfra","meta","pdin")) break
            val size = when (small) {
                0L -> f.length() - p
                1L -> if (p <= f.length()-16) f.readLong() else return null
                else -> small
            }
            if (size < (if (small == 1L) 16 else 8) || size > f.length() - p) return null
            when (type) {
                "ftyp" -> mov = f.ascii(p+8,4) == "qt  "
                "mdat" -> data = size > 8
                "moov" -> video = "vide" in f.ascii(p, minOf(size, 4194304L).toInt())
            }
            p += size
        }
        return if (data && video) MotionSlice(start, p-start, mov) else null
    }

    private val uuid = Regex("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    fun appleIds(file: File, video: Boolean): Set<String> = RandomAccessFile(file,"r").use { f ->
        val header = f.ascii(0, 512 * 1024)
        val text = if (video) header + f.ascii(maxOf(0, f.length()-524288), 524288) else header
        if (video && !text.contains("com.apple.quicktime.content.identifier")) return emptySet()
        if (!video && !text.contains("Apple")) return emptySet()
        uuid.findAll(text).map { it.value.lowercase() }.toSet()
    }
}

internal fun shouldLoadOriginal(scale: Float) = scale > 2f
