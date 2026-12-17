package app.couplespace.twogether

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class PeriodGardenTest {
    private val start = LocalDate.of(2026, 12, 3)
    private fun entry(offset: Long, length: Long? = 5) =
        CycleEntry("entry$offset", start.plusDays(offset), length?.let { start.plusDays(offset + it - 1) }, length == null)

    @Test fun v5DatesUseInclusiveDayOneAndSeparatePointFromRange() {
        val result = projectPeriod(listOf(entry(-57), entry(-28), entry(0), entry(-85)), start.plusDays(11))!!
        assertEquals(listOf(28, 29, 28), result.intervals)
        val f = result.forecast!!
        assertEquals(LocalDate.of(2026, 12, 31), f.start)
        assertEquals(LocalDate.of(2027, 1, 4), f.end)
        assertEquals(LocalDate.of(2026, 12, 16), f.ovulation)
        assertEquals(LocalDate.of(2026, 12, 15)..LocalDate.of(2026, 12, 21), f.window)
        assertEquals(PeriodMark.NONE, f.mark(start.plusDays(11)))
        assertEquals(PeriodMark.WINDOW, f.mark(start.plusDays(18)))
        assertEquals(PeriodMark.NONE, f.mark(start.plusDays(19)))
        assertEquals(PeriodMark.NONE, f.mark(f.end.plusDays(1)))
    }

    @Test fun firstRecordUsesExplicitFallbackWithoutInventingAnEnd() {
        assertNull(projectPeriod(emptyList(), start))
        val initial = projectPeriod(listOf(entry(0, null)), start)!!
        assertEquals(initial.forecast!!.start, initial.forecast.end)
        assertEquals(start.plusDays(28), initial.forecast.start)
        val second = projectPeriod(listOf(entry(-31, 4), entry(0, 5)), start)!!.forecast!!
        assertEquals(start.plusDays(31), second.start)
        assertEquals(5, second.duration)
        assertNull(projectPeriod(listOf(entry(0), entry(-45)), start)!!.forecast)
        assertNull(projectPeriod(listOf(entry(0, null).copy(endUnknown = false)), start.plusDays(28))!!.forecast)
    }

    @Test fun projectionUsesOnlySixRecentIntervalsAndSkipsOutliersWithoutBridging() {
        val history = listOf(0L,-30,-89,-120,-150,-178,-206,-227).map { entry(it) }
        val result = projectPeriod(history, start)!!
        assertTrue(result.excluded)
        assertEquals(listOf(30,31,30,28,28), result.intervals)
        assertEquals(start.plusDays(30), result.forecast!!.start)
        assertNull(PeriodForecast(start.plusDays(40), 5, start).window)
    }

    @Test fun everyMonthHasOneSelectablePetalPerDayAndClampsNavigation() {
        for (month in listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 11), YearMonth.of(2027, 2), YearMonth.of(2028, 2))) {
            assertNull(petalDate(month, 0f, 0f))
            assertNull(petalDate(month, 200f, 200f))
            assertEquals(month.atEndOfMonth(), month.preferredDay(31))
            for (i in 0 until month.lengthOfMonth()) {
                val angle = 2 * Math.PI * i / month.lengthOfMonth()
                assertEquals(month.atDay(i+1), petalDate(month, (149 * kotlin.math.sin(angle)).toFloat(), (-149 * kotlin.math.cos(angle)).toFloat()))
            }
        }
    }

    @Test fun calendarEstimatesOnlyWithinRecordedCyclesAndOneForecast() {
        val jan = LocalDate.of(2026, 1, 1)
        val dates = CalendarPeriods(listOf(jan.plusDays(28)..jan.plusDays(32), jan..jan.plusDays(4)),
            jan.plusDays(56)..jan.plusDays(60))
        assertEquals(PeriodMark.ACTUAL, dates.mark(jan))
        assertEquals("", dates.label(jan.plusDays(6)))
        assertEquals(PeriodMark.NONE, dates.mark(jan.plusDays(8)))
        assertEquals(PeriodMark.WINDOW, dates.mark(jan.plusDays(12)))
        assertEquals(PeriodMark.OVULATION, dates.mark(jan.plusDays(13)))
        assertEquals("预计排卵期", dates.label(jan.plusDays(14)))
        assertEquals(PeriodMark.OVULATION, dates.mark(jan.plusDays(41)))
        assertEquals(PeriodMark.EXPECTED, dates.mark(jan.plusDays(56)))
        assertEquals("", dates.label(jan.minusDays(1)))
        assertEquals("", dates.label(jan.plusDays(61)))
        assertEquals("", CalendarPeriods(emptyList(), null).label(jan))
        val gap = CalendarPeriods(listOf(jan..jan.plusDays(4)), jan.plusDays(90)..jan.plusDays(94))
        assertEquals("", gap.label(jan.plusDays(75)))
        val ongoing = CalendarPeriods(listOf(jan..jan), jan.plusDays(28)..jan.plusDays(32),
            jan.plusDays(1)..jan.plusDays(9))
        assertEquals(PeriodMark.PENDING, ongoing.mark(jan.plusDays(8)))
        assertEquals(listOf("最近" to jan, "预计" to jan.plusDays(28)), ongoing.starts)
    }

    @Test fun monthLegendOnlyContainsVisibleDatesAndCyclesThroughMatches() {
        val jan = LocalDate.of(2026, 1, 1)
        val hidden = CalendarPeriods(emptyList(), null)
        val shared = CalendarPeriods(listOf(jan..jan.plusDays(4)), jan.plusDays(28)..jan.plusDays(32))
        val events = setOf(jan, jan.plusDays(13), jan.plusMonths(1))
        fun month(partner: CalendarPeriods) = calendarLegend(YearMonth.from(jan), hidden, partner, events, setOf(jan))
        val legend = month(shared)
        assertEquals(listOf(jan), legend[CalendarSymbol.SPECIAL])
        assertEquals(listOf(jan,jan.plusDays(13)), legend[CalendarSymbol.EVENT])
        assertEquals(listOf(jan.plusDays(13)), legend[CalendarSymbol.OVULATION])
        assertEquals(6, legend.getValue(CalendarSymbol.WINDOW).size)
        assertEquals(3, legend.getValue(CalendarSymbol.EXPECTED).size)
        assertEquals(jan.plusDays(13), nextMarkedDate(legend.getValue(CalendarSymbol.EVENT), jan))
        assertEquals(jan, nextMarkedDate(legend.getValue(CalendarSymbol.EVENT), jan.plusDays(13)))
        assertEquals(setOf(CalendarSymbol.SPECIAL, CalendarSymbol.EVENT), month(hidden).keys)
        assertTrue(calendarLegend(YearMonth.from(jan),hidden,hidden,emptySet(),emptySet()).isEmpty())
    }

    @Test fun dailyFieldsRespectExistingValues() {
        assertEquals(listOf("pain", "mood"), periodQuickFields(false, ""))
        assertEquals(listOf("flow", "pain", "mood"), periodQuickFields(true, ""))
        assertEquals(periodQuickFields(true, ""), periodQuickFields(false, "旧记录"))
    }

    @Test fun patchKeepsUntouchedLegacyAndHiddenFields() {
        val old = mapOf("flow" to "旧记录", "performance" to "非常棒", "mood" to "难过")
        val edited = old + mapOf("mood" to "", "pain" to "不痛", "day" to "ignored")
        assertEquals(mapOf("mood" to "", "pain" to "不痛"), periodChanges(old, edited))
        assertTrue(periodChanges(old, old).isEmpty())
    }

    @Test fun weekCrossingTheYearKeepsPendingDaysSeparateFromRecordedDays() {
        val start = LocalDate.of(2026, 12, 31)
        val end = start.plusDays(2)
        val entries = listOf(CycleEntry("id", start, null, false))
        val days = recordedDays(YearMonth.from(start), entries) + recordedDays(YearMonth.from(end), entries)
        val pending = start.plusDays(1)..end
        val forecast = PeriodForecast(end, 5)
        assertEquals(PeriodMark.ACTUAL, calendarMark(start, days, pending, forecast))
        assertEquals(PeriodMark.PENDING, calendarMark(end, days, pending, forecast))
        assertEquals(PeriodMark.EXPECTED, calendarMark(end.plusDays(1), days, pending, forecast))
        assertEquals(PeriodMark.OVULATION, calendarMark(end.minusDays(15), days, pending, forecast))
    }
}
