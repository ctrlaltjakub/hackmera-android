package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import java.io.File
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RestoreHistoryTest {
    @get:Rule val folder=TemporaryFolder()
    private val dir get()=File(folder.root,"returned")
    private val history get()=RestoreHistory(dir)
    private val a="Hackmera 12345678-9abc-4def-89ab-cdef12345678"
    private val b="Hackmera 23456789-abcd-4ef0-9abc-def012345678"
    private val oldLog="Hackmera 0.3.2-dev v008 at 00100100\r\nReady. Films 1.\r\n"

    private fun card(uri:String,link:String?=null,log:String=oldLog):Card {
        val drive=object:Drive by TestDrive(folder.newFolder(),false) {
            override val id="content://private-drive/$uri"
            override fun children(folder:Entry?):List<Entry> = error("Unexpected drive access")
            override fun open(file:Entry):InputStream = error("Unexpected file access")
        }
        return Card(drive,emptyMap(),null,log,Software(BuildFamily.EARLY,HybridKit.VERSION,true),
            link,null,null,null)
    }

    @Test fun survivesRestartAndStaleOrMissingCardFiles() {
        val restored=card("first",a)
        assertFalse(history.applies(restored))
        assertFalse(dir.exists())
        history.remember(restored)
        history.remember(card("first",a))
        assertTrue(history.applies(card("first",a)))
        assertTrue(history.applies(card("first",null,"")))
        assertTrue(history.applies(card("first",b,"new log")))
        assertTrue(history.applies(card("reselected",a)))
        assertFalse(history.applies(card("other",b)))
        assertFalse(history.applies(card("other",null)))
        val file=dir.listFiles()!!.single()
        val text=file.name+file.readText()
        assertFalse(text.contains(restored.drive.id) || text.contains(a) || text.contains(oldLog))
        // A cloned HMLINK.ID cannot retire the original drive's warning.
        assertFalse(history.retire(card("reselected",a)))
        assertTrue(history.applies(restored))
        assertTrue(history.retire(restored))
        assertFalse(history.applies(restored))
        assertTrue(dir.listFiles()!!.any { it.extension=="confirmed" })
        history.remember(restored)
        assertTrue(history.applies(restored))
        assertTrue(history.retire(restored))
        assertFalse(history.applies(restored))
    }

    @Test fun missingOrInvalidLinksNeverMatchUnrelatedDrives() {
        history.remember(card("one"))
        history.remember(card("two","bad"))
        assertTrue(history.applies(card("one",a)))
        assertTrue(history.applies(card("two")))
        assertFalse(history.applies(card("three")))
        assertFalse(history.applies(card("three","bad")))
        assertFalse(history.retire(card("one",a)))
        assertTrue(history.applies(card("one")))
        assertTrue(history.retire(card("one")))
        assertFalse(history.applies(card("one")))
        assertTrue(history.applies(card("two")))
    }

    @Test fun conflictingEvidenceCannotForgetTwoCards() {
        history.remember(card("one",a))
        history.remember(card("two",b))
        assertFalse(history.retire(card("one",b)))
        assertTrue(history.applies(card("one",a)))
        assertTrue(history.applies(card("two",b)))
        assertFalse(history.retire(card("one")))
        assertTrue(history.applies(card("one",a)))
        assertTrue(history.retire(card("one",a)))
        assertFalse(history.applies(card("one",a)))
        assertTrue(history.applies(card("two",b)))
    }

    @Test fun theSameMarkerOnTwoDrivesIsAmbiguousEvenWithOneExactMatch() {
        val first=card("first",a)
        val second=card("second",a)
        history.remember(first)
        history.remember(second)
        assertFalse(history.retire(first))
        assertFalse(history.retire(second))
        assertTrue(history.applies(first))
        assertTrue(history.applies(second))
    }

    @Test fun damagedHistoryBlocksChangesAndAnInterruptedSaveKeepsEarlierReceipts() {
        val existing=card("one",a)
        val next=card("two",b)
        history.remember(existing)
        val committed=dir.listFiles()!!.single()
        File(dir,"saving-interrupted.part").writeText("partial")
        assertTrue(history.applies(existing))
        assertFalse(history.applies(next))
        committed.writeText("")
        assertTrue(history.applies(existing))
        assertThrows(IllegalStateException::class.java) { history.remember(existing) }
        assertThrows(IllegalStateException::class.java) { history.retire(existing) }
        assertTrue(committed.exists())
    }
}
