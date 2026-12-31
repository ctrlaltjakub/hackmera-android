package computer.jakub.hackmera

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

@RunWith(AndroidJUnit4::class) class GalleryDatesTest {
    @get:Rule val test=createComposeRule()

    @Test fun eitherEndpointLetsYouChooseMonthFirstAndKeepTheWholeMonth() {
        val today=LocalDate.now()
        val other=today.withMonth(if(today.monthValue==2) 3 else 2).withDayOfMonth(1)
        val last=other.withDayOfMonth(other.lengthOfMonth())
        val days=mapOf<LocalDate?,Int>(today to 1,other to 3,last to 5)
        var saved by mutableStateOf("")
        test.setContent { Theme { GalleryDates(days,saved) { saved=it } } }
        fun field(name:String)=test.onNodeWithContentDescription(name)
        fun open()=field("Filter by date").performClick()
        open()
        field("From day").assertIsSelected().assert(hasStateDescription(today.dayOfMonth.toString()))
        field("To year").assert(hasStateDescription(today.year.toString()))
        test.onNodeWithText("Show 1 file").assertIsDisplayed()
        field("To month").performClick()
        val otherMonth=other.month.getDisplayName(TextStyle.FULL,Locale.getDefault())
        field(otherMonth).performScrollTo().performClick()
        field("From month").assert(hasStateDescription(otherMonth))
        field("To day").performClick()
        test.onNodeWithText("Whole month").performScrollTo().performClick()
        test.onNodeWithText("Show 8 files").performClick()
        test.runOnIdle {
            val range=DateWindow.read(saved)
            assertEquals(other,range.from?.start)
            assertEquals(last,range.to?.end)
        }
        open()
        field("From day").assert(hasStateDescription("1"))
        field("To day").assert(hasStateDescription(last.dayOfMonth.toString()))
        val second=other.plusDays(1)
        field(DatePart(second.year,second.monthValue,2).label()).performScrollTo().performClick()
        test.onNodeWithText("Show 5 files").performClick()
        test.runOnIdle { assertEquals(second,DateWindow.read(saved).from?.start) }
    }
}
