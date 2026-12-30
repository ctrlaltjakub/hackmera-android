package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

class LegacyChecksTest {
    @get:Rule val folder=TemporaryFolder()
    private val original=ByteArray(65536){(it*9).toByte()}
    private val helper=File("src/main/assets/checks/v008.arm").readBytes()
    private val releases=ReleaseIndex("""{"v008":{"version":"0.2.7-dev","sha256":"${original.sha256()}","previous":{}},"v012":{"version":"2","sha256":"other","previous":{}}}""")
    private val config=CardFormat(listOf(Simulation.example()),Preferences(),BuildFamily.EARLY).encode()
    private fun drive():TestDrive {
        val root=folder.newFolder()
        File(root,"DCIM").mkdir()
        File(root,"DCIM/PICT0002.jpg").writeBytes(ByteArray(1300))
        File(root,"HACKMERA.DAT").writeBytes(config)
        File(root,"HACK.BIN").writeBytes(original)
        File(root,"HACKLOG.TXT").writeText("Hackmera 0.2.7-dev v008 at 00100100\r\nApplied config "+
            checksum(config,8).hex8()+".\r\nReady. Films 1. RAW support 1. Startup 2.\r\n")
        return TestDrive(root)
    }
    private fun inventory(d:TestDrive)=d.root.walk().filter { it.isFile }.associate { it.name to it.readBytes().sha256() }
    private fun stamp(a:ByteArray) {
        ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN).putInt(60,checksum(a,0,60))
    }
    private val outputs=listOf(SensorReport.RESULT,Snapshot.RECEIPT,Snapshot.IMAGE)
    private fun checkReservations(d:TestDrive,chip:Boolean) {
        val sensor=d.root.resolve(SensorReport.REQUEST).readBytes()
        assertEquals(64,sensor.size)
        assertArrayEquals(sensor,d.root.resolve(SensorReport.RESULT).readBytes())
        if(chip) {
            val request=d.root.resolve(Snapshot.REQUEST).readBytes()
            assertEquals(64,request.size)
            assertArrayEquals(request,d.root.resolve(Snapshot.RECEIPT).readBytes())
            val image=ByteArray(2_097_152)
            repeat(32768) { request.copyInto(image,64*it) }
            assertArrayEquals(image,d.root.resolve(Snapshot.IMAGE).readBytes())
        } else for(name in listOf(Snapshot.REQUEST,Snapshot.RECEIPT,Snapshot.IMAGE))
            assertFalse(d.root.resolve(name).exists())
    }
    private fun startCamera(d:TestDrive,chip:Boolean,panel:Int?=null,module:ByteArray=helper) {
        assertArrayEquals(module,File(d.root,"HACK.BIN").readBytes())
        val result=File(d.root,SensorReport.REQUEST).readBytes()
        result[3]=73
        byteArrayOf(1,5,0x3c,1,1,0,10,20,10,20,10,20).copyInto(result,6)
        if(panel!=null) {
            result[11]='D'.code.toByte()
            for(i in 0..2) result.le().putShort(18+i*2,panel.toShort())
        }
        stamp(result)
        File(d.root,SensorReport.RESULT).writeBytes(result)
        if(chip) {
            val backup=ByteArray(Snapshot.SIZE){(it*13).toByte()}
            "SPII".toByteArray().copyInto(backup)
            File(d.root,Snapshot.IMAGE).writeBytes(backup)
            val receipt=File(d.root,Snapshot.REQUEST).readBytes()
            receipt[7]=2
            ByteBuffer.wrap(receipt).order(ByteOrder.LITTLE_ENDIAN).putInt(12,checksum(backup))
            stamp(receipt)
            File(d.root,Snapshot.RECEIPT).writeBytes(receipt)
        }
    }

    private fun LegacyChecks.complete(d:TestDrive,chip:Boolean=true,panel:Int?=0x9109,cancel:Boolean=false):File {
        begin(inspect(d,releases),chip,true)
        startCamera(d,chip,panel)
        return finish(d,folder.newFolder(),cancel).directory
    }

    @Test fun reopensTheExactTwoReadBackupWithoutChangingTheCard() {
        val d=drive()
        val before=inventory(d)
        val store=folder.newFolder()
        val dir=LegacyChecks(releases,store,helper).complete(d)
        val checks=LegacyChecks(releases,store,helper)
        val card=inspect(d,releases)
        val history=checks.lastCheck(card)!!
        val image=checks.verifiedSnapshot(card,history)
        assertArrayEquals(File(dir,"verified/"+Snapshot.IMAGE).readBytes(),image)
        image.fill(0)
        assertEquals("SPII",checks.verifiedSnapshot(card,history).decodeToString(0,4))
        fun refused(h:LegacyChecks.History=history) {
            assertThrows(IllegalStateException::class.java) { checks.verifiedSnapshot(card,h) }
        }
        refused(history.copy(config="different"))
        refused(history.copy(original="different"))
        refused(history.copy(helper="different"))
        refused(history.copy(checkId="../active"))
        refused(history.copy(drive="other"))
        refused(history.copy(link="other"))
        assertEquals(before,inventory(d))
        val originals=listOf("HACK.BIN","HACKMERA.DAT","HACKLOG.TXT")
        for(name in originals+listOf("HMLINK.ID","JH_PENDING.BIN","HMN12345.MOD")) {
            val f=File(d.root,name)
            val old=if(f.isFile) f.readBytes() else null
            val date=f.lastModified()
            if(name=="HMLINK.ID")f.writeText("Hackmera 12345678-9abc-4def-89ab-cdef12345678")
            else f.writeText("changed")
            refused()
            if(old==null) f.delete() else { f.writeBytes(old);f.setLastModified(date) }
        }
        assertEquals(before,inventory(d))
    }

    @Test fun refusesIncompleteOrUnsupportedChecksAndMixedSessions() {
        val d=drive()
        val checks=LegacyChecks(releases,folder.newFolder(),helper)
        val first=checks.complete(d)
        val card=inspect(d,releases)
        val old=checks.lastCheck(card)!!
        val second=checks.complete(d)
        val recent=checks.lastCheck(card)!!
        fun refused(h:LegacyChecks.History) {
            assertTrue(runCatching { checks.verifiedSnapshot(card,h) }.isFailure)
        }
        refused(old)
        refused(recent.copy(report=old.report))
        assertEquals(Snapshot.SIZE,checks.verifiedSnapshot(card,recent).size)
        // Even a valid request, receipt and image from another check must fail.
        for(name in listOf(Snapshot.REQUEST,"verified/"+Snapshot.REQUEST,"verified/"+Snapshot.RECEIPT,"verified/"+Snapshot.IMAGE)) {
            File(first,name).copyTo(File(second,name),overwrite=true)
        }
        refused(recent)
        for(i in 0..3) {
            checks.complete(d,chip=i!=0,panel=when(i) { 1->0x9107;2->null;else->0x9109 },cancel=i==3)
            refused(checks.lastCheck(card)!!)
        }
    }

    @Test fun validatesTheRetainedBytesAndBothReceiptsAgain() {
        val d=drive()
        val checks=LegacyChecks(releases,folder.newFolder(),helper)
        val dir=checks.complete(d)
        val card=inspect(d,releases)
        val history=checks.lastCheck(card)!!
        val verified=File(dir,"verified")
        fun refused() { assertTrue(runCatching { checks.verifiedSnapshot(card,history) }.isFailure) }
        for(file in listOf(File(dir,LegacyChecks.ORIGINAL),File(dir,Snapshot.STAGING),File(verified,Snapshot.STAGING),
            File(verified,"done"), File(verified,SensorReport.RESULT),File(verified,SensorReport.REQUEST),
            File(verified,Snapshot.REQUEST),File(verified,Snapshot.RECEIPT),File(verified,Snapshot.IMAGE))) {
            val old=file.readBytes()
            file.writeBytes(old.copyOf().apply { this[0]=(this[0]+1).toByte() })
            refused()
            file.writeBytes(old)
        }
        val image=File(verified,Snapshot.IMAGE)
        val other=image.readBytes().apply { this[99]=42 }
        image.writeBytes(other)
        val receipt=File(verified,Snapshot.RECEIPT)
        val ack=receipt.readBytes().apply { le().putInt(12,checksum(other));stamp(this) }
        receipt.writeBytes(ack)
        Snapshot.validate(BuildFamily.EARLY,File(dir,Snapshot.REQUEST).readBytes(),ack,other)
        refused()
        assertFalse(checks.lastCheck(card)!!.backedUp)
        image.delete()
        assertFalse(checks.lastCheck(card)!!.backedUp)
        refused()
    }

    @Test fun canCleanUpPreviousRevisionButCannotStageIt() {
        val path=System.getenv("HACKMERA_PREVIOUS_CHECK")
        Assume.assumeTrue("Requires the previous helper",path!=null)
        val old=File(checkNotNull(path)).readBytes()
        for(completed in listOf(false,true)) {
            val d=drive()
            val before=inventory(d)
            val store=folder.newFolder()
            val previous=LegacyChecks(releases,store,old)
            assertThrows(IllegalArgumentException::class.java) { previous.begin(inspect(d,releases),true,true) }
            assertEquals(before,inventory(d))
            LegacyChecks(releases,store,helper).begin(inspect(d,releases),true,true)
            // Older sessions did not preallocate any outputs or record claims.
            val active=store.resolve("active")
            for(name in outputs) {
                assertTrue(d.root.resolve(name).delete())
                assertTrue(active.resolve("claim-$name").delete())
            }
            assertTrue(active.resolve("reserved").delete())
            d.root.resolve(LegacyChecks.ORIGINAL).writeBytes(old)
            active.resolve(Snapshot.STAGING).writeBytes(old)
            val info=active.resolve("check.json")
            info.writeText(info.readText().replace(LegacyChecks.HASH,old.sha256()))
            val restart=LegacyChecks(releases,store,helper)
            assertFalse(restart.isPrepared(d))
            if(completed) startCamera(d,true,0x9109,old)
            assertEquals(completed,restart.ready(inspect(d,releases)))
            val out=restart.finish(d,folder.newFolder(),cancel=!completed)
            assertEquals(completed,out.backup!=null)
            assertEquals(before,inventory(d))
            assertNull(restart.pending())
            if(completed) {
                val card=inspect(d,releases)
                val history=checkNotNull(restart.lastCheck(card))
                assertThrows(IllegalStateException::class.java) { restart.verifiedSnapshot(card,history) }
            }
        }
    }

    @Test fun startRestartAndRestore() {
        for(chip in listOf(false,true)) {
            val store=folder.newFolder()
            val d=drive()
            val before=inventory(d)
            val service=LegacyChecks(releases,store,helper)
            service.begin(inspect(d,releases),chip,true)
            val pending=inspect(d,releases)
            checkReservations(d,chip)
            assertTrue(service.isPrepared(d))
            assertFalse(service.ready(pending))
            assertFalse(pending.writable)
            assertFalse(pending.installed)
            assertNull(pending.modifications.warning)
            assertNull(pending.modifications.hackmera)
            assertTrue(pending.problem!!.contains("Finish or cancel"))
            assertArrayEquals(original,File(d.root,Snapshot.PARKED).readBytes())
            startCamera(d,chip)
            val restart=LegacyChecks(releases,store,helper)
            assertFalse(restart.isPrepared(d))
            assertEquals(chip,restart.pending()!!.withBackup)
            assertTrue(restart.ready(inspect(d,releases)))
            val out=restart.finish(d,folder.newFolder(),false)
            assertEquals(BuildFamily.EARLY,out.report!!.family)
            assertTrue(out.unfinished.isEmpty())
            if(chip) ZipFile(out.backup!!).use { zip ->
                assertEquals(Snapshot.SIZE.toLong(),zip.getEntry(Snapshot.IMAGE).size)
            } else assertNull(out.backup)
            assertNull(restart.pending())
            assertEquals(before,inventory(d))
        }
    }

    @Test fun parkedFileAndRequestAloneCannotHideAnUnknownModule() {
        val d=drive()
        File(d.root,Snapshot.PARKED).writeBytes(original)
        File(d.root,SensorReport.REQUEST).writeBytes(ByteArray(64))
        File(d.root,LegacyChecks.ORIGINAL).writeBytes(ByteArray(65536))
        val card=inspect(d,releases)
        assertTrue(card.modifications.unknownModule)
        assertFalse(card.writable)
        assertFalse(card.installed)
    }
    @Test fun refuseMixingAndTampering() {
        for(mode in 0..5) {
            val d=drive()
            val store=folder.newFolder()
            val asset=helper.copyOf()
            when(mode) {
                1 -> File(d.root,"JH_BAD.BIN").writeBytes(byteArrayOf(5))
                2 -> File(d.root,Snapshot.REQUEST).writeText("unexpected")
                3 -> asset[12]=(asset[12].toInt() xor 1).toByte()
                4 -> File(d.root,SensorReport.RESULT).writeText("previous attempt")
                5 -> File(d.root,"HACKLOG.TXT").delete()
            }
            val before=inventory(d)
            val service=LegacyChecks(releases,store,asset)
            assertTrue(runCatching { service.begin(inspect(d,releases),true,mode!=0) }.isFailure)
            assertNull(service.pending())
            assertEquals(before,inventory(d))
        }
    }

    @Test fun refusesClaimedOutputsAndInsufficientCardSpaceBeforeStaging() {
        for(chip in listOf(false,true)) for(name in outputs+listOf("low space")) {
            val d=drive()
            if(name in outputs) d.root.resolve(name.lowercase()).writeBytes(byteArrayOf())
            val source=object:Drive by d {
                override fun available()=if(name in outputs) 8_388_608L else if(chip) 4_194_303L else 1_048_575L
            }
            val before=inventory(d)
            val service=LegacyChecks(releases,folder.newFolder(),helper)
            assertThrows(IllegalArgumentException::class.java) { service.begin(inspect(source,releases),chip,true) }
            assertEquals(before,inventory(d))
            assertNull(service.pending())
        }
    }

    @Test fun aMatchingPrefixAppearingBeforeItsClaimIsNotOurs() {
        val d=drive()
        val late=d.root.resolve(Snapshot.IMAGE)
        val source=object:Drive by d {
            override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                d.writeNew(file,write)
                if(file.key==Snapshot.RECEIPT) late.writeBytes(d.root.resolve(Snapshot.REQUEST).readBytes())
            }
        }
        val service=LegacyChecks(releases,folder.newFolder(),helper)
        assertThrows(IllegalStateException::class.java) { service.begin(inspect(source,releases),true,true) }
        val foreign=late.readBytes()
        val out=service.finish(d,folder.newFolder(),true)
        assertEquals(listOf(Snapshot.IMAGE),out.unfinished)
        assertArrayEquals(foreign,late.readBytes())
        assertArrayEquals(original,d.root.resolve(LegacyChecks.ORIGINAL).readBytes())
    }

    @Test fun validatesEntireReservationBeforeSwitchingTheModule() {
        for(phase in 0..2) {
            val d=drive()
            val image=d.root.resolve(Snapshot.IMAGE)
            fun damage() {
                image.writeBytes(image.readBytes().apply { this[lastIndex]=(last().toInt() xor 1).toByte() })
            }
            val source=object:Drive by d {
                override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                    d.writeNew(file,write)
                    if(phase==0 && file.key==Snapshot.IMAGE || phase==1 && file.key==Snapshot.STAGING) damage()
                }
                override fun rename(file:Entry,name:String):Entry {
                    assertEquals(2,phase)
                    assertEquals(Snapshot.PARKED,name)
                    checkReservations(d,true)
                    return d.rename(file,name).also { damage() }
                }
            }
            val service=LegacyChecks(releases,folder.newFolder(),helper)
            assertThrows(IllegalStateException::class.java) { service.begin(inspect(source,releases),true,true) }
            assertFalse(service.isPrepared(d))
            val damaged=image.readBytes()
            val out=service.finish(d,folder.newFolder(),true)
            assertArrayEquals(original,d.root.resolve(LegacyChecks.ORIGINAL).readBytes())
            assertEquals(listOf(Snapshot.IMAGE),out.unfinished)
            assertArrayEquals(damaged,image.readBytes())
        }
    }

    @Test fun interruptedReservationWritesRemoveOnlyTheExactStagedPrefix() {
        for(target in outputs) for(damaged in listOf(false,true)) {
            val d=drive()
            val before=inventory(d)
            val store=folder.newFolder()
            val source=object:Drive by d {
                override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                    if(file.key!=target) return d.writeNew(file,write)
                    val stream=ByteArrayOutputStream()
                    write(stream)
                    val prefix=stream.toByteArray().copyOf(stream.size()-11)
                    if(damaged) prefix[prefix.lastIndex]=(prefix.last().toInt() xor 1).toByte()
                    d.writeNew(file) { it.write(prefix) }
                    throw IOException("Unplugged during reservation")
                }
            }
            val service=LegacyChecks(releases,store,helper)
            assertThrows(IOException::class.java) { service.begin(inspect(source,releases),true,true) }
            val partial=d.root.resolve(target).readBytes()
            val restart=LegacyChecks(releases,store,helper)
            assertFalse(restart.ready(inspect(d,releases)))
            val out=restart.finish(d,folder.newFolder(),true)
            if(damaged) {
                assertEquals(listOf(target),out.unfinished)
                assertEquals(before+(target to partial.sha256()),inventory(d))
            } else {
                assertTrue(out.unfinished.isEmpty())
                assertEquals(before,inventory(d))
            }
        }
    }

    @Test fun preservesShortCameraResultsEvenWhenTheyStartLikeTheRequests() {
        val d=drive()
        val service=LegacyChecks(releases,folder.newFolder(),helper)
        service.begin(inspect(d,releases),true,true)
        val partial=mapOf(SensorReport.RESULT to 3, Snapshot.RECEIPT to 6, Snapshot.IMAGE to 1024)
        for((name,n) in partial) {
            val file=d.root.resolve(name)
            file.writeBytes(file.readBytes().copyOf(n))
        }
        val short=inventory(d)
        assertFalse(service.ready(inspect(d,releases)))
        assertFalse(service.isPrepared(d))
        val out=service.finish(d,folder.newFolder(),true)
        assertEquals(outputs.toSet(),out.unfinished.toSet())
        for(name in outputs) assertEquals(short[name],inventory(d)[name])
        assertNull(out.report)
        assertNull(out.backup)
    }

    @Test fun partiallyOverwrittenReservationsAreNotOursToDelete() {
        val d=drive()
        val service=LegacyChecks(releases,folder.newFolder(),helper)
        service.begin(inspect(d,releases),true,true)
        val mixed=mapOf(SensorReport.RESULT to "HMSI",Snapshot.IMAGE to "SPII")
        for((name,prefix) in mixed) RandomAccessFile(d.root.resolve(name),"rw").use { it.writeBytes(prefix) }
        val changed=inventory(d)
        assertFalse(service.ready(inspect(d,releases)))
        val out=service.finish(d,folder.newFolder(),true)
        assertEquals(mixed.keys,out.unfinished.toSet())
        for(name in mixed.keys) assertEquals(changed[name],inventory(d)[name])
        assertNull(out.report)
        assertNull(out.backup)
    }

    @Test fun cancelBeforeCameraStartupKeepsThePreviousCompletedBackupAvailable() {
        val d=drive()
        val store=folder.newFolder()
        val backups=folder.newFolder()
        val checks=LegacyChecks(releases,store,helper)
        val before=inventory(d)
        checks.begin(inspect(d,releases),true,true)
        startCamera(d,true,0x9109)
        val first=checks.finish(d,backups,false)
        val zip=checkNotNull(first.backup)
        val digest=zip.readBytes().sha256()
        val card=inspect(d,releases)
        val prior=checkNotNull(checks.lastCheck(card))
        val expected=checks.verifiedSnapshot(card,prior)
        checks.begin(card,true,true)
        val restart=LegacyChecks(releases,store,helper)
        assertNull(restart.finish(d,backups,true).backup)
        assertEquals(before,inventory(d))
        assertEquals(digest,zip.readBytes().sha256())
        assertEquals(1,backups.listFiles()!!.size)
        val restored=inspect(d,releases)
        assertTrue(checkNotNull(restart.lastCheck(restored)).backedUp)
        assertArrayEquals(expected,restart.verifiedSnapshot(restored,prior))
    }

    private fun v008Block():ByteArray {
        val path=System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue("Requires the private v008 original",path!=null)
        val program=File(checkNotNull(path)).inputStream().use { it.prefix(OriginalProgram.LENGTH) }
        assertEquals(OriginalProgram.DIGEST,program.sha256())
        return program.copyOf(8192)
    }

    private fun partialImage(checks:LegacyChecks,d:TestDrive,block:ByteArray):ByteArray {
        checks.begin(inspect(d,releases),true,true)
        startCamera(d,false,0x9109)
        val file=d.root.resolve(Snapshot.IMAGE)
        val partial=file.readBytes()
        block.copyInto(partial)
        partial.fill(42,8192,16384)
        file.writeBytes(partial)
        return partial
    }

    @Test fun cancelRecoversProvenPartialAfterInterruptionAtEveryCleanupStep() {
        val block=v008Block()
        for(i in 1..8) {
            val d=drive()
            val before=inventory(d)
            val store=folder.newFolder()
            val backups=folder.newFolder()
            val checks=LegacyChecks(releases,store,helper)
            val partial=partialImage(checks,d,block)
            assertFalse(checks.ready(inspect(d,releases)))
            assertThrows(IOException::class.java) { checks.finish(Interrupt(d,i),backups,true) }
            val restart=LegacyChecks(releases,store,helper)
            assertFalse(restart.ready(inspect(d,releases)))
            val out=restart.finish(d,backups,true)
            assertNull(out.backup)
            assertTrue(out.unfinished.isEmpty())
            assertEquals(before,inventory(d))
            assertTrue(backups.listFiles()!!.isEmpty())
            assertArrayEquals(partial,out.directory.resolve("interrupted-chip.part").readBytes())
            for(name in listOf(Snapshot.IMAGE,Snapshot.RECEIPT,"image.sha256"))
                assertFalse(out.directory.resolve("verified/$name").exists())
            val card=inspect(d,releases)
            val history=checkNotNull(restart.lastCheck(card))
            assertFalse(history.backedUp)
            assertThrows(IllegalStateException::class.java) { restart.verifiedSnapshot(card,history) }
            assertTrue(LegacyChecks.supported(card))
        }
    }

    @Test fun partialRequiresExplicitCancelAndNeverReplacesOlderProof() {
        val block=v008Block()
        val d=drive()
        val store=folder.newFolder()
        val backups=folder.newFolder()
        val checks=LegacyChecks(releases,store,helper)
        checks.begin(inspect(d,releases),true,true)
        startCamera(d,true,0x9109)
        val first=checks.finish(d,backups,false)
        val old=checkNotNull(checks.lastCheck(inspect(d,releases)))
        val zip=checkNotNull(first.backup)
        val digest=zip.readBytes().sha256()
        val prior=first.directory.resolve("verified/"+Snapshot.IMAGE)
        val privateHash=prior.readBytes().sha256()
        val partial=partialImage(checks,d,block)
        assertThrows(IllegalStateException::class.java) { checks.finish(d,backups,false) }
        assertArrayEquals(partial,d.root.resolve(Snapshot.IMAGE).readBytes())
        val restart=LegacyChecks(releases,store,helper)
        val result=restart.finish(d,backups,true)
        assertTrue(result.unfinished.isEmpty())
        assertNull(result.backup)
        assertEquals(1,backups.listFiles()!!.size)
        assertEquals(digest,zip.readBytes().sha256())
        assertEquals(privateHash,prior.readBytes().sha256())
        val card=inspect(d,releases)
        val latest=checkNotNull(restart.lastCheck(card))
        assertFalse(latest.backedUp)
        assertFalse(latest.report.sameCheck(old.report))
        assertThrows(IllegalStateException::class.java) { restart.verifiedSnapshot(card,old) }
        restart.begin(card,true,true)
        assertTrue(restart.isPrepared(d))
    }

    @Test fun missingProofOrForeignBytesLeaveTheImageUntouched() {
        val block=v008Block()
        for(mode in 0..7) {
            val d=drive()
            val store=folder.newFolder()
            val backups=folder.newFolder()
            val checks=LegacyChecks(releases,store,helper)
            val bytes=partialImage(checks,d,block)
            when(mode) {
                0 -> bytes.fill(42,16384) // Full overwrite without a receipt or unique suffix.
                1 -> bytes[1024]=(bytes[1024].toInt() xor 1).toByte()
                2 -> bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
                3 -> bytes.fill(42,16384,16896) // Not a whole camera transfer.
                4 -> assertTrue(store.resolve("active/claim-"+Snapshot.IMAGE).delete())
                5 -> d.root.resolve(Snapshot.RECEIPT).writeBytes(Snapshot.request(BuildFamily.EARLY))
                6 -> d.root.resolve(SensorReport.RESULT).writeText("different camera")
                7 -> assertTrue(store.resolve("active/reserved").delete())
            }
            val image=d.root.resolve(Snapshot.IMAGE)
            image.writeBytes(bytes)
            assertFalse(checks.ready(inspect(d,releases)))
            val result=checks.finish(d,backups,true)
            assertNull(result.backup)
            assertTrue(Snapshot.IMAGE in result.unfinished)
            assertArrayEquals(bytes,image.readBytes())
            assertFalse(result.directory.resolve("interrupted-chip.part").exists())
            assertTrue(backups.listFiles()!!.isEmpty())
        }
    }

    @Test fun shorterRequestDuringCancellationCannotAuthorizeRemoval() {
        val block=v008Block()
        val d=drive()
        val store=folder.newFolder()
        val backups=folder.newFolder()
        val checks=LegacyChecks(releases,store,helper)
        val bytes=partialImage(checks,d,block)
        val request=d.root.resolve(Snapshot.REQUEST)
        val prefix=request.readBytes().copyOf(7)
        val changed=object:Drive by d {
            override fun open(file:Entry):InputStream {
                if(file.key==Snapshot.RECEIPT) request.writeBytes(prefix)
                return d.open(file)
            }
        }
        assertThrows(IllegalStateException::class.java) { checks.finish(changed,backups,true) }
        assertArrayEquals(prefix,request.readBytes())
        assertArrayEquals(bytes,d.root.resolve(Snapshot.IMAGE).readBytes())
        assertFalse(checks.ready(inspect(d,releases)))
        assertTrue(backups.listFiles()!!.isEmpty())
    }

    @Test fun refusesToRemoveAnImageChangedAfterPrivateRetention() {
        val block=v008Block()
        val d=drive()
        val store=folder.newFolder()
        val backups=folder.newFolder()
        val checks=LegacyChecks(releases,store,helper)
        val bytes=partialImage(checks,d,block)
        val retained=store.resolve("active/interrupted-chip.part")
        val image=d.root.resolve(Snapshot.IMAGE)
        val other=bytes.copyOf().apply { this[0]=0 }
        val changed=object:Drive by d {
            override fun open(file:Entry):InputStream {
                if(file.key==Snapshot.IMAGE && retained.isFile) image.writeBytes(other)
                return d.open(file)
            }
        }
        assertThrows(IllegalStateException::class.java) { checks.finish(changed,backups,true) }
        assertArrayEquals(bytes,retained.readBytes())
        assertArrayEquals(other,image.readBytes())
        val restart=LegacyChecks(releases,store,helper)
        assertFalse(restart.ready(inspect(d,releases)))
        val out=restart.finish(d,backups,true)
        assertTrue(Snapshot.IMAGE in out.unfinished)
        assertArrayEquals(other,image.readBytes())
        assertNull(out.backup)
        assertTrue(backups.listFiles()!!.isEmpty())
    }

    @Test fun realSensorAloneCannotPromoteReservedBackupDuringCancellationOrRetry() {
        for(i in 1..8) {
            val d=drive()
            val before=inventory(d)
            val store=folder.newFolder()
            val backups=folder.newFolder()
            val service=LegacyChecks(releases,store,helper)
            service.begin(inspect(d,releases),true,true)
            startCamera(d,false,0x9109)
            assertFalse(service.ready(inspect(d,releases)))
            assertFalse(service.isPrepared(d))
            assertThrows(IOException::class.java) { service.finish(Interrupt(d,i),backups,true) }
            val restart=LegacyChecks(releases,store,helper)
            assertFalse(restart.ready(inspect(d,releases)))
            val out=restart.finish(d,backups,true)
            assertTrue(out.unfinished.isEmpty())
            assertNotNull(out.report)
            assertNull(out.backup)
            assertFalse(out.directory.resolve("verified/"+Snapshot.RECEIPT).exists())
            assertFalse(restart.lastCheck(inspect(d,releases))!!.backedUp)
            assertEquals(before,inventory(d))
            assertTrue(backups.listFiles()!!.isEmpty())
        }
    }

    @Test fun readyRejectsWrongSensorOrReceiptNonceAndDamagedOrReservedImage() {
        val d=drive()
        val service=LegacyChecks(releases,folder.newFolder(),helper)
        service.begin(inspect(d,releases),true,true)
        val image=d.root.resolve(Snapshot.IMAGE)
        val placeholder=image.readBytes()
        startCamera(d,true,0x9109)
        val originalImage=image.readBytes()
        image.writeBytes(placeholder)
        assertFalse(service.ready(inspect(d,releases)))
        image.writeBytes(originalImage)
        for(name in outputs) {
            val f=d.root.resolve(name)
            val real=f.readBytes()
            val changed=real.copyOf()
            // Both reply formats include random request bytes at this offset.
            changed[37]=(changed[37].toInt() xor 1).toByte()
            if(name!=Snapshot.IMAGE) stamp(changed)
            f.writeBytes(changed)
            assertFalse(service.ready(inspect(d,releases)))
            f.writeBytes(real)
            assertTrue(service.ready(inspect(d,releases)))
        }
        val wrong=d.root.resolve(Snapshot.RECEIPT)
        val foreign=wrong.readBytes().apply { this[42]=(this[42].toInt() xor 1).toByte();stamp(this) }
        wrong.writeBytes(foreign)
        val out=service.finish(d,folder.newFolder(),true)
        assertNull(out.backup)
        assertEquals(setOf(Snapshot.RECEIPT,Snapshot.IMAGE),out.unfinished.toSet())
        assertArrayEquals(foreign,wrong.readBytes())
        assertArrayEquals(originalImage,image.readBytes())
    }

    private class Interrupt(private val d:Drive,var stop:Int): Drive by d {
        private fun next() { if(--stop==0) throw IOException("Cable disconnected") }
        override fun create(folder:Entry?,name:String,directory:Boolean)=d.create(folder,name,directory).also { next() }
        override fun writeNew(file:Entry,write:(OutputStream)->Unit) { d.writeNew(file,write);next() }
        override fun rename(file:Entry,name:String)=d.rename(file,name).also { next() }
        override fun delete(file:Entry) { d.delete(file);next() }
    }
    @Test fun unplugAtEveryStagingOperation() {
        // Create and write each request, reservation and helper, then two renames.
        for(chip in listOf(false,true)) for(i in 1..(if(chip) 14 else 8)) {
            val d=drive()
            val before=inventory(d)
            val store=folder.newFolder()
            val service=LegacyChecks(releases,store,helper)
            assertThrows(IOException::class.java) { service.begin(inspect(Interrupt(d,i),releases),chip,true) }
            val again=LegacyChecks(releases,store,helper)
            val result=again.finish(d,folder.newFolder(),true)
            assertArrayEquals(original,File(d.root,"HACK.BIN").readBytes())
            assertEquals("staging $i backup $chip",before,inventory(d))
            assertTrue(result.unfinished.isEmpty())
        }
    }
    @Test fun unplugAtEveryCleanupOperation() {
        for(i in 1..8) {
            val d=drive()
            val before=inventory(d)
            val store=folder.newFolder()
            val backups=folder.newFolder()
            val service=LegacyChecks(releases,store,helper)
            service.begin(inspect(d,releases),true,true)
            startCamera(d,true)
            assertThrows(IOException::class.java) { service.finish(Interrupt(d,i),backups,false) }
            val restart=LegacyChecks(releases,store,helper)
            assertTrue(restart.ready(inspect(d,releases)))
            val result=restart.finish(d,backups,false)
            assertEquals("cleanup $i",before,inventory(d))
            assertNotNull(result.report)
            assertNotNull(result.backup)
            assertEquals(1,backups.listFiles()!!.size)
        }
    }
}
