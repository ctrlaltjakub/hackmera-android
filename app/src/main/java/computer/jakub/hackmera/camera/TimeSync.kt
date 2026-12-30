package computer.jakub.hackmera.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.LocalDateTime
import java.util.zip.CRC32

/** A write is valid only for the current attachment and previous clock receipt.
 * It carries local calendar fields, never a UTC timestamp or an offset. */
object TimeSync {
    fun packet(report:CameraReport,time:LocalDateTime,receipt:Int):ByteArray {
        require(receipt!=0 && receipt!=report.receipt && report.sequence!=0L)
        val first=report.firstYear ?: error("The camera clock is unavailable. Wait for transfers to finish.")
        check(time.year in first..2099) { "The phone date is outside the camera's supported range." }
        val a=ByteArray(32)
        val b=ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN)
        b.put("HMT1".toByteArray())
        b.putInt(report.sequence.toInt()).putInt(report.uptime.toInt()).putInt(report.receipt).putInt(receipt)
        b.putShort(time.year.toShort()).put(time.monthValue.toByte()).put(time.dayOfMonth.toByte())
        b.put(time.hour.toByte()).put(time.minute.toByte()).put(time.second.toByte())
        b.putInt(28,CRC32().apply { update(a,0,28) }.value.toInt())
        return a
    }

    interface Channel {
        fun read():CameraReport
        fun send(data:ByteArray):Boolean
    }

    fun sync(expected:CameraReport,wire:Channel,receipt:Int,now:()->LocalDateTime={ LocalDateTime.now() }):CameraReport {
        val before=wire.read()
        check(before.sameSession(expected) && before.receipt==expected.receipt && !before.ejected) {
            "The connected camera changed. Check its time again."
        }
        val desired=now().withNano(0)
        val data=packet(before,desired,receipt)
        // If the status packet was lost, verify first. Never send a second write automatically.
        val acknowledged=wire.send(data)
        val after=wire.read()
        val actual=after.time
        val current=now().withNano(0)
        check(after.sameSession(before) && after.receipt==receipt && actual!=null &&
            Duration.between(desired,current).seconds in 0..3 &&
            Duration.between(current,actual).seconds in -2..2) {
            if(acknowledged) "The camera didn't confirm the phone time. Check its date and time."
            else "Couldn’t verify the change. Wait for transfers to finish and try again."
        }
        return after
    }
}
