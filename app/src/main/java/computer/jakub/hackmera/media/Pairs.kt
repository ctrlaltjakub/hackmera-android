package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum

internal const val LEGACY_RAW_LENGTH=1_843_940L

/**
 * A reused number is only a candidate. The independent camera embeds its
 * exposure ID in both originals. Older cameras instead saved a separate
 * JPEG receipt and a recipe in the DNG. Never guess when either is missing.
 */
private data class Evidence(val width: Int, val mode: Int, val name: String,
                            val values: List<Int>?, val id: String?=null, val time: String?=null)
private fun Capture.evidence(id:String?=null,time:String?=null)=Evidence(width,mode,name,values,id,time)
private fun ByteArray.ascii(at:Int,count:Int)=String(this,at,count,Charsets.US_ASCII)
private fun ByteArray.exposure(label:Int,id:Int,time:Int):Evidence? {
    val code=ascii(id,32)
    if(code.any { it !in "0123456789abcdef" } || this[id+32]!=0.toByte()) return null
    return Raw.description(ascii(label,149))?.evidence(code,ascii(time,19))
}
private fun Item.evidence():Evidence? {
    if(type==MediaType.RAW) {
        if(file.ext!="DNG") return null
        val b=open().use { it.prefix(1024) }
        if(b.size!=1024 || b.ascii(0,4)!="II*\u0000") return null
        return when(file.size) {
            1_844_224L -> if(b.ascii(404,8)=="Hackmera") b.exposure(512,832,432) else null
            LEGACY_RAW_LENGTH -> if(checksum(b,0,410)==0x28cb79cd) Raw.description(b.ascii(400,149))?.evidence() else null
            else -> null
        }
    }
    if(type!=MediaType.PHOTO) return null
    val b=open().use { it.prefix(436) }
    if(b.size==436 && b.ascii(6,6)=="Exif\u0000\u0000" && b.ascii(187,8)=="Hackmera")
        return b.exposure(236,396,204)
    return shot()?.takeIf { it.withRaw && it.target==BuildFamily.EARLY }?.evidence()
}

/** A return replaces all source identities with the destination card. Reject
 * a mixed number before it can create an apparent pair on the next scan.
 * Older, untagged originals from one source can still travel together. */
internal fun singleReturnShot(items:List<Item>):Boolean {
    if(items.size==1) return true
    if(items.size!=2) return false
    val photo=items.singleOrNull { it.type==MediaType.PHOTO } ?: return false
    val raw=items.singleOrNull { it.type==MediaType.RAW } ?: return false
    if(photo.source.isBlank() || photo.source!=raw.source || photo.shot()?.withRaw==false) return false
    return photo.evidence()==raw.evidence()
}

fun verifiedPairs(items:List<Item>,checkActive:()->Unit={}):Map<String,Item> {
    val result=mutableMapOf<String,Item>()
    for(group in items.filter { !it.isInternal && it.type!=MediaType.VIDEO }.groupBy { it.group }.values) {
        if(group.none { it.type==MediaType.RAW } || group.none { it.type==MediaType.PHOTO }) continue
        val byEvidence=group.mapNotNull { item ->
            checkActive()
            runCatching { item.evidence() }.getOrNull()?.let { it to item }
        }.groupBy({it.first},{it.second})
        for(candidates in byEvidence.values) {
            if(candidates.size!=2 || candidates[0].type==candidates[1].type) continue
            val (one,two)=candidates
            result[one.key]=two
            result[two.key]=one
        }
    }
    return result
}
