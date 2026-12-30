package computer.jakub.hackmera

import computer.jakub.hackmera.ui.DatePart
import computer.jakub.hackmera.ui.DateWindow
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DateWindowTest {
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
