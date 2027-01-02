package computer.jakub.hackmera

import computer.jakub.hackmera.camera.CameraReport
import computer.jakub.hackmera.film.checksum
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Debug only. Fixed-size counters on the first successful Link response.
 * Neither boot tokens nor raw packets should be copied to the log. */
internal object LinkProbe {
    private fun supportsMirror(link:CameraReport)=
        (link.build==0x30aL && link.version=="0.3.10-dev") ||
        (link.build==0x30bL && link.version=="0.3.11-dev") ||
        (link.build==0x30cL && link.version=="0.3.12-dev") ||
        (link.build==0x30dL && link.version=="0.3.13-dev") ||
        (link.build==0x30eL && link.version=="0.3.14-dev") ||
        (link.build==0x30fL && link.version=="0.3.15-dev")

    fun sample(link:CameraReport,current:()->Boolean,record:(String)->Unit,read:(Int,ByteArray)->Int) {
        if(!ProbeTiming.supports(link.build) || link.version!="0.3.${link.build and 255L}-dev" ||
            link.sequence !in 1L..0xffffffffL) return
        fun packet(value:Int):ByteArray? {
            val bytes=ByteArray(64)
            return runCatching { bytes.takeIf { read(value,it)==it.size } }.getOrNull()
        }
        if(!current()) return
        val timing=packet(2)?.let(ProbeTiming::describe)
        if(!current()) return
        record(timing ?: "probe unavailable")
        if(!supportsMirror(link) || !current()) return
        val mirror=packet(3)?.let { describeMirror(it,link) }
        if(current()) record(mirror ?: "mirror unavailable")
    }

    /** Evidence about changes observed on this boot. No claim about the
     * state of the entire card, later host writes or physical durability. */
    fun describeMirror(bytes:ByteArray,link:CameraReport):String? {
        if(bytes.size!=64 || bytes.decodeToString(0,4)!="HFM1" ||
            !supportsMirror(link) || link.sequence==0L) return null
        val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun word(i:Int)=data.getInt(i*4).toLong() and 0xffffffffL
        if(checksum(bytes,0,60)!=data.getInt(60) || word(1)!=link.sequence || word(2)!=link.build) return null
        val state=when(word(3)) {
            0L -> "unavailable"
            1L -> "active"
            2L -> "checking"
            3L -> "suspended"
            else -> return null
        }
        val clean=(8..14).all { word(it)==0L }
        val observed=word(3)==1L && clean && word(4)==word(5) &&
            word(6) in 1L..(word(4)*64L) && word(6)==word(7)
        val result=when {
            observed -> "observed"
            !clean || word(3)==3L -> "attention"
            else -> "inconclusive"
        }
        return "mirror state=$state flushes=${word(4)} completed=${word(5)} changed=${word(6)} verified=${word(7)} "+
            "skipped=${word(8)} readFail=${word(9)} primaryFail=${word(10)} primaryMismatch=${word(11)} "+
            "conflict=${word(12)} secondaryFail=${word(13)} secondaryMismatch=${word(14)} result=$result"
    }
}
