package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

class HybridClockTest {
    private val now=LocalDateTime.of(2027,3,1,12,34,56)
    private val epoch=LocalDateTime.of(2025,1,1,0,0)
    private val seconds=ChronoUnit.SECONDS.between(epoch,now)
    private fun sample(phase:Int,receipt:Int=0,build:Int=HybridFixtures.CURRENT):HybridStatus {
        val x=ByteArray(64)
        val b=x.le()
        b.put("HLK1".toByteArray()).putInt(0x140a9109).putInt(build).putInt(183)
            .putInt(-7).putInt(1400).putShort(2027).put(3).put(1).put(12).put(34).put(56).put(3)
            .putInt(1).putInt(2).putInt(1400).putInt(1)
            .putInt(phase).putInt(receipt).putInt(if(phase==2) seconds.toInt() else 0)
        b.putInt(60,checksum(x,0,60))
        return HybridStatus.read(x)
    }
    private fun run(rows:List<HybridStatus?>,expected:HybridStatus=rows.first()!!,time:LocalDateTime=now,
                    ops:MutableList<Int> = mutableListOf()):HybridStatus {
        val iter=rows.iterator()
        return HybridClock.sync(expected,HybridClock.Wire { op,value->
            ops+=op
            when(op) {
                HybridClock.READ->assertEquals(HybridClock.STATUS,value)
                HybridClock.PREPARE->assertEquals(seconds.toInt(),value)
                HybridClock.APPLY->assertEquals(rows[1]!!.check,value)
                else->error("unexpected command")
            }
            iter.next()
        },{time},{})
    }
    @Test fun physicalCounterMustConfirmEvenWithLostAck() {
        for(build in 0x302..HybridFixtures.CURRENT) {
            fun frame(phase:Int,receipt:Int=0)=sample(phase,receipt,build)
            val ticket=frame(2).check
            for(ack in listOf(null,frame(3))) {
                val ops=mutableListOf<Int>()
                val after=run(listOf(frame(1),frame(2),ack,frame(3),frame(1,ticket)),ops=ops)
                assertEquals(now,after.camera.time)
                assertEquals(build.toLong(),after.camera.build)
                assertEquals(listOf(0x4b,0x4c,0x4d,0x4b,0x4b),ops)
            }
        }
    }
    @Test fun unknownBuildCannotStartSyncEvenIfItReportsReady() {
        val future=sample(1,build=HybridFixtures.FUTURE)
        val ops=mutableListOf<Int>()
        assertThrows(IllegalStateException::class.java) { run(listOf(future),ops=ops) }
        assertTrue(ops.isEmpty())
    }
    @Test fun noCommitToChangedOrUnconfirmedCamera() {
        val s=sample(2)
        val otherBuilds=HybridFixtures.earlier.keys.map { sample(2,build=it) }
        for(bad in otherBuilds+listOf(null,s.copy(panel=0x9107),s.copy(proposal=s.proposal+1),
                s.copy(camera=s.camera.copy(sequence=2)),s.copy(camera=s.camera.copy(receipt=1)),
                s.copy(check=0),s.copy(phase=3))) {
            val ops=mutableListOf<Int>()
            assertThrows(IllegalStateException::class.java){ run(listOf(sample(1),bad),ops=ops) }
            assertFalse(ops.contains(HybridClock.APPLY))
        }
        assertThrows(IllegalStateException::class.java){run(listOf(sample(0)))}
        assertThrows(IllegalStateException::class.java){run(listOf(sample(1)),time=epoch.minusSeconds(1))}
        assertThrows(IllegalStateException::class.java){run(listOf(sample(1)),time=now.withYear(2100))}
    }
    @Test fun failureNeverRetriesTheWrite() {
        val final=sample(1,sample(2).check)
        for(bad in listOf(null,sample(4),sample(1),final.copy(camera=final.camera.copy(time=now.minusHours(1))))) {
            val ops=mutableListOf<Int>()
            assertThrows(IllegalStateException::class.java){run(listOf(sample(1),sample(2),null,bad),ops=ops)}
            assertEquals(1,ops.count { it==0x4d })
        }
    }
    @Test fun nativeGuestRoundTrip() {
        val folder=System.getenv("HACKMERA_TEST_HYBRID")
        Assume.assumeTrue(folder!=null)
        val bytes=File(folder,"hybrid/clock-link.bin").readBytes()
        assertEquals(256,bytes.size)
        val frames=(0..3).map { HybridStatus.read(bytes.copyOfRange(it*64,it*64+64)) }
        frames.forEach(HybridFixtures::assertCurrent)
        val result=run(frames)
        assertEquals(now,result.camera.time)
        assertEquals(frames[1].check,result.camera.receipt)
    }
}
