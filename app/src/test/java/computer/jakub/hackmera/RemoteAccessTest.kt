package computer.jakub.hackmera

import computer.jakub.hackmera.camera.RemoteAccess
import computer.jakub.hackmera.camera.RemoteAccess.Action.*
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteAccessTest {
    @Test fun changingUsbAttachmentsDoesNotStopThisCamera() {
        val link=RemoteAccess()
        assertEquals(ASK,link.select("A",false))
        assertEquals(OPEN,link.select("A",true))
        assertEquals(KEEP,link.select("A",true))
        assertEquals(UNAVAILABLE,link.select(null,false))
        assertEquals(ASK,link.select("A",false))
        assertEquals(OPEN,link.select("A",true))
        assertEquals(ASK,link.select("B",false))
        assertEquals(OPEN,link.select("B",true))
        link.stopped()
        assertEquals(OPEN,link.select("B",true))
    }

    @Test fun denialDoesNotRepromptUntilRetryOrNewAttachment() {
        val link=RemoteAccess()
        assertEquals(ASK,link.select("A",false))
        link.stopped()
        assertEquals(RETRY,link.select("A",false))
        assertEquals(ASK,link.select("A",false,retry=true))
        assertEquals(RETRY,link.select("A",false))
        assertEquals(ASK,link.select("B",false))
    }
}
