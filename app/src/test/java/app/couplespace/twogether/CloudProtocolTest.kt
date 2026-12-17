package app.couplespace.twogether

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CloudProtocolTest {
    @Test fun albumDoesNotFetchAnOriginalOnOpenOrPageChange() {
        assertFalse(prefetchMedia("album", "photo"))
        assertEquals(AlbumSize.PREVIEW, albumPhotoSize("first", null))
        assertEquals(AlbumSize.ORIGINAL, albumPhotoSize("first", "first"))
        assertEquals(AlbumSize.PREVIEW, albumPhotoSize("second", "first"))
        assertEquals("1280x1280f", albumPhotoSize("second", null).thumb)
    }

    @Test fun cipherRejectsTamperingAndOtherAccounts() {
        val key = MediaCipher.key()
        val data = ByteArray(65537) { (it % 251).toByte() }
        val first = MediaCipher.encrypt(data, key)
        val second = MediaCipher.encrypt(data, key)
        assertEquals(data.size + 28, first.size)
        assertFalse(first.contentEquals(second))
        assertArrayEquals(data, MediaCipher.decrypt(first, key))
        assertThrows(IOException::class.java) { MediaCipher.decrypt(first, MediaCipher.key()) }
        first[123] = (first[123].toInt() xor 1).toByte()
        assertThrows(IOException::class.java) { MediaCipher.decrypt(first, key) }
    }

    @Test fun exactBlockAndTail() {
        val layout = CloudLayout(CLOUD_BLOCK.toLong() + 101)
        assertEquals(2,layout.count)
        assertEquals(CLOUD_PLAIN.toLong()+73,layout.clearBytes)
        assertTrue(layout.validResponse(1,206,101,"bytes 10485760-10485860/10485861"))
        assertFalse(layout.validResponse(1,206,101,"bytes 0-100/10485861"))
        assertFalse(layout.validResponse(1,200,101,null))
        assertTrue(CloudLayout(CLOUD_BLOCK.toLong()).validResponse(0,200,CLOUD_BLOCK.toLong(),null))
        assertThrows(IOException::class.java) { CloudLayout(CLOUD_BLOCK.toLong()+28) }
        assertThrows(IOException::class.java) { CloudLayout(0) }
    }

    @Test fun providerMustUseHttpsAndExactHostSuffix() {
        for (bad in listOf("https://fake189.cn/path", "http://x.189.cn/", "https://x.ctyun.cn.test/",
            "https://user@x.189.cn/", "https://x.189.cn:444/", "https://couple.example.com/api/")) {
            assertThrows(IOException::class.java) { cloudEndpoint(bad) }
        }
        val signed = "https://a.mini189.cn/data?sig=a%2Fb%3D"
        assertEquals(signed, cloudEndpoint(signed).toString())
    }

    @Test fun evictionKeepsActiveWritesAndDrafts() {
        val base = Files.createTempDirectory("media-test").toFile()
        try {
            val root = File(base,"media").apply { mkdirs() }
            val draft = File(base,"draft").apply { writeText("queued") }
            val oldest = File(root,"a.jpg").apply { writeBytes(ByteArray(100)); setLastModified(1000) }
            val newer = File(root,"b.part").apply { writeBytes(ByteArray(100)); setLastModified(2000) }
            val active = File(root,"pending.writing").apply { writeBytes(ByteArray(100)) }
            trimMediaCache(root,newer,200)
            assertFalse(oldest.exists())
            assertTrue(newer.exists() && active.exists() && draft.exists())
        } finally { base.deleteRecursively() }
    }
}
