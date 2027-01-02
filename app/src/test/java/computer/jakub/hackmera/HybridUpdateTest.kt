package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

/** Pin the expected release independently of the bundled code. */
internal object HybridFixtures {
    const val CURRENT=0x30f
    const val FUTURE=CURRENT+1
    fun version(build:Int)="0.3.${build-0x300}-dev"
    fun assertCurrent(status:HybridStatus) {
        assertEquals(CURRENT.toLong(),status.camera.build)
        assertEquals(version(CURRENT),status.camera.version)
    }

    // Earlier modules stay outside the APK. Each real fixture is optional independently.
    data class Earlier(val variable:String,val digest:String)
    val earlier=mapOf(
        0x302 to Earlier("HACKMERA_MODULE_032",HybridKit.MODULE_032),
        0x303 to Earlier("HACKMERA_MODULE_033",HybridKit.MODULE_033),
        0x304 to Earlier("HACKMERA_MODULE_034",HybridKit.MODULE_034),
        0x305 to Earlier("HACKMERA_MODULE_035",HybridKit.MODULE_035),
        0x306 to Earlier("HACKMERA_MODULE_036",HybridKit.MODULE_036),
        0x307 to Earlier("HACKMERA_MODULE_037",HybridKit.MODULE_037),
        0x308 to Earlier("HACKMERA_MODULE_038",HybridKit.MODULE_038),
        0x309 to Earlier("HACKMERA_MODULE_039",HybridKit.MODULE_039),
        0x30a to Earlier("HACKMERA_MODULE_0310",HybridKit.MODULE_0310),
        0x30b to Earlier("HACKMERA_MODULE_0311",HybridKit.MODULE_0311),
        0x30c to Earlier("HACKMERA_MODULE_0312",HybridKit.MODULE_0312),
        0x30d to Earlier("HACKMERA_MODULE_0313",HybridKit.MODULE_0313),
        0x30e to Earlier("HACKMERA_PREVIOUS_MODULE",HybridKit.PREVIOUS_MODULE)
    )
    fun priorCardModule(build:Int):ByteArray {
        val (variable,digest)=earlier.getValue(build)
        val path=System.getenv(variable)
        Assume.assumeTrue("Set $variable for the ${version(build)} card module",path!=null)
        val bytes=File(checkNotNull(path)).readBytes()
        assertEquals(65536,bytes.size)
        assertEquals(digest,bytes.sha256())
        assertNotEquals(HybridKit.MODULE,bytes.sha256())
        return bytes
    }
}

class HybridUpdateTest {
    @get:Rule val folder=TemporaryFolder()
    private val kit=HybridKit.load { File("src/main/assets",it).readBytes() }
    private val old=ByteArray(65536){(it*7+3).toByte()}
    private val modules=(0x301 until HybridFixtures.CURRENT).associateWith { build->
        ByteArray(65536){(it*11+build).toByte()}
    }
    private val index=ReleaseIndex(JSONObject(File("src/main/assets/legacy.json").readText()).apply {
        val previous=getJSONObject("v008").getJSONObject("previous")
        previous.put(old.sha256(),"0.2.7-dev")
        for((build,bytes) in modules) previous.put(bytes.sha256(),HybridFixtures.version(build))
    }.toString())
    private val config=CardFormat(listOf(Simulation.example()),Preferences(),BuildFamily.EARLY).encode()
    private fun log(version:String)="Hackmera $version v008 at 00100100\r\nApplied config "+
        checksum(config,8).hex8()+".\r\nReady. Films 1. RAW support 1. Startup 0.\r\n"

    private fun response(panel:Int=0x9109):SensorReport {
        val x=SensorReport.request(BuildFamily.EARLY)
        x[3]='I'.code.toByte()
        byteArrayOf(1,5,0x3c,1,1,68,10,20,10,20,10,20).copyInto(x,6)
        for(i in 0..2) x.le().putShort(18+i*2,panel.toShort())
        x.le().putInt(60,checksum(x,0,60))
        return SensorReport.live(x)
    }

    private inner class Fixture(val failAt:Int=0) {
        val root=folder.newFolder()
        val records=folder.newFolder()
        val backups=folder.newFolder()
        private val base=TestDrive(root)
        private var changes=0
        private fun change() { if(++changes==failAt) error("Interrupted on card operation $changes") }
        val d=object:Drive by base {
            override fun rename(file:Entry,name:String):Entry=base.rename(file,name).also { change() }
            override fun create(folder:Entry?,name:String,directory:Boolean)=base.create(folder,name,directory).also { change() }
            override fun writeNew(file:Entry,write:(java.io.OutputStream)->Unit) { base.writeNew(file,write);change() }
            override fun delete(file:Entry) { base.delete(file);change() }
        }
        init {
            root.resolve("DCIM").mkdir()
            root.resolve("DCIM/PICT0001.jpg").writeBytes(ByteArray(128))
            root.resolve("DCIM/MOVI0002.AVI").writeBytes(ByteArray(1600))
            root.resolve("HACK.BIN").writeBytes(old)
            root.resolve("HACKMERA.DAT").writeBytes(config)
            root.resolve("HACKLOG.TXT").writeText(log("0.2.7-dev"))
        }
        val proof=response()
        val history=LegacyChecks.History(10,proof,false,d.id.toByteArray().sha256(),"",config.sha256(),old.sha256(),LegacyChecks.HASH)
        fun service()=HybridUpdate(index,kit,records,backups)
        fun card()=inspect(d,index)
        fun originals()=root.walk().filter { it.isFile }.associate { it.relativeTo(root).path to it.readBytes().sha256() }
        fun boot():HybridStatus {
            root.resolve("HACKLOG.TXT").writeText(log(HybridKit.VERSION)+"Link 00000019.\r\n")
            return reply(HybridFixtures.CURRENT,25)
        }
        val status=live()
        suspend fun start(report:HybridStatus=status)=service().beginLinked(card(),report,true,{report})
    }
    private val again=HybridUpdate.Phase.RESTART
    private val interrupted=HybridUpdate.Phase.INTERRUPTED
    private val confirmed=HybridUpdate.Phase.CONFIRMED

    private fun Fixture.live(build:Int=0x301):HybridStatus {
        val version=HybridFixtures.version(build)
        val bytes=modules.getValue(build)
        root.resolve("HACK.BIN").writeBytes(bytes)
        root.resolve("HACKLOG.TXT").writeText(log(version)+"Link 00000017.\r\n")
        return reply(build,23)
    }

    private fun reply(build:Int,sequence:Int):HybridStatus {
        val data=ByteArray(64)
        data.le().put("HLK1".toByteArray()).putInt(0x140a9109).putInt(build).putInt(checksum(config,8))
            .putInt(sequence).putInt(1500)
        data.le().putInt(60,checksum(data,0,60))
        return HybridStatus.read(data)
    }

    @Test fun runningHybridChecksConnectionAcrossEveryWrite()=runBlocking {
        for(build in modules.keys) for(stop in 1..5) {
            val f=Fixture()
            val live=f.live(build)
            assertTrue(HybridUpdate.linked(f.card(),live))
            val originals=f.originals()
            var calls=0
            val result=runCatching {
                f.service().beginLinked(f.card(),live,true,{
                    if(++calls==stop)live.copy(camera=live.camera.copy(sequence=99)) else live
                })
            }
            if(stop==5) {
                assertEquals(again,result.getOrThrow())
                assertEquals(4,calls)
                val current=f.boot()
                assertEquals(confirmed,f.service().inspectTransfer(f.card(),true,current))
            } else {
                assertTrue(result.isFailure)
                if(f.service().pending)f.service().discardPartial(f.card())
                assertEquals(originals,f.originals())
            }
        }
    }

    @Test fun shippedIndexRetainsEarlierBuildsAndRecoveryIsRestrictedToKnownInstallers() {
        val shipped=ReleaseIndex(File("src/main/assets/legacy.json").readText())
        val module031="64c94b3d4babe3ac58b6a9a47873219d4b3659c2fee76efbf22f23ef9782cc1f"
        assertEquals(Software(BuildFamily.EARLY,"0.3.1-dev",false),shipped[module031])
        assertEquals(HybridFixtures.CURRENT.toLong(),HybridKit.BUILD)
        assertEquals(HybridFixtures.version(HybridFixtures.CURRENT),HybridKit.VERSION)
        assertEquals(modules.keys.associate { HybridFixtures.version(it) to it.toLong() },HybridKit.previousLinks)
        assertEquals(Software(BuildFamily.EARLY,HybridKit.VERSION,true),shipped[HybridKit.MODULE])
        assertTrue(HybridKit.recoveryModule(HybridKit.MODULE))
        // alpha19 must be recognized as an earlier card even without a fixture on disk.
        assertEquals(Software(BuildFamily.EARLY,"0.3.14-dev",false),
            shipped["5b94e2420bfd6438e11c669465a4e839a2779eb1418abc9c820733021690ae37"])
        assertEquals((0x302 until HybridFixtures.CURRENT).toSet(),HybridFixtures.earlier.keys)
        for((build,module) in HybridFixtures.earlier) {
            assertEquals(Software(BuildFamily.EARLY,HybridFixtures.version(build),false),shipped[module.digest])
            assertTrue(HybridKit.recoveryModule(module.digest))
        }
        assertFalse(HybridKit.recoveryModule(module031))
        assertFalse(HybridKit.recoveryModule("0".repeat(64)))
    }

    @Test fun shortcutsDescribeOnlyFeaturesSupportedByTheRunningVersion() {
        for(build in 0x303..HybridFixtures.CURRENT) {
            val version=HybridFixtures.version(build)
            assertTrue(HybridKit.stampMenu(version))
            assertTrue(HybridKit.automaticSave(version))
        }
        for(version in listOf("0.3.1-dev","0.3.2-dev")) {
            assertTrue(HybridKit.stampMenu(version))
            assertFalse(HybridKit.automaticSave(version))
        }
        for(version in listOf(null,"0.3.0-dev",HybridFixtures.version(HybridFixtures.FUTURE))) {
            assertFalse(HybridKit.stampMenu(version))
            assertFalse(HybridKit.automaticSave(version))
        }
    }

    @Test fun linkRequiresMatchingHardwareSessionAndBuild() {
        val f=Fixture()
        for(build in HybridFixtures.earlier.keys) {
            val live=f.live(build)
            val card=f.card()
            assertTrue(HybridUpdate.linked(card,live))
            for(wrong in listOf(
                f.status,live.copy(panel=0x9107),
                live.copy(camera=live.camera.copy(build=0x301)),
                live.copy(camera=live.camera.copy(build=HybridFixtures.FUTURE.toLong())),
                live.copy(camera=live.camera.copy(sequence=42)),
                live.copy(camera=live.camera.copy(flags=64))
            )) assertFalse(HybridUpdate.linked(card,wrong))
        }
    }

    private fun Fixture.changeTarget(target:String) {
        val record=records.resolve("transfer.json")
        record.writeText(JSONObject(record.readText()).put("new",target).toString())
    }

    @Test fun olderAppCopyRequiresTheRecordedStartupBeforeCleanupAndCanThenUpgradeAgain()=runBlocking {
        for(target in HybridFixtures.earlier.keys) for(source in 0x301 until target) {
            val f=Fixture()
            val previous=modules.getValue(target)
            assertEquals(again,f.start(f.live(source)))
            f.changeTarget(previous.sha256())
            f.root.resolve("HACK.BIN").writeBytes(previous)
            val restart=f.service()
            assertEquals(again,restart.inspectTransfer(f.card(),true))
            val live=f.live(target)
            val scanned=f.card()
            f.boot() // A stale scan must not delete the previous file.
            val before=f.originals()
            assertEquals(HybridUpdate.Phase.CHECK_FILES,restart.inspectTransfer(scanned,true,live))
            assertEquals(before,f.originals())
            // This log names the current app's version, not the earlier
            // app's recorded target or the previous module.
            assertEquals(HybridUpdate.Phase.CHECK_FILES,restart.inspectTransfer(f.card(),true))
            f.live(target)
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(f.card(),true))
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(f.card(),true,f.status))
            assertEquals(confirmed,restart.inspectTransfer(f.card(),true,live))
            assertFalse(restart.pending)
            assertEquals(previous.sha256(),f.originals()["HACK.BIN"])
            assertTrue(HybridUpdate.linked(f.card(),live))
            assertFalse(f.card().updating)
        }
    }

    @Test fun aMatchingBootDoesNotAuthorizeAnOlderOrSameBuildTransfer()=runBlocking {
        for(source in HybridFixtures.earlier.keys) for(target in 0x302..source) {
            val f=Fixture()
            assertEquals(again,f.start(f.live(source)))
            f.changeTarget(modules.getValue(target).sha256())
            f.live(target)
            val before=f.originals()
            assertEquals(HybridUpdate.Phase.CHECK_FILES,f.service().inspectTransfer(f.card(),true))
            assertTrue(f.service().pending)
            assertEquals(before,f.originals())
        }
    }

    @Test fun neverDeleteAnUnverifiedOlderPrefixOrAcceptAnUnknownOrBackwardTicket()=runBlocking {
        for(target in HybridFixtures.earlier.keys) for(mode in 0..5) {
            val previous=modules.getValue(target)
            val f=Fixture(3)
            val before=f.originals()
            assertTrue(runCatching { f.start() }.isFailure)
            val staged=f.root.listFiles()!!.single { it.name.startsWith("HMN") }
            f.changeTarget(when(mode) {
                4 -> old.sha256()
                5 -> "0".repeat(64)
                else -> previous.sha256()
            })
            staged.writeBytes(when(mode) {
                0 -> previous
                1 -> byteArrayOf()
                2 -> previous.copyOf(5000)
                3 -> kit.module(HardwareMatch.SUPPORTED).copy().copyOf(100)
                else -> byteArrayOf()
            })
            val restart=f.service()
            if(mode<=1) {
                assertEquals(interrupted,restart.inspectTransfer(f.card()))
                restart.discardPartial(f.card())
                assertEquals(before,f.originals())
            } else {
                val untouched=f.originals()
                assertEquals(HybridUpdate.Phase.CHECK_FILES,restart.inspectTransfer(f.card(),true))
                assertTrue(runCatching { restart.discardPartial(f.card()) }.isFailure)
                assertEquals(untouched,f.originals())
                assertTrue(restart.pending)
            }
        }
    }

    @Test fun linkedUpdateRejectsWrongPanelOldLogAndNoConsent()=runBlocking {
        val f=Fixture()
        val live=f.live()
        val original=f.originals()
        assertTrue(runCatching { f.service().beginLinked(f.card(),live,false,{live}) }.isFailure)
        assertTrue(runCatching { f.service().beginLinked(f.card(),live,true,{live.copy(panel=0x9107)}) }.isFailure)
        assertEquals(original,f.originals())
        val stale=f.card()
        f.root.resolve("HACKLOG.TXT").appendText("Link 00000018.\r\n")
        assertTrue(runCatching { f.service().beginLinked(stale,live,true,{live}) }.isFailure)
        assertTrue(f.backups.listFiles()!!.isEmpty())
    }

    @Test fun pendingCleanupBlocksSyncEvenAfterThePreviousFileWasRemoved() {
        for(phase in HybridUpdate.Phase.entries) {
            assertFalse(phase.blocksWrites(false))
            assertEquals(phase!=HybridUpdate.Phase.OTHER_CARD,phase.blocksWrites(true))
        }
    }

    @Test fun ambiguousStartupNeverRetiresTheSavedModule()=runBlocking {
        val f=Fixture()
        val record=f.root.resolve("HACKLOG.TXT")
        val live=f.status
        val valid=record.readText()
        for(extra in listOf("Link broken.","Hackmera other v008 at 00100100","Applied config 00000000.","Ready. Films 1.")) {
            record.writeText(valid+extra+"\r\n")
            assertFalse(HybridUpdate.linked(f.card(),live))
        }
        record.writeText(valid)
        assertEquals(again,f.start())
        val boot=log(HybridKit.VERSION)
        for(suffix in listOf("","Link broken.\r\n","Link 00000019.\r\nLink 00000017.\r\n",
            "Link 00000019.\r\nApplied config 00000000.\r\n","Link 00000019.\r\n"+boot)) {
            record.writeText(boot+suffix)
            val before=f.originals()
            assertEquals(HybridUpdate.Phase.CHECK_FILES,f.service().inspectTransfer(f.card(),true))
            assertTrue(f.service().pending)
            assertEquals(before,f.originals())
        }
        val current=f.boot()
        assertEquals(confirmed,f.service().inspectTransfer(f.card(),true,current))
    }

    @Test fun aShortWriteOfJustTheVersionCannotConfirmTheNewStartup()=runBlocking {
        val f=Fixture()
        val file=f.root.resolve("HACKLOG.TXT")
        fun padded(version:String,link:String)=log(version).replaceFirst("\r\n","\r\nLink $link.\r\n").padEnd(512)
        val oldLog=padded(f.status.camera.version,"00000017")
        val newLog=padded(HybridKit.VERSION,"00000019")
        file.writeText(oldLog)
        assertEquals(again,f.start())
        val cut=newLog.indexOf("Link")
        val current=reply(HybridFixtures.CURRENT,25)
        val restart=f.service()
        val oldCut=oldLog.indexOf("Link")
        if(cut>oldCut) {
            // Going from 0.3.9 to 0.3.10 overwrites the first character
            // of Link. A malformed record must keep the previous module.
            file.writeText(newLog.take(cut)+oldLog.drop(cut))
            val originals=f.originals()
            val torn=f.card()
            assertNull(torn.startup?.link)
            assertEquals(HybridUpdate.Phase.CHECK_FILES,restart.inspectTransfer(torn,true,current))
            assertTrue(restart.pending)
            assertEquals(originals,f.originals())
        }
        // Also simulate a complete new header over an intact stale Link,
        // independent of the number of characters in the new version.
        file.writeText((newLog.take(cut)+oldLog.drop(oldCut)).trimEnd().plus("\r\n").padEnd(512))
        val card=f.card()
        assertEquals(UpdateBoot.LOADED,UpdateBoot.read(card,checkNotNull(index[modules.getValue(0x301).sha256()]),
            checkNotNull(index[HybridKit.MODULE])))
        val before=f.originals()
        assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(card))
        for(status in listOf(null,f.status,current)) {
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(card,true,status))
            assertTrue(restart.pending)
            assertEquals(before,f.originals())
        }
        file.writeText(newLog)
        assertEquals(confirmed,restart.inspectTransfer(f.card(),true,current))
        assertFalse(restart.pending)
    }

    @Test fun cleanupRequiresTheRecordedCameraBuildSettingsAndSession()=runBlocking {
        val f=Fixture()
        f.start()
        val live=f.boot()
        val card=f.card()
        val before=f.originals()
        val restart=f.service()
        for(wrong in listOf(live.copy(panel=0x9107),
            live.copy(camera=live.camera.copy(sensor=0)),
            live.copy(camera=live.camera.copy(build=0x301)),
            live.copy(camera=live.camera.copy(build=HybridFixtures.FUTURE.toLong())),
            live.copy(camera=live.camera.copy(applied=live.camera.applied xor 1)),
            live.copy(camera=live.camera.copy(sequence=42)),
            live.copy(camera=live.camera.copy(flags=64)))) {
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(card,true,wrong))
            assertTrue(restart.pending)
            assertEquals(before,f.originals())
        }
        assertEquals(confirmed,restart.inspectTransfer(card,live=live))
        assertTrue(restart.pending)
        assertEquals(before,f.originals())
        assertEquals(confirmed,restart.inspectTransfer(card,true,live))
    }

    @Test fun firstLinkedTargetCanFinishAnEarlierWebUpdateOnlyWithLiveProof()=runBlocking {
        val f=Fixture()
        f.start()
        // The 0.3.1 app could stage this transfer from the web release.
        val ticket=f.records.resolve("transfer.json")
        val target=modules.getValue(0x301)
        ticket.writeText(JSONObject(ticket.readText()).put("old",old.sha256()).put("new",target.sha256()).toString())
        f.root.listFiles()!!.single { it.name.startsWith("HMP") }.writeBytes(old)
        val live=f.live(0x301)
        val card=f.card()
        assertFalse(FirstInstall.matchesStartup(card,live))
        assertTrue(HybridUpdate.matchesStartup(card,live))
        val restart=f.service()
        for(wrong in listOf(null,live.copy(panel=0x9107),live.copy(camera=live.camera.copy(sequence=42)),
            live.copy(camera=live.camera.copy(build=0x302)))) {
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(card,true,wrong))
            assertTrue(restart.pending)
            assertTrue(f.card().updating)
        }
        assertEquals(confirmed,restart.inspectTransfer(card,true,live))
        assertFalse(restart.pending)
    }

    @Test fun lossOfConnectionBeforeEitherDeleteKeepsTheReceiptUntilReverified()=runBlocking {
        for(stop in 2..3) {
            val f=Fixture()
            f.start()
            val live=f.boot()
            val restart=f.service()
            var checks=0
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(f.card(),true,live) { ++checks<stop })
            assertEquals(stop==2,f.card().updating)
            assertTrue(restart.pending)
            assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(f.card(),true))
            assertTrue(restart.pending)
            assertEquals(confirmed,restart.inspectTransfer(f.card(),true,live))
            assertFalse(restart.pending)
        }
    }

    @Test fun changedLogOrReceiptDuringConfirmationKeepsThePreviousFile()=runBlocking {
        for(file in listOf("transfer.json","HACKLOG.TXT")) {
            val f=Fixture()
            f.start()
            val live=f.boot()
            val restart=f.service()
            val changed=if(file=="transfer.json") f.records.resolve(file) else f.root.resolve(file)
            val reviewed=changed.readText()
            val result=restart.inspectTransfer(f.card(),true,live) {
                changed.writeText(reviewed+" ")
                true
            }
            assertEquals(HybridUpdate.Phase.CHECK_FILES,result)
            assertTrue(f.card().updating)
            assertTrue(restart.pending)
            changed.writeText(reviewed)
            assertEquals(confirmed,restart.inspectTransfer(f.card(),true,live))
        }
    }

    @Test fun onlyModuleChangesAndConfirmationRequiresNewBoot()=runBlocking {
        val f=Fixture()
        val before=f.originals()
        assertTrue(HybridUpdate.offered(f.card()))
        assertEquals(again,f.start())
        assertEquals(again,f.service().inspectTransfer(f.card(),true))
        assertTrue(f.service().pending)
        assertFalse(f.card().writable)
        assertEquals(HybridKit.MODULE,f.originals()["HACK.BIN"])
        java.util.zip.ZipFile(f.backups.listFiles()!!.single()).use { zip ->
            for((name,digest) in before) assertEquals(digest,zip.getInputStream(zip.getEntry(name)).use { it.readBytes().sha256() })
        }
        val current=f.boot()
        assertEquals(confirmed,f.service().inspectTransfer(f.card(),true,current))
        assertFalse(f.service().pending)
        assertTrue(f.card().applied==true && f.card().writable)
        assertFalse(HybridUpdate.offered(f.card()))
        assertEquals(before.keys,f.originals().keys)
        for((name,h) in before) if(name !in setOf("HACK.BIN","HACKLOG.TXT")) assertEquals(h,f.originals()[name])
    }

    private val failed=HybridUpdate.Phase.FAILED_START
    private fun refusal(version:String=HybridKit.VERSION,reason:String="Unexpected firmware. Stock mode.")=
        "Hackmera $version v008 at 00400000\r\n$reason\r\n"

    @Test fun onlyAnExplicitTargetRefusalAllowsPuttingBackThePreviousModule()=runBlocking {
        for(reason in listOf("Unexpected firmware. Stock mode.","HACKMERA.DAT invalid or missing. Stock mode.")) {
            val f=Fixture()
            val before=f.originals()
            assertEquals(again,f.start())
            val restart=f.service()
            assertEquals(again,restart.inspectTransfer(f.card(),true))
            assertTrue(runCatching { restart.discardPartial(f.card(),failed) }.isFailure)
            val report=f.root.resolve("HACKLOG.TXT")
            report.writeText(refusal(reason=reason))
            val untouched=f.originals()
            assertEquals(failed,restart.inspectTransfer(f.card(),true))
            assertTrue(runCatching { restart.discardPartial(f.card()) }.isFailure)
            assertEquals(untouched,f.originals())
            restart.discardPartial(f.card(),failed)
            assertFalse(restart.pending)
            assertEquals(before-"HACKLOG.TXT",f.originals()-"HACKLOG.TXT")
            assertEquals(refusal(reason=reason),report.readText())
            assertFalse(f.card().installed) // Wait for the previous module's own new record.
            report.writeText(log(f.status.camera.version))
            assertTrue(f.card().installed)
            assertTrue(f.card().writable)
            assertTrue(f.backups.listFiles()!!.single().isFile)
        }
    }

    @Test fun failedStartupRequiresTheRecordedEarlierTargetAndTheSameCard()=runBlocking {
        for(target in HybridFixtures.earlier.keys) {
            val f=Fixture()
            val before=f.originals()
            f.start()
            val image=modules.getValue(target)
            f.changeTarget(image.sha256())
            f.root.resolve("HACK.BIN").writeBytes(image)
            val report=f.root.resolve("HACKLOG.TXT")
            report.writeText(refusal())
            assertEquals(HybridUpdate.Phase.CHECK_FILES,f.service().inspectTransfer(f.card()))
            val failure=refusal(HybridFixtures.version(target))
            report.writeText(failure)
            val other=Fixture()
            other.root.resolve("HACK.BIN").writeBytes(image)
            other.root.resolve("HACKLOG.TXT").writeText(failure)
            assertEquals(f.d.id,other.d.id) // TestDrive deliberately reuses one id.
            val same=other.originals()
            val service=f.service()
            assertEquals(HybridUpdate.Phase.CHECK_FILES,service.inspectTransfer(other.card(),true))
            assertTrue(runCatching { service.discardPartial(other.card(),failed) }.isFailure)
            assertEquals(same,other.originals())
            assertTrue(service.pending)
            assertEquals(failed,service.inspectTransfer(f.card()))
            service.discardPartial(f.card(),failed)
            assertEquals(before-"HACKLOG.TXT",f.originals()-"HACKLOG.TXT")
        }
    }

    @Test fun missingMalformedMixedOrDuplicateReportsCannotTriggerRecovery()=runBlocking {
        val f=Fixture()
        f.start()
        val file=f.root.resolve("HACKLOG.TXT")
        val exact=refusal()
        file.writeText(exact)
        val reviewed=f.card()
        val restart=f.service()
        assertEquals(failed,restart.inspectTransfer(reviewed))
        for(bad in listOf("",exact.trimEnd(),exact+exact,exact+log(HybridKit.VERSION),
            log(HybridKit.VERSION)+exact,exact.replace("00400000","bad"),
            exact.replace("v008","v012"),exact.replace("firmware.","firmware?"),
            exact.replace("\r\n","\n"),refusal(f.status.camera.version),refusal("unknown"),
            log(f.status.camera.version)+log(HybridKit.VERSION))) {
            file.writeText(bad)
            val before=f.originals()
            assertEquals(HybridUpdate.Phase.CHECK_FILES,restart.inspectTransfer(f.card(),true))
            assertTrue(runCatching { restart.discardPartial(reviewed,failed) }.isFailure)
            assertEquals(before,f.originals())
            assertTrue(restart.pending)
        }
        val current=f.boot()
        assertTrue(runCatching { restart.discardPartial(reviewed,failed) }.isFailure)
        assertEquals(HybridUpdate.Phase.VERIFY,restart.inspectTransfer(f.card(),true))
        assertEquals(confirmed,restart.inspectTransfer(f.card(),true,current))
    }

    @Test fun changedModulesSettingsOrOtherSoftwareBlockRollbackEvenAfterReview()=runBlocking {
        for(change in 0..7) {
            val f=Fixture()
            f.start()
            f.root.resolve("HACKLOG.TXT").writeText(refusal())
            val service=f.service()
            val reviewed=f.card()
            assertEquals(failed,service.inspectTransfer(reviewed))
            val parked=f.root.listFiles()!!.single { HybridUpdate.reserved.matches(it.name) }
            when(change) {
                0 -> parked.writeBytes(old)
                1 -> f.root.resolve("HACK.BIN").writeBytes(modules.getValue(0x302))
                2 -> f.root.resolve("HACKMERA.DAT").writeText("changed")
                3 -> f.root.resolve("HACK.INI").writeText("unrelated")
                4 -> f.root.resolve("JH_unknown.bin").writeText("unknown installer")
                5 -> f.root.resolve("HI000000.TAG").writeText("another install")
                6 -> f.root.resolve("HMLINK.ID").writeText("Hackmera 12345678-0000-4000-8000-0123456789ab")
                7 -> f.root.resolve("HMN"+parked.name.drop(3)).writeText("unrelated")
            }
            val before=f.originals()
            assertTrue(service.inspectTransfer(f.card(),true) in
                setOf(HybridUpdate.Phase.OTHER_CARD,HybridUpdate.Phase.CHECK_FILES))
            assertTrue(runCatching { service.discardPartial(reviewed,failed) }.isFailure)
            assertTrue(service.pending)
            assertEquals(before,f.originals())
        }
    }

    @Test fun changedDocumentOrLostConnectionStopsRecoveryBeforeTheNextMove()=runBlocking {
        val f=Fixture()
        val before=f.originals()
        f.start()
        f.root.resolve("HACKLOG.TXT").writeText(refusal())
        val service=f.service()
        val card=f.card()
        val reviewed=card.copy(index=card.index+("HACK.BIN" to card.index.getValue("HACK.BIN").copy(token="previous document")))
        val intact=f.originals()
        assertTrue(runCatching { service.discardPartial(reviewed,failed) }.isFailure)
        assertEquals(intact,f.originals())

        // Drop the connection immediately after the failed module becomes inert.
        val active=f.root.resolve("HACK.BIN")
        assertTrue(runCatching { service.discardPartial(card,failed) { active.exists() } }.isFailure)
        assertFalse(active.exists())
        assertEquals(intact.values.sorted(),f.originals().values.sorted())
        val restart=f.service()
        assertEquals(failed,restart.inspectTransfer(f.card()))
        restart.discardPartial(f.card(),failed)
        assertEquals(before-"HACKLOG.TXT",f.originals()-"HACKLOG.TXT")
    }

    @Test fun recoveryResumesAfterEachMoveOrDeleteWithoutLosingTheOriginal()=runBlocking {
        for(failAt in 5..7) {
            val f=Fixture(failAt)
            val before=f.originals()
            f.start()
            f.root.resolve("HACKLOG.TXT").writeText(refusal())
            assertTrue(runCatching { f.service().discardPartial(f.card(),failed) }.isFailure)
            assertTrue(before.getValue("HACK.BIN") in f.originals().values)
            val restart=f.service()
            val phase=restart.inspectTransfer(f.card(),true)
            assertEquals(if(failAt==7) interrupted else failed,phase)
            restart.discardPartial(f.card(),phase)
            assertFalse(restart.pending)
            assertEquals(before-"HACKLOG.TXT",f.originals()-"HACKLOG.TXT")
        }
    }

    @Test fun interruptionAfterEveryWrite()=runBlocking {
        for(i in 1..5) {
            val f=Fixture(i)
            val before=f.originals()
            val out=runCatching { f.start() }
            if(i<5) assertTrue(out.isFailure)
            val recovery=f.service()
            assertTrue(recovery.pending)
            if(i<=3) {
                assertEquals(interrupted,recovery.inspectTransfer(f.card(),true))
                recovery.discardPartial(f.card())
                assertEquals(before,f.originals())
            } else {
                assertEquals(again,recovery.inspectTransfer(f.card(),true))
                val current=f.boot()
                if(i==5) {
                    assertEquals(HybridUpdate.Phase.CHECK_FILES,recovery.inspectTransfer(f.card(),true,current))
                    assertEquals(HybridUpdate.Phase.VERIFY,recovery.inspectTransfer(f.card(),true))
                    assertTrue(recovery.pending)
                }
                assertEquals(confirmed,recovery.inspectTransfer(f.card(),true,current))
            }
            assertFalse(recovery.pending)
        }
    }

    @Test fun refuseUnmatchedChecksMissingConsentAndOtherFiles()=runBlocking {
        for(i in 0..7) {
            val f=Fixture()
            val past=when(i) {
                2->f.history.copy(helper="old")
                3->f.history.copy(config="new")
                4->f.history.copy(report=response(0x9107))
                5->f.history.copy(drive="other")
                else->f.history
            }
            if(i==6) f.root.resolve("JH_000.bin").writeText("another update")
            if(i==7) f.root.resolve("HMN00000.MOD").writeText("someone else's file")
            val before=f.originals()
            val actual=if(i==1) response() else f.proof
            val checks=LegacyChecks(index,folder.newFolder(),File("src/main/assets/checks/v008.arm").readBytes())
            assertTrue(runCatching { f.service().beginVerified(f.card(),past,checks,i!=0,{actual}) }.isFailure)
            assertEquals(before,f.originals())
            assertTrue(f.backups.listFiles()!!.isEmpty())
        }
    }

    @Test fun losingLiveIdentityDoesNotActivateAnUpdate()=runBlocking {
        for(stop in 2..4) {
            val f=Fixture()
            val original=f.originals()
            var n=0
            assertTrue(runCatching {
                f.service().beginLinked(f.card(),f.status,true,{if(++n==stop) f.status.copy(panel=0x9107) else f.status})
            }.isFailure)
            if(f.service().pending) f.service().discardPartial(f.card())
            assertEquals(original,f.originals())
        }
    }

    @Test fun leaveUnrelatedDataUntouchedDuringRecovery()=runBlocking {
        val f=Fixture(2)
        assertTrue(runCatching { f.start() }.isFailure)
        f.root.listFiles()!!.single { HybridUpdate.reserved.matches(it.name) }.writeText("changed")
        val before=f.originals()
        assertEquals(HybridUpdate.Phase.CHECK_FILES,f.service().inspectTransfer(f.card(),true))
        assertTrue(runCatching { f.service().discardPartial(f.card()) }.isFailure)
        assertEquals(before,f.originals())
    }
}
