package app.couplespace.twogether

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException

private val cloudDomains = listOf(".189.cn", ".mini189.cn", ".ctyunxs.cn", ".ctyun.cn", ".chinatelecom.cn")

internal fun otaCloudRequest(raw: String, offset: Long, etag: String?): Request {
    val target = raw.toHttpUrlOrNull()
    if (target == null || !target.isHttps || target.port != 443 || target.fragment != null ||
        target.username.isNotEmpty() || target.password.isNotEmpty() ||
        cloudDomains.none { target.host.endsWith(it) }) throw IOException("Invalid OTA host")
    return Request.Builder().url(target)
        .header("Accept-Encoding", "identity")
        .header("Cache-Control", "no-store")
        .apply {
            if (offset > 0 && etag != null) {
                header("Range", "bytes=$offset-")
                header("If-Range", etag)
            }
        }.build()
}
