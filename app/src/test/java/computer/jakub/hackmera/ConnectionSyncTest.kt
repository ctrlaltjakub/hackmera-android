package computer.jakub.hackmera

import computer.jakub.hackmera.ConnectionSync.Action
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.media.AutoImports
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.items
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FilterInputStream
import java.io.InputStream

class ConnectionSyncTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
    private val skipped=mutableMapOf<String,Long>()
    private fun imports()=AutoImports({ skipped.toMap() }) { skipped.putAll(it);true }

    @Test fun noActionsUntilOptedInAndOncePerAttachmentEvenWithRepeatedEvents() {
        val tasks=ConnectionSync()
        fun next(ready:Boolean=true,clock:Boolean=true)=tasks.next("usb",false,ready,true,clock)
        tasks.observe("usb",false,false)
        assertNull(next())
        tasks.observe("usb",true,true)
        assertNull(next())
        tasks.observe(null,true,true)
        tasks.observe("usb",true,true)
        assertNull(next(false))
        assertEquals(Action.CLOCK,next())
        assertNull(next(false))
        assertEquals(Action.IMPORT,next())
        repeat(5) {
            tasks.observe("usb",true,true)
            assertNull(next())
        }
        // A late USB permission result can start the clock after a file import.
        tasks.observe(null,true,true)
        tasks.observe("usb",true,true)
        assertEquals(Action.IMPORT,next(clock=false))
        assertNull(next(false))
        assertEquals(Action.CLOCK,next())
        assertNull(next())
        tasks.observe("second",true,true)
        assertNull(next())
        assertEquals(Action.CLOCK,tasks.next("second",false,true,true,true))
    }

    @Test fun aFirmwareOperationOrManualOptOutConsumesTheAttachment() {
        val tasks=ConnectionSync()
        tasks.observe("A",true,true)
        assertNull(tasks.next("A",true,false,true,true))
        tasks.observe("A",true,true)
        assertNull(tasks.next("A",false,true,true,true))
        tasks.observe("B",true,true)
        tasks.skipClock()
        assertEquals(Action.IMPORT,tasks.next("B",false,true,true,true))
        assertNull(tasks.next("B",false,true,true,true))
        tasks.observe("C",true,false)
        tasks.skipImport()
        assertNull(tasks.next("C",false,true,true,true))
    }

    @Test fun pendingMoveNeedsItsOwnOptInAndCanWaitForAUsbPermissionReply() {
        val tasks=ConnectionSync()
        fun next(canMove:Boolean=true)=tasks.next("usb",false,true,true,false,canMove)
        fun attach(copy:Boolean,move:Boolean) {
            tasks.observe(null,false,false)
            tasks.observe("usb",copy,false,move)
        }
        attach(true,true)
        assertEquals(Action.IMPORT,next(false))
        assertNull(next(false))
        assertEquals(Action.MOVE,next())
        assertNull(next())
        attach(true,true)
        assertEquals(Action.IMPORT_AND_MOVE,next())
        assertNull(next())
        attach(false,true)
        assertNull(next(false))
        assertEquals(Action.MOVE,next())
        attach(true,false)
        tasks.observe("usb",true,false,true)
        assertEquals(Action.IMPORT,next())
        assertNull(next())
        attach(true,true)
        assertEquals(Action.IMPORT,next(false))
        tasks.skipMove()
        assertNull(next())
        attach(true,true)
        assertNull(tasks.next("usb",true,true,true,false,true))
        assertNull(next())
    }

    @Test fun automaticMoveRequiresFreshCameraVolumeAndKnownSoftware() {
        val entry=Entry("DCIM","DCIM",0,0,true)
        val card=Card(TestDrive(folder.newFolder()),mapOf(entry.key to entry),
            CardFormat(emptyList(),Preferences(),BuildFamily.EARLY),"",
            Software(BuildFamily.EARLY,HybridKit.VERSION,true),null,null,null,null)
        val watch=InstallWatch()
        val drives=listOf("AAAA-BBBB")
        val usb=listOf("camera")
        fun allowed()=ConnectionSync.moveReady(card,watch.observe(usb,drives),null)
        assertFalse("Already mounted when the app started",allowed())
        watch.observe(emptyList(),drives)
        assertFalse("The phone's own SD was already present",allowed())
        assertFalse(ConnectionSync.importReady(card,watch.observe(usb,drives),null))
        watch.observe(emptyList(),emptyList())
        watch.observe(usb,emptyList())
        assertTrue(watch.observe(usb,drives))
        assertTrue(ConnectionSync.importReady(card.copy(software=null),true,null))
        assertFalse("A stock camera can carry a card with old Hackmera files",allowed())
        assertFalse(ConnectionSync.moveReady(card.copy(software=null),true,null))
        assertFalse(ConnectionSync.moveReady(card.copy(afterRestore=true),true,null))
        assertFalse(watch.observe(usb,drives+"EEEE-FFFF"))
        assertFalse("No rearming after an ambiguous mount",allowed())
    }

    @Test fun onlyAClockCapableLiveMatchCanSyncAndNoPendingFirmwareOperation() {
        val bytes=ByteArray(64)
        bytes.le().put("HLK1".toByteArray()).putInt(0x140a9109).putInt(HybridFixtures.CURRENT)
            .putInt(183).putInt(15).putInt(1400).putInt(48,1)
        bytes.le().putInt(60,checksum(bytes,0,60))
        val status=HybridStatus.read(bytes)
        val cfg=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY,fingerprint=183)
        val record="Hackmera ${HybridKit.VERSION} v008 at 00100100\r\nLink 0000000f.\r\n"+
            "Applied config 000000b7.\r\nReady. Films 0. RAW support 1. Startup 0.\r\n"
        val dcim=Entry("DCIM","DCIM",0,0,true)
        val card=Card(TestDrive(folder.newFolder()),mapOf(dcim.key to dcim),cfg,record,
            Software(BuildFamily.EARLY,HybridKit.VERSION,true),null,null,null,null)
        fun ready(c:Card=card,live:HybridStatus=status)=ConnectionSync.clockReady(c,live.camera,live,null)
        assertTrue(ready())
        assertTrue(ConnectionSync.importReady(card,false,status))
        assertTrue(ConnectionSync.moveReady(card,true,status))
        assertTrue(ConnectionSync.rotationReady(card,status))
        assertFalse(ConnectionSync.rotationReady(card,null))
        assertFalse(ConnectionSync.rotationReady(card,status.copy(phase=3)))
        assertFalse(ConnectionSync.rotationReady(card.copy(afterRestore=true),status))
        assertFalse(ConnectionSync.rotationReady(card.copy(log=record.replace("0000000f","0000000e")),status))
        assertFalse(ConnectionSync.moveReady(card,true,null))
        assertFalse(ConnectionSync.moveReady(card,true,status.copy(camera=status.camera.copy(flags=44))))
        assertFalse(ConnectionSync.moveReady(card,false,status))
        assertFalse(ConnectionSync.moveReady(card,true,status.copy(panel=0x9107)))
        assertFalse(ConnectionSync.moveReady(card,true,status.copy(phase=3)))
        assertFalse(ConnectionSync.moveReady(card.copy(log=record.replace("0000000f","0000000e")),true,status))
        assertFalse(ready(card.copy(log=record.replace("0000000f","0000000e"))))
        assertFalse(ready(live=status.copy(panel=0x9107)))
        assertFalse(ready(live=status.copy(phase=3)))
        assertFalse(ready(live=status.copy(camera=status.camera.copy(firstYear=null))))
        assertFalse(ready(live=status.copy(camera=status.camera.copy(flags=44))))
        val returned=card.copy(afterRestore=true)
        assertFalse(ready(returned))
        assertFalse(ConnectionSync.moveReady(returned,true,status))
        assertFalse(ConnectionSync.importReady(returned,false,status))
        assertFalse(ready(card.copy(problem="Check files")))
        for(name in listOf("HI123456.TAG","HR123456.TAG","JH_12345678.bin","HMP12345.MOD")) {
            val file=Entry(name,name,64,10)
            val blocked=card.copy(index=mapOf(file.key to file))
            assertTrue(name,ConnectionSync.blocked(blocked))
            assertFalse(name,ConnectionSync.rotationReady(blocked,status))
            assertFalse(ready(blocked))
        }
    }

    private fun photos():TestDrive {
        val root=folder.newFolder()
        assertTrue(root.resolve("DCIM").mkdir())
        assertTrue(root.resolve("RAW").mkdir())
        return TestDrive(root,canWrite=false)
    }
    private suspend fun sync(library:Collection,drive:Drive,publish:((Item)->Unit)?=null,
                             active:()->Boolean={true}):Collection.ImportReport {
        val card=inspect(drive,releases)
        return imports().copyNew(card,card.items(),library,active,{ _,saved ->
            assertTrue(checkNotNull(saved.local).isFile)
            assertEquals(saved.digest,saved.local!!.readBytes().sha256())
        },publish,{})
    }

    @Test fun completedRestoreAllowsOnlyCopyOnANewlyObservedMount()=runBlocking {
        val drive=TestDrive(photos().root)
        val jpeg=drive.root.resolve("DCIM/PICT0001.JPG").apply { writeText("JPEG") }
        val raw=drive.root.resolve("RAW/PICT0001.DNG").apply { writeText("RAW") }
        val marker=drive.root.resolve("HR123456.TAG").apply { writeText("pending restore") }
        val history=RestoreHistory(folder.newFolder())
        val pending=inspect(drive,releases)
        history.remember(pending)
        val tasks=ConnectionSync()
        fun next(card:Card,observed:Boolean)=tasks.next("usb",ConnectionSync.blocked(card),true,
            ConnectionSync.importReady(card,observed,null),ConnectionSync.clockReady(card,null,null,null),
            ConnectionSync.moveReady(card,observed,null))
        tasks.observe("usb",true,true,true)
        assertNull(next(pending,true))
        assertTrue(marker.delete())
        val clean=inspect(drive,releases)
        assertTrue(history.applies(clean))
        val returned=clean.copy(afterRestore=true)
        assertNull("Cleanup must not start another action",next(returned,true))
        tasks.observe(null,true,true,true)
        tasks.observe("usb",true,true,true)
        assertNull(next(returned,false))
        assertEquals(Action.IMPORT,next(returned,true))
        assertNull(next(returned,true))
        val library=Collection(folder.newFolder())
        val copied=imports().copyNew(returned,returned.items(),library,{true},{ _,_ -> },null,{})
        assertEquals(2,copied.verified)
        assertEquals(setOf("JPEG","RAW"),library.scan().map { it.local!!.readText() }.toSet())
        assertEquals("JPEG",jpeg.readText())
        assertEquals("RAW",raw.readText())
        assertTrue(history.applies(inspect(drive,releases)))
    }

    @Test fun importKeepsExistingOriginalsAndSharesOnlyNewFilesWhenEnabled()=runBlocking {
        val d=photos()
        val files=mapOf("DCIM/PICT0001.JPG" to "JPEG","RAW/PICT0001.DNG" to "RAW",
            "DCIM/MOVI0002.AVI" to "movie","DCIM/PICT0003.JPG" to "")
        for((name,body) in files) d.root.resolve(name).writeText(body)
        val library=Collection(folder.newFolder())
        val first=sync(library,d)
        assertEquals(3,first.verified)
        assertEquals(1,first.empty)
        val exposed=mutableListOf<String>()
        val publish:(Item)->Unit={ exposed.add(it.file.name) }
        assertEquals(0,sync(library,d,publish).verified)
        assertTrue(exposed.isEmpty())
        d.root.resolve("DCIM/PICT0004.JPG").writeText("next")
        assertEquals(1,sync(library,d,publish).verified)
        assertEquals(listOf("PICT0004.JPG"),exposed)
        assertTrue(d.root.resolve("DCIM/MOVI0002.AVI").delete())
        assertEquals(0,sync(library,d,publish).verified)
        assertEquals(4,library.scan().size)
        assertFalse(d.root.resolve("DCIM/MOVI0002.AVI").exists())
        for((name,body) in files) if(!name.endsWith("AVI")) assertEquals(body,d.root.resolve(name).readText())
    }

    @Test fun deletionFollowsBytesAcrossRenamesButNotReusedDatesAndFilenames()=runBlocking {
        val d=photos()
        val file=d.root.resolve("DCIM/PICT0001.JPG").apply { writeText("first") }
        val stamp=file.lastModified()
        val library=Collection(folder.newFolder())
        assertEquals(1,sync(library,d).verified)
        val original=library.scan().single()
        imports().rememberDeletion(listOf(original))
        assertTrue(checkNotNull(original.local).parentFile!!.deleteRecursively())
        assertEquals(0,sync(library,d).verified)
        file.copyTo(d.root.resolve("DCIM/PICT0002.JPG"))
        file.writeText("other")
        assertTrue(file.setLastModified(stamp))
        assertEquals(1,sync(library,d).verified)
        assertEquals("other",library.scan().single().local!!.readText())
        val manual=inspect(d,releases).items().single { it.file.name=="PICT0002.JPG" }
        assertEquals(1,library.importCard(listOf(manual)).verified)
        assertEquals(2,library.scan().size)
    }

    @Test fun aShareFailureRetainsThePrivateOriginalWithoutRepeatedAttempts()=runBlocking {
        val d=photos()
        val src=d.root.resolve("DCIM/PICT0001.JPG")
        src.writeText("a photo")
        val library=Collection(folder.newFolder())
        var attempts=0
        val share:(Item)->Unit={ attempts++;error("Phone gallery unavailable") }
        val report=sync(library,d,share)
        assertEquals(1,report.verified)
        assertEquals(1,report.unshared)
        assertEquals(0,sync(library,d,share).verified)
        assertEquals(1,attempts)
        assertArrayEquals(src.readBytes(),library.scan().single().local!!.readBytes())
    }

    @Test fun changedBytesBetweenDigestAndImportPreserveTheEarlierCopy()=runBlocking {
        val d=photos()
        val src=d.root.resolve("DCIM/MOVI0001.AVI")
        src.writeText("first")
        val library=Collection(folder.newFolder())
        assertEquals(1,sync(library,d).verified)
        src.writeText("other")
        var opens=0
        val drive=object:Drive by d {
            override fun open(file:Entry):InputStream {
                if(++opens==2) src.writeText("third")
                return d.open(file)
            }
        }
        try {
            sync(library,drive,{ fail("Unverified file was shared") })
            fail("Should stop when a file changes during import")
        } catch(e:IllegalArgumentException) {
            assertTrue(e.message!!.contains("changed during import"))
        }
        assertEquals("first",library.scan().single().local!!.readText())
        assertEquals("third",src.readText())
    }

    @Test fun disconnectWhileReadingAVideoCannotPublishAPartialPrivateOrPublicCopy()=runBlocking {
        val d=photos()
        val bytes=ByteArray(1024*1024) { (it*17).toByte() }
        val original=d.root.resolve("DCIM/MOVI0001.AVI").apply { writeBytes(bytes) }
        var count=0
        val drive=object:Drive by d {
            override fun open(file:Entry):InputStream=object:FilterInputStream(d.open(file)) {
                override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also { if(it>0)count+=it }
            }
        }
        val root=folder.newFolder()
        val library=Collection(root)
        try {
            sync(library,drive,{ fail("No publication after disconnect") },active={ count==0 })
            fail("Disconnect must stop the read")
        } catch(_:CancellationException) { }
        assertTrue(count in 1 until bytes.size)
        assertTrue(root.listFiles()!!.isEmpty())
        assertArrayEquals(bytes,original.readBytes())
        assertEquals(1,sync(library,d).verified)
    }
}
