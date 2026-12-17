package app.couplespace.twogether

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecordDateTest {
    @Test fun selectedDayWinsOverUploadDate() {
        assertEquals(LocalDate.of(2024,2,29),journalDay("2024-02-29","2026-05-25 19:35:00.000Z"))
    }

    @Test fun oldAndMalformedEntriesUseLocalCreationDate() {
        val created = "2026-05-24 20:00:00.000Z"
        val local = recordCreatedAt(created)!!.toLocalDate()
        assertEquals(local, journalDay("",created))
        assertEquals(local, journalDay("2026-02-30",created))
        assertNull(journalDay("",""))
    }

    @Test fun recordsHaveOneNavigationLevel() {
        assertEquals(listOf("日记","图库","精选集","特别日"),RecordTab.entries.map { it.label })
    }
}
