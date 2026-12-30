package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ManualSettingsTest {
    @get:Rule val folder=TemporaryFolder()
    private val module="test module".toByteArray()
    private val link="Hackmera aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val initial=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY,active=3,generation=255)
    private val films=listOf(Simulation.example())
    private val edits=Preferences(raw=true,sounds=0,filters=1,photoStamp=PhotoStamp.DATE_TIME)

    private fun read(version:String=HybridKit.VERSION):Card {
        val hash=module.sha256()
        val index=ReleaseIndex("""{"v008":{"version":"$version","sha256":"$hash","previous":{}},
            "v012":{"version":"0.2.7-dev","sha256":"other","previous":{}}}""")
        return inspect(TestDrive(folder.root,false),index)
    }

    private fun boot(version:String=HybridKit.VERSION,session:String="00000017") {
        val current=CardFormat.decode(File(folder.root,ManualSettings.NAME).readBytes())
        File(folder.root,"HACKLOG.TXT").writeText("Hackmera $version v008 at 00100100\r\nLink $session.\r\n"+
            "Applied config ${current.fingerprint!!.hex8()}.\r\nReady. Films ${current.films.size}. RAW support 1.\r\n")
    }

    @Before fun setup() {
        folder.newFolder("DCIM")
        folder.newFile("HACK.BIN").writeBytes(module)
        folder.newFile("HMLINK.ID").writeText(link)
        folder.newFile(ManualSettings.NAME).writeBytes(initial.encode())
        boot()
    }

    @Test fun readOnlyExportContainsOnlyTheReviewedSettings() {
        val card=read()
        assertFalse(card.writable)
        val export=ManualSettings.prepare(card,films,edits)
        val expected=initial.revised(films,edits).encode()
        assertEquals(9504,expected.size)
        export.bytes().fill(0)
        assertArrayEquals(expected,export.bytes())
        ZipInputStream(export.zip().inputStream()).use {
            assertEquals("HACKMERA.DAT",it.nextEntry.name)
            assertArrayEquals(expected,it.readBytes())
            assertNull(it.nextEntry)
        }
        val decoded=CardFormat.decode(expected)
        assertEquals(0,decoded.active)
        assertEquals(0,decoded.generation)
        assertEquals(edits.copy(sounds=1),decoded.settings)
        assertEquals(card.index,read().index)
        assertArrayEquals(initial.encode(),File(folder.root,ManualSettings.NAME).readBytes())
    }

    @Test fun verifiedCopyAndConfirmedStartupAreSeparateEvenAcrossProcessDeath() {
        val receipt=ManualSettings.prepare(read(),films,edits).receipt()
        assertFalse(receipt.contains(link))
        val export=ManualSettings.fromReceipt(receipt)
        assertThrows(IllegalStateException::class.java) { export.verify(read()) }
        val file=File(folder.root,ManualSettings.NAME)
        file.writeBytes(export.bytes())
        val copied=read()
        assertFalse(ManualSettings.eligible(copied))
        assertEquals(ManualSettings.Verification.COPIED,export.verify(copied))
        boot(session="00000018")
        val applied=read()
        assertTrue(export.matches(applied))
        assertEquals(ManualSettings.Verification.APPLIED,export.verify(applied))
        // Same length, old inspected fingerprint, bytes replaced before the final read.
        file.writeBytes(export.bytes().also { it[it.lastIndex]=1 })
        assertThrows(IllegalStateException::class.java) { export.verify(applied) }
    }

    @Test fun checksMatchTheSelectedDriveMarkerAndBuild() {
        val card=read()
        val export=ManualSettings.prepare(card,films,edits)
        val other=object:Drive by card.drive { override val id="other" }
        assertFalse(export.matches(card.copy(drive=other)))
        boot("0.3.8-dev")
        assertFalse(export.matches(read("0.3.8-dev")))
        boot()
        val marker=File(folder.root,"HMLINK.ID")
        marker.writeText(link.dropLast(1)+"b")
        assertTrue(ManualSettings.eligible(read()))
        assertFalse(export.matches(read()))
        assertTrue(marker.delete())
        assertFalse(export.matches(read()))
        val unlinked=ManualSettings.prepare(read(),emptyList(),edits)
        assertEquals(8864,unlinked.bytes().size)
        File(folder.root,ManualSettings.NAME).writeBytes(unlinked.bytes())
        assertEquals(ManualSettings.Verification.COPIED,ManualSettings.fromReceipt(unlinked.receipt()).verify(read()))
        assertFalse(marker.exists())
    }

    @Test fun pendingConflictingAndIncompleteCardsNeverQualify() {
        val card=read()
        val export=ManualSettings.prepare(card,films,edits)
        fun blocked(c:Card) {
            assertFalse(ManualSettings.eligible(c))
            assertFalse(export.matches(c))
            assertThrows(IllegalArgumentException::class.java) { ManualSettings.prepare(c,films,edits) }
        }
        blocked(card.copy(afterRestore=true))
        blocked(card.copy(config=null))
        blocked(card.copy(software=Software(BuildFamily.LATE,HybridKit.VERSION,true)))
        for(name in listOf("JH_TEST.BIN","HMXFER.DAT","HI000001.TAG","HMN12345.MOD","HR000001.TMP",
            "HMPEND.TMP","HMPREV.TMP","HMSET0.CFG","HACK.INI","BACKUP.JSON")) {
            val file=folder.newFile(name)
            blocked(read())
            assertTrue(file.delete())
        }
        File(folder.root,"HACK.BIN").writeText("unknown")
        blocked(read())
    }

    @Test fun exportEnforcesVersionStampAndFilmLimits() {
        fun rejected(card:Card,choices:List<Simulation> = films,settings:Preferences=edits) {
            assertThrows(IllegalArgumentException::class.java) { ManualSettings.prepare(card,choices,settings) }
        }
        val card=read()
        val many=List(17) { Simulation("Test $it","test_$it") }
        rejected(card,many)
        rejected(card,films+films)
        rejected(card,settings=edits.copy(stamps=StampSettings()))
        assertEquals(16,CardFormat.decode(ManualSettings.prepare(card,many.take(16),edits).bytes()).films.size)
        val legacy=edits.copy(photoStamp=PhotoStamp.LEGACY_TIME)
        boot("0.3.0-dev")
        rejected(read("0.3.0-dev"))
        ManualSettings.prepare(read("0.3.0-dev"),films,legacy)
        boot("0.2.7-dev")
        rejected(read("0.2.7-dev"),settings=legacy)
        ManualSettings.prepare(read("0.2.7-dev"),films,Preferences())
        boot("0.2.6-dev")
        rejected(read("0.2.6-dev"),settings=Preferences())
    }

    @Test fun invalidRecordsAreRejected() {
        val valid=ManualSettings.prepare(read(),films,edits).receipt()
        for(text in listOf("",valid.dropLast(1),valid.replaceFirst("1 ","2 "),"a".repeat(13_001))) {
            assertThrows(IllegalArgumentException::class.java) { ManualSettings.fromReceipt(text) }
        }
    }
}
