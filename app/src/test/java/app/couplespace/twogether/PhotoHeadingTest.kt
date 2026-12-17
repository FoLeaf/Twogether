package app.couplespace.twogether

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PhotoHeadingTest {
    @Test fun coordinatesAreNeverTitles() {
        assertNull(readablePlace("30.251°, 120.150°"))
        assertNull(readablePlace("-12.345, 65.432"))
        assertNull(readablePlace("null"))
        assertEquals("杭州市 · 西湖区", readablePlace(" 杭州市 · 西湖区 "))
    }

    @Test fun lookupUsesGpsAndCanDeclineUnknownLocations() {
        val regions = PhotoRegions(File("src/main/assets/photo-regions.bin").readBytes())
        assertEquals("杭州市 · 西湖区", regions.lookup(30.251,120.15))
        assertEquals("北京市 · 东城区", regions.lookup(39.915,116.390))
        assertEquals("上海市 · 浦东新区", regions.lookup(31.236,121.498))
        assertNull(regions.lookup(0.0,0.0))
        assertNull(regions.lookup(35.68,139.76))
        assertNull(regions.lookup(26.0,129.0))
    }

    @Test fun buttonReportsPlainBytesAndOmitsUnknownLengths() {
        assertEquals("查看原图", originalPhotoLabel(null))
        assertEquals("查看原图", originalPhotoLabel(-1))
        assertEquals("查看原图(114K)", originalPhotoLabel(113579))
        assertEquals("查看原图(1M)", originalPhotoLabel(1_000_000))
        assertEquals("查看原图(1M)", originalPhotoLabel(1_048_576))
        assertEquals("查看原图(1.5M)", originalPhotoLabel(1_500_000))
        assertEquals("查看原图(12.5M)", originalPhotoLabel(CloudLayout(12_500_056).clearBytes))
    }
}
