package computer.jakub.hackmera.camera

import java.time.Duration
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Local calendar on v008. Only the current link and a recent, echoed
 * proposal can commit a change. Never retry a write on a lost response. */
internal object HybridClock {
    const val READ=0x4b
    const val STATUS=0x484d0001
    const val PREPARE=0x4c
    const val APPLY=0x4d
    private val epoch=LocalDateTime.of(2025,1,1,0,0)
    private const val CHANGED="The camera connection changed. Check its time again."
    private const val UNCERTAIN="The camera didn’t confirm the new time. Check its clock before trying again."

    fun interface Wire {
        /** null means the request was sent but a complete reply wasn't received. */
        fun request(op:Int,argument:Int):HybridStatus?
    }

    fun sync(expected:HybridStatus,wire:Wire,now:()->LocalDateTime={LocalDateTime.now()},
             pause:()->Unit={Thread.sleep(45)}):HybridStatus {
        check(expected.camera.firstYear==2025 && expected.hardware==HardwareMatch.SUPPORTED)
        fun checked(reading:HybridStatus?):HybridStatus {
            val value=checkNotNull(reading) { UNCERTAIN }
            check(value.hardware==HardwareMatch.SUPPORTED && value.camera.sameSession(expected.camera)) { CHANGED }
            return value
        }
        val before=checked(wire.request(READ,STATUS))
        check(before.camera.receipt==expected.camera.receipt && before.camera.firstYear==2025) { CHANGED }
        val desired=now().withNano(0)
        check(desired.year in 2025..2099) { "The phone date is outside the camera’s supported range." }
        val seconds=ChronoUnit.SECONDS.between(epoch,desired)
        val offer=checked(wire.request(PREPARE,seconds.toInt()))
        val ticket=offer.check
        check(offer.phase==2 && offer.proposal==seconds && ticket!=0 &&
            ticket!=before.camera.receipt && offer.camera.receipt==before.camera.receipt &&
            offer.camera.sameSession(before.camera)) { CHANGED }
        val ack=wire.request(APPLY,ticket)
        if(ack!=null) {
            checked(ack)
            check(ack.phase==3 && ack.camera.sameSession(offer.camera)) { UNCERTAIN }
        }
        repeat(24) {
            pause()
            val after=checked(wire.request(READ,STATUS))
            check(after.camera.sameSession(offer.camera)) { CHANGED }
            if(after.phase==3)return@repeat
            val actual=after.camera.time
            val current=now().withNano(0)
            check(after.phase==1 && after.camera.receipt==ticket && actual!=null &&
                Duration.between(desired,current).seconds in 0..3 &&
                Duration.between(current,actual).seconds in -2..2) { UNCERTAIN }
            return after
        }
        error(UNCERTAIN)
    }
}
