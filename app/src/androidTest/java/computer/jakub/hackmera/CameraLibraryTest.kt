package computer.jakub.hackmera

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.StudioFormat
import androidx.compose.foundation.layout.Column
import computer.jakub.hackmera.ui.FilmLibrary
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class CameraLibraryTest {
    @get:Rule val test=createComposeRule()
    private val source=Simulation.example().copy(name="Été")
    private var active:Simulation?=null

    @Test fun filmSwitchesReflectPendingOrderLimitAndDisconnectWithoutOpeningTheEditor() {
        val extra=Simulation("Summer")
        val cameraFilms=listOf(source)+List(15) { Simulation("Roll $it") }
        var selected by mutableStateOf<List<Simulation>?>(cameraFilms)
        var editable by mutableStateOf(true)
        test.setContent { Theme { Column {
            FilmLibrary(phone=listOf(source,extra)+cameraFilms.drop(1),currentId=source.id,
                camera=selected,canChoose=editable,changed=selected!=cameraFilms,canExport=true,
                open={active=it},
                toggle={ item,on -> selected=if(on) selected!!+item else selected!!-item },
                move={ item,delta ->
                    selected=selected!!.toMutableList().apply {
                        val old=indexOf(item)
                        add(old+delta,removeAt(old))
                    }
                },
                edit={fail()},duplicate={fail()},
                export={_,_->fail("Unexpected export")},remove={fail("Unexpected delete")})
        } } }
        val first=test.onNodeWithContentDescription("Use ${source.name} on camera")
        val second=test.onNodeWithContentDescription("Use ${extra.name} on camera")
        test.onNodeWithText("16 / 16 on camera").assertExists()
        second.assertIsOff().assertIsNotEnabled()
        first.assertIsOn().performClick()
        test.onNodeWithText("15 / 16 selected for camera").assertExists()
        second.assertIsEnabled().performClick()
        second.assertIsOn()
        first.assertIsOff().assertIsNotEnabled()
        test.onNodeWithContentDescription("More options for ${extra.name}").performClick()
        test.onNodeWithText("Move down on camera").assertDoesNotExist()
        test.onNodeWithText("Move up on camera").performClick()
        test.runOnIdle {
            assertEquals(extra,selected!![14])
            assertNull(active)
            editable=false
        }
        second.assertIsNotEnabled()
        test.runOnIdle { selected=null }
        first.assertDoesNotExist()
        second.assertDoesNotExist()
        test.onNodeWithText("Connect your camera",substring=true).assertExists()
        test.onNodeWithText(extra.name).performClick()
        test.runOnIdle { assertSame(extra,active) }
    }

    @Test fun overflowTargetsOnlyTheTappedPhoneFilmAndRemainsAvailableOffline() {
        val other=Simulation("Moon")
        var saved:Pair<Simulation,StudioFormat>?=null
        var removed:Simulation?=null
        var edited:Simulation?=null
        var duplicated:Simulation?=null
        test.setContent { Theme {
            FilmLibrary(phone=listOf(source,other),currentId=source.id,camera=null,
                canChoose=false,changed=false,canExport=true,
                open={active=it},toggle={_,_->fail()},move={_,_->fail()},
                edit={edited=it},duplicate={duplicated=it},
                export={item,format->saved=item to format},remove={removed=it})
        } }
        val menu=test.onNodeWithContentDescription("More options for Moon")
        test.onNodeWithText("Export PNG").assertDoesNotExist()
        menu.performClick()
        test.onNodeWithText("Edit name and icon").performClick()
        test.runOnIdle { assertSame(other,edited);assertNull(active) }
        menu.performClick()
        test.onNodeWithText("Duplicate").performClick()
        test.runOnIdle { assertSame(other,duplicated);assertNull(active) }
        menu.performClick()
        test.onNodeWithText("Export PNG").performClick()
        test.runOnIdle { assertEquals(other to StudioFormat.PNG,saved);assertNull(active) }
        menu.performClick()
        test.onNodeWithText("Back up as JSON").performClick()
        test.runOnIdle { assertEquals(other to StudioFormat.JSON,saved) }
        menu.performClick()
        test.onNodeWithText("Delete simulation").performClick()
        test.runOnIdle { assertEquals(other,removed);assertNull(active) }
    }

    @Test fun busyLibraryCannotModifyAnAttachedCameraOrDeleteALinkedFilm() {
        test.setContent { Theme {
            FilmLibrary(phone=listOf(source),currentId=source.id,camera=listOf(source),
                canChoose=false,changed=false,canExport=false,
                open={active=it},toggle={_,_->fail()},move={_,_->fail()},
                edit={fail()},duplicate={fail()},export={_,_->fail()},remove={fail()})
        } }
        test.onNodeWithContentDescription("Use ${source.name} on camera").assertIsNotEnabled()
        test.onNodeWithContentDescription("More options for ${source.name}").performClick()
        test.onNodeWithText("Edit name and icon").assertIsNotEnabled()
        test.onNodeWithText("Duplicate").assertIsNotEnabled()
        test.onNodeWithText("Delete simulation").assertIsNotEnabled()
        test.onNodeWithText("Export PNG").assertIsNotEnabled()
    }
}
