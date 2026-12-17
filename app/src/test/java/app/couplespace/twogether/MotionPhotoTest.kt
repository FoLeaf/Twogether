package app.couplespace.twogether

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

class MotionPhotoTest {
    private fun box(type: String, text: String) =
        ByteBuffer.allocate(8 + text.length).putInt(8 + text.length).put(type.toByteArray()).put(text.toByteArray()).array()

    @Test fun playbackKeepsTheStillFrameBounds() {
        assertEquals(1f, motionScale(0f), .0001f)
        assertEquals(1.016f, motionScale(1f), .0001f)
        assertEquals(1f to 1f, videoFit(.75f, .75f))
        val (wideX, wideY) = videoFit(.76f, .75f)
        assertTrue(wideX > 1f && wideY == 1f)
        val (narrowX, narrowY) = videoFit(.74f, .75f)
        assertTrue(narrowX == 1f && narrowY > 1f)
        for ((video, photo) in listOf((16f/9) to .75f, .75f to (16f/9))) {
            val (x,y) = videoFit(video, photo)
            assertTrue(x <= 1f && y <= 1f)
            assertEquals(video, photo*x/y, .0001f)
        }
    }

    @Test fun encryptedLimitAndZoom() {
        assertEquals(134218092L, MAX_CIPHER_BYTES)
        assertEquals(MAX_MOTION_BYTES,CloudLayout(MAX_CIPHER_BYTES).clearBytes)
        assertThrows(IOException::class.java) { CloudLayout(MAX_CIPHER_BYTES+1) }
        assertFalse(shouldLoadOriginal(2f))
        assertTrue(shouldLoadOriginal(2.01f))
    }

    @Test fun embeddedMovieWithVendorTrailerAndInvalidInputs() {
        val photo = File.createTempFile("motion",".jpg")
        val out = File.createTempFile("motion",".mp4")
        try {
            val head = byteArrayOf(-1,-40) + "Camera:MotionPhoto".toByteArray() + ByteArray(131045)
            val video = box("ftyp","isom") + box("mdat","sample") + box("moov","hdlr-vide")
            photo.writeBytes(head + video + "SEFT".toByteArray())
            val slice = requireNotNull(MotionPhoto.inspect(photo))
            slice.extract(photo,out)
            assertArrayEquals(video,out.readBytes())
            for (bad in listOf(head,head+video.dropLast(4).toByteArray(),head+box("ftyp","isom")+box("moov","vide"),video)) {
                photo.writeBytes(bad)
                assertNull(MotionPhoto.inspect(photo))
            }
        } finally { photo.delete(); out.delete() }
    }

    @Test fun sampleWhenProvided() {
        val path = System.getenv("MOTION_TEST_PIXEL") ?: return
        val slice = requireNotNull(MotionPhoto.inspect(File(path)))
        assertEquals(2603594L, slice.offset)
        assertEquals(3487735L,slice.length)
    }
}
