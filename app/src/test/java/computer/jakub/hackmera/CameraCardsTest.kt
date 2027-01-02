package computer.jakub.hackmera

import computer.jakub.hackmera.camera.CameraCard
import computer.jakub.hackmera.camera.CardMountHistory
import org.junit.Assert.*
import org.junit.Test

class CameraCardsTest {
    private val roots=mapOf("cardA" to "0403-0201","cardB" to "AF13-DABB","other" to "BEEF-1234")
    private val granted=setOf("cardA","cardB")
    private fun attach(volume:String,port:String="USB1",known:Set<String> = granted,readable:Set<String> = granted)=
        checkNotNull(CameraCard.match(port,volume,known,readable,roots::get))

    @Test fun onlyAnExternalVolumeRootCanBeRemembered() {
        val android="com.android.externalstorage.documents"
        assertEquals("ABCD-1234",CameraCard.rootId(android,"abCd-1234:"))
        for(folder in listOf("primary:","primary:Documents","primary:Documents/Hackmera","ABCD-1234:DCIM",
            "ABCD-1234","ABCD-1234::","ABCD-1234:../","ABCD-123Z:","ABCD-1234:/","downloads:"))
            assertNull(folder,CameraCard.rootId(android,folder))
        assertNull(CameraCard.rootId("com.other.documents","ABCD-1234:"))
        assertNull(CameraCard.rootId(null,"ABCD-1234:"))
    }

    @Test fun noGuessForAmbiguousOrUnknownStorage() {
        assertEquals("AF13-DABB",CameraCard.single(listOf("af13-dabb")))
        for(disks in listOf(emptyList(),listOf(null),listOf("0403-0201",null),
            listOf("primary"),listOf("0403-0201","0403-0201"),listOf("0403-0201","AF13-DABB")))
            assertNull(CameraCard.single(disks))
        assertNull(CameraCard.match(null,"0403-0201",granted,granted,roots::get))
        assertNull(CameraCard.match("USB1",null,granted,granted,roots::get))
    }

    @Test fun switchingCardsAndUsbPortsKeepsBothAuthorizations() {
        assertEquals("cardA",attach("0403-0201").grant)
        assertEquals("cardB",attach("af13-dabb",port="USB2").grant)
        assertEquals("cardA",attach("0403-0201",port="USB3").grant)
        assertFalse(attach("0403-0201").shouldAsk(null,false))
    }

    @Test fun missingOrUnrelatedGrantNeverOpensThePreviousDrive() {
        val different=attach("beef-1234",readable=granted+"other")
        val revoked=attach("AF13-DABB",readable=setOf("cardA"))
        val forgotten=attach("0403-0201",known=setOf("cardB"))
        for(card in listOf(different,revoked,forgotten)) {
            assertNull(card.grant)
            assertTrue(card.shouldAsk(null,false))
            assertFalse(card.shouldAsk(null,true))
        }
        assertEquals("cardB",attach("AF13-DABB",known=setOf("cardB")).grant)
    }

    @Test fun cancellationSuppressesOnlyThisAttachment() {
        val card=attach("beef-1234")
        assertTrue(card.shouldAsk(null,false))
        assertFalse(attach("BEEF-1234").shouldAsk(card.key,false))
        assertTrue(attach("BEEF-1234",port="USB2").shouldAsk(card.key,false))
        assertTrue(attach("1111-2222").shouldAsk(card.key,false))
    }

    @Test fun preexistingSdAndLingeringEjectedCardAreNeverTheNextSuggestion() {
        val history=CardMountHistory()
        assertTrue(history.accepts(true,"AAAA-BBBB",false)) // cold launch, already attached
        assertFalse(history.accepts(false,"AAAA-BBBB",false))
        assertFalse(history.accepts(true,"aaaa-bbbb",false))
        assertFalse(history.accepts(true,null,false))
        assertTrue(history.accepts(true,"0000-1111",false))
        assertTrue(history.accepts(true,"AAAA-BBBB",true)) // observed removal and return
        assertFalse(history.accepts(false,null,false))
        assertTrue(history.accepts(true,"AAAA-BBBB",false))
    }
}
