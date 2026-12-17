package app.couplespace.twogether

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal data class OtaRelease(
    val versionCode: Long, val versionName: String, val sizeBytes: Long, val sha256: String, val notes: String,
) {
    fun sameApk(other: OtaRelease) =
        versionCode == other.versionCode && sizeBytes == other.sizeBytes && sha256 == other.sha256

    companion object {
        fun parse(body: String) = try {
            val value = JSONObject(body)
            OtaRelease(value.getLong("versionCode"), value.getString("versionName"), value.getLong("sizeBytes"),
                value.getString("sha256"), value.getString("notes")).also {
                if (it.versionCode !in 1..2_100_000_000 || it.versionName.isBlank() || it.sizeBytes <= 0 ||
                    !it.sha256.matches(Regex("[a-f0-9]{64}"))) throw IOException("Invalid update manifest")
            }
        } catch (error: JSONException) {
            throw IOException("Invalid update manifest", error)
        }
    }
}

internal class InvalidOtaPackage : IOException("APK validation failed")

internal class OtaPackage(private val context: Context, private val api: PocketBase) {
    private val directory = File(context.filesDir, "ota")
    private val packages = File(directory, "packages")
    private val state = AtomicFile(File(directory, "download.json"))

    @Suppress("DEPRECATION")
    private val signatureFlags =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private val installed by lazy { context.packageManager.getPackageInfo(context.packageName, signatureFlags) }
    val installedVersion get() = PackageInfoCompat.getLongVersionCode(installed)

    fun clear() {
        state.delete()
        packages.listFiles()?.forEach { it.delete() }
    }

    fun reconcile(owner: String?, release: OtaRelease? = null, checked: Boolean = false): Long {
        val download = read()
        if (download == null || download.owner != owner || download.versionCode <= installedVersion ||
            (checked && (release == null || !download.matches(owner, release)))) {
            clear()
            return 0
        }
        return download.file.length()
    }

    suspend fun download(session: Session, release: OtaRelease, progress: (Long) -> Unit) {
        val existing = read()?.takeIf { it.matches(session.id, release) }
        val offset = existing?.file?.length() ?: 0L
        if (offset == release.sizeBytes) return
        if (offset > 0 && transfer(session, release, existing, offset, progress)) return
        clear()
        progress(0)
        transfer(session, release, null, 0, progress)
    }

    private suspend fun transfer(session: Session, release: OtaRelease, existing: Download?, offset: Long,
                                 progress: (Long) -> Unit): Boolean {
        val operation = currentCoroutineContext()
        return api.downloadUpdate(session, release, offset, existing?.etag) { response ->
            operation.ensureActive()
            if (offset > 0 && response.code in listOf(200, 206, 416) && !response.matchesRange(release, offset, existing?.etag)) {
                return@downloadUpdate false
            }
            if (response.code != (if (offset == 0L) 200 else 206)) throw ServerError(response.code, "")
            val body = response.body ?: throw IOException("Missing APK")
            val etag = response.header("ETag")?.takeIf(::strongEtag) ?: throw IOException("Missing strong ETag")
            val encoding = response.header("Content-Encoding")
            if (body.contentLength() != release.sizeBytes - offset || encoding != null && encoding != "identity") {
                throw IOException("Unexpected APK response")
            }
            val download = existing ?: Download(session.id, release.versionCode, release.sha256, release.sizeBytes, etag)
            packages.mkdirs()
            if (existing == null) write(download)
            var received = offset
            var lastProgress = 0L
            body.byteStream().use { input ->
                download.file.outputStreamAt(offset).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (received < release.sizeBytes) {
                        operation.ensureActive()
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), release.sizeBytes - received).toInt())
                        if (read < 0) throw IOException("Incomplete APK")
                        output.write(buffer, 0, read)
                        received += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastProgress >= 100 || received == release.sizeBytes) {
                            progress(received)
                            lastProgress = now
                        }
                    }
                }
            }
            true
        }
    }

    private fun Response.matchesRange(release: OtaRelease, offset: Long, etag: String?) =
        code == 206 && header("ETag") == etag &&
            header("Content-Range") == "bytes $offset-${release.sizeBytes - 1}/${release.sizeBytes}" &&
            body?.contentLength() == release.sizeBytes - offset &&
            header("Content-Encoding").let { it == null || it == "identity" }

    suspend fun verifiedFile(owner: String, release: OtaRelease): File = withContext(Dispatchers.IO) {
        val saved = read()?.takeIf { it.matches(owner, release) } ?: throw InvalidOtaPackage()
        val file = saved.file
        if (file.length() != release.sizeBytes) throw InvalidOtaPackage()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) throw InvalidOtaPackage()
        val archive = context.packageManager.getPackageArchiveInfo(file.path, signatureFlags) ?: throw InvalidOtaPackage()
        if (archive.packageName != context.packageName || PackageInfoCompat.getLongVersionCode(archive) != release.versionCode ||
            release.versionCode <= installedVersion || signers(archive).isEmpty() || signers(archive) != signers(installed)) {
            throw InvalidOtaPackage()
        }
        file
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo) =
        (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures).orEmpty().toSet()

    private inner class Download(val owner: String, val versionCode: Long, val sha256: String, val size: Long, val etag: String) {
        val file get() = File(packages, "$versionCode-$sha256.apk")
        fun matches(owner: String?, release: OtaRelease) =
            this.owner == owner && release.versionCode == versionCode && release.sha256 == sha256 && release.sizeBytes == size
    }

    private fun read(): Download? = try {
        val value = JSONObject(state.readFully().decodeToString())
        val download = Download(value.getString("owner"), value.getLong("versionCode"), value.getString("sha256"),
            value.getLong("sizeBytes"), value.getString("etag"))
        download.takeIf { it.versionCode > 0 && it.sha256.matches(Regex("[a-f0-9]{64}")) &&
            strongEtag(it.etag) && it.file.isFile && it.file.length() in 1..it.size }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun write(download: Download) {
        val stream = state.startWrite()
        try {
            stream.write(json("owner" to download.owner, "versionCode" to download.versionCode,
                "sha256" to download.sha256, "sizeBytes" to download.size, "etag" to download.etag)
                .toString().encodeToByteArray())
            state.finishWrite(stream)
        } catch (error: IOException) {
            state.failWrite(stream)
            throw error
        }
    }
}

private fun strongEtag(value: String) = value.matches(Regex("\"[!#-~]+\""))
private fun File.outputStreamAt(offset: Long) = java.io.FileOutputStream(this, offset != 0L)
