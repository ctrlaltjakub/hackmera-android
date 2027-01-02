package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

private val owner=Regex("""DCIM/PICT[0-9]{4}\.JPG""")
private val marker=Regex("""HMETA/PICT[0-9]{4}\.ROT""")
internal val Entry.rotationMarker get()=!directory && marker.matches(key)
private const val LIMIT=16*1024*1024

/** The camera checks both inexpensive checksums. Android additionally checks
 * the complete original SHA-256. A file number only locates a candidate. */
internal data class CardTurn(val size:Long,val check:Int,val angle:Int,val digest:String) {
    fun bytes():ByteArray {
        require(size in 1..LIMIT.toLong() && angle in 0..3 && digest.length==64)
        val out=ByteBuffer.allocate(52).order(LITTLE_ENDIAN)
        out.putInt(MAGIC).putInt(0).putInt(size.toInt()).putInt(check).putInt(angle)
        for(part in digest.chunked(2)) out.put(part.toInt(16).toByte())
        return out.array().also { out.putInt(4,checksum(it,8)) }
    }

    companion object {
        private const val MAGIC=0x31545248 // HRT1
        fun parse(bytes:ByteArray):CardTurn? {
            if(bytes.size!=52) return null
            val data=ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
            if(data.int!=MAGIC || data.int!=checksum(bytes,8)) return null
            return CardTurn(data.int.toLong(),data.int,data.int,bytes.copyOfRange(20,52).hex())
                .takeIf { it.size in 1..LIMIT.toLong() && it.angle in 0..3 }
        }
        fun from(jpeg:ByteArray,angle:Int)=CardTurn(jpeg.size.toLong(),checksum(jpeg),angle,jpeg.sha256())
    }
}

internal data class TurnChange(val photo:Entry,val previous:CardTurn?,val desired:CardTurn)
internal data class CardTurns(val incoming:Map<String,Int>,val changes:List<TurnChange>)

// Read only possible matches. Skip known RAW files in the local index. A
// transferred RAW whose JPEG stayed on the camera has a separate pair receipt.
internal fun Card.planTurns(phone:List<Item>,edits:Map<String,Int>,initial:Boolean=true,active:()->Unit):CardTurns {
    val unknown=edits.keys.toMutableSet()
    val sizes=mutableSetOf<Long>()
    for(item in phone) if(item.digest in edits) {
        unknown.remove(item.digest)
        if(item.type==MediaType.PHOTO) sizes+=item.file.size
    }
    val incoming=mutableMapOf<String,Int>()
    val conflicts=hashSetOf<String>()
    val changes=mutableListOf<TurnChange>()
    for(photo in media) {
        if(!owner.matches(photo.key) || photo.size !in 1..LIMIT.toLong()) continue
        val companion=index["HMETA/${photo.base}.ROT"]
        if((!initial || companion==null) && unknown.isEmpty() && photo.size !in sizes) continue
        active()
        val previous=companion?.takeIf { it.rotationMarker && it.size==52L }
            ?.let { CardTurn.parse(drive.read(it,52)) }
        if(previous==null && unknown.isEmpty() && photo.size !in sizes) continue
        val actual=CardTurn.from(drive.read(photo,photo.size.toInt()),previous?.angle ?: 0)
        val angle=edits[actual.digest]
        if(angle!=null) {
            require(angle in 0..3)
            if(previous==actual && angle==actual.angle || companion==null && angle==0) continue
            check(companion==null || previous!=null) {
                "Can’t verify ${photo.base}.ROT. Its contents were left alone. Check the card and reconnect."
            }
            changes+=TurnChange(photo,previous,actual.copy(angle=angle))
        } else if(initial && previous==actual) {
            val prior=incoming.put(actual.digest,actual.angle)
            if(prior!=null && prior!=actual.angle) conflicts+=actual.digest
        }
    }
    active()
    return CardTurns(incoming-conflicts,changes)
}
