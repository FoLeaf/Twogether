package app.couplespace.twogether

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventWindowTest {
    private val now = Instant.parse("2026-12-13T12:00:00Z")
    private fun event(start: Long, end: Long) = EventWindow(now.plusSeconds(start), now.plusSeconds(end))

    @Test fun ongoingThenUpcomingThenRecentlyEnded() {
        val past = event(-120, -60)
        val future = event(60, 120)
        assertNull(nearestEventIndex(emptyList(), now))
        assertEquals(1, nearestEventIndex(listOf(past, event(-90, 0)), now))
        assertEquals(2, nearestEventIndex(listOf(event(-1, 0), event(86400, 87000), future), now))
        assertEquals(1, nearestEventIndex(listOf(future, event(-60, 60), past), now))
        assertEquals(0, nearestEventIndex(listOf(event(0, 1), future), now))
    }
}
