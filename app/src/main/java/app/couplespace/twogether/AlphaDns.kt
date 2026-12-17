package app.couplespace.twogether

import android.content.Context
import android.util.Base64
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class AlphaDns(context: Context, private val host: String) : Dns {
    private val prefs = context.getSharedPreferences("alpha-dns", Context.MODE_PRIVATE)
    private val cacheMillis = 30_000L
    // A resolver call can outlive its caller on Android. Keep at most one native lookup in flight.
    private val system = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, SynchronousQueue()) { task ->
        Thread(task, "alpha-system-dns").apply { isDaemon = true }
    }
    private val bootstrap = OkHttpClient.Builder().callTimeout(2, TimeUnit.SECONDS).followRedirects(false).build()
    private val fallbacks = listOf(resolver("1.1.1.1", 1), resolver("8.8.8.8", 8))
    private var addresses = emptyList<InetAddress>()
    private var expiresAt = Long.MIN_VALUE

    init {
        val age = System.currentTimeMillis() - prefs.getLong("saved", 0)
        if (age in 0 until cacheMillis) {
            addresses = prefs.getString("addresses", "").orEmpty().split(',').mapNotNull { saved ->
                try { InetAddress.getByAddress(Base64.decode(saved, Base64.NO_WRAP)) }
                catch (_: IllegalArgumentException) { null }
                catch (_: UnknownHostException) { null }
            }
            if (addresses.isNotEmpty()) expiresAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cacheMillis - age)
        }
    }

    private fun resolver(address: String, octet: Byte) = DnsOverHttps.Builder()
        .client(bootstrap)
        .url("https://$address/dns-query".toHttpUrl())
        .bootstrapDnsHosts(InetAddress.getByAddress(ByteArray(4) { octet }))
        .build()

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname != host) return Dns.SYSTEM.lookup(hostname)
        return synchronized(this) {
            if (System.nanoTime() >= expiresAt) {
                val primary = systemLookup()
                addresses = if (primary.any { !it.isSynthetic() }) primary else {
                    val resolved = fallbacks.firstNotNullOfOrNull { resolver ->
                        try { resolver.lookup(host).takeIf { it.isNotEmpty() } }
                        catch (_: UnknownHostException) { null }
                    }.orEmpty()
                    (resolved + primary).distinct()
                }
                expiresAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(if (addresses.isEmpty()) 1_000L else cacheMillis)
                val public = addresses.filterNot { it.isSynthetic() }
                if (public.isNotEmpty()) {
                    prefs.edit().putLong("saved", System.currentTimeMillis())
                        .putString("addresses", public.joinToString(",") { Base64.encodeToString(it.address, Base64.NO_WRAP) })
                        .apply()
                }
            }
            addresses.ifEmpty { throw UnknownHostException(hostname) }
        }
    }

    private fun systemLookup(): List<InetAddress> {
        val lookup = try {
            system.submit<List<InetAddress>> { Dns.SYSTEM.lookup(host) }
        } catch (_: RejectedExecutionException) {
            return emptyList()
        }
        return try {
            lookup.get(1, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            lookup.cancel(true)
            emptyList()
        } catch (_: ExecutionException) {
            emptyList()
        } catch (error: InterruptedException) {
            lookup.cancel(true)
            Thread.currentThread().interrupt()
            throw UnknownHostException(host).apply { initCause(error) }
        }
    }

    // Some local proxies use the RFC 2544 block for synthetic DNS responses.
    private fun InetAddress.isSynthetic(): Boolean {
        val bytes = address
        return bytes.size == 4 && (bytes[0].toInt() and 255) == 198 && bytes[1].toInt() in 18..19
    }
}
