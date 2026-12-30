package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.time.LocalDateTime
import java.util.zip.CRC32
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CameraReportTest {
    // Reply produced by the independent camera's USB handler in tests/usb.c.
    private val data=("484d553111000a140104020fd9000000"+"e301000021000000000002000200ea07"+
        "0c1c0c2a120000002a0000004c08bdfe"+"000000000000000000000000984da6cf")
        .chunked(2).map {it.toInt(16).toByte()}.toByteArray()

    @Test fun readOnlySessionCannotPublishANewRecord() {
        val prior=CameraReport.read(data)
        assertNull(prior.cardWriteWarning)
        val current=prior.copy(sequence=0,flags=prior.flags or 64)
        assertTrue(current.cardWriteWarning!!.contains("back up"))
        assertTrue(current.copy(flags=prior.flags or 32).cardWriteWarning!!.contains("Reconnect"))
    }

    @Test fun liveValuesAndIntegrity() {
        System.getenv("HACKMERA_TEST_FIRMWARE")?.let {
            val reply=File(it,"info.bin")
            if(reply.exists()) assertArrayEquals(data,reply.readBytes())
        }
        val value=CameraReport.read(data)
        assertEquals(2,value.battery)
        assertEquals("SP140A",value.sensorName)
        assertEquals(LocalDateTime.of(2026,12,28,12,42,18),value.time)
        assertEquals("1.4.2",value.version)
        assertTrue(value.confirmed && value.charging && value.responding && !value.protected)
        assertTrue(value.sameSession(value))
        assertFalse(value.sameSession(value.copy(sequence=1)))
        for(i in data.indices) for(j in 0..7) {
            val corrupt=data.copyOf()
            corrupt[i]=(corrupt[i].toInt() xor (1 shl j)).toByte()
            assertTrue(runCatching { CameraReport.read(corrupt) }.isFailure)
        }
        for((offset,n) in listOf(11 to 16,28 to 4,32 to 13,33 to 32,34 to 24,57 to 5)) {
            val corrupt=data.copyOf()
            corrupt[offset]=n.toByte()
            val crc=CRC32().apply { update(corrupt,0,60) }.value
            ByteBuffer.wrap(corrupt).order(ByteOrder.LITTLE_ENDIAN).putInt(60,crc.toInt())
            assertTrue(runCatching { CameraReport.read(corrupt) }.isFailure)
        }
    }
}
