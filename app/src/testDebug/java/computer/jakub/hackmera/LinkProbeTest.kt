package computer.jakub.hackmera

import computer.jakub.hackmera.camera.CameraReport
import computer.jakub.hackmera.camera.HybridStatus
import computer.jakub.hackmera.camera.le
import computer.jakub.hackmera.film.checksum
import org.junit.Assert.*
import org.junit.Test

class LinkProbeTest {
    private val boot=0x9a8b7c6d.toInt()
    private fun ByteArray.finish()=apply { le().putInt(60,checksum(this,0,60)) }
    private fun link(build:Int=0x30f):CameraReport {
        val raw=ByteArray(64)
        raw.le().put("HLK1".toByteArray()).putInt(0x140a9109).putInt(build).putInt(193)
            .putInt(boot).putInt(1500)
        return HybridStatus.read(raw.finish()).camera
    }
    private fun mirror(vararg changes:Pair<Int,Int>):ByteArray {
        val raw=ByteArray(64)
        val buffer=raw.le().put("HFM1".toByteArray())
        for(n in listOf(boot,0x30f,1,2,2,7,7)) buffer.putInt(n)
        changes.forEach { (word,value)->buffer.putInt(word*4,value) }
        return raw.finish()
    }

    @Test fun onlyKnownBinaryBuildsGetTheThirdRead() {
        for(build in listOf(0x307,0x308,0x309,0x30a,0x30b,0x30c,0x30d,0x30e,0x30f,0x310,0x1030a,0x1030b,0x1030c,0x1030d,0x1030e,0x1030f)) {
            val camera=link(build)
            val requests=mutableListOf<Int>()
            val log=mutableListOf<String>()
            LinkProbe.sample(camera,{true},log::add) { value,bytes ->
                assertEquals(64,bytes.size)
                requests+=value
                if(value==2) {
                    bytes.le().put("HPR2".toByteArray())
                    bytes.finish()
                } else mirror(2 to build).copyInto(bytes)
                bytes.size
            }
            assertEquals(when(build) {
                0x308,0x309 -> listOf(2)
                0x30a,0x30b,0x30c,0x30d,0x30e,0x30f -> listOf(2,3)
                else -> emptyList()
            },requests)
            assertEquals(requests.size,log.size)
            if(log.isNotEmpty()) assertTrue(log.first().startsWith("probe failures=0"))
            if(build==0x30a || build==0x30b || build==0x30c || build==0x30d || build==0x30e || build==0x30f) assertTrue(log.last().endsWith("result=observed"))
        }
        assertEquals("0.3.10-dev",link(0x30a).version)
        assertEquals("0.3.11-dev",link(0x30b).version)
        assertEquals("0.3.12-dev",link(0x30c).version)
        assertEquals("0.3.13-dev",link(0x30d).version)
        assertEquals("0.3.14-dev",link(0x30e).version)
        assertEquals("0.3.15-dev",link().version)
        assertEquals("0.3.16-dev",link(0x310).version)
    }

    @Test fun reportsCountersWithoutTheBootTokenOrRawData() {
        val live=link()
        assertTrue(live.sequence>Int.MAX_VALUE)
        val log=LinkProbe.describeMirror(mirror(),live)
        assertEquals("mirror state=active flushes=2 completed=2 changed=7 verified=7 skipped=0 readFail=0 "+
            "primaryFail=0 primaryMismatch=0 conflict=0 secondaryFail=0 secondaryMismatch=0 result=observed",log)
        val high=LinkProbe.describeMirror(mirror(4 to -1,5 to -1,6 to -1,7 to -1),live)!!
        assertTrue(high.contains("verified=4294967295"))
        assertTrue(high.endsWith("result=observed"))
    }

    @Test fun wrongSessionVersionSignatureOrChecksumCannotSupplyEvidence() {
        val live=link()
        val data=mirror()
        for(i in data.indices) {
            assertNull(LinkProbe.describeMirror(data.copyOf(i),live))
            assertNull(LinkProbe.describeMirror(data.copyOf().apply { this[i]=(this[i].toInt() xor 1).toByte() },live))
        }
        assertNull(LinkProbe.describeMirror(data.copyOf(65),live))
        for(invalid in listOf(mirror(0 to 0x32525048),mirror(1 to boot+1),mirror(2 to 0x309),
            mirror(2 to 0x30a),mirror(2 to 0x30b),mirror(2 to 0x30c),mirror(2 to 0x30d),mirror(2 to 0x30e),
            mirror(2 to 0x1030d),mirror(2 to 0x1030e),mirror(2 to 0x1030f),mirror(3 to 4),mirror(3 to -1)))
            assertNull(LinkProbe.describeMirror(invalid,live))
        assertNull(LinkProbe.describeMirror(mirror(2 to 0x309),link(0x309)))
        assertNull(LinkProbe.describeMirror(mirror(1 to 0),live.copy(sequence=0)))
        assertNull(LinkProbe.describeMirror(data,live.copy(version="0.3.14-dev")))
        for(invalid in listOf(live.copy(sequence=0),live.copy(sequence=-1),live.copy(version="0.3.14-dev"))) {
            var called=false
            LinkProbe.sample(invalid,{true},{called=true}) { _,_->called=true;64 }
            assertFalse(called)
        }
    }

    @Test fun zeroEditsPartialPagesAndReportedFailuresNeverCountAsSuccess() {
        val live=link()
        for(data in listOf(mirror(3 to 0),mirror(3 to 2),mirror(6 to 0,7 to 0),
            mirror(5 to 1),mirror(7 to 1),mirror(4 to 0,5 to 0),mirror(6 to 129,7 to 129))) {
            assertTrue(LinkProbe.describeMirror(data,live)!!.endsWith("result=inconclusive"))
        }
        for(word in 8..14) {
            assertTrue(LinkProbe.describeMirror(mirror(word to 1),live)!!.endsWith("result=attention"))
        }
        assertTrue(LinkProbe.describeMirror(mirror(3 to 3),live)!!.endsWith("result=attention"))
    }

    @Test fun diagnosticsFailIndependentlyAndDoNotRetryOrFollowAnUnplug() {
        for(stop in listOf("timing","short","disconnect","stale","offline","exception")) {
            val log=mutableListOf<String>()
            val calls=mutableListOf<Int>()
            var current=stop!="offline"
            LinkProbe.sample(link(),{current},log::add) { value,bytes ->
                calls+=value
                if(value==2) {
                    if(stop=="timing") error("timing interrupted")
                    if(stop=="disconnect") current=false
                    -1
                } else {
                    if(stop=="exception") error("metadata interrupted")
                    if(stop=="stale") current=false
                    mirror().copyInto(bytes)
                    if(stop=="short") 63 else 64
                }
            }
            when(stop) {
                "offline" -> assertTrue(calls.isEmpty() && log.isEmpty())
                "disconnect" -> { assertEquals(listOf(2),calls);assertTrue(log.isEmpty()) }
                else -> {
                    assertEquals(listOf(2,3),calls)
                    assertEquals("probe unavailable",log.first())
                    when(stop) {
                        "timing" -> assertTrue(log.last().endsWith("result=observed"))
                        "stale" -> assertEquals(1,log.size)
                        else -> assertEquals("mirror unavailable",log.last())
                    }
                }
            }
        }
    }
}
