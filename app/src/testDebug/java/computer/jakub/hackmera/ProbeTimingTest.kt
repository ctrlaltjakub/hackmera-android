package computer.jakub.hackmera

import computer.jakub.hackmera.film.checksum
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProbeTimingTest {
    @Test fun onlyKnownTimingModulesReceiveTheReadRequest() {
        assertTrue(ProbeTiming.supports(0x308L))
        assertTrue(ProbeTiming.supports(0x309L))
        assertTrue(ProbeTiming.supports(0x30aL))
        assertTrue(ProbeTiming.supports(0x30bL))
        assertTrue(ProbeTiming.supports(0x30cL))
        assertTrue(ProbeTiming.supports(0x30dL))
        assertTrue(ProbeTiming.supports(0x30eL))
        assertTrue(ProbeTiming.supports(0x30fL))
        for(build in listOf(0L,0x307L,0x310L,0x10309L,0x1030fL,-1L))
            assertFalse(ProbeTiming.supports(build))
    }

    private fun report():ByteArray {
        val b=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        b.put("HPR2".toByteArray()).putInt(2)
        for(i in listOf(2089,2171,2293,0,0,1,-101,-19,23,1,1,2,0)) b.putInt(i)
        b.putInt(checksum(b.array(),0,60))
        return b.array()
    }
    @Test fun timingIncludesFailedAndCurrentPlugAcrossClockWrap() {
        assertEquals("probe failures=2 missed(power=82 span=122 resets=0 last=none drops=1) "+
            "connected(power=82 span=42 resets=1 last=20 drops=2) result=0",ProbeTiming.describe(report()))
    }
    @Test fun ignoresIncompleteCorruptOrUnknownReplies() {
        val packet=report()
        for(i in packet.indices) {
            assertNull(ProbeTiming.describe(packet.copyOf(i)))
            assertNull(ProbeTiming.describe(packet.copyOf().apply { this[i]=(this[i].toInt() xor 1).toByte() }))
        }
        packet[3]='3'.code.toByte()
        ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN).putInt(60,checksum(packet,0,60))
        assertNull(ProbeTiming.describe(packet))
    }
}
