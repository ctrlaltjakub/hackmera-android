package computer.jakub.hackmera

import computer.jakub.hackmera.ui.DatePart
import computer.jakub.hackmera.ui.DateWindow
import computer.jakub.hackmera.ui.DateField
import computer.jakub.hackmera.ui.ShortDate
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class DateWindowTest {
    @Test fun phoneDatePatternSetsTheTappableOrderAndSeparators() {
        val date=LocalDate.of(2026,3,7)
        fun text(pattern:String?):String {
            val format=ShortDate(pattern,Locale.US)
            return format.order.mapIndexed { i,f ->
                format.number(date,f)+format.separators.getOrElse(i) { "" }
            }.joinToString("")
        }
        assertEquals("07.03.26",text(null))
        assertEquals("07.03.26",text("unrecognized"))
        assertEquals("07.03.2026",text("dd.MM.yyyy"))
        assertEquals("3/7/26",text("M/d/yy"))
        assertEquals("2026-03-07",text("y-MM-dd"))
    }

    @Test fun pickerOpensAtTodayAndEveryFieldCanBeEditedIndependently() {
        val today=LocalDate.of(2024,1,31)
        val initial=DateWindow().startingToday(today)
        assertTrue(initial.includes(today))
        assertFalse(initial.includes(today.minusDays(1)))
        for(side in listOf(false,true)) {
            val feb=initial.changeField(side,DateField.MONTH,2,today)
            assertEquals(DatePart(2024,2,29),feb.from)
            assertEquals(feb.from,feb.to)
            val next=feb.changeField(side,DateField.YEAR,2025,today)
            assertEquals(DatePart(2025,2,28),next.to)
            assertEquals(next.from,next.to)
            val fixed=next.changeField(false,DateField.DAY,3,today).changeField(true,DateField.DAY,18,today)
            assertEquals(DatePart(2025,2,3),fixed.from)
            assertEquals(DatePart(2025,2,18),fixed.to)
            assertEquals(fixed,DateWindow.read(fixed.encode()).startingToday(today))
        }
    }

    @Test fun eitherEndCanStartAndTheOtherMirrorsUntilEdited() {
        for(end in listOf(true,false)) {
            var range=DateWindow()
            for(part in listOf(DatePart(2024),DatePart(2024,2),DatePart(2024,2,29))) {
                range=DateWindow.read(range.choose(end,part).encode())
                assertEquals(part,range.from)
                assertEquals(part,range.to)
                assertTrue(range.includes(part.start))
                assertTrue(range.includes(part.end))
                assertFalse(range.includes(part.start.minusDays(1)))
                assertFalse(range.includes(part.end.plusDays(1)))
                assertFalse(range.includes(null))
            }
            val other=DatePart(if(end)2023 else 2025,11)
            range=range.choose(!end,other).choose(end,DatePart(2024,1))
            assertTrue(range.valid)
            assertEquals(other,if(end)range.from else range.to)
        }
    }

    @Test fun datesSpanAcrossNewYearAndRejectBackwardsIntervals() {
        val window=DateWindow().choose(true,DatePart(2026,1)).choose(false,DatePart(2025,11,30))
        assertTrue(window.valid)
        assertTrue(window.includes(LocalDate.of(2026,1,31)))
        assertTrue(window.includes(LocalDate.of(2025,12,25)))
        assertFalse(window.includes(LocalDate.of(2025,11,29)))
        assertFalse(window.choose(true,DatePart(2024)).valid)
    }

    @Test fun unknownOnlyAndUnfilteredSurviveRecreation() {
        val unknown=DateWindow.read("undated")
        assertTrue(unknown.includes(null))
        assertFalse(unknown.includes(LocalDate.of(2023,1,1)))
        assertFalse(unknown.choose(false,DatePart(2023)).unknown)
        assertTrue(DateWindow.read("").includes(null))
        assertTrue(DateWindow.read("").includes(LocalDate.of(2023,1,1)))
    }
}
