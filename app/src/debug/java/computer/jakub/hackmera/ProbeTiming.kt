package computer.jakub.hackmera

import computer.jakub.hackmera.film.checksum
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Counters and elapsed camera ticks only. No raw packets or device IDs. */
internal object ProbeTiming {
    fun supports(build:Long)=build==0x308L || build==0x309L || build==0x30aL || build==0x30bL || build==0x30cL || build==0x30dL || build==0x30eL || build==0x30fL

    fun describe(bytes:ByteArray):String? {
        if(bytes.size!=64 || bytes.decodeToString(0,4)!="HPR2") return null
        val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if(checksum(bytes,0,60)!=buffer.getInt(60)) return null
        fun word(i:Int)=buffer.getInt(i*4).toUInt()
        fun sample(i:Int):String {
            val high=word(i)
            val start=word(i+1)
            val end=word(i+2)
            val resets=word(i+3)
            val reset=word(i+4)
            val power=if(high==0u) "low" else (start-high).toInt().toString()
            val last=if(resets==0u) "none" else (reset-start).toString()
            return "power=$power span=${end-start} resets=$resets last=$last drops=${word(i+5)}"
        }
        val count=word(1)
        val previous=if(count>0u) " missed(${sample(2)})" else ""
        return "probe failures=$count$previous connected(${sample(8)}) result=${word(14).toInt()}"
    }
}
