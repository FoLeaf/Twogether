package app.couplespace.twogether

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class WidgetContentTest {
    private val today = LocalDate.of(2026, 12, 13)
    private val event = WidgetDay("event:sea", "一起去看海", today, today.plusDays(2))
    private val anniversary = WidgetDay("date:first", "初次约会", today, firstYear = 2024)

    @Test fun calendarStagesUseWholeDaysAndDoNotLoopOneOffEvents() {
        assertEquals("还有 6 天", event.stage(today.minusDays(6)))
        assertEquals("明天见", event.stage(today.minusDays(1)))
        assertEquals("就在今天", event.stage(today))
        assertEquals("进行中", event.stage(today.plusDays(2)))
        assertEquals("昨天", event.stage(today.plusDays(3)))
        assertEquals("已过去 2 天", event.stage(today.plusDays(4)))
        assertEquals("2周年快乐", anniversary.stage(today))
        assertEquals("就在今天", anniversary.copy(firstYear = 2026).stage(today))
    }

    @Test fun choicesRespectPinsAndDeletedDates() {
        val next = WidgetDay("event:train", "接站", today.plusDays(1))
        val items = listOf(anniversary, event, next)
        assertEquals(anniversary, widgetDayChoice(items, true, "", today))
        assertEquals(event, widgetDayChoice(items, false, "", today))
        assertEquals(next, widgetDayChoice(items, false, next.key, today))
        assertNull(widgetDayChoice(items, false, "event:deleted", today))
        assertNull(widgetDayChoice(items, false, anniversary.key, today))
        assertNull(widgetDayChoice(items, false, "", today.plusDays(4)))
        assertEquals(event, widgetDayChoice(items, false, event.key, today.plusDays(4)))
    }

    @Test fun yesterdayIsShownForOneDayUnlessThereIsAnEventToday() {
        val year = WidgetDay("date:new", "跨年", LocalDate.of(2027, 12, 31), firstYear = 2024)
        assertEquals(2, year.yearsYesterday(LocalDate.of(2027, 1, 1)))
        assertNull(year.yearsYesterday(LocalDate.of(2027, 1, 2)))
        val leap = year.copy(anniversaryDate = java.time.MonthDay.of(2, 29))
        assertEquals(4, leap.yearsYesterday(LocalDate.of(2028, 3, 1)))
        val next = WidgetDay("event:new", "新约定", today.plusDays(5))
        assertEquals(event, widgetDayChoice(listOf(next, event), false, "", today.plusDays(3)))
        assertEquals(next, widgetDayChoice(listOf(next, event), false, "", today.plusDays(4)))
    }

    @Test fun startDayIsDayOne() {
        assertEquals(1L, relationshipDays(today, today))
        assertEquals(528L, relationshipDays(LocalDate.of(2025, 7, 4), today))
    }
}
