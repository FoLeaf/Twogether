package app.couplespace.twogether

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class OtaCloudTest {
    @Test fun rejectsForeignAndInsecureHosts() {
        for (url in listOf("http://file.189.cn/a", "https://file.189.cn.other.test/a",
            "https://not189.cn/", "https://secret@a.189.cn/", "https://a.189.cn:8080/",
            "https://couple.example.com/api/", "https://127.0.0.1/", "bad url")) {
            assertThrows(IOException::class.java) { otaCloudRequest(url, 0, null) }
        }
    }

    @Test fun signedUrlAndRangeWithoutSession() {
        val url = "https://data.mini189.cn/thing?auth=a%2Fb%2Bc%3D"
        val request = otaCloudRequest(url, 1024, "\"abc\"")
        assertEquals(url, request.url.toString())
        assertEquals("bytes=1024-", request.header("Range"))
        assertEquals("\"abc\"", request.header("If-Range"))
        assertEquals("identity", request.header("Accept-Encoding"))
        assertNull(request.header("Authorization"))
        assertNull(request.header("Cookie"))
        assertNull(otaCloudRequest("https://a.ctyunxs.cn/file", 0, null).header("Range"))
    }
}
