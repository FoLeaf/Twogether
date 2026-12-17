package app.couplespace.twogether

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumPhotoTimeTest {
    @Test fun cameraTimeSurvivesUploadWithoutTimezoneShift() {
        val original = exifCaptureTime("2024:02:29 23:45:00")!!
        val stored = original.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        assertEquals("2024-02-29T23:45:00", stored)
        val uploaded = LocalDateTime.of(2025, 5, 12, 12, 0)
        assertEquals("2024年2月29日 23:45", photoTimeLabel(albumCaptureTime(stored), uploaded))
    }

    @Test fun missingOrInvalidTimeUsesUploadInDeviceZone() {
        assertNull(exifCaptureTime(null))
        assertNull(exifCaptureTime("0000:00:00 00:00:00"))
        assertNull(exifCaptureTime("2025:02:29 15:20:30"))
        val uploaded = recordCreatedAt("2024-12-31 17:02:03.456Z", ZoneId.of("Asia/Shanghai"))
        for (value in listOf("", "null", "2024-13-32T00:00:00")) {
            assertEquals("2025年1月1日 01:02", photoTimeLabel(albumCaptureTime(value), uploaded))
        }
        assertEquals("日期未知", photoTimeLabel(null, recordCreatedAt("")))
    }
}
