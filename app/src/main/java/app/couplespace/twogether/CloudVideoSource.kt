package app.couplespace.twogether

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.runBlocking
import java.io.IOException

// Media3 invokes these callbacks on its loader thread. The player only sees
// plaintext offsets. Neither the signed URL nor the AES key is a media URI.
@OptIn(UnstableApi::class)
internal class CloudVideoSource(private val reader: CloudTransfer.Reader) : BaseDataSource(true) {
    private var block = -1
    private var data = ByteArray(0)
    private var position = 0L
    private var end = 0L
    private var current: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val length = io { reader.layout().clearBytes }
        position = dataSpec.position
        if (position !in 0..length) throw IOException("Invalid seek")
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) length
            else position + minOf(length - position, dataSpec.length)
        current = dataSpec.uri
        transferStarted(dataSpec)
        return end - position
    }

    override fun getUri(): Uri? = current
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        reader.validateAccess()
        val part = (position / CLOUD_PLAIN).toInt()
        if (block != part) {
            data = io { reader.chunk(part) }
            block = part
        }
        val from = (position % CLOUD_PLAIN).toInt()
        val count = minOf(length, data.size - from, (end - position).toInt())
        expectMedia(count > 0)
        data.copyInto(buffer, offset, from, from + count)
        position += count
        bytesTransferred(count)
        return count
    }

    private fun <T> io(action: suspend () -> T): T = try {
        runBlocking { action() }
    } catch (e: InterruptedException) {
        throw IOException("Video load interrupted",e)
    }

    override fun close() {
        if (current != null) transferEnded()
        current = null
        block = -1
        data = ByteArray(0)
    }
}
