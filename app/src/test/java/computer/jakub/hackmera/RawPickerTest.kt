package computer.jakub.hackmera

import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.ImportStatus
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.RawChoice
import computer.jakub.hackmera.ui.RawChoices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RawPickerTest {
    @get:Rule val folder=TemporaryFolder()
    private val hash="a".repeat(64)
    private val phone=Item(Entry("RAW/PICT0001.DNG","phone",1024,30),digest=hash)
    private val card=Item(Entry("RAW/PICT0001.DNG","camera",1024,30))
    private val renamed=Item(Entry("RAW/PICT0023.DNG","different number",1024,60))
    private val jpeg=Item(Entry("DCIM/PICT0001.JPG","jpeg",1024,40))
    private val video=Item(Entry("DCIM/MOV0002.AVI","video",1234567,60))

    @Test fun galleryMatcherUsesRealBytesOverNamesAndDates() = runBlocking {
        val original=ByteArray(1024) { (it%197).toByte() }
        val different=original.copyOf().apply { this[lastIndex]=1 }
        val saved=phone.copy(local=folder.newFile().apply { writeBytes(original) },digest=original.sha256())
        val reused=card.copy(local=folder.newFile().apply { writeBytes(different) })
        val duplicate=renamed.copy(local=folder.newFile().apply { writeBytes(original) })
        val choices=RawChoices(listOf(saved),listOf(reused,duplicate))
        ImportStatus().copies(choices.pending,listOf(saved),{ true },choices::checked)
        assertEquals(setOf(RawChoice(saved,"Both"),RawChoice(reused,"Camera")),choices.rows(true).toSet())
    }

    @Test fun matchingRawShowsJustOneLocalChoiceEvenWhenRenumbered() {
        val choices=RawChoices(listOf(phone,jpeg),listOf(renamed,jpeg,video))
        assertEquals(listOf(renamed),choices.pending)
        assertEquals(listOf(RawChoice(phone,"Phone")),choices.rows(false))
        choices.checked(renamed,hash,phone)
        assertEquals(listOf(RawChoice(phone,"Both")),choices.rows(true))
    }

    @Test fun sameNumberDateAndLengthDoNotMergeDifferentPhotos() {
        val choices=RawChoices(listOf(phone),listOf(card,renamed))
        choices.checked(card,"b".repeat(64),null)
        choices.checked(renamed,hash,phone)
        assertEquals(setOf(RawChoice(phone,"Both"),RawChoice(card,"Camera")),choices.rows(true).toSet())
    }

    @Test fun unresolvedOrFailedMatchesNeverHideAnOriginalAfterScanning() {
        val choices=RawChoices(listOf(phone),listOf(renamed,card))
        choices.checked(card,"",null)
        assertEquals(2,choices.rows(false).size)
        val rows=choices.rows(true)
        assertEquals(renamed,rows.first().item)
        assertEquals(setOf(phone,renamed,card),rows.map { it.item }.toSet())
        assertFalse(rows.any { it.location=="Both" })
    }

    @Test fun eachLocationCanWorkIndependentlyAndUnrelatedMediaNeedsNoScan() {
        val offline=RawChoices(listOf(phone,phone.copy(source="other"),video),emptyList())
        assertTrue(offline.pending.isEmpty())
        assertEquals(listOf(RawChoice(phone,"Phone")),offline.rows(true))
        val connected=RawChoices(listOf(jpeg),listOf(jpeg,video,card))
        assertTrue(connected.pending.isEmpty())
        assertEquals(listOf(RawChoice(card,"Camera")),connected.rows(false))
    }
}
