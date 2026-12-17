package app.couplespace.twogether

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val CLOUD_BLOCK = 10 * 1024 * 1024
internal const val CLOUD_OVERHEAD = 28
internal const val CLOUD_PLAIN = CLOUD_BLOCK - CLOUD_OVERHEAD
internal val cloudId = Regex("[a-f0-9]{32}")
internal const val CLOUD_CACHE_BYTES = 256L * 1024 * 1024

internal fun expectMedia(ok: Boolean) {
    if (!ok) throw IOException("Invalid media response")
}

internal fun cloudEndpoint(value: String): HttpUrl {
    val u = value.toHttpUrlOrNull() ?: throw IOException("Invalid media host")
    expectMedia(u.isHttps && u.port == 443 && u.username.isEmpty() && u.password.isEmpty() &&
        u.fragment == null && listOf(".189.cn", ".mini189.cn", ".ctyunxs.cn", ".ctyun.cn", ".chinatelecom.cn")
            .any { u.host.endsWith(it) })
    return u
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun ByteArray.digest(name: String) = MessageDigest.getInstance(name).digest(this).hex()

internal object MediaCipher {
    private val random = SecureRandom()
    fun key() = ByteArray(32).also { random.nextBytes(it) }

    fun encrypt(input: ByteArray, key: ByteArray): ByteArray {
        expectMedia(input.size in 1..CLOUD_PLAIN && key.size == 32)
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return ByteArray(input.size + CLOUD_OVERHEAD).also {
            iv.copyInto(it)
            expectMedia(cipher.doFinal(input, 0, input.size, it, iv.size) == it.size - iv.size)
        }
    }

    fun decrypt(input: ByteArray, key: ByteArray): ByteArray {
        expectMedia(input.size in (CLOUD_OVERHEAD + 1)..CLOUD_BLOCK && key.size == 32)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, input, 0, 12))
            return cipher.doFinal(input, 12, input.size - 12)
        } catch (e: java.security.GeneralSecurityException) {
            throw IOException("Media authentication failed", e)
        }
    }
}

internal const val MAX_MOTION_BYTES = 128L shl 20
internal const val MAX_CIPHER_BYTES = MAX_MOTION_BYTES + ((MAX_MOTION_BYTES + CLOUD_PLAIN - 1) / CLOUD_PLAIN) * CLOUD_OVERHEAD

internal class CloudLayout(val bytes: Long) {
    init { expectMedia(bytes in 29..MAX_CIPHER_BYTES && (bytes - 1) % CLOUD_BLOCK >= CLOUD_OVERHEAD) }
    val count = ((bytes - 1) / CLOUD_BLOCK + 1).toInt()
    val clearBytes = bytes - count * CLOUD_OVERHEAD
    fun range(part: Int): LongRange {
        expectMedia(part in 0 until count)
        val start = part.toLong() * CLOUD_BLOCK
        return start until minOf(start + CLOUD_BLOCK, bytes)
    }
    fun validResponse(part: Int, code: Int, length: Long, header: String?): Boolean {
        val slice = range(part)
        return length == slice.last - slice.first + 1 &&
            ((code == 206 && header == "bytes ${slice.first}-${slice.last}/$bytes") ||
                (count == 1 && code == 200 && header == null))
    }
}

// Only immutable media and partial reads live here. Upload drafts and transfer
// checkpoints are kept outside this tree and are never evicted as cache.
internal fun trimMediaCache(root: File, keep: File? = null, limit: Long = CLOUD_CACHE_BYTES) {
    val files = root.walkTopDown().filter { it.isFile }.toList()
    var bytes = files.sumOf { it.length() }
    if (bytes <= limit) return
    for (file in files.sortedBy { it.lastModified() }) {
        if (file == keep || file.name.endsWith(".writing")) continue
        val n = file.length()
        if (file.delete()) bytes -= n
        if (bytes <= limit) break
    }
}
