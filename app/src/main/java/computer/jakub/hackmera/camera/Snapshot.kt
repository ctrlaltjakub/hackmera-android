package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.checksum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

private fun ByteArray.words() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

/** Card protocol for the legacy Hackmera SD extension. This never infers a
 * factory version from an image captured after an earlier modification. */
object Snapshot {
    const val SIZE = 2*1024*1024
    const val REQUEST = "HMSNAP.REQ"
    const val RECEIPT = "HMCOPY.OK"
    const val IMAGE = "HMCOPY.HMB"
    const val STAGING = "HMSNAP.TMP"
    const val PARKED = "HMPARK.MOD"
    val files = setOf(REQUEST, RECEIPT, IMAGE, STAGING, PARKED)
    private fun header(data: ByteArray, family: BuildFamily, passes:Int): Boolean {
        if(data.size!=64 || family==BuildFamily.UNSPECIFIED) return false
        val b=data.words()
        return b.getInt(0)==0x50434d48 && data[4].toInt()==1 && data[5].toInt()==family.number &&
            data[6].toInt()==1 && data[7].toInt()==passes && b.getInt(8)==SIZE && b.getInt(60)==checksum(data,0,60)
    }

    fun request(family: BuildFamily): ByteArray {
        require(family!=BuildFamily.UNSPECIFIED)
        val data=ByteArray(64)
        val b=data.words()
        b.put("HMCP".toByteArray()).put(1).put(family.number.toByte()).put(1).put(0).putInt(SIZE).putInt(0)
        b.put(ByteArray(44).also { SecureRandom().nextBytes(it) })
        b.putInt(checksum(data,0,60))
        return data
    }

    fun validate(family: BuildFamily, request: ByteArray, receipt: ByteArray, image: ByteArray): String {
        require(header(request,family,0) && request.words().getInt(12)==0 &&
            header(receipt,family,2) && request.copyOfRange(16,60).contentEquals(receipt.copyOfRange(16,60))) {
            "The backup did not finish twice on this camera. Keep the existing software."
        }
        require(image.size==SIZE && image.words().getInt(0)==0x49495053 && receipt.words().getInt(12)==checksum(image)) {
            "The chip backup does not match the two camera reads."
        }
        return image.sha256()
    }
}
