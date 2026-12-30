package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import java.io.File
import org.junit.*
import org.junit.Assert.*

class HardwareSupportTest {
    private val request=SensorReport.request(BuildFamily.EARLY)
    private fun response(panel:Int?,last:Int?=panel):ByteArray {
        val a=request.copyOf()
        a[3]='I'.code.toByte()
        byteArrayOf(1,5,0x3c,1,1,0,10,20,10,20,10,20).copyInto(a,6)
        if(panel!=null) {
            a[11]='D'.code.toByte()
            for(i in 0..2) a.le().putShort(18+i*2,(if(i==2) last!! else panel).toShort())
        }
        a.le().putInt(60,checksum(a,0,60))
        return a
    }

    @Test fun unstableOrMissingNeverMatches() {
        for(panel in listOf(null,0,65535)) {
            val result=SensorReport.parse(request,response(panel))
            assertNull(result.displayId)
            assertEquals(HardwareMatch.UNKNOWN,result.hardware)
        }
        assertEquals(HardwareMatch.UNKNOWN,SensorReport.parse(request,response(0x9107,0x9109)).hardware)
        assertEquals(HardwareMatch.UNSUPPORTED,SensorReport.parse(request,response(0x9107)).hardware)
        assertEquals(HardwareMatch.SUPPORTED,SensorReport.parse(request,response(0x9109)).hardware)
        for(i in 11..23) {
            val damaged=response(0x9109)
            damaged[i]=(damaged[i].toInt() xor 1).toByte()
            assertThrows(IllegalArgumentException::class.java) { SensorReport.parse(request,damaged) }
        }
        val forged=response(0x9109)
        forged[11]=0
        forged.le().putInt(60,checksum(forged,0,60))
        assertThrows(IllegalArgumentException::class.java) { SensorReport.parse(request,forged) }
    }

    @Test fun matchOnlyThisCheckOverUsb() {
        val raw=response(0x9109)
        val card=SensorReport.parse(request,raw)
        val live=SensorReport.live(raw)
        assertTrue(live.sameCheck(card))
        assertFalse(live.sameCheck(null))
        val earlier=raw.copyOf()
        earlier[32]=(earlier[32].toInt() xor 1).toByte()
        earlier.le().putInt(60,checksum(earlier,0,60))
        assertFalse(SensorReport.live(earlier).sameCheck(card))
        assertFalse(SensorReport.live(response(0x9107)).sameCheck(card))
        val blank=raw.copyOf()
        blank.fill(0,24,60)
        blank.le().putInt(60,checksum(blank,0,60))
        for(invalid in listOf(blank,response(null),raw.copyOf(63),raw.copyOf(65),request,raw.reversedArray())) {
            assertThrows(IllegalArgumentException::class.java) { SensorReport.live(invalid) }
        }
    }

    @Test fun stableDifferentSensorIsUnsupported() {
        fun other(code:Int,state:Int):HardwareMatch {
            val a=response(0x9109)
            a[6]=0
            a[7]=state.toByte()
            for(i in 0..2) a.le().putShort(12+i*2,code.toShort())
            a.le().putInt(60,checksum(a,0,60))
            return SensorReport.live(a).hardware
        }
        assertEquals(HardwareMatch.UNSUPPORTED,other(0x140b,4))
        for(code in listOf(0,0x140a,65535)) assertEquals(HardwareMatch.UNKNOWN,other(code,4))
        for(status in listOf(1,2,3,5,6,7)) assertEquals(HardwareMatch.UNKNOWN,other(0x140b,status))
    }

    @Test fun liveNeedsBothMessagesInOneSession() {
        val h=Hardware(1,0x140a,0x9109,2048)
        val r=CameraReport(1,h.sensor,"1.0.1",1,15,2,123,3,12,null,1,7,0,null,0,12457)
        val p=UpdatePort(h,2,1,0,true,0,0,0,"0".repeat(32),0,12457)
        assertEquals(HardwareMatch.UNKNOWN,HardwareSupport.live(null,p))
        assertEquals(HardwareMatch.UNKNOWN,HardwareSupport.live(r,null))
        assertEquals(HardwareMatch.UNKNOWN,HardwareSupport.live(r.copy(sequence=3),p))
        assertEquals(HardwareMatch.UNKNOWN,HardwareSupport.live(r.copy(flags=0),p))
        assertEquals(HardwareMatch.UNSUPPORTED,HardwareSupport.live(r.copy(sensor=0x9732),null))
        assertEquals(HardwareMatch.UNSUPPORTED,HardwareSupport.live(r,p.copy(hardware=h.copy(panel=0x9107))))
        assertEquals(HardwareMatch.SUPPORTED,HardwareSupport.live(r,p))
        val mismatched=h.copy(panel=0x9107)
        // Even a release explicitly naming this other screen must be refused.
        val info=FirmwareInfo("1.0.2",2,4352,listOf(mismatched),"","")
        assertNotNull(DirectUpdate.blocked(r,p.copy(hardware=mismatched),info))
        val key="11".repeat(32)
        val store=ReleaseCatalog.bundled("""{"schema":1,"publicKey":"$key","approved":[[1,5130,37127,2048]]}""")
        assertFalse(store.supports(mismatched))
    }

    @Test fun cameraHelperReports() {
        val root=System.getenv("HACKMERA_TEST_HYBRID")
        Assume.assumeNotNull(root)
        for((name,expected) in mapOf("normal" to HardwareMatch.SUPPORTED,
             "other-display" to HardwareMatch.UNSUPPORTED,"changed-display" to HardwareMatch.UNKNOWN,
             "no-display" to HardwareMatch.UNKNOWN,"floating-display" to HardwareMatch.UNKNOWN)) {
            val pair=File(root,"display-$name.pair").readBytes()
            assertEquals(128,pair.size)
            val actual=SensorReport.parse(pair.copyOf(64),pair.copyOfRange(64,128))
            assertEquals(name,expected,actual.hardware)
            assertTrue(SensorReport.live(pair.copyOfRange(64,128)).sameCheck(actual))
        }
    }
}
