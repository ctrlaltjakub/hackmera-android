package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import org.junit.*
import org.junit.Assert.*
import java.time.LocalDateTime

class ClockSyncTest {
    private val t=LocalDateTime.of(2028,2,29,23,59,59)
    private val active=CameraReport(1,0x140a,"1.0.0",0,15,9,123,3,12,t.minusDays(1),5,7,0,2025,0)

    @Test fun noSilentWriteOrUnverifiedSuccess() {
        var current=active
        var sent=0
        var result=active
        val wire=object:TimeSync.Channel {
            override fun read()=current
            override fun send(data:ByteArray):Boolean {
                sent++
                current=result
                return false
            }
        }
        fun sync()=TimeSync.sync(active,wire,17) {t}
        for(change in listOf(active.copy(board=2),active.copy(sequence=0),active.copy(receipt=91),
            active.copy(firstYear=null),active.copy(uptime=14),active.copy(flags=32))) {
            current=change
            assertTrue(runCatching {sync()}.isFailure)
        }
        assertEquals(0,sent)
        for(change in listOf(active.copy(time=t),active.copy(receipt=17,time=t.plusMinutes(3)),
            active.copy(receipt=17,time=null),active.copy(receipt=17,time=t,sensor=0x9732))) {
            current=active
            result=change
            assertTrue(runCatching {sync()}.isFailure)
        }
        assertEquals(4,sent)
        current=active
        result=active.copy(receipt=17,time=t.plusSeconds(1))
        assertEquals(t.plusSeconds(1),sync().time)
        assertEquals(5,sent)
    }

    /** Runs the C firmware's real USB handler on the other end of the pipe. */
    @Test fun independentFirmwareExchange() {
        val tool=System.getenv("HACKMERA_CLOCK_TOOL")
        Assume.assumeTrue(tool!=null)
        val proc=ProcessBuilder(tool,"--bridge").redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val usb=object:TimeSync.Channel {
            override fun read():CameraReport {
                proc.outputStream.write(82)
                proc.outputStream.flush()
                return CameraReport.read(proc.inputStream.readNBytes(64))
            }
            override fun send(data:ByteArray):Boolean {
                proc.outputStream.write(87)
                proc.outputStream.write(data)
                proc.outputStream.flush()
                return proc.inputStream.read()==1
            }
        }
        try {
            var state=usb.read()
            assertEquals(2025,state.firstYear)
            for((n,time) in listOf(t,t.plusSeconds(1),t.minusHours(5),LocalDateTime.of(2099,12,31,23,59,59)).withIndex()) {
                state=TimeSync.sync(state,usb,n+31){time}
                assertEquals(time,state.time)
                assertEquals(n+31,state.receipt)
            }
            proc.outputStream.close()
            assertEquals(0,proc.waitFor())
        } finally { proc.destroyForcibly() }
    }
}
