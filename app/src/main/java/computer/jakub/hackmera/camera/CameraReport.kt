package computer.jakub.hackmera.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.util.zip.CRC32

/** A typed, read-only snapshot of the device on USB. Never selects a firmware package. */
data class CameraReport(
    val board:Int, val sensor:Int, val version:String, val build:Long, val uptime:Long,
    val sequence:Long, val sectors:Long, val battery:Int?, val flags:Int, val time:LocalDateTime?,
    val generation:Int, val applied:Int, val active:Int, val firstYear:Int?, val receipt:Int, val recordCrc:Long=-1
) {
    val sensorName get()=when(sensor) {
        0x140a -> "SP140A"
        0x9732 -> "OV9732"
        0 -> "Unknown sensor"
        else -> "Sensor ID 0x"+sensor.toString(16).uppercase()
    }
    val charging get()=flags and 1!=0
    val confirmed get()=flags and 4!=0
    val responding get()=flags and 8!=0
    val ejected get()=flags and 32!=0
    val protected get()=flags and 64!=0
    /** A live restriction takes precedence over an older writable card record.
     * Read-only firmware cannot replace that record on the card. */
    val cardWriteWarning:String? get()=when {
        ejected -> "The camera drive is disconnected. Reconnect it to make changes."
        protected -> "The camera has made the card read-only. You can still back up your photos and videos. Check the card on a computer before using it again."
        else -> null
    }
    fun sameSession(previous:CameraReport) =
        sequence==previous.sequence && uptime>=previous.uptime && board==previous.board &&
        sensor==previous.sensor && sectors==previous.sectors && build==previous.build && version==previous.version

    companion object {
        fun read(data:ByteArray):CameraReport {
            require(data.size==64 && data.decodeToString(0,4)=="HMU1")
            val b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            fun int(offset:Int)=b.getInt(offset).toLong() and 0xffffffffL
            fun short(offset:Int)=b.getShort(offset).toInt() and 0xffff
            fun byte(offset:Int)=data[offset].toInt() and 255
            require(CRC32().apply { update(data,0,60) }.value==int(60))
            val flags=byte(11)
            require(flags and 0x90==0 && byte(28) in setOf(0,1,2,3,255))
            require(byte(29)<=100)
            require(listOf(37,38,39,56,57,58,59).all { byte(it)==0 })
            val time=if((30..36).all { byte(it)==0 }) null else {
                require(short(30) in 2000..2099)
                runCatching { LocalDateTime.of(short(30),byte(32),byte(33),byte(34),byte(35),byte(36)) }
                    .getOrNull() ?: error("Invalid camera date.")
            }
            return CameraReport(short(4),short(6),"${byte(8)}.${byte(9)}.${byte(10)}",int(12),int(16),
                int(20),int(24),byte(28).takeIf { it<=3 },flags,time,b.getInt(40),b.getInt(44),b.getInt(48),byte(29).takeIf { it>0 }?.plus(1999),b.getInt(52),int(60))
        }
    }
}
