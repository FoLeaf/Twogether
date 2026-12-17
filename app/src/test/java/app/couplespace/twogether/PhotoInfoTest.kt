package app.couplespace.twogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoInfoTest {
    @Test fun avoidDuplicatingTheCameraBrand() {
        assertEquals("Canon EOS R6", cameraName("Canon", "Canon EOS R6"))
        assertEquals("Google Pixel 7 Pro", cameraName("Google", "Pixel 7 Pro"))
        assertEquals("Pixel", cameraName(null, "Pixel"))
        assertNull(cameraName(null, "  "))
    }

    @Test fun exactShuttersAndLongExposuresUseDifferentUnitsOfPrecision() {
        assertEquals("1/125 秒", shutterLabel(0.008))
        assertEquals("1/4000 秒", shutterLabel(0.00025))
        assertEquals("0.8 秒", shutterLabel(0.8))
        assertEquals("10 秒", shutterLabel(10.0))
        assertEquals("2.5 秒", shutterLabel(2.5))
        assertNull(shutterLabel(Double.NaN))
        assertNull(shutterLabel(0.0))
    }
}
