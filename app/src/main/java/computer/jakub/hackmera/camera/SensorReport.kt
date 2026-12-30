package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.checksum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/** An observation of the sensor, never authorization to modify boot storage. */
class SensorReport private constructor(
    val family: BuildFamily?,
    val value: Int?,
    val displayId: Int?,
    val detail: String,
    private val digest:String
) {
    val hardware = HardwareSupport.observed(value,displayId)

    /** Match all bytes, including the phone's random 36-byte request.
     * Same model + same drive without this specific startup does not match. */
    fun sameCheck(other:SensorReport?)=other!=null && other.digest==digest

    companion object {
        const val REQUEST="HMSENSE.REQ"
        const val RESULT="HMSENSE.ID"
        private fun ByteArray.le()=ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
        fun request(build:BuildFamily):ByteArray {
            require(build!=BuildFamily.UNSPECIFIED)
            val a=ByteArray(64)
            a.le().put("HMSQ".toByteArray()).put(1).put(build.number.toByte())
            ByteArray(36).also { SecureRandom().nextBytes(it) }.copyInto(a,24)
            a.le().putInt(60,checksum(a,0,60))
            return a
        }
        private fun valid(a:ByteArray,prefix:String)=a.size==64 && a.decodeToString(0,4)==prefix &&
            a[4].toInt()==1 && a.le().getInt(60)==checksum(a,0,60)

        fun parse(request:ByteArray,response:ByteArray):SensorReport {
            require(valid(request,"HMSQ") && valid(response,"HMSI") && request[5]==response[5] &&
                request.sliceArray(6..23).all { it.toInt()==0 } &&
                request.sliceArray(24..59).contentEquals(response.sliceArray(24..59))) {
                "This sensor reading is damaged or belongs to a different check."
            }
            return decode(response)
        }

        /** Read only on the dedicated single-start ID connection. Compare
         * against a locally verified request before pairing with any card. */
        fun live(response:ByteArray):SensorReport {
            require(valid(response,"HMSI") && response[5].toInt()==8 &&
                response[11].toInt()=='D'.code && (24..59).any { response[it].toInt()!=0 })
            return decode(response)
        }

        private fun decode(response:ByteArray):SensorReport {
            val r=response.le()
            val read=(0..2).map { r.getShort(12+2*it).toInt() and 65535 }
            val code=read.distinct().singleOrNull()
            val state=response[7].toInt()
            val family=when {
                state!=5 -> null
                code==0x140a && response[5].toInt()==8 && response[6].toInt()==1 &&
                    response[8].toInt()==0x3c && response[9].toInt() in 0..2 && response[9]==response[10] -> BuildFamily.EARLY
                code==0x9732 && response[5].toInt()==12 && response[6].toInt()==2 &&
                    response[8].toInt()==0x36 && response[9].toInt()==-1 && response[10].toInt()==-1 -> BuildFamily.LATE
                else -> null
            }
            val display=when (r.u8(11)) {
                0 -> { // Sensor-only helpers already in circulation.
                    require((18..23).all { r.u8(it)==0 }) { "Unrecognized display record." }
                    null
                }
                'D'.code -> {
                    require(r.u8(5)==8) { "Unknown display check for this software." }
                    // Three samples of the same cached display reply.
                    listOf(r.u16(18),r.u16(20),r.u16(22)).distinct().singleOrNull()
                        ?.takeIf { it in 1..0xfffe }
                }
                else -> error("Unrecognized hardware check.")
            }
            // OTHER_ID is only reported after three stable reads on a known bus.
            // Never promote OTHER_ID or an ambiguous reply to a positive match.
            val other=code?.takeIf { state==4 && r.u8(5)==8 && r.u8(6)==0 && r.u8(8)==0x3c &&
                r.u8(9) in 0..2 && r.u8(9)==r.u8(10) && it in 1..0xfffe && it!=HardwareSupport.SENSOR }
            val sensorName=family?.label?.substringBefore(" ·")
            val detail=when {
                family!=null && display!=null ->
                    "$sensorName sensor · Display 0x"+display.toString(16).uppercase().padStart(4,'0')
                family!=null -> "$sensorName sensor detected. The display could not be verified."
                other!=null -> "The sensor reported a different ID (0x"+other.toString(16).uppercase().padStart(4,'0')+")."
                state==1 -> "No reply from the sensor. Its model is still unknown."
                state==2 -> "The sensor wasn’t ready to identify itself."
                state==6 -> "The sensor check couldn't finish. Turn the camera off and restart it before taking a photo."
                else -> "No reliable match. Keep the existing software."
            }
            return SensorReport(family,code.takeIf { family!=null } ?: other,display,detail,response.sha256())
        }
    }
}
