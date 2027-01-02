package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.CancellationException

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
    if(code.all { it=='0' } || code.any { it !in "0123456789abcdef" } || this[id+32]!=0.toByte()) return null
    val whenTaken=ascii(time,19)
    if(!Regex("[0-9]{4}:[0-9]{2}:[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}").matches(whenTaken)) return null
    return Raw.description(ascii(label,149))?.evidence(code,whenTaken)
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
    val image=photo.evidence()
    val negative=raw.evidence()
    if(image!=negative) return false
    return image==null || image.id!=null || PairHistory().accepts(photo,raw) {}
}

fun verifiedPairs(items:List<Item>,checkActive:()->Unit={}):Map<String,Item> {
    val result=mutableMapOf<String,Item>()
    val history=PairHistory()
    for(group in items.filter { !it.isInternal && it.type!=MediaType.VIDEO }.groupBy { it.group }.values) {
        if(group.none { it.type==MediaType.RAW } || group.none { it.type==MediaType.PHOTO }) continue
        val byEvidence=group.mapNotNull { item ->
            checkActive()
            runCatching { item.evidence() }.getOrNull()?.let { it to item }
        }.groupBy({it.first},{it.second})
        for((evidence,candidates) in byEvidence) {
            if(candidates.size!=2) continue
            val photo=candidates.singleOrNull { it.type==MediaType.PHOTO } ?: continue
            val raw=candidates.singleOrNull { it.type==MediaType.RAW } ?: continue
            if(photo.source.isBlank() || photo.card!=null && raw.card!=null && photo.card!==raw.card) continue
            if(evidence.id==null) {
                // Incomplete or ambiguous metadata for a reused file number
                // is not grounds to hide the second file in a collapsed row.
                if(group.size!=2) continue
                try { if(!history.accepts(photo,raw,checkActive)) continue }
                catch(cancel:CancellationException) { throw cancel }
                catch(_:Exception) { continue }
            }
            result[photo.key]=raw
            result[raw.key]=photo
        }
    }
    return result
}

// A moved RAW and its JPEG can live on different devices. Keep all matches
// so that callers can reject a receipt which isn't unique in both directions.
internal fun movedPhotoPartners(dir:File):Map<String,Set<String>> {
    if(!dir.exists()) return emptyMap()
    check(Files.isDirectory(dir.toPath(),NOFOLLOW_LINKS))
    val fileName=Regex("[0-9a-f]{64}-[0-9a-f]{64}")
    val links=mutableMapOf<String,MutableSet<String>>()
    for(file in checkNotNull(dir.listFiles())) {
        if(!fileName.matches(file.name)) continue
        check(Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS) && file.length()==0L)
        val (negative,photo)=file.name.split('-')
        links.getOrPut(negative) { mutableSetOf() }.add(photo)
        links.getOrPut(photo) { mutableSetOf() }.add(negative)
    }
    return links
}

// Hybrid firmware writes the JPEG and RAW in sequence. A time close to
// the JPEG is only a veto against a different shot, never proof of a pair.
// Prefer the two content hashes recorded when the RAW moved to the phone.
private class PairHistory {
    private val byFolder=mutableMapOf<File,Map<String,Set<String>>>()

    private fun partners(item:Item):Map<String,Set<String>> {
        val root=item.local?.parentFile?.parentFile ?: return emptyMap()
        return byFolder.getOrPut(root) { movedPhotoPartners(File(root,".privacy/.moved")) }
    }

    fun accepts(photo:Item,raw:Item,active:()->Unit):Boolean {
        if(raw.file.key!="RAW/"+photo.file.base+".DNG" || photo.file.key!="DCIM/"+photo.file.base+".JPG") return false
        val pastRaw=partners(raw)[raw.digest]
        val pastPhoto=partners(photo)[photo.digest]
        if(pastRaw!=null || pastPhoto!=null) {
            fun hash(item:Item)=item.digest.ifEmpty {
                item.open().use { transfer(it,null,item.file.size) { active() } }
            }
            return (pastRaw==null || pastRaw.singleOrNull()==hash(photo)) &&
                (pastPhoto==null || pastPhoto.singleOrNull()==hash(raw))
        }
        if(photo.card!==raw.card) return false
        val a=raw.file.modified
        val b=photo.file.modified
        return a>0 && b>0 && kotlin.math.abs(a-b)<=10_000L
    }
}
