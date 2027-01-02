package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.HybridRestore.Phase
import computer.jakub.hackmera.camera.InstalledProgram.Match
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

/** All writes target disposable directories. The optional private v008 input
 * is only read and never included in the repository. */
class HybridRestoreTest {
    @get:Rule val folder=TemporaryFolder()
    private val kit=HybridKit.load { File("src/main/assets",it).readBytes() }
    private val helper=File("src/main/assets/checks/v008.arm").readBytes()
    private val old=ByteArray(65536) { (it*7+1).toByte() }
    private val releases=ReleaseIndex(JSONObject(File("src/main/assets/legacy.json").readText()).apply {
        getJSONObject("v008").getJSONObject("previous").put(old.sha256(),"0.2.7-dev")
    }.toString())
    private val original by lazy {
        val path=System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue("Requires the private v008 original",path!=null)
        File(checkNotNull(path)).inputStream().use { it.prefix(OriginalProgram.LENGTH) }
    }
    private fun ByteArray.stamp() { le().putInt(60,checksum(this,0,60)) }
    private fun sensor(request:ByteArray,panel:Int=0x9109):ByteArray = request.copyOf().apply {
        this[3]='I'.code.toByte()
        byteArrayOf(1,5,0x3c,1,1,68,10,20,10,20,10,20).copyInto(this,6)
        for(i in 0..2)le().putShort(18+i*2,panel.toShort())
        stamp()
    }
    private fun File.damage() {
        writeBytes(readBytes().apply { this[lastIndex]=(last().toInt() xor 1).toByte() })
    }

    private inner class Fixture(legacy:Boolean=false,delay:Boolean=false,panel:Int=0x9109,
                                backup:Boolean=true,sameCard:Boolean=false,alterChip:(ByteArray)->Unit={}) {
        val root=folder.newFolder()
        val records=folder.newFolder()
        val backups=folder.newFolder()
        val store=folder.newFolder()
        val retained=folder.newFolder()
        val target=root.resolve(OriginalProgram.NAME)
        private val base=TestDrive(root)
        val operations=mutableListOf<String>()
        var interrupt:String?=null
        private fun record(op:String) {
            operations+=op
            if(interrupt==op)throw IOException("Lost connection after $op")
        }
        val drive=object:Drive by base {
            override fun available()=64L*1024*1024
            override fun create(folder:Entry?,name:String,directory:Boolean):Entry {
                assertNull(folder)
                assertFalse(name.startsWith("JH_",true))
                return base.create(folder,name,directory).also { record(if(name.endsWith(".TAG"))"create marker" else "create") }
            }
            override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                assertFalse(file.key.startsWith("JH_"))
                base.writeNew(file,write)
                record(if(file.name.endsWith(".TAG"))"write marker" else "write")
            }
            override fun rename(file:Entry,name:String):Entry {
                assertEquals(OriginalProgram.NAME,name)
                assertEquals(OriginalProgram.DIGEST,base.read(file,OriginalProgram.LENGTH).sha256())
                return base.rename(file,name).also { record("rename") }
            }
            override fun delete(file:Entry) {
                base.delete(file)
                record(if(file.name.endsWith(".TAG"))"delete marker" else "delete")
            }
        }
        fun checks()=LegacyChecks(releases,retained,helper)
        fun service()=HybridRestore(releases,kit,checks(),OriginalStore(store),records,backups)
        fun card()=inspect(drive,releases)
        fun inventory()=root.walk().filter { it.isFile }.associate { it.relativeTo(root).path to it.readBytes().sha256() }
        val session:File
        val live:SensorReport
        val reviewed:Card
        val history:LegacyChecks.History
        init {
            val program=original.inputStream().use(OriginalStore(store)::importFile)
            val config=CardFormat(listOf(Simulation.example()),Preferences(delayedStartup=delay),BuildFamily.EARLY)
            val parts=kit.install(HardwareMatch.SUPPORTED,program,config)
            root.resolve("DCIM").mkdir()
            root.resolve("DCIM/PICT0001.jpg").writeBytes(ByteArray(1400){5})
            root.resolve("HACK.BIN").writeBytes(if(legacy)old else parts[0].copy())
            root.resolve("HACKMERA.DAT").writeBytes(parts[1].copy())
            root.resolve("HMLINK.ID").writeText("Hackmera 12345678-9abc-4def-89ab-cdef12345678")
            val version=if(legacy)"0.2.7-dev" else HybridKit.VERSION
            root.resolve("HACKLOG.TXT").writeText("Hackmera $version v008 at 00100100\r\nApplied config "+
                checksum(parts[1].copy(),8).hex8()+".\r\nReady. Films 1. RAW support 1. Startup 0.\r\n")

            if(sameCard) {
                val log=root.resolve("HACKLOG.TXT")
                log.writeText(log.readText().replace("Applied config","Link 00000017.\r\nApplied config"))
                root.resolve("SPIDCIM").mkdir()
                root.resolve("RAW").mkdir()
                root.resolve("RAW/PICT0001.DNG").writeBytes(ByteArray(130000){5})
                root.resolve("HMETA").mkdir()
                root.resolve("HMETA/PICT0001.HMR").writeBytes(ByteArray(100){7})
                root.resolve("RAWPAIR.TXT").writeText("PICT0001")
                root.resolve("NOTES.TXT").writeText("unrelated file")
                for(i in 0..1) root.resolve("HMST$i.DAT").writeBytes(ByteArray(28).apply {
                    "HMS1".toByteArray().copyInto(this)
                    parts[1].copy().copyInto(this,8,4,8)
                    le().putInt(12,i+1)
                    le().putInt(4,checksum(this,8))
                })
            }
            // Emulate just the helper's two responses, using the phone's real requests.
            checks().begin(inspect(base,releases),backup,true)
            val report=sensor(root.resolve(SensorReport.REQUEST).readBytes(),panel)
            live=SensorReport.live(report)
            root.resolve(SensorReport.RESULT).writeBytes(report)
            if(backup) {
                val chip=ByteArray(Snapshot.SIZE){-1}
                parts.last().copy().copyInto(chip)
                chip.fill(42,0x170000)
                alterChip(chip)
                root.resolve(Snapshot.IMAGE).writeBytes(chip)
                val receipt=root.resolve(Snapshot.REQUEST).readBytes()
                receipt[7]=2
                receipt.le().putInt(12,checksum(chip))
                receipt.stamp()
                root.resolve(Snapshot.RECEIPT).writeBytes(receipt)
            }
            session=checks().finish(base,backups,false).directory
            reviewed=card()
            history=checkNotNull(checks().lastCheck(reviewed))
            assertTrue(live.sameCheck(history.report))
        }
        suspend fun start(accepted:Boolean=true,power:Boolean=true,read:suspend ()->SensorReport={live})=
            service().begin(reviewed,history,accepted,power,read)
        suspend fun ownerStart(accepted:Boolean=true,power:Boolean=true,read:suspend ()->SensorReport={live})=
            service().begin(reviewed,history,accepted,power,read,ownerDiagnostic=true)
        fun updater()=HybridUpdate(releases,kit,records,backups)
        fun updateCard()=inspect(TestDrive(root),releases)
        suspend fun update(accepted:Boolean=true,read:suspend ()->SensorReport={live},progress:(Float)->Unit={})=
            updater().beginVerified(updateCard(),history,checks(),accepted,read,progress)
        fun assertProgram(expected:Match) {
            val image=checks().verifiedSnapshot(updateCard(),history)
            try { assertEquals(expected,InstalledProgram.classify(image)) } finally { image.fill(0) }
        }
    }

    private suspend fun refused(block:suspend ()->Unit) {
        try { block() } catch(_:Exception) { return }
        fail("The operation should have stopped")
    }

    @Test fun legacyUpdateAcceptsAllThreeVerifiedHackmeraProgramsAndOnlyReplacesTheModule()=runBlocking {
        for(match in listOf(Match.HACKMERA,Match.WEB_SOUNDS,Match.EARLY_WEB)) {
            val f=Fixture(legacy=true) { chip ->
                when(match) {
                    // Keep the first WAV header, silence its samples and clear the padding.
                    Match.WEB_SOUNDS -> chip.fill(0,0x121e00+44,0x122e00)
                    Match.EARLY_WEB -> original.copyInto(chip,0x1fae8,0x1fae8,0x1faec)
                    else -> Unit
                }
            }
            f.assertProgram(match)
            val before=f.inventory()
            var reads=0
            assertEquals(HybridUpdate.Phase.RESTART,f.update(read={ reads++;f.live }))
            assertTrue(reads>=3)
            val files=f.inventory()
            val parked=files.keys.single { it.startsWith("HMP") && HybridUpdate.reserved.matches(it) }
            assertEquals(old.sha256(),files[parked])
            assertEquals(before+("HACK.BIN" to HybridKit.MODULE),files-parked)
            assertEquals(HybridUpdate.Phase.RESTART,f.updater().inspectTransfer(f.updateCard()))
        }
    }

    private suspend fun Fixture.refuseUpdate(accepted:Boolean=true,read:suspend ()->SensorReport={live},
                                              progress:(Float)->Unit={}) {
        val before=inventory()
        refused { update(accepted,read,progress) }
        assertFalse(updater().pending)
        assertEquals(before,inventory())
    }

    @Test fun legacyUpdateRejectsOriginalAndUnknownProgramsEvenWithValidReceipts()=runBlocking {
        val stock=Fixture(legacy=true) { original.copyInto(it) }
        stock.assertProgram(Match.ORIGINAL)
        stock.refuseUpdate()
        val unknown=Fixture(legacy=true) { it[0x110000]=(it[0x110000].toInt() xor 1).toByte() }
        unknown.assertProgram(Match.UNKNOWN)
        unknown.refuseUpdate()
    }

    @Test fun legacyUpdateRejectsAnotherVerifiedModification()=runBlocking {
        val path=System.getenv("HACKMERA_TEST_EXTERNAL_UPDATE")
        Assume.assumeNotNull(path)
        val f=Fixture(legacy=true) { chip ->
            File(checkNotNull(path)).inputStream().use { it.prefix(0x170000) }.copyInto(chip)
        }
        f.assertProgram(Match.OTHER_MOD)
        f.refuseUpdate()
    }

    @Test fun legacyUpdateRejectsTheDiagnosticProgram()=runBlocking {
        val path=System.getenv("HACKMERA_TEST_LAB")
        Assume.assumeNotNull(path)
        val f=Fixture(legacy=true) { chip ->
            File(checkNotNull(path),Snapshot.IMAGE).inputStream().use { it.prefix(OriginalProgram.LENGTH) }.copyInto(chip)
        }
        f.assertProgram(Match.LAB)
        f.refuseUpdate()
    }

    private fun diagnostic(panel:Int=0x9109,sameCard:Boolean=false,alter:(ByteArray)->Unit={}):Fixture {
        val path=System.getenv("HACKMERA_TEST_LAB")
        Assume.assumeNotNull(path)
        return Fixture(panel=panel,sameCard=sameCard) { chip ->
            val program=File(checkNotNull(path),Snapshot.IMAGE).inputStream().use { it.prefix(OriginalProgram.LENGTH) }
            try {
                assertEquals(OriginalProgram.LENGTH,program.size)
                program.copyInto(chip)
                alter(chip)
            } finally { program.fill(0) }
        }
    }

    private val Fixture.receipts get()=RestoreHistory(File(records,"history"))
    private val Fixture.trial get()=OwnerReinstall(receipts,checks(),backups)
    private val Fixture.installer get()=FirstInstall(releases,kit,OriginalStore(store),records,backups)
    private suspend fun activeOwner():Fixture {
        Assume.assumeTrue(OwnerReinstall.enabled)
        val f=diagnostic(sameCard=true)
        assertEquals(Phase.READY,f.ownerStart())
        assertTrue(f.service().ownerReady())
        f.receipts.remember(f.card())
        return f
    }
    private suspend fun confirmedOwner():Fixture {
        val f=activeOwner()
        f.service().clear(f.card(),true,f.trial) { true }
        assertFalse(f.service().pending)
        assertEquals(f.history.checkId,f.trial.inspect(f.card()).checkId)
        // The real restore takes longer than the backup name's one-second resolution.
        val backup=f.backups.listFiles()!!.single { it.name.startsWith("Hackmera-card-") }
        assertTrue(backup.renameTo(f.backups.resolve("restored.zip")))
        return f
    }
    private suspend fun Fixture.reinstall(accepted:Boolean=true,power:Boolean=true,delay:Boolean=false,
                                          live:suspend ()->HardwareMatch={HardwareMatch.UNKNOWN})=
        installer.begin(updateCard().copy(afterRestore=true),accepted,power,live,delayedStartup=delay,owner=trial)
    private fun Fixture.status(seq:Long)=HybridStatus(CameraReport(0,0x140a,HybridKit.VERSION,HybridKit.BUILD,
        1000,seq,0,3,12,null,1,checkNotNull(card().config?.fingerprint),0,2025,0),0x9109,0,1,0,0)

    @Test fun ownerReinstallNeedsAnExplicitDebugBuildAndMoreThanAnOldProgramAndWarning()=runBlocking {
        val f=diagnostic(sameCard=true)
        f.receipts.remember(f.card())
        val initial=f.inventory()
        refused { f.trial.inspect(f.card()) }
        refused { f.reinstall() }
        refused { f.installer.begin(f.updateCard().copy(afterRestore=true),true,true,{ HardwareMatch.UNKNOWN }) }
        assertEquals(initial,f.inventory())
    }

    @Test fun ownerReinstallBlocksCancelledLostOrIncompleteRestoreConfirmation()=runBlocking {
        val ordinary=activeOwner()
        ordinary.service().clear(ordinary.card(),true)
        refused { ordinary.reinstall() }
        val disconnected=activeOwner()
        refused { disconnected.service().clear(disconnected.card(),true,disconnected.trial) { false } }
        assertTrue(disconnected.target.exists())
        for(stop in listOf("delete","delete marker")) {
            val f=activeOwner()
            f.interrupt=stop
            refused { f.service().clear(f.card(),true,f.trial) { true } }
            f.interrupt=null
            assertFalse(f.service().ownerReady(Phase.INTERRUPTED))
            assertFalse(f.receipts.awaitingReinstall())
            refused { f.service().clear(f.card(),true,f.trial) { true } }
            f.service().clear(f.card(),true)
            refused { f.reinstall() }
            assertTrue(f.receipts.applies(f.card()))
        }
        val lost=diagnostic(sameCard=true)
        lost.interrupt="rename"
        refused { lost.ownerStart() }
        assertEquals(Phase.READY,lost.service().inspectTransfer(lost.card()))
        assertFalse(lost.service().ownerReady())
        lost.receipts.remember(lost.card())
        refused { lost.service().clear(lost.card(),true,lost.trial) { true } }
    }

    @Test fun ownerConfirmationCanResumeOnlyAfterVerifiedCleanup()=runBlocking {
        suspend fun disconnected():Fixture {
            val f=activeOwner()
            // The USB identity is lost only after both deletes returned.
            refused { f.service().clear(f.card(),true,f.trial) { f.target.exists() } }
            assertFalse(f.target.exists())
            assertTrue(f.root.listFiles()!!.none { HybridRestore.reserved.matches(it.name) })
            assertTrue(f.service().pending)
            assertEquals(Phase.INTERRUPTED,f.service().inspectTransfer(f.card()))
            assertTrue(f.service().ownerReady(Phase.INTERRUPTED))
            assertFalse(f.receipts.awaitingReinstall())
            refused { f.trial.inspect(f.card()) }
            return f
        }
        val f=disconnected()
        val unchanged=f.inventory()
        refused { f.service().clear(f.card(),true,f.trial) { false } }
        val log=f.root.resolve("HACKLOG.TXT")
        val kept=log.readBytes()
        log.damage()
        refused { f.service().clear(f.card(),true,f.trial) { true } }
        log.writeBytes(kept)
        assertFalse(f.receipts.awaitingReinstall())
        val before=f.operations.toList()
        f.receipts.remember(f.card())
        f.service().clear(f.card(),true,f.trial) { true }
        assertFalse(f.service().pending)
        assertEquals(f.history.checkId,f.trial.inspect(f.card()).checkId)
        assertEquals(unchanged,f.inventory())
        assertEquals(before,f.operations)

        val closed=disconnected()
        closed.service().clear(closed.card(),true)
        refused { closed.trial.inspect(closed.card()) }
        assertTrue(closed.receipts.applies(closed.card()))
    }

    @Test fun ownerReinstallRequiresUniqueMatchingDriveMarkerProofAndFreshConsent()=runBlocking {
        val f=confirmedOwner()
        val before=f.inventory()
        refused { f.reinstall(accepted=false) }
        refused { f.reinstall(power=false) }
        refused { f.reinstall(delay=true) }
        refused { f.reinstall { HardwareMatch.SUPPORTED } }
        refused { f.reinstall { HardwareMatch.UNSUPPORTED } }
        val other=inspect(object:Drive by f.drive { override val id="clone" },releases)
        refused { f.trial.inspect(other) }
        for(name in listOf("HACK.BIN","HACKMERA.DAT","HMLINK.ID","HACKLOG.TXT","HMST0.DAT","HMST1.DAT")) {
            val file=f.root.resolve(name)
            val original=file.readBytes()
            file.damage()
            refused { f.reinstall() }
            file.writeBytes(original)
        }
        for(name in listOf("HACK.INI","HMOTHER.DAT","JH_NEW.bin","HI3421FE.TAG","HMPEND.TMP")) {
            val file=f.root.resolve(name)
            file.writeText("interrupted")
            refused { f.reinstall() }
            assertTrue(file.delete())
        }
        f.receipts.remember(other)
        refused { f.reinstall() }
        assertEquals(before,f.inventory())
        assertTrue(f.receipts.applies(f.card()))
    }

    @Test fun ownerReinstallRechecksPrivateFilesAndAttachmentAfterStaging()=runBlocking {
        for(stop in listOf("archive","snapshot","backup","config","connection")) {
            val f=confirmedOwner()
            val original=f.inventory()
            var tried=false
            refused {
                f.reinstall {
                    if(f.root.listFiles()!!.any { it.name.endsWith(".TMP") }) {
                        tried=true
                        when(stop) {
                            "archive" -> assertTrue(f.backups.listFiles()!!.single { it.name.startsWith("Installed-") }.delete())
                            "snapshot" -> f.session.resolve("verified/"+Snapshot.IMAGE).damage()
                            "backup" -> assertTrue(f.backups.listFiles()!!.single { it.name.startsWith("Hackmera-card-") }.delete())
                            "config" -> f.root.resolve("HMST0.DAT").damage()
                            else -> error("disconnected")
                        }
                    }
                    HardwareMatch.UNKNOWN
                }
            }
            assertTrue(tried)
            assertFalse(f.inventory().keys.any { it.startsWith("JH_") })
            assertTrue(f.installer.neverPublished())
            f.installer.clear(f.updateCard(),false)
            if(stop!="config") assertEquals(original,f.inventory())
        }
    }

    @Test fun ownerCancellationLeavesOriginalSettingsLinkAndEveryPhotoInPlace()=runBlocking {
        val f=confirmedOwner()
        val before=f.inventory()
        assertEquals(FirstInstall.Phase.READY,f.reinstall())
        refused { f.installer.clear(f.updateCard(),false) }
        f.installer.clear(f.updateCard(),false) { true }
        assertEquals(before,f.inventory())
        assertTrue(f.receipts.applies(f.card()))
        refused { f.trial.inspect(f.card()) }
    }

    @Test fun ownerReinstallPublishesOnlyNormalInstallerAndNeedsNewLiveStartup()=runBlocking {
        val f=confirmedOwner()
        val before=f.inventory()
        assertEquals(FirstInstall.Phase.READY,f.reinstall())
        val wrote=f.inventory()-before.keys
        assertEquals(2,wrote.size)
        assertTrue(wrote.keys.any { it.matches(Regex("HI[A-F0-9]{6}[.]TAG")) })
        assertEquals(HybridKit.DEFAULT,wrote["JH_5408202612250101_0852BD42.bin"])
        assertEquals(before,f.inventory()-wrote.keys)
        assertEquals("00000017",f.installer.priorBoot())
        val backup=f.backups.listFiles()!!.single { it.name.startsWith("Hackmera-card-") }
        ZipFile(backup).use { zip ->
            for((name,digest) in before-"NOTES.TXT")
                assertEquals(digest,zip.getInputStream(zip.getEntry(name)).use { it.readBytes().sha256() })
        }
        refused { f.installer.clear(f.updateCard(),true,confirmed=f.status(0x17)) }
        val log=f.root.resolve("HACKLOG.TXT")
        log.writeText(log.readText().replace("Link 00000017","Link 00000018"))
        assertEquals(FirstInstall.Phase.RECHECK,f.installer.inspectTransfer(f.updateCard()))
        refused { f.installer.clear(f.updateCard(),false) { true } }
        refused { f.installer.clear(f.updateCard(),true) }
        refused { f.installer.clear(f.updateCard(),true,confirmed=f.status(0x17)) }
        refused { f.installer.clear(f.updateCard(),true,confirmed=f.status(0x18).copy(panel=0x9107)) }
        f.installer.clear(f.updateCard(),true,confirmed=f.status(0x18))
        assertEquals(before-"HACKLOG.TXT",f.inventory()-"HACKLOG.TXT")
        assertTrue(f.receipts.applies(f.card()))
        assertTrue(f.receipts.retire(f.card()))
        assertFalse(f.receipts.applies(f.card()))
    }

    @Test fun ordinaryRestoreRejectsLabEvenWithAValidCurrentCardAndMatchingLiveCheck()=runBlocking {
        val f=diagnostic()
        f.assertProgram(Match.LAB)
        assertTrue(HybridRestore.eligible(f.reviewed))
        assertTrue(f.history.backedUp && f.history.original==HybridKit.MODULE)
        assertEquals(HardwareMatch.SUPPORTED,f.live.hardware)
        assertTrue(f.live.sameCheck(f.history.report))
        val before=f.inventory()
        // The helper already saved its software backup. Keep it byte-for-byte intact.
        fun backups()=f.backups.listFiles()!!.associate { it.name to it.readBytes().sha256() }
        val saved=backups()
        var reads=0
        val error=runCatching { f.start { reads++;f.live } }.exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message?.contains("installed program differs")==true)
        assertEquals(1,reads)
        assertTrue(f.operations.isEmpty() && !f.target.exists())
        assertEquals(before,f.inventory())
        assertTrue(f.records.listFiles()!!.isEmpty() && !f.service().pending)
        assertEquals(saved,backups())
    }

    @Test fun ownerOptionDoesNotBroadenTheStandardSourceList() {
        val expected=mutableSetOf(Match.HACKMERA)
        if(BuildConfig.DEBUG && BuildConfig.OWNER_DIAGNOSTIC_RESTORE) expected.add(Match.LAB)
        if(!BuildConfig.DEBUG) assertFalse(BuildConfig.OWNER_DIAGNOSTIC_RESTORE)
        assertEquals(expected,Match.entries.filter { HybridRestore.sourceAllowed(it) }.toSet())
        assertFalse(HybridRestore.sourceAllowed(null))
    }

    @Test fun explicitOwnerTestIsLockedExceptInAnOptedInDebugBuild()=runBlocking {
        val f=diagnostic(sameCard=true)
        f.assertProgram(Match.LAB)
        val before=f.inventory()
        val chip=f.backups.listFiles()!!.single()
        val digest=chip.readBytes().sha256()
        if(BuildConfig.DEBUG && BuildConfig.OWNER_DIAGNOSTIC_RESTORE) {
            var reads=0
            assertEquals(Phase.READY,f.ownerStart { reads++;f.live })
            assertTrue(reads>=3)
            assertArrayEquals(original,f.target.readBytes())
            assertEquals(HybridKit.MODULE,f.root.resolve("HACK.BIN").readBytes().sha256())
            f.service().clear(f.card(),true)
        } else {
            refused { f.ownerStart() }
            assertTrue(f.operations.isEmpty())
        }
        assertEquals(before,f.inventory())
        assertEquals(digest,chip.readBytes().sha256())
    }

    @Test fun ownerConsentCannotReplaceAnyOtherProgramOrSkipSafetyChecks()=runBlocking {
        val lab=diagnostic()
        refused { lab.ownerStart(accepted=false) }
        refused { lab.ownerStart(power=false) }
        val different=SensorReport.live(sensor(SensorReport.request(BuildFamily.EARLY)))
        refused { lab.ownerStart { different } }
        assertTrue(lab.operations.isEmpty())
        for(f in listOf(Fixture(),diagnostic(0x9107),
            diagnostic { it[321]=(it[321].toInt() xor 1).toByte() },
            diagnostic { it[OriginalProgram.LENGTH]=0 })) {
            refused { f.ownerStart() }
            assertTrue(f.operations.isEmpty())
        }
    }

    @Test fun ownerRestoreRejectsAnUnusableReinstallPathBeforeActivation()=runBlocking {
        Assume.assumeTrue(OwnerReinstall.enabled)
        val noBootLink=diagnostic()
        refused { noBootLink.ownerStart() }
        assertTrue(noBootLink.operations.isEmpty())
        val absent=diagnostic(sameCard=true)
        check(absent.root.resolve("SPIDCIM").delete())
        refused { absent.ownerStart() }
        assertTrue(absent.operations.isEmpty())
        val changed=diagnostic(sameCard=true)
        var reads=0
        refused { changed.ownerStart {
            if(++reads==3) changed.root.resolve("HMINTRO.DAT").writeText("changed")
            changed.live
        } }
        assertEquals(3,reads)
        assertFalse(changed.target.exists() || "rename" in changed.operations)
        val returning=activeOwner()
        val state=returning.root.resolve("HMST1.DAT")
        val saved=state.readBytes()
        state.damage()
        refused { returning.service().clear(returning.card(),true,returning.trial) { true } }
        assertTrue(returning.target.exists() && returning.service().ownerReady())
        state.writeBytes(saved)
        returning.service().clear(returning.card(),true,returning.trial) { true }
        assertEquals(returning.history.checkId,returning.trial.inspect(returning.card()).checkId)
    }

    @Test fun exactPrivateBackupMustSurviveTheFinalHandshake()=runBlocking {
        Assume.assumeTrue(BuildConfig.DEBUG && BuildConfig.OWNER_DIAGNOSTIC_RESTORE)
        val missing=diagnostic(sameCard=true)
        assertTrue(missing.backups.listFiles()!!.single().delete())
        refused { missing.ownerStart() }
        assertTrue(missing.operations.isEmpty())
        // Same program, different private request and sensor receipt.
        val swapped=diagnostic(sameCard=true)
        val other=diagnostic()
        other.backups.listFiles()!!.single().copyTo(swapped.backups.listFiles()!!.single(),overwrite=true)
        refused { swapped.ownerStart() }
        assertTrue(swapped.operations.isEmpty())
        for(archive in listOf(false,true)) {
            val f=diagnostic(sameCard=true)
            val file=if(archive) f.backups.listFiles()!!.single() else f.session.resolve("verified/"+Snapshot.IMAGE)
            var reads=0
            refused {
                f.ownerStart {
                    if(++reads==3) assertTrue(file.delete())
                    f.live
                }
            }
            assertEquals(3,reads)
            assertFalse(f.target.exists() || "rename" in f.operations)
            assertEquals(Phase.INTERRUPTED,f.service().inspectTransfer(f.card()))
            f.service().clear(f.card(),true)
        }
    }

    @Test fun legacyUpdateRequiresConsentTheSameLiveCheckAndAnIntactBackup()=runBlocking {
        val f=Fixture(legacy=true)
        f.refuseUpdate(accepted=false)
        val other=SensorReport.live(sensor(SensorReport.request(BuildFamily.EARLY)))
        f.refuseUpdate(read={ other })
        Fixture(legacy=true,backup=false).refuseUpdate()
        val image=f.session.resolve("verified/"+Snapshot.IMAGE)
        image.damage()
        f.refuseUpdate()
        assertTrue(image.delete())
        f.refuseUpdate()
    }

    @Test fun legacyUpdateChecksThePrivateProofAgainAfterArchivingAndBeforeStaging()=runBlocking {
        for(name in listOf(Snapshot.IMAGE,Snapshot.RECEIPT)) {
            val f=Fixture(legacy=true)
            var changed=false
            f.refuseUpdate { progress ->
                if(!changed && progress>0 && progress<.8f) {
                    f.session.resolve("verified/$name").damage()
                    changed=true
                }
            }
            assertTrue(changed)
            assertTrue(f.backups.listFiles()!!.any { it.name.startsWith("Hackmera-card-") })
        }
    }

    @Test fun exactPreviousRestoreRecordCanBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x30e)
    }

    @Test fun exact0313RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x30d)
    }

    @Test fun exact0312RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x30c)
    }

    @Test fun exact0311RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x30b)
    }

    @Test fun exact0310RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x30a)
    }

    @Test fun exact039RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x309)
    }

    @Test fun exact038RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x308)
    }

    @Test fun exact037RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x307)
    }

    @Test fun exact036RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x306)
    }

    @Test fun exact035RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x305)
    }

    @Test fun exact034RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x304)
    }

    @Test fun exact033RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x303)
    }

    @Test fun exact032RestoreRecordCanStillBeClearedWithoutAllowingANewRestore()=runBlocking {
        verifyEarlierRestore(0x302)
    }

    private suspend fun verifyEarlierRestore(build:Int) {
        val version=HybridFixtures.version(build)
        val previous=HybridFixtures.priorCardModule(build)
        val f=Fixture()
        assertEquals(Phase.READY,f.start())
        val record=f.records.resolve("restore.json")
        record.writeText(record.readText().replace(HybridKit.MODULE,previous.sha256()))
        val restart=f.service()
        assertEquals(Phase.OTHER_CARD,restart.inspectTransfer(f.card()))
        val before=f.inventory()
        refused { restart.clear(f.card(),true) }
        assertEquals(before,f.inventory())
        f.root.resolve("HACK.BIN").writeBytes(previous)
        val log=f.root.resolve("HACKLOG.TXT")
        log.writeText(log.readText().replace(HybridKit.VERSION,version))
        assertEquals(Phase.READY,restart.inspectTransfer(f.card()))
        restart.clear(f.card(),true)
        assertFalse(restart.pending)
        assertFalse(f.target.exists())
        assertArrayEquals(previous,f.root.resolve("HACK.BIN").readBytes())
        assertFalse(HybridRestore.eligible(f.card()))
        assertTrue(HybridUpdate.offered(f.card()))
    }

    @Test fun publishesOnlyTheOriginalLastAndClearsItOnlyAfterConfirmation()=runBlocking {
        for(delay in listOf(false,true)) {
            val f=Fixture(delay=delay)
            val before=f.inventory()
            assertEquals(Phase.NONE,f.service().inspectTransfer(f.card()))
            var reads=0
            assertEquals(Phase.READY,f.start { reads++;f.live })
            assertTrue(reads>=3)
            assertEquals(listOf("create marker","write marker","create","write","rename"),f.operations)
            val files=f.inventory()
            val marker=files.keys.single { it.matches(Regex("HR[A-F0-9]{6}[.]TAG")) }
            assertEquals(before+(OriginalProgram.NAME to OriginalProgram.DIGEST),files-marker)
            assertArrayEquals(original,f.target.readBytes())
            val archive=f.backups.listFiles()!!.single { it.name.startsWith("Hackmera-card-") }
            ZipFile(archive).use { zip ->
                for((name,digest) in before)
                    assertEquals(digest,zip.getInputStream(zip.getEntry(name)).use { it.readBytes().sha256() })
            }
            val restart=f.service()
            assertTrue(restart.pending)
            assertEquals(Phase.READY,restart.inspectTransfer(f.card()))
            refused { f.start() }
            refused { restart.clear(f.card(),false) }
            assertTrue(f.target.isFile && restart.pending)
            restart.clear(f.card(),true)
            assertFalse(f.service().pending)
            assertEquals(Phase.NONE,f.service().inspectTransfer(f.card()))
            assertEquals(before,f.inventory())
        }
    }

    @Test fun requiresConsentFullPowerTheCurrentModuleAndACompleteCheck()=runBlocking {
        val current=Fixture()
        refused { current.start(accepted=false) }
        refused { current.start(power=false) }
        assertTrue(current.operations.isEmpty())
        for(f in listOf(Fixture(legacy=true),Fixture(panel=0x9107),Fixture(backup=false),
            Fixture { it[0x110000]=(it[0x110000].toInt() xor 1).toByte() })) {
            refused { f.start() }
            assertTrue(f.operations.isEmpty())
        }
    }

    @Test fun rechecksStoredBackupOriginalAndTheActualCardBeforeWriting()=runBlocking {
        for(i in 0..6) {
            val f=Fixture()
            when(i) {
                0 -> OriginalStore(f.store).clear()
                1 -> f.store.listFiles()!!.single().damage()
                2 -> f.session.resolve("verified/"+Snapshot.IMAGE).damage()
                3 -> f.root.resolve("HACKMERA.DAT").damage()
                4 -> f.root.resolve("HACK.BIN").damage()
                5 -> f.root.resolve("JH_OTHER.bin").writeText("another installation")
                6 -> f.root.resolve("HMLINK.ID").writeText("Hackmera 22345678-9abc-4def-89ab-cdef12345678")
            }
            val before=f.inventory()
            refused { f.start() }
            assertTrue("Unexpected card write in case $i",f.operations.isEmpty())
            assertEquals(before,f.inventory())
        }
    }

    @Test fun rejectsADifferentSessionEvenWithTheSameSupportedParts()=runBlocking {
        for(stop in 1..3) {
            val f=Fixture()
            val other=SensorReport.live(sensor(SensorReport.request(BuildFamily.EARLY)))
            var reads=0
            refused { f.start { if(++reads==stop)other else f.live } }
            assertEquals(stop,reads)
            assertFalse(f.target.exists())
        }
        val f=Fixture()
        val other=SensorReport.live(sensor(f.session.resolve(SensorReport.REQUEST).readBytes(),0x9107))
        refused { f.start { other } }
        assertTrue(f.operations.isEmpty())
    }

    @Test fun lostConnectionBeforeAndAfterRenameIsRecoverableAcrossAppRestarts()=runBlocking {
        for(stop in listOf("create marker","write marker","create","write","rename")) {
            val f=Fixture()
            val before=f.inventory()
            f.interrupt=stop
            refused { f.start() }
            val resumed=f.service()
            assertTrue(resumed.pending)
            assertEquals(stop=="rename",f.target.exists())
            assertEquals(if(stop=="rename") Phase.READY else Phase.INTERRUPTED,resumed.inspectTransfer(f.card()))
            refused { resumed.clear(f.card(),false) }
            resumed.clear(f.card(),true)
            assertFalse(f.service().pending)
            assertEquals(before,f.inventory())
        }
    }

    @Test fun cleanupCanResumeAfterEitherDeletionWithoutTouchingTheModule()=runBlocking {
        for(stop in listOf("delete","delete marker")) {
            val f=Fixture()
            val before=f.inventory()
            f.start()
            f.interrupt=stop
            refused { f.service().clear(f.card(),true) }
            assertFalse(f.target.exists())
            val resumed=f.service()
            assertEquals(Phase.INTERRUPTED,resumed.inspectTransfer(f.card()))
            resumed.clear(f.card(),true)
            assertFalse(resumed.pending)
            assertEquals(before,f.inventory())
        }
    }

    @Test fun rechecksTheStagedBytesAndMarkerBeforeActivation()=runBlocking {
        for(suffix in listOf(".TMP",".TAG")) {
            val f=Fixture()
            var damaged=false
            refused {
                f.service().begin(f.reviewed,f.history,true,true,{ f.live }) {
                    if(!damaged && f.operations.lastOrNull()=="write") {
                        f.root.listFiles()!!.single { file->file.name.endsWith(suffix) }.damage()
                        damaged=true
                    }
                }
            }
            assertTrue(damaged)
            assertFalse(f.target.exists() || "rename" in f.operations)
            val before=f.inventory()
            refused { f.service().clear(f.card(),true) }
            assertEquals(before,f.inventory())
        }
    }

    @Test fun lastHandshakeCannotMaskAChangedInstaller()=runBlocking {
        for(name in listOf("HACK.BIN",".TMP",".TAG","JH_NEW.bin","HACK.INI","HIABCDEF.TAG","hiabcdef.tmp")) {
            val f=Fixture()
            var reads=0
            refused {
                f.start {
                    if(++reads==3) {
                        if(name.startsWith(".")) f.root.listFiles()!!.single { it.name.endsWith(name) }.damage()
                        else f.root.resolve(name).writeText("changed")
                    }
                    f.live
                }
            }
            assertFalse("Activated after $name changed",f.target.exists() || "rename" in f.operations)
        }
    }

    @Test fun firstInstallFilesBlockRestoreRecoveryEvenWithAnEarlierScan()=runBlocking {
        for(active in listOf(false,true)) {
            val f=Fixture()
            val before=f.inventory()
            if(active) f.start() else {
                f.interrupt="write"
                refused { f.start() }
            }
            val reviewed=f.card()
            val restart=f.service()
            val prior=if(active) Phase.READY else Phase.INTERRUPTED
            assertEquals(prior,restart.inspectTransfer(reviewed))
            for(suffix in listOf("TAG","MOD","SET","TMP")) {
                val conflict=f.root.resolve("hiabcdef.$suffix")
                conflict.writeText("a different installation")
                val changed=f.inventory()
                assertEquals(Phase.CHECK_FILES,restart.inspectTransfer(f.card()))
                refused { restart.clear(reviewed,true) }
                assertEquals(changed,f.inventory())
                assertTrue(restart.pending)
                assertTrue(conflict.delete())
            }
            assertEquals(prior,restart.inspectTransfer(f.card()))
            restart.clear(f.card(),true)
            assertEquals(before,f.inventory())
        }
    }

    @Test fun neverRemovesUnownedOrAlteredFiles()=runBlocking {
        val f=Fixture()
        f.target.writeBytes(original)
        refused { f.service().clear(f.card(),true) }
        assertArrayEquals(original,f.target.readBytes())
        for(active in listOf(false,true)) {
            val owned=Fixture()
            val before=owned.inventory()
            if(active)owned.start() else {
                owned.interrupt="write"
                refused { owned.start() }
            }
            val reviewed=owned.card()
            val name=(owned.inventory().keys-before.keys).single { !it.endsWith(".TAG") }
            owned.root.resolve(name).damage()
            val changed=owned.inventory()
            val restart=owned.service()
            assertEquals(Phase.CHECK_FILES,restart.inspectTransfer(owned.card()))
            refused { restart.clear(reviewed,true) }
            assertEquals(changed,owned.inventory())
            assertTrue(restart.pending)
        }
    }

    @Test fun matchingRestoreBytesFromAnotherAttemptAreNotEnoughForCleanup()=runBlocking {
        val first=Fixture()
        val second=Fixture()
        first.start()
        second.start()
        val earlier=first.root.listFiles()!!.single { it.name.endsWith(".TAG") }
        val newer=second.root.listFiles()!!.single { it.name.endsWith(".TAG") }
        assertFalse(earlier.readBytes().contentEquals(newer.readBytes()))
        val reviewed=first.card()
        earlier.writeBytes(newer.readBytes())
        val changed=first.inventory()
        val restart=first.service()
        assertTrue(restart.inspectTransfer(first.card()) in setOf(Phase.CHECK_FILES,Phase.OTHER_CARD))
        refused { restart.clear(reviewed,true) }
        assertEquals(changed,first.inventory())
        assertTrue(restart.pending)
    }

    @Test fun anotherDriveCannotClaimAnExistingTransfer()=runBlocking {
        val f=Fixture()
        f.start()
        val sameFiles=object:Drive by f.drive { override val id="different drive" }
        val other=inspect(sameFiles,releases)
        val resumed=f.service()
        assertEquals(Phase.OTHER_CARD,resumed.inspectTransfer(other))
        refused { resumed.clear(other,true) }
        assertTrue(f.target.isFile && resumed.pending)
    }
}
