package computer.jakub.hackmera

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.originals
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

@RunWith(AndroidJUnit4::class) class CameraSettingsTest {
    @get:Rule val test=createComposeRule()
    private val hybrid=Software(BuildFamily.EARLY,HybridKit.VERSION,true)
    private var draft by mutableStateOf(Preferences())
    private var software by mutableStateOf<Software?>(hybrid)

    private fun stamp(live:Int?=null,startup:Int?=null) {
        val clock=LocalDateTime.of(2028,2,29,8,7,6)
        test.setContent {
            Theme { Page { PhotoStampSettings(software,draft,live,clock,startup) { draft=it } } }
        }
    }

    @Test fun offlinePreviewOnlyOffersHybridControls() {
        software=null
        stamp()
        test.onNodeWithText("Preview only",substring=true).assertExists()
        test.onNodeWithText("Off").assertIsSelected()
        test.onNodeWithText("Date + time").performScrollTo().performClick()
        test.onNodeWithText("Date + time").assertIsSelected()
        test.onNodeWithText("Video timestamp").assertDoesNotExist()
        test.onNodeWithText("Date order").assertDoesNotExist()
        test.runOnIdle {
            assertEquals(PhotoStamp.DATE_TIME,draft.photoStamp)
            assertNull(draft.stamps)
        }
    }

    @Test fun startupModeIsShownWithoutChangingTheInheritedSwitch() {
        stamp(startup=1)
        test.onNodeWithText("At startup · Date").assertExists()
        test.onNodeWithText("Date").assertIsSelected()
        test.runOnIdle { assertEquals(PhotoStamp.CAMERA,draft.photoStamp) }
        test.onNodeWithText("Date + time").performScrollTo().performClick()
        test.runOnIdle { assertEquals(PhotoStamp.DATE_TIME,draft.photoStamp) }
    }

    @Test fun liveModeAndDraftAreDistinctAndAllThreeModesRoundTrip() {
        stamp(2,startup=1)
        test.onNodeWithText("At startup",substring=true).assertDoesNotExist()
        test.onNodeWithText("Date + time").assertIsSelected()
        test.onNodeWithText("Example · 2028-02-29 08:07:06").assertExists()
        val card=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY)
        for((name,mode) in listOf("Off" to PhotoStamp.OFF,"Date" to PhotoStamp.DATE,"Date + time" to PhotoStamp.DATE_TIME)) {
            test.onNodeWithText(name).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
            test.onNodeWithText(name).assertIsSelected()
            test.onNodeWithText("At USB connection · Date + time").assertExists()
            test.runOnIdle {
                val bytes=card.revised(emptyList(),draft).encode()
                assertEquals(mode.code,bytes[23].toInt())
                assertEquals(mode,CardFormat.decode(bytes).settings.photoStamp)
            }
        }
    }

    @Test fun inheritedDateSwitchIsNotReportedAsOff() {
        stamp()
        test.onNodeWithText("Photo Date switch",substring=true).assertExists()
        for(name in listOf("Off","Date","Date + time")) test.onNodeWithText(name).assertIsNotSelected()
        test.runOnIdle { assertEquals(Preferences(),draft) }
    }

    @Test fun legacyFirmwareKeepsItsOwnSupportedModes() {
        software=hybrid.copy(version="0.3.0-dev")
        stamp()
        val control=test.onNodeWithText("Add time to date")
        control.assertIsOff().performClick()
        control.assertIsOn()
        test.runOnIdle {
            assertEquals(PhotoStamp.LEGACY_TIME,draft.photoStamp)
            software=hybrid.copy(version="0.2.7-dev")
        }
        control.assertDoesNotExist()
        test.onNodeWithText("Date + time").assertDoesNotExist()
        test.onNodeWithText("use Photo Date",substring=true).assertExists()
    }

    @Test fun independentCameraKeepsItsVideoAndDateOrderControls() {
        software=Software(BuildFamily.UNSPECIFIED,"1.4.2",false)
        draft=Preferences(stamps=StampSettings(2,true,1))
        stamp()
        test.onNodeWithText("Video timestamp").performScrollTo().assertIsOn().performClick()
        test.onNodeWithText("M–D–Y").performScrollTo().performClick()
        test.runOnIdle {
            assertEquals(PhotoStamp.CAMERA,draft.photoStamp)
            assertEquals(StampSettings(2,false,2),draft.stamps)
        }
    }

    @Test fun hidingRememberedFilterFallsBackToNormalAndPreservesStamp() {
        draft=Preferences(photoStamp=PhotoStamp.DATE_TIME)
        val card=CardFormat(emptyList(),draft,BuildFamily.EARLY,active=2)
        test.setContent { Theme { Page { OriginalFilters(draft,card.active) { draft=it } } } }
        test.onNodeWithText("Original filters").performClick()
        test.onNodeWithText("Normal").assertIsOn().assertIsNotEnabled()
        test.onNodeWithText("Cool").performScrollTo().assertIsOn().performClick()
        test.onNodeWithText("Normal will replace Cool",substring=true).assertExists()
        test.onNodeWithText("11 of 12 enabled").assertExists()
        test.runOnIdle {
            val revised=CardFormat.decode(card.revised(emptyList(),draft).encode())
            assertEquals(0,revised.active)
            assertEquals(4095-4,revised.settings.filters)
            assertEquals(PhotoStamp.DATE_TIME,revised.settings.photoStamp)
        }
        test.onNodeWithText("Normal only").performScrollTo().performClick()
        for(name in originals.drop(1)) test.onNodeWithText(name).assertIsOff()
        test.onNodeWithText("Normal").assertIsOn().assertIsNotEnabled()
        test.onNodeWithText("Show all").performScrollTo().performClick()
        test.onNodeWithText("Normal will replace Cool",substring=true).assertDoesNotExist()
        for(name in originals) test.onNodeWithText(name).assertIsOn()
    }

    @Test fun rollbackOnlyOffersAnExplicitDraftWithoutReplacingUnsyncedEdits() {
        val retry=Preferences(raw=true)
        var warning by mutableStateOf<SyncReview?>(SyncReview(SyncReview.Issue.PREVIOUS,retry))
        var ready by mutableStateOf(false)
        test.setContent {
            Theme { Panel(background=Ink) {
                warning?.let { review ->
                    SyncWarning(review,draft==Preferences(),ready) { load ->
                        if(load) draft=checkNotNull(review.draft) else warning=null
                    }
                }
            } }
        }
        val load=test.onNodeWithText("Load preferences for review")
        test.onNodeWithText("before your last sync",substring=true).assertExists()
        load.assertIsNotEnabled()
        test.runOnIdle { ready=true;draft=Preferences(start=1) }
        load.assertDoesNotExist()
        test.runOnIdle { draft=Preferences() }
        load.performClick()
        test.runOnIdle { assertEquals(retry,draft) }
        load.assertDoesNotExist()
        test.onNodeWithText("Dismiss sync warning").performClick()
        test.onNodeWithText("before your last sync",substring=true).assertDoesNotExist()
        test.runOnIdle { assertEquals(retry,draft) }
    }

    @Test fun discardNeedsConfirmationAndIsBoundToOneCard() {
        val base=Preferences()
        var card by mutableIntStateOf(1)
        draft=base.copy(photoStamp=PhotoStamp.DATE_TIME,filters=4093)
        test.setContent {
            Theme { Panel(background=Ink) { PendingSettings(card,base,draft,true) { draft=it } } }
        }
        test.onNodeWithText("2 unsynced settings",substring=true).assertExists()
        val discard=test.onNodeWithText("Discard settings edits")
        discard.performClick()
        test.onNodeWithText("Keep editing").performClick()
        test.runOnIdle { assertNotEquals(base,draft) }
        discard.performClick()
        test.runOnIdle { card=2 }
        test.onNodeWithText("Discard edits").assertDoesNotExist()
        discard.performClick()
        test.onNodeWithText("Discard edits").performClick()
        discard.assertDoesNotExist()
        test.runOnIdle { assertEquals(base,draft) }
    }
}
