package computer.jakub.hackmera

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test

/** Optional installation and restore cycle. Use only a disposable emulator's internal InstallProbe
 * folder. Android's system picker grants the folder permission. This exercises
 * the real DocumentsProvider and leaves every USB device out of the test. */
class InstallProviderTest {
    private fun exercise(start:Boolean,step:String?=null) {
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("installProbe")=="emulator")
        val delayed=args.getString("delayedStartup")?.toBooleanStrict() ?: false
        check(Build.MODEL.startsWith("sdk_gphone") && Build.HARDWARE.startsWith("ranchu"))
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val folder=app.getSharedPreferences("workshop", Context.MODE_PRIVATE).getString("uri",null)
        val expected="content://com.android.externalstorage.documents/tree/primary%3AInstallProbe"
        check(folder==expected) { "Select the emulator's internal InstallProbe folder first." }
        val drive=AndroidDrive(app.contentResolver,Uri.parse(expected),true)
        val releases=ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use {it.readText()})
        val kit=HybridKit.load { name -> app.assets.open(name).use { it.readBytes() } }
        val scratch=File(app.noBackupFilesDir,"provider-probe")
        val store=OriginalStore(File(scratch,"original"))
        val backups=File(scratch,"archives")
        val state=File(scratch,"records")
        val service=FirstInstall(releases,kit,store,state,backups)
        fun scan()=inspect(drive,releases)
        val card=scan()
        val media="DCIM/PICT0001.JPG"
        val payload="test\n".toByteArray()
        assertArrayEquals(payload,drive.read(card.index.getValue(media),payload.size))
        if(step=="update" || step=="updated") {
            check(!delayed)
            val current=HybridStatus.read(File(scratch,"status.bin").readBytes())
            assertTrue(current.matches(card))
            val update=HybridUpdate(releases,kit,File(scratch,"update"),backups)
            val active=card.index.getValue("HACK.BIN")
            val cfg=drive.read(card.index.getValue("HACKMERA.DAT"),9504)
            if(step=="update") {
                assertTrue(HybridUpdate.linked(card,current))
                assertEquals(HybridKit.PREVIOUS_MODULE,drive.read(active,65536).sha256())
                var checks=0
                val phase=runBlocking { update.beginLinked(card,current,true,{
                    checks++
                    HybridStatus.read(File(scratch,"status.bin").readBytes())
                }) }
                assertEquals(4,checks)
                assertEquals(HybridUpdate.Phase.RESTART,phase)
                val parked=scan()
                assertFalse(current.matches(parked))
                assertEquals(1,parked.index.keys.count(HybridUpdate.reserved::matches))
                assertEquals(HybridUpdate.Phase.RESTART,update.inspectTransfer(parked,true))
            } else {
                assertEquals(HybridKit.VERSION,card.software?.version)
                assertEquals(HybridUpdate.Phase.VERIFY,update.inspectTransfer(card,true))
                assertTrue(update.pending)
                assertTrue(scan().updating)
                assertEquals(HybridUpdate.Phase.CONFIRMED,update.inspectTransfer(card,true,current))
                assertFalse(update.pending)
                val done=scan()
                assertTrue(current.matches(done))
                assertTrue(done.writable)
                assertFalse(done.index.keys.any(HybridUpdate.reserved::matches))
                assertEquals(HybridUpdate.Phase.NONE,update.inspectTransfer(done))
            }
            val again=scan()
            assertTrue(again.pending.isEmpty())
            assertArrayEquals(payload,drive.read(again.index.getValue(media),payload.size))
            assertEquals(HybridKit.MODULE,drive.read(again.index.getValue("HACK.BIN"),65536).sha256())
            assertArrayEquals(cfg,drive.read(again.index.getValue("HACKMERA.DAT"),9504))
            ZipFile(backups.listFiles()!!.single { it.extension=="zip" }).use { archive ->
                fun bytes(path:String)=archive.getInputStream(archive.getEntry(path)).use { it.readBytes() }
                assertArrayEquals(payload,bytes(media))
                assertArrayEquals(cfg,bytes("HACKMERA.DAT"))
                assertEquals(HybridKit.PREVIOUS_MODULE,bytes("HACK.BIN").sha256())
            }
            return
        }
        val expectedProgram=if(delayed) HybridKit.DELAYED else HybridKit.DEFAULT
        val settings=Preferences(delayedStartup=delayed)
        if(!start) {
            assertEquals(settings,card.config?.settings)
            val sound=card.log.lineSequence().single { it.contains("Deferred power sound") }
            assertEquals("Sensor family SP140A. Deferred power sound "+(if(delayed) "1." else "0."),sound)
        }
        if(step!=null) {
            val checks=LegacyChecks(releases,File(scratch,"checks"),app.assets.open("checks/v008.arm").use { it.readBytes() })
            val restorer=HybridRestore(releases,kit,checks,store,File(scratch,"restore"),backups)
            when(step) {
                "check" -> {
                    assertTrue(HybridStatus.read(File(scratch,"status.bin").readBytes()).matches(card))
                    assertTrue(LegacyChecks.supported(card))
                    checks.begin(card,withBackup=true,accepted=true)
                    assertTrue(checks.isPrepared(drive))
                }
                "restore" -> {
                    val live=SensorReport.live(File(scratch,"live.id").readBytes())
                    assertEquals(HardwareMatch.SUPPORTED,live.hardware)
                    assertTrue(checks.ready(card))
                    val result=checks.finish(drive,backups,false)
                    assertTrue(result.unfinished.isEmpty())
                    assertTrue(checkNotNull(result.backup).isFile)
                    val checked=scan()
                    val history=checkNotNull(checks.lastCheck(checked))
                    assertTrue(live.sameCheck(history.report))
                    val bytes=checks.verifiedSnapshot(checked,history)
                    val program=bytes.copyOf(OriginalProgram.LENGTH)
                    try {
                        assertEquals(InstalledProgram.Match.HACKMERA,InstalledProgram.classify(bytes))
                        assertEquals(expectedProgram,program.sha256())
                    } finally { program.fill(0);bytes.fill(0) }
                    val state=runBlocking { restorer.begin(checked,history,true,true,{ live }) }
                    assertEquals(HybridRestore.Phase.READY,state)
                    val prepared=scan()
                    assertEquals(state,restorer.inspectTransfer(prepared))
                    assertFalse(prepared.writable)
                    val target=prepared.pending.single()
                    assertEquals(OriginalProgram.NAME.uppercase(),target.key)
                    assertEquals(OriginalProgram.DIGEST,drive.read(target,OriginalProgram.LENGTH).sha256())
                }
                "cleanup" -> {
                    assertEquals(HybridRestore.Phase.READY,restorer.inspectTransfer(card))
                    val restored=RestoreHistory(File(scratch,"restored"))
                    restored.remember(card)
                    restorer.clear(card,true)
                    val done=scan()
                    assertTrue(restored.applies(done))
                    assertEquals(settings,done.config?.settings)
                    assertTrue(done.pending.isEmpty())
                    assertFalse(done.copy(afterRestore=true).installed)
                    assertEquals(HybridRestore.Phase.NONE,restorer.inspectTransfer(done))
                    assertArrayEquals(payload,drive.read(done.index.getValue(media),payload.size))
                }
                else -> error("Unknown emulator step")
            }
            return
        }
        if(start) {
            assertEquals(setOf("DCIM","SPIDCIM",media),card.index.keys)
            assertFalse(state.exists())
            File(scratch,"input.bin").inputStream().use { store.importFile(it) }
            val result=runBlocking {
                service.begin(card,true,true,{ HardwareMatch.UNKNOWN },delayedStartup=delayed)
            }
            assertEquals(FirstInstall.Phase.READY,result)
            assertFalse(scan().writable)
        }
        ZipFile(backups.listFiles()!!.single { it.extension=="zip" }).use { archive ->
            assertArrayEquals(payload,archive.getInputStream(archive.getEntry(media)).use { it.readBytes() })
        }
        val staged=scan()
        assertEquals(settings,staged.config?.settings)
        val target=staged.pending.single()
        assertEquals(if(delayed) "JH_5408202612250101_0852BCD7.bin" else "JH_5408202612250101_0852BD42.bin",target.name)
        assertEquals(expectedProgram,drive.read(target,OriginalProgram.LENGTH).sha256())
        assertEquals(if(start) FirstInstall.Phase.READY else FirstInstall.Phase.RECHECK,service.inspectTransfer(staged))
        if(!start) {
            val status=HybridStatus.read(File(scratch,"status.bin").readBytes())
            assertEquals(HardwareMatch.SUPPORTED,status.hardware)
            assertTrue(status.matches(card))
            service.clear(card,true)
            val finished=scan()
            assertTrue(status.matches(finished))
            assertEquals(settings,finished.config?.settings)
            assertTrue(finished.writable)
            assertArrayEquals(payload,drive.read(finished.index.getValue(media),payload.size))
            assertTrue(finished.index.keys.none { it.startsWith("JH_") || FirstInstall.reserved.matches(it) })
            assertEquals(FirstInstall.Phase.NONE,service.inspectTransfer(finished))
        }
    }

    @Test fun prepareUpdateOnEmulator()=exercise(false,"update")
    @Test fun confirmUpdateOnEmulator()=exercise(false,"updated")
    @Test fun beginCheckOnEmulator()=exercise(false,"check")
    @Test fun prepareRestoreOnEmulator()=exercise(false,"restore")
    @Test fun finishRestoreOnEmulator()=exercise(false,"cleanup")
    @Test fun prepareOnEmulator()=exercise(true)
    @Test fun verifyOnEmulator()=exercise(false)
}
