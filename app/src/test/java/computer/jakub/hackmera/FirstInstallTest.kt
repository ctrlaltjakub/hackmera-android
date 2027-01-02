package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.FirstInstall.Phase
import computer.jakub.hackmera.film.Simulation
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

/** No device access. Only the optional, privately supplied original is read outside the fixtures. */
class FirstInstallTest {
    @get:Rule val folder=TemporaryFolder()
    private val kit=HybridKit.load { File("src/main/assets",it).readBytes() }
    private val releases=ReleaseIndex(File("src/main/assets/legacy.json").readText())
    private val reference by lazy {
        val path=System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue("Requires the private v008 original",path!=null)
        File(checkNotNull(path)).inputStream().use { it.prefix(OriginalProgram.LENGTH) }
    }

    private val slots=listOf("HACKLOG.TXT","HMST0.DAT","HMST1.DAT")
    private val installedNames=slots+listOf("HACK.BIN","HACKMERA.DAT")

    private fun String.update()=startsWith("JH_",true)

    private fun settings(film:Simulation,delayed:Boolean)=
        CardFormat(listOf(film),Preferences(delayedStartup=delayed),BuildFamily.EARLY).encode()

    private fun assertBundled(config:CardFormat) {
        val film=config.films.single()
        val expected=Simulation.example()
        assertEquals("SWEET NOSTALGY",film.name)
        assertEquals(expected.cardId,film.cardId)
        assertEquals(expected.values,film.values)
        assertEquals(expected.icon.map { it.rgb565() },film.icon.map { it.rgb565() })
    }

    @Test fun currentAndPreviousSettingsMatchOnlyTheirApprovedStartupProfiles() {
        for(delayed in listOf(false,true)) {
            val current=settings(Simulation.example(),delayed)
            val previous=settings(Simulation.legacyExample(),delayed)
            assertBundled(CardFormat.decode(current))
            assertEquals(HybridKit.settingsDigest(delayed),current.sha256())
            assertEquals(HybridKit.settingsDigest(delayed,legacy=true),previous.sha256())
            assertNotEquals(current.sha256(),previous.sha256())
            assertNotEquals(HybridKit.settingsDigest(!delayed),current.sha256())
            assertNotEquals(HybridKit.settingsDigest(!delayed,legacy=true),previous.sha256())
        }
    }

    private inner class Fixture(original:Boolean=true,writable:Boolean=true,internalPhotos:Boolean=true) {
        val root=folder.newFolder()
        val backups=folder.newFolder()
        val records=folder.newFolder()
        val originals=OriginalStore(folder.newFolder())
        private val base=TestDrive(root,writable)
        val operations=mutableListOf<String>()
        var failAfter:Int?=null
        var afterPublish:(()->Unit)?=null
        var volumeId=root.absolutePath
        var liveReads=0
        var free=64L*1024*1024
        val initial:Map<String,String>

        init {
            if(original) originals.importFile(reference.inputStream())
            root.resolve("DCIM").mkdir()
            val photo=root.resolve("DCIM/PICT0001.JPG")
            photo.writeBytes(ByteArray(1024) { it.toByte() }) // Backups preserve opaque media bytes.
            if(internalPhotos) {
                root.resolve("SPIDCIM").mkdir()
                photo.copyTo(root.resolve("SPIDCIM/PICT0000.JPG"))
            }
            initial=inventory()
        }

        fun inventory()=root.walk().filter { it.isFile }.associate {
            it.relativeTo(root).invariantSeparatorsPath to it.readBytes().sha256()
        }

        fun retained()=inventory().filterKeys { it in installedNames } +
            ("HMLINK.ID" to root.listFiles()!!.single { it.extension=="TAG" }.readBytes().sha256())

        fun checkBackup() {
            val archive=backups.listFiles()!!.single { it.extension=="zip" }
            ZipFile(archive).use { zip ->
                for((name,digest) in initial) {
                    val entry=checkNotNull(zip.getEntry(name))
                    assertEquals(name,digest,zip.getInputStream(entry).use { it.readBytes().sha256() })
                }
            }
        }

        // Simulate losing the connection after the provider changed the card
        // but before the caller received its reply. Subsequent writes also fail.
        private fun connected() {
            if(failAfter==operations.size) throw IOException("Disconnected after operation ${operations.size}")
        }
        private fun record(op:String) {
            operations+=op
            connected()
        }
        val drive=object:Drive by base {
            override val id get()=volumeId
            override fun available()=free
            override fun create(folder:Entry?,name:String,directory:Boolean):Entry {
                connected()
                assertFalse("Created active update directly",name.update())
                return base.create(folder,name,directory).also { record("create") }
            }
            override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                connected()
                assertFalse("Wrote active update directly",file.name.update())
                base.writeNew(file,write)
                record("write")
            }
            override fun rename(file:Entry,name:String):Entry {
                connected()
                if(name.update()) {
                    checkBackup()
                    assertFalse(file.name.update())
                    assertTrue(root.listFiles()!!.none { it.name.update() })
                    assertProgram(File(file.token),name)
                }
                return base.rename(file,name).also { record(if(name.update()) "publish" else "rename"); if(name.update()) afterPublish?.invoke() }
            }
            override fun delete(file:Entry) {
                connected()
                base.delete(file)
                record("delete")
            }
        }

        fun assertProgram(file:File,name:String=file.name) {
            assertEquals(HybridKit.MODULE,root.resolve("HACK.BIN").readBytes().sha256())
            val cfg=CardFormat.decode(root.resolve("HACKMERA.DAT").readBytes())
            assertEquals(BuildFamily.EARLY,cfg.target)
            val delayed=cfg.settings.delayedStartup
            assertEquals(OriginalProgram.LENGTH.toLong(),file.length())
            assertEquals(if(delayed) HybridKit.DELAYED else HybridKit.DEFAULT,file.readBytes().sha256())
            assertEquals(if(delayed) "JH_5408202612250101_0852BCD7.bin" else "JH_5408202612250101_0852BD42.bin",name)
        }

        fun service(proof:File=records)=FirstInstall(releases,kit,originals,proof,backups)
        fun card()=inspect(drive,releases)
        fun phase()=service().inspectTransfer(card())
        suspend fun start(accepted:Boolean=true,fullBattery:Boolean=true,expected:Card=card(),delayed:Boolean=false,
                          live:suspend ()->HardwareMatch={ HardwareMatch.UNKNOWN })=
            service().begin(expected,accepted,fullBattery,{ liveReads++; live() },delayedStartup=delayed)
    }

    private suspend fun refused(block:suspend ()->Unit) {
        try { block() } catch(_:Exception) { return }
        fail("The first install operation should have stopped")
    }

    private suspend fun Fixture.noWrites(block:suspend ()->Unit) {
        val before=inventory()
        val count=operations.size
        refused(block)
        assertEquals(before,inventory())
        assertEquals(count,operations.size)
    }

    @Test fun requiresANewAttachmentWithItsOwnVolume() {
        val usb=listOf("usb-1")
        val own=listOf("phone-card")
        val camera=listOf("camera-card")
        val watch=InstallWatch()
        assertFalse(watch.observe(usb,own))
        assertFalse(watch.observe(emptyList(),own))
        assertFalse(watch.observe(usb,own))
        assertFalse(watch.observe(usb,own+camera))
        assertFalse(watch.observe(usb,camera))
        assertFalse(watch.observe(emptyList(),emptyList()))
        assertFalse(watch.observe(usb,emptyList()))
        assertTrue(watch.observe(usb,camera))
        assertTrue(watch.observe(usb,camera))
        assertFalse(watch.observe(usb,own))
        assertFalse(watch.observe(usb,camera))
        assertFalse(watch.observe(emptyList(),emptyList()))
        assertTrue(watch.observe(usb,camera))
        assertFalse(watch.observe(listOf("usb-2"),camera))
    }

    @Test fun onlyASingleMatchingRemovableRootCanBeSelected() {
        val authority="com.android.externalstorage.documents"
        val volume=listOf("A100-6DEF")
        assertTrue(InstallConnection.root(authority,"a100-6def:",volume))
        for(doc in listOf("primary:","A100-6DEF:DCIM","A100-6DEF:folder/","A100-6DEC:","A100-6DEF","home:"))
            assertFalse(InstallConnection.root(authority,doc,volume))
        assertFalse(InstallConnection.root("other.provider","A100-6DEF:",volume))
        assertFalse(InstallConnection.root(authority,"A100-6DEF:",emptyList()))
        assertFalse(InstallConnection.root(authority,"A100-6DEF:",volume+volume))
    }

    @Test fun requiresTheVerifiedReference()=runBlocking {
        val f=Fixture(original=false)
        f.noWrites { f.start() }
        assertEquals(Phase.NONE,f.phase())
    }

    @Test fun requiresConsentBatteryAnUnknownCameraAndBothStockFolders()=runBlocking {
        val f=Fixture()
        f.noWrites { f.start(accepted=false) }
        f.noWrites { f.start(fullBattery=false) }
        for(match in listOf(HardwareMatch.SUPPORTED,HardwareMatch.UNSUPPORTED))
            f.noWrites { f.start { match } }
        f.noWrites { f.start { throw IOException("Disconnected") } }
        f.free=1
        f.noWrites { f.start() }
        val missingDcim=Fixture()
        assertTrue(missingDcim.root.resolve("DCIM").renameTo(missingDcim.root.resolve("OTHER")))
        for(other in listOf(Fixture(writable=false),Fixture(internalPhotos=false),missingDcim))
            other.noWrites { other.start() }
    }

    @Test fun neverOverwritesAnExistingModuleUpdateOrOtherModification()=runBlocking {
        val f=Fixture()
        val reviewed=f.card()
        for(name in listOf("hack.bin","jh_other.bin","HACK.INI","SUPPORT/MONOTAB.BIN","HACKMERA.DAT")) {
            val file=f.root.resolve(name)
            file.parentFile!!.mkdirs()
            file.writeText("already here")
            f.noWrites { f.start() }
            f.noWrites { f.start(expected=reviewed) }
            assertTrue(file.delete())
        }
        f.root.resolve("HACK.BIN").writeBytes(kit.module(HardwareMatch.SUPPORTED).copy())
        f.root.resolve("HACK.INI").writeText("another installation")
        f.noWrites { f.start() }
    }

    @Test fun backsUpBothFoldersAndPublishesOnlyTheVerifiedProgramLast()=runBlocking {
        val f=Fixture()
        assertEquals(Phase.NONE,f.phase())
        assertEquals(Phase.READY,f.start())
        assertTrue(f.liveReads>=3)
        assertEquals("publish",f.operations.last())
        assertEquals(1,f.operations.count { it=="publish" })
        f.assertProgram(f.root.listFiles()!!.single { it.name.update() })
        assertEquals(Phase.READY,f.phase())
        val config=f.root.resolve("HACKMERA.DAT").readBytes()
        val decoded=CardFormat.decode(config)
        assertTrue(decoded.settings.detail)
        assertFalse(decoded.settings.raw)
        assertFalse(decoded.settings.delayedStartup)
        assertBundled(decoded)
        System.getenv("HYBRID_TEST_OUTPUT")?.let { path ->
            val dest=File(path)
            check(dest.isDirectory && !dest.resolve("DCIM").exists())
            dest.resolve("first-install.cfg").writeBytes(config)
        }
        f.noWrites { f.start() }
        val installed=f.retained()
        f.service().clear(f.card(),keepModule=true)
        assertEquals(Phase.NONE,f.phase())
        assertEquals(f.initial+installed,f.inventory())
        f.checkBackup()
    }

    @Test fun delayedChimeKeepsEveryOtherDefaultAndEverySafetyCheck()=runBlocking {
        val f=Fixture()
        f.noWrites { f.start(accepted=false,delayed=true) }
        f.noWrites { f.start(fullBattery=false,delayed=true) }
        f.noWrites { f.start(delayed=true) { HardwareMatch.UNSUPPORTED } }
        f.noWrites { f.start(delayed=true) { HardwareMatch.SUPPORTED } }
        val missing=Fixture(original=false)
        missing.noWrites { missing.start(delayed=true) }
        assertEquals(Phase.READY,f.start(delayed=true))
        val program=f.root.listFiles()!!.single { it.name.update() }
        f.assertProgram(program)
        assertEquals("publish",f.operations.last())
        f.checkBackup()
        val config=CardFormat.decode(f.root.resolve("HACKMERA.DAT").readBytes())
        assertEquals(Preferences(delayedStartup=true),config.settings)
        assertBundled(config)
        val normal=Fixture()
        normal.start()
        val before=normal.root.listFiles()!!.single { it.name.update() }.readBytes()
        val after=program.readBytes()
        assertEquals(before.size,after.size)
        assertEquals((0x63bc..0x63bf).toList(),before.indices.filter { before[it]!=after[it] })
        f.service().clear(f.card(),keepModule=false) { true }
        assertEquals(f.initial,f.inventory())
    }

    @Test fun startupSoundReceiptsAndProgramPrefixesAreNotInterchangeable()=runBlocking {
        val ordinary=Fixture()
        val delayed=Fixture()
        ordinary.start()
        delayed.start(delayed=true)
        for((f,other) in listOf(ordinary to delayed,delayed to ordinary)) {
            val receipt=f.records.resolve("install.json")
            val original=receipt.readText()
            val alternate=org.json.JSONObject(other.records.resolve("install.json").readText())
            for(field in listOf("schema","target","file","settings")) {
                receipt.writeText(org.json.JSONObject(original).put(field,alternate.get(field)).toString())
                assertEquals(field,Phase.CHECK_FILES,f.phase())
                f.noWrites { f.service().clear(f.card(),false) { true } }
            }
            receipt.writeText(original)
            val update=f.root.listFiles()!!.single { it.name.update() }
            val misplaced=other.root.listFiles()!!.single { it.name.update() }
            val tmp=f.root.resolve(f.root.listFiles()!!.single { it.extension=="TAG" }.nameWithoutExtension+".TMP")
            val image=update.readBytes()
            assertTrue(update.renameTo(tmp))
            tmp.writeBytes(misplaced.readBytes().copyOf(0x6400))
            assertEquals(Phase.CHECK_FILES,f.phase())
            f.noWrites { f.service().clear(f.card(),false) { true } }
            tmp.writeBytes(image.copyOf(0x6400))
            assertEquals(Phase.INTERRUPTED,f.phase())
            tmp.writeBytes(image)
            assertTrue(tmp.renameTo(update))
            assertEquals(Phase.READY,f.phase())
        }
    }

    @Test fun reservationsAreBoundToOneTicketAndCannotConfirmStartup()=runBlocking {
        val f=Fixture()
        f.start()
        val id=f.root.listFiles()!!.single { it.extension=="TAG" }.readText().removePrefix("Hackmera ")
        assertEquals(36,id.length)
        val expected=listOf("!HML $id".padEnd(512),"!S0 "+id.take(24),"!S1 "+id.take(24))
        for((name,data) in slots.zip(expected)) assertArrayEquals(data.toByteArray(),f.root.resolve(name).readBytes())
        assertNull(f.card().lastReport)
        assertFalse(f.root.listFiles()!!.any { it.extension in listOf("LOG","ST0","ST1") })
        val f2=Fixture()
        f2.start()
        for(name in slots) assertNotEquals(f.inventory()[name],f2.inventory()[name])
    }

    @Test fun failedFinalReadbackNeverOffersAnotherStartOrFullCancellation()=runBlocking {
        for(name in slots) for(missing in listOf(false,true)) {
            val f=Fixture()
            val file=f.root.resolve(name)
            f.afterPublish={
                if(missing) assertTrue(file.delete()) else file.writeBytes(file.readBytes().apply { this[lastIndex]=1 })
            }
            refused { f.start() }
            assertEquals(Phase.RECHECK,f.phase())
            val before=f.retained()
            f.noWrites { f.service().clear(f.card(),false) { true } }
            f.service().clear(f.card(),true)
            assertEquals(f.initial+before,f.inventory())
        }
    }

    @Test fun neverPublishesWhenAReservationChangesBeforeFinalRename()=runBlocking {
        val base=Fixture()
        base.start()
        for(name in slots) {
            val f=Fixture()
            refused { f.start {
                if(f.liveReads==base.liveReads) f.root.resolve(name).writeText("changed")
                HardwareMatch.UNKNOWN
            } }
            assertFalse("publish" in f.operations)
            assertEquals(Phase.CHECK_FILES,f.phase())
            f.noWrites { f.service().clear(f.card(),false) { true } }
        }
    }

    @Test fun differentCameraWithSameVolumeAndDefaultsCannotRetireReceipt()=runBlocking {
        val a=Fixture()
        val b=Fixture()
        b.volumeId=a.volumeId
        a.start()
        val s=a.service()
        assertEquals(Phase.CHECK_FILES,s.inspectTransfer(b.card()))
        b.start()
        b.service().clear(b.card(),true)
        fun checkOther() {
            assertEquals(Phase.CHECK_FILES,s.inspectTransfer(b.card()))
            assertTrue(a.records.resolve("install.json").exists())
        }
        checkOther()
        b.noWrites { s.clear(b.card(),true) }
        a.failAfter=a.operations.size+2
        refused { s.clear(a.card(),true) }
        a.failAfter=null
        checkOther()
        b.noWrites { s.clear(b.card(),true) }
        assertEquals(Phase.RECHECK,a.phase())
        val old=a.root.resolve("HMLINK.ID")
        val own=old.readBytes()
        old.writeBytes(b.root.resolve("HMLINK.ID").readBytes())
        assertEquals(Phase.CHECK_FILES,a.phase())
        a.noWrites { s.clear(a.card(),true) }
        old.writeBytes(own)
        // A later boot and two settings writes legitimately replace every slot.
        a.root.resolve("HACKLOG.TXT").writeText("Hackmera new boot")
        for(slot in slots.drop(1)) a.root.resolve(slot).writeBytes(ByteArray(28))
        val operations=a.operations.size
        s.clear(a.card(),true)
        assertEquals(operations,a.operations.size)
        assertEquals(Phase.NONE,a.phase())
    }

    @Test fun unexpectedLinkNeverGetsOverwrittenOrAuthorizesCleanup()=runBlocking {
        val f=Fixture()
        f.start()
        f.root.resolve("HMLINK.ID").writeText("Hackmera 12345678-2222-4321-8000-0123456789ab")
        assertEquals(Phase.CHECK_FILES,f.phase())
        f.noWrites { f.service().clear(f.card(),true) }
        f.noWrites { f.service().clear(f.card(),false) { true } }
    }

    @Test fun interruptedSettingsRequireTheExactFilmAndTimingFromTheReceipt()=runBlocking {
        val baseline=Fixture()
        baseline.start()
        val afterSettings=baseline.operations.indices.filter { baseline.operations[it]=="write" }[2]+1
        for(delayed in listOf(false,true)) {
            val f=Fixture()
            f.failAfter=afterSettings
            refused { f.start(delayed=delayed) }
            f.failAfter=null
            val file=f.root.listFiles()!!.single { it.extension=="SET" }
            val current=file.readBytes().copyOf(512)
            file.writeBytes(current)
            assertEquals(Phase.INTERRUPTED,f.phase())
            val earlier=settings(Simulation.legacyExample(),delayed)
            file.writeBytes(earlier.copyOf(512))
            assertEquals(Phase.CHECK_FILES,f.phase())
            val record=f.records.resolve("install.json")
            val receipt=org.json.JSONObject(record.readText())
            record.writeText(receipt.put("settings",earlier.sha256()).toString())
            assertEquals(Phase.INTERRUPTED,f.phase())
            file.writeBytes(current)
            assertEquals(Phase.CHECK_FILES,f.phase())
            f.noWrites { f.service().clear(f.card(),false) }
            file.writeBytes(earlier.copyOf(512))
            f.service().clear(f.card(),false)
            assertEquals(f.initial,f.inventory())
        }
    }

    @Test fun acceptsOnlyTheCorrectPrefixForInterruptedReservationStages()=runBlocking {
        val base=Fixture()
        base.start()
        for((idx,ext) in listOf("LOG","ST0","ST1").withIndex()) {
            val f=Fixture()
            f.failAfter=base.operations.indices.filter { base.operations[it]=="write" }[4+idx]+1
            refused { f.start() }
            f.failAfter=null
            val file=f.root.listFiles()!!.single { it.extension==ext }
            val half=file.readBytes().copyOf((file.length()/2).toInt())
            file.writeBytes(half)
            assertEquals(Phase.INTERRUPTED,f.phase())
            file.writeBytes(half.clone().apply { this[lastIndex]=0 })
            assertEquals(Phase.CHECK_FILES,f.phase())
            f.noWrites { f.service().clear(f.card(),false) }
            file.writeBytes(half)
            f.service().clear(f.card(),false)
            assertEquals(f.initial,f.inventory())
        }
    }

    @Test fun checksLiveHardwareAgainAfterBackupAndBeforePublication()=runBlocking {
        val baseline=Fixture()
        assertEquals(Phase.READY,baseline.start())
        assertTrue(baseline.liveReads>=3)
        for(stop in 1..baseline.liveReads) {
            val f=Fixture()
            refused { f.start { if(f.liveReads==stop) HardwareMatch.UNSUPPORTED else HardwareMatch.UNKNOWN } }
            assertEquals(stop,f.liveReads)
            assertFalse("Activated after check $stop", "publish" in f.operations)
            assertTrue(f.root.listFiles()!!.none { it.name.update() })
            if(stop==1) assertTrue(f.operations.isEmpty())
        }
    }

    @Test fun anotherInstallerAppearingDuringTheLastLiveCheckPreventsPublication()=runBlocking {
        val baseline=Fixture()
        assertEquals(Phase.READY,baseline.start())
        for(name in listOf("JH_OTHER.bin","HACK.INI")) {
            val f=Fixture()
            val other=f.root.resolve(name)
            refused {
                f.start {
                    if(f.liveReads==baseline.liveReads) other.writeText("preserve this")
                    HardwareMatch.UNKNOWN
                }
            }
            assertEquals("preserve this",other.readText())
            assertFalse("publish" in f.operations)
        }
    }

    @Test fun everyInterruptedMutationCanBeInspectedAfterRestart()=runBlocking { interruptedCopies(false) }

    @Test fun delayedInstallRecoversAfterEveryInterruptedMutation()=runBlocking { interruptedCopies(true) }

    private suspend fun interruptedCopies(delayed:Boolean) {
        val baseline=Fixture()
        assertEquals(Phase.READY,baseline.start(delayed=delayed))
        val steps=baseline.operations
        assertTrue("create" in steps && "write" in steps && "publish" in steps)
        for(stop in 1..steps.size) {
            val f=Fixture()
            f.failAfter=stop
            refused { f.start(delayed=delayed) }
            f.failAfter=null
            assertEquals(steps.take(stop),f.operations)
            val published=steps[stop-1]=="publish"
            assertEquals(published,f.root.listFiles()!!.any { it.name.update() })
            assertEquals("After step $stop",if(published) Phase.READY else Phase.INTERRUPTED,f.phase())
            val unrelated=f.root.resolve("OWNER.TXT").apply { writeText("keep me") }.readBytes().sha256()
            assertEquals(!published,f.service().neverPublished())
            if(published) f.noWrites { f.service().clear(f.card(),keepModule=false) }
            f.service().clear(f.card(),keepModule=false) { true }
            assertEquals(Phase.NONE,f.phase())
            assertEquals(f.initial+("OWNER.TXT" to unrelated),f.inventory())
        }
    }

    @Test fun verifiedStartupPreventsCancellationAndKeepsSettings()=runBlocking {
        verifyStartup(HybridFixtures.CURRENT)
    }

    @Test fun previousAppInstallationNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x30e)
        verifyStartup(0x30e,delayed=true)
    }

    @Test fun installationFrom0313StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x30d)
        verifyStartup(0x30d,delayed=true)
    }

    @Test fun installationFrom0312StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x30c)
        verifyStartup(0x30c,delayed=true)
    }

    @Test fun installationFrom0311StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x30b)
        verifyStartup(0x30b,delayed=true)
    }

    @Test fun installationFrom0310StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x30a)
        verifyStartup(0x30a,delayed=true)
    }

    @Test fun installationFrom039StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x309)
        verifyStartup(0x309,delayed=true)
    }

    @Test fun installationFrom038StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x308)
        verifyStartup(0x308,delayed=true)
    }

    @Test fun installationFrom037StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x307)
    }

    @Test fun installationFrom036StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x306)
    }

    @Test fun installationFrom035StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x305)
    }

    @Test fun installationFrom034StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x304)
    }

    @Test fun installationFrom033StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x303)
    }

    @Test fun installationFrom032StillNeedsTheExactEarlierModuleAndLiveBuild()=runBlocking {
        verifyStartup(0x302)
    }

    private suspend fun verifyStartup(build:Int,delayed:Boolean=false) {
        val version=HybridFixtures.version(build)
        val previous=if(build==HybridFixtures.CURRENT) null else HybridFixtures.priorCardModule(build)
        val f=Fixture()
        f.start(delayed=delayed)
        if(previous!=null) {
            val record=f.records.resolve("install.json")
            val earlier=settings(Simulation.legacyExample(),delayed)
            f.root.resolve("HACKMERA.DAT").writeBytes(earlier)
            val receipt=org.json.JSONObject(record.readText()).put("module",previous.sha256()).put("settings",earlier.sha256())
            if(build<0x308) {
                val tag=f.root.listFiles()!!.single { it.extension=="TAG" }
                tag.writeText(tag.readText().replace("Hackmera ","Hackmera install "))
                receipt.put("schema",1)
                slots.forEach { assertTrue(f.root.resolve(it).delete()) }
            } else {
                // Alpha06 reserved a log and two state slots with both startup timings.
                assertEquals(if(delayed) 3 else 2,receipt.getInt("schema"))
            }
            record.writeText(receipt.toString())
            assertEquals(Phase.CHECK_FILES,f.phase())
            f.noWrites { f.service().clear(f.card(),true) }
            f.root.resolve("HACK.BIN").writeBytes(previous)
            assertEquals(Phase.READY,f.phase())
        }
        val card=f.card()
        val fingerprint=checkNotNull(card.config?.fingerprint)
        val reply=ByteArray(64)
        val b=reply.le()
        b.put("HLK1".toByteArray()).putInt(0x140a9109).putInt(build).putInt(fingerprint)
            .putInt(0x4227).putInt(100)
        b.putInt(60,computer.jakub.hackmera.film.checksum(reply,0,60))
        val response=HybridStatus.read(reply)
        assertFalse(response.matches(card))
        val log="Hackmera $version v008 at 00400000\r\nLink 00004227.\r\n"+
            "Applied config %08x.\r\nReady. Films 1. RAW support 1. Startup 0.\r\n".format(fingerprint)
        f.root.resolve("HACKLOG.TXT").writeText(log)
        val running=f.card()
        assertTrue(FirstInstall.matchesStartup(running,response))
        for(other in 0x301..HybridFixtures.FUTURE) if(other!=build)
            assertFalse(FirstInstall.matchesStartup(running,response.copy(camera=response.camera.copy(build=other.toLong()))))
        assertFalse(FirstInstall.matchesStartup(running,response.copy(panel=0x9107)))
        assertFalse(running.writable)
        f.noWrites { f.service().clear(card,false) }
        f.service().clear(running,true)
        val clean=f.card()
        assertTrue(response.matches(clean))
        assertEquals(previous!=null,HybridUpdate.offered(clean))
        assertEquals(previous?.sha256() ?: HybridKit.MODULE,f.inventory()["HACK.BIN"])
        assertTrue(clean.writable)
        assertTrue(clean.pending.isEmpty())
        assertFalse(FirstInstall.eligible(clean))
        if(build>=0x308) {
            assertNotNull(clean.link)
            assertTrue(slots.all { it in clean.index })
            assertEquals(delayed,clean.config?.settings?.delayedStartup)
        }
        f.checkBackup()
    }

    @Test fun partialStageIsAcceptedOnlyWithTheCorrectContents()=runBlocking {
        val f=Fixture()
        f.start()
        val stage=f.root.listFiles()!!.single { it.extension=="TAG" }.nameWithoutExtension+".TMP"
        val update=f.root.listFiles()!!.single { it.name.update() }
        val tmp=f.root.resolve(stage)
        val partial=update.readBytes().copyOf(10111)
        check(update.renameTo(tmp))
        tmp.writeBytes(partial)
        assertEquals(Phase.INTERRUPTED,f.phase())
        tmp.writeBytes(partial.clone().apply { this[100]=this[100].inc() })
        assertEquals(Phase.CHECK_FILES,f.phase())
        f.noWrites { f.service().clear(f.card(),false) }
        tmp.writeBytes(partial)
        f.service().clear(f.card(),false) { true }
        assertEquals(f.initial,f.inventory())
    }

    @Test fun interruptedCleanupNeverRemovesAnInstalledModuleAndCanFinish()=runBlocking {
        for(keep in listOf(true,false)) for(step in 1..if(keep) 2 else 7) {
            val f=Fixture()
            f.start()
            val preserve=keep || step==1
            val expected=if(preserve) f.retained() else emptyMap()
            f.failAfter=f.operations.size+step
            refused { f.service().clear(f.card(),keep) { true } }
            f.failAfter=null
            assertTrue(f.root.listFiles()!!.none { it.name.update() })
            assertEquals(if(keep && step==2) Phase.RECHECK else if(preserve) Phase.INTERRUPTED else Phase.CANCELLING,f.phase())
            if(preserve) f.noWrites { f.service().clear(f.card(),false) { false } }
            // After a process restart there is no original session. Losing
            // only the installer delete reply still protects both files.
            val before=f.operations.size
            f.service().clear(f.card(),preserve) { false }
            if(!preserve) assertEquals(7-step,f.operations.size-before)
            assertEquals(Phase.NONE,f.phase())
            assertEquals(f.initial+expected,f.inventory())
        }
    }

    @Test fun recordingCancellationNeverAuthorizesDeletingASurvivingModuleOnReconnect()=runBlocking {
        val f=Fixture()
        f.start()
        val pair=f.retained()
        val record=f.records.resolve("install.json")
        refused { f.service().clear(f.card(),false) { "cancelling" !in record.readText() } }
        assertTrue("cancelling" in record.readText())
        assertFalse(f.service().neverPublished())
        assertEquals(Phase.INTERRUPTED,f.phase())
        f.noWrites { f.service().clear(f.card(),false) { false } }
        f.service().clear(f.card(),true)
        assertEquals(f.initial+pair,f.inventory())
    }

    @Test fun resumedCancellationRechecksTheMarkerSettingsAndAbsenceOfStartupFiles()=runBlocking {
        val f=Fixture()
        f.start()
        val update=f.root.listFiles()!!.single { it.name.update() }
        val module=f.root.resolve("HACK.BIN")
        val settings=f.root.resolve("HACKMERA.DAT")
        val tag=f.root.listFiles()!!.single { it.extension=="TAG" }
        val startup=mapOf(update to update.readBytes(),module to module.readBytes(),
            f.root.resolve("HACKLOG.TXT") to "Stock mode.".toByteArray())
        f.failAfter=f.operations.size+2
        refused { f.service().clear(f.card(),false) { true } }
        f.failAfter=null
        val reviewed=f.card()
        assertEquals(Phase.CANCELLING,f.phase())
        assertFalse(f.service().neverPublished())
        f.noWrites { f.service().clear(reviewed,true) }
        f.noWrites { f.service().clear(reviewed,false,stillConnected={false}) { false } }
        val other=Fixture(original=false)
        other.noWrites { f.service().clear(other.card(),false) { false } }
        for((file,bytes) in startup) {
            file.writeBytes(bytes)
            f.noWrites { f.service().clear(reviewed,false) { false } }
            assertTrue(file.delete())
        }
        for(file in listOf(settings,tag)) {
            val original=file.readBytes()
            file.writeBytes(original.copyOf(original.size-1))
            f.noWrites { f.service().clear(reviewed,false) { false } }
            assertTrue(file.delete())
            if(file==tag) f.noWrites { f.service().clear(reviewed,false) { false } }
            file.writeBytes(original)
        }
        f.service().clear(f.card(),false) { false }
        assertEquals(f.initial,f.inventory())
        f.checkBackup()
    }

    @Test fun missingLogAfterReconnectCanNeverAuthorizeRemovingTheModule()=runBlocking {
        for(log in listOf(null,"Hackmera 0.3.2-dev v008 at 00400000\r\nUnexpected firmware. Stock mode.\r\n")) {
            val f=Fixture()
            f.start()
            if(log!=null) f.root.resolve("HACKLOG.TXT").writeText(log) else assertTrue(f.root.resolve("HACKLOG.TXT").delete())
            assertEquals(Phase.RECHECK,f.phase())
            assertFalse(f.service().neverPublished())
            f.noWrites { f.service().clear(f.card(),keepModule=false) }
            val files=f.retained()
            f.service().clear(f.card(),keepModule=true)
            assertEquals(f.initial+files,f.inventory())
            assertEquals(Phase.NONE,f.phase())
            f.checkBackup()
        }
    }

    @Test fun droppingConnectionDuringCancellationProtectsTheRemainingFiles()=runBlocking {
        val f=Fixture()
        f.start()
        val files=f.retained()
        val count=f.operations.size
        refused { f.service().clear(f.card(),false) { f.operations.size==count } }
        assertEquals(Phase.INTERRUPTED,f.phase())
        f.service().clear(f.card(),true)
        assertEquals(f.initial+files,f.inventory())
    }

    @Test fun cleanupNeedsTheMatchingPhoneRecordAndCard()=runBlocking {
        val f=Fixture()
        assertEquals(Phase.READY,f.start())
        val other=Fixture(original=false)
        val service=f.service()
        assertEquals(Phase.OTHER_CARD,service.inspectTransfer(other.card()))
        other.noWrites { service.clear(other.card(),keepModule=false) }
        f.noWrites { f.service(folder.newFolder()).clear(f.card(),keepModule=false) }
        f.service().clear(f.card(),keepModule=false) { true }
        assertEquals(f.initial,f.inventory())
        f.checkBackup()
    }

    @Test fun cleanupRechecksEachOwnedFileEvenWithAStaleCardScan()=runBlocking {
        for(name in listOf("HACK.BIN","HACKMERA.DAT","update")) {
            val f=Fixture()
            assertEquals(Phase.READY,f.start())
            val reviewed=f.card()
            val file=if(name=="update") f.root.listFiles()!!.single { it.name.update() } else f.root.resolve(name)
            file.writeBytes(file.readBytes().apply { this[lastIndex]=(last().toInt() xor 1).toByte() })
            assertEquals(Phase.CHECK_FILES,f.phase())
            f.noWrites { f.service().clear(reviewed,keepModule=false) }
        }
    }
}
