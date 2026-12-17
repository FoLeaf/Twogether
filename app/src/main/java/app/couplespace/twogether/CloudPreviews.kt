package app.couplespace.twogether

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

private fun previewBitmap(file: File, high: Boolean): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) throw IOException("Cannot decode photo")
    var sample = 1
    while (if (high) longest / (sample * 2) >= 2048 else longest / sample > 2560) sample *= 2
    val image = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw IOException("Cannot decode photo")
    val exif = try { ExifInterface(file) } catch (_: IOException) { return image }
    if (!exif.isFlipped && exif.rotationDegrees == 0) return image
    val matrix = Matrix().apply {
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(image,0,0,image.width,image.height,matrix,true).also {
        if (it !== image) image.recycle()
    }
}

private fun Bitmap.jpeg(dest: File, edge: Int, quality: Int = 85) {
    val scale = minOf(1f, edge.toFloat() / maxOf(width,height))
    val resized = Bitmap.createScaledBitmap(this, (width*scale).roundToInt().coerceAtLeast(1),
        (height*scale).roundToInt().coerceAtLeast(1), true)
    val temp = File(dest.path + ".writing")
    try {
        temp.outputStream().use { expectMedia(resized.compress(Bitmap.CompressFormat.JPEG, quality, it)) }
        expectMedia(temp.renameTo(dest))
    } finally {
        if (resized !== this) resized.recycle()
        temp.delete()
    }
}

internal fun makeMediaPreviews(source: Attachment, tile: File, preview: File, album: Boolean = false) {
    val video = source.mime.startsWith("video/")
    try {
        val bitmap = if (video) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(source.file.path)
                (if (android.os.Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480) else retriever.frameAtTime)
                    ?: throw IOException("Missing video frame")
            } finally { retriever.release() }
        } else previewBitmap(source.file, album)
        try {
            bitmap.jpeg(tile, 480)
            if (!video) {
                if (album) bitmap.jpeg(preview, 2048, 90) else bitmap.jpeg(preview, 1280)
            }
        } finally { bitmap.recycle() }
    } catch (error: RuntimeException) { throw IOException("Cannot generate preview", error) }
}
