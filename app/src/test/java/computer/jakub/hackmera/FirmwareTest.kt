package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

class FirmwareTest {
    private val source=System.getenv("HACKMERA_TEST_FIRMWARE")?.let(::File)
    private fun fixture(name:String):ByteArray {
        Assume.assumeTrue(source!=null)
        return File(source,"updates/$name").readBytes()
    }
    private fun newImage()=Firmware.verify(fixture("new.hmx"),fixture("test.pub"))
    @Test fun signedManifest() {
        val key=fixture("test.pub")
        val image=fixture("new.hmx")
        val release=Firmware.verify(image,key)
        assertEquals(2,release.info.profiles.size)
        assertEquals("1.0.2",release.info.version)
        assertEquals(2L,release.info.build)
        assertTrue(Hardware(0xface,0x140a,0x9109,2048) in release.info.profiles)
        for(pos in listOf(1,9,12,16,19,20,33,45,158,198,256,image.lastIndex)) {
            val changed=image.copyOf()
            changed[pos]=(changed[pos].toInt() xor 1).toByte()
            assertTrue(runCatching { Firmware.verify(changed,key) }.isFailure)
        }
        for(name in listOf("duplicate","untrusted")) {
            assertTrue(runCatching { Firmware.verify(fixture("$name.hmx"),key) }.isFailure)
        }
        assertTrue(runCatching { Firmware.verify(fixture("next.hmx"),key,release.info) }.isFailure)
        assertEquals(FirmwareInfo.MAX,Firmware.verify(fixture("maximum.hmx"),key).info.size)
        assertTrue(runCatching { Firmware.verify(image.copyOf(image.size-1),key) }.isFailure)
    }

    private val hw=Hardware(0xface,0x140a,0x9109,2048)
    @Test fun signedChecklistAndSeparateDownload() {
        val public=fixture("test.pub").hex()
        val trust="""{"schema":1,"publicKey":"$public","approved":[[64206,5130,37129,2048]]}"""
        var fetches=0
        var body=fixture("new.hmx")
        val store=ReleaseCatalog.bundled(trust) { name,n->
            ++fetches
            if(name.endsWith(".header")) body.copyOf(n) else body
        }
        assertTrue(store.supports(hw))
        assertTrue(runCatching { store.latest(hw.copy(panel=0x9107)) }.isFailure)
        assertEquals(0,fetches)
        val offer=store.latest(hw)
        assertEquals(1,fetches)
        assertEquals(offer,store.offline(hw,body.inputStream()).info)
        assertEquals(1,fetches)
        assertEquals(offer,store.download(hw,offer).info)
        assertEquals(2,fetches)
        body=fixture("next.hmx")
        assertTrue(runCatching { store.download(hw,offer) }.isFailure)
        body=fixture("other.hmx")
        assertTrue(runCatching { store.offline(hw,body.inputStream()) }.isFailure)
        assertTrue(runCatching { store.latest(hw) }.isFailure)
        for(bad in listOf("{}",trust.replace(public,"0".repeat(64)),trust.replace("2048","1"))) {
            assertTrue(runCatching { ReleaseCatalog.bundled(bad) }.isFailure)
        }
    }

    @Test fun cardAndRebootProof() {
        val info=newImage().info
        val drive=TestDrive(File("unused"))
        val report=CameraReport(hw.board,hw.sensor,"1.0.1",1,15,2,123,3,12,null,1,7,0,null,0,12457)
        val card=Card(drive,mapOf("DCIM" to Entry("DCIM","DCIM",0,0,true)),
            CardFormat(emptyList(),Preferences(),BuildFamily.UNSPECIFIED,fingerprint=7),"",
            Software(BuildFamily.UNSPECIFIED,"1.0.1",true),null,null,null,null,report,1)
        val idle=UpdatePort(hw,2L,1L,0,true,0,0,0,"0".repeat(32),0,12457)
        assertNull(preflight(card,report,idle,info))
        for(other in listOf(card.copy(lastReport=null),card.copy(lastReport=report.copy(sequence=1)),
            card.copy(lastReport=report.copy(recordCrc=12456)),card.copy(problem="check"),
            card.copy(lastReport=report.copy(sectors=83)),card.copy(lastReport=report.copy(generation=2)))) {
            assertNotNull(preflight(other,report,idle,info))
        }
        for(r in listOf(report.copy(battery=2),report.copy(flags=8),report.copy(build=2),
            report.copy(flags=44),report.copy(applied=8))) assertNotNull(preflight(card,r,idle,info))
        assertNotNull(preflight(card,report,idle.copy(available=false),info))
        assertNotNull(preflight(card,report,idle.copy(hardware=hw.copy(panel=0x9107)),info))
        val review=Review(drive.id.toByteArray().sha256(),hw,2,1,info.build,info.version,"e".repeat(32))
        val restored=Review.read(review.serialize())
        val ready=idle.copy(stage=3,candidate=info.build,ticket=restored.ticket)
        assertEquals(review,restored)
        assertEquals(ReviewState.REVIEW,restored.status(card,report,ready))
        assertEquals(ReviewState.CHECKING,restored.status(card,report,ready.copy(ticket="a".repeat(32))))
        assertEquals(ReviewState.RECONNECT,restored.status(card,null,null))
        fun state(r:CameraReport,h:Hardware=hw)=restored.status(card.copy(lastReport=r),r,
            idle.copy(activeBuild=r.build,sequence=r.sequence,hardware=h))
        val updated=report.copy(sequence=3,build=2,version=info.version)
        assertEquals(ReviewState.OTHER_CAMERA,state(updated,hw.copy(panel=0x9107)))
        assertEquals(ReviewState.PREVIOUS,state(report.copy(sequence=3)))
        assertEquals(ReviewState.CHECKING,state(updated.copy(flags=8)))
        assertEquals(ReviewState.CHECKING,state(updated.copy(sequence=2)))
        assertEquals(ReviewState.CHECKING,state(updated.copy(sequence=1)))
        assertEquals(ReviewState.CHECKING,state(updated.copy(version="1.0.1")))
        assertEquals(ReviewState.VERIFIED,state(updated))
    }

    /** Exercise the exact camera runtime from the companion firmware tree.
     * Failure paths run on the SAME connection before the successful try. */
    @Test(timeout=30000) fun firmwareReceiver() {
        receiver(listOf(File(source,"download").absolutePath,"--bridge"))
    }

    @Test(timeout=90000) fun packetLevelArmReceiver() {
        val python=System.getenv("HACKMERA_TEST_ARM_PYTHON")
        Assume.assumeTrue(python!=null)
        receiver(listOf(checkNotNull(python),"tests/volume_arm.py","--update-bridge"))
    }

    private fun receiver(command:List<String>) {
        val release=newImage()
        val proc=ProcessBuilder(command).directory(checkNotNull(source).absoluteFile.parentFile)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        var written=0
        var attempted=0
        var fault=""
        var approvals=0
        val wire=object:DirectUpdate.Wire {
            fun message(op:Int,index:Int=0,out:ByteArray?=null):ByteArray? {
                val cmd=ByteArray(8)
                val b=cmd.le()
                b.put(if(out==null) 0xc0.toByte() else 0x40.toByte())
                b.put(op.toByte()).putShort(1).putShort(index.toShort()).putShort((out?.size ?: 64).toShort())
                proc.outputStream.write(cmd)
                if(out!=null) proc.outputStream.write(out)
                proc.outputStream.flush()
                return when(val n=proc.inputStream.read()) {
                    255->null
                    -1->error("Camera test closed")
                    else->proc.inputStream.readNBytes(n).also {check(it.size==n)}
                }
            }
            override fun camera()=CameraReport.read(checkNotNull(message(0x48)))
            override fun status():UpdatePort {
                val raw=checkNotNull(message(0x49))
                if(fault=="checksum" && raw[22].toInt()==2) {
                    raw[56]=(raw[56].toInt() xor 1).toByte()
                    raw.le().putInt(60,CRC32().apply { update(raw,0,60) }.value.toInt())
                }
                return UpdatePort.read(raw)
            }
            override fun send(request:Int,index:Int,bytes:ByteArray):Boolean {
                attempted++
                if(request==0x51 && index==4 && fault=="cable") return false
                val result=message(request,index,bytes)!=null
                if(request==0x52) {
                    ++approvals
                    if(fault=="ack") return false
                }
                if(result) written++
                return result
            }
        }
        try {
            val camera=wire.camera()
            val status=wire.status()
            val wrong=Firmware.verify(fixture("other.hmx"),fixture("test.pub"))
            fun expectFailure(report:CameraReport=camera,ack:Boolean=true,backup:Boolean=true,f:Firmware=release) {
                val failed=runCatching { DirectUpdate.transfer(report,status,f,wire,ack,backup) }
                assertTrue(failed.isFailure)
                assertEquals(status,wire.status())
            }
            expectFailure(f=wrong)
            expectFailure(report=camera.copy(sequence=777))
            expectFailure(ack=false)
            expectFailure(backup=false)
            assertEquals(0,attempted)
            for(name in listOf("cable","checksum")) {
                fault=name
                expectFailure()
            }
            assertTrue(written>0)
            assertEquals(0,approvals)
            var seen=0f
            fault="ack"
            val result=DirectUpdate.transfer(camera,status,release,wire,true,true) {
                assertTrue(it in seen..1f)
                seen=it
            }
            assertEquals(1f,seen,0f)
            assertEquals(1,approvals)
            assertEquals(3,result.stage)
            assertEquals(2L,result.candidate)
            proc.outputStream.close()
            assertTrue(proc.waitFor(30,TimeUnit.SECONDS))
            assertEquals(0,proc.exitValue())
        } finally { proc.destroyForcibly() }
    }
}
