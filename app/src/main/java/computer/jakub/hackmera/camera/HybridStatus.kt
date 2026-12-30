package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import java.time.LocalDateTime

/** One disk-mode status reply. It deliberately exposes no update channel.
 * A matching boot log relates this drive to the reading for display only. */
internal data class HybridStatus(val camera:CameraReport,val panel:Int,val stamp:Int,
                                val phase:Int,val proposal:Long,val check:Int) {
    val hardware get()=HardwareSupport.observed(camera.sensor,panel)
    fun matches(card:Card?):Boolean {
        if(card?.installed!=true || card.applied!=true || camera.applied!=card.config?.fingerprint ||
            card.software?.version!=camera.version) return false
        val startup=card.startup ?: return false
        return startup.identifies(card.software) && startup.link==camera.sequence.toInt().hex8()
    }

    companion object {
        fun read(bytes:ByteArray):HybridStatus {
            require(bytes.size==64 && bytes.decodeToString(0,4)=="HLK1")
            val b=bytes.le()
            require(checksum(bytes,0,60)==b.getInt(60))
            val phase=b.getInt(48)
            val receipt=b.getInt(52)
            val proposal=b.u32(56)
            require(phase in 0..4 && if(phase==2) proposal<=2366755199L else proposal==0L)
            if(b.u32(8)<0x302)require(phase==0 && receipt==0)
            val attach=b.u32(40)
            val ticks=b.u32(20)
            val delta=(ticks-attach) and 0xffffffffL
            val sequence=b.u32(16)
            val bars=b.u8(31)
            require(sequence!=0L && (bars<=3 || bars==255) && b.getInt(44) in 0..2 && b.u8(11)==0)
            val version="${b.u8(10)}.${b.u8(9)}.${b.u8(8)}-dev"
            val time=if(b.u16(24) !in 2025..2099 || delta>8640000L) null else runCatching {
                LocalDateTime.of(b.u16(24),b.u8(26),b.u8(27),b.u8(28),b.u8(29),b.u8(30)).plusSeconds(delta/100)
            }.getOrNull()
            val canSet=b.u32(8) in 0x302L..HybridKit.BUILD && phase in setOf(1,2,4) &&
                HardwareSupport.observed(b.u16(6),b.u16(4))==HardwareMatch.SUPPORTED
            val report=CameraReport(board=0,sensor=b.u16(6),version=version,build=b.u32(8),uptime=ticks*10,
                sequence=sequence,sectors=0,
                // Older versions repeat the level sampled at attachment indefinitely.
                battery=bars.takeIf { it<=3 && b.u32(8) in 0x303L..HybridKit.BUILD },flags=12,time=time,
                generation=b.getInt(32),applied=b.getInt(12),active=b.getInt(36),firstYear=2025.takeIf { canSet },receipt=receipt)
            return HybridStatus(report,b.u16(4),b.getInt(44),phase,proposal,b.getInt(60))
        }
    }
}
