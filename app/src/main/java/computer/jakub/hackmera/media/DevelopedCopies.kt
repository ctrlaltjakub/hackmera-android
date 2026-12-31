package computer.jakub.hackmera.media

import androidx.exifinterface.media.ExifInterface
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

internal const val DEVELOPED_TAG="HackmeraStudio1/"
internal val Item.developed get()=source.startsWith("developed:")
private val originalDate=DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss",Locale.ROOT)
private val originalOffset=DateTimeFormatter.ofPattern("xxx",Locale.ROOT)

// Carry the exact name and 56 dials in the JPEG. No camera ID, private
// filesystem path, RAW fingerprint or invented exposure data is exported.
internal fun developedTag(width:Int,sim:Simulation):String {
    require(width==960 || width==800)
    val encoder=Base64.getUrlEncoder().withoutPadding()
    val name=encoder.encodeToString(sim.name.toByteArray())
    val dials=encoder.encodeToString(sim.values.map(Int::toByte).toByteArray())
    return "$DEVELOPED_TAG$width/$name/$dials"
}
internal fun developedCapture(tag:String):Capture?=runCatching {
    require(tag.startsWith(DEVELOPED_TAG) && tag.length<=512)
    val fields=tag.removePrefix(DEVELOPED_TAG).split('/')
    require(fields.size==3)
    val width=fields[0].toInt()
    val decoder=Base64.getUrlDecoder()
    val sim=Simulation(decoder.decode(fields[1]).decodeToString(),id="developed",
        values=decoder.decode(fields[2]).map(Byte::toInt))
    require(developedTag(width,sim)==tag)
    Capture(12,width,sim.name,sim.values,withRaw=false)
}.getOrNull()

internal fun Collection.develop(bytes:ByteArray,width:Int,sim:Simulation,key:String,privatePhoto:Boolean,
                                capturedAt:Long?=null,active:()->Unit):Item {
    checkSpace(bytes.size.toLong()*3)
    val temp=File.createTempFile(".develop-",".jpg",folder)
    try {
        temp.writeBytes(bytes)
        val tag=developedTag(width,sim)
        val taken=capturedAt?.takeIf { it>0 }
        ExifInterface(temp).apply {
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION,tag)
            setAttribute(ExifInterface.TAG_SOFTWARE,"Hackmera Studio")
            // Keep the capture date even if copying the JPEG resets its file time.
            if(taken!=null) {
                val local=Instant.ofEpochMilli(taken).atZone(ZoneId.systemDefault())
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,local.format(originalDate))
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,local.format(originalOffset))
            }
            saveAttributes()
        }
        check(ExifInterface(temp).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)==tag) {
            "Couldn’t verify the film simulation in this JPEG."
        }
        active()
        val hash=temp.inputStream().use { transfer(it,null,temp.length()) }
        if(privatePhoto) privacy.change(setOf(hash),true)
        val name=(1+hash.take(7).toInt(16)%9999).toString().padStart(4,'0')
        val entry=Entry("DCIM/PICT$name.JPG",hash,temp.length(),taken ?: System.currentTimeMillis())
        val item=Item(entry,source="developed:"+key.toByteArray().sha256())
        return store(item,hash,null,active) { temp.inputStream() }
    } finally { temp.delete() }
}

/** Restore a missing half beside the other half, even when a user
 * renumbered that verified exposure on the card. The normal return
 * preflight still reopens every occupied file and rejects conflicts. */
internal fun pairedDestinations(camera:Card,items:List<Item>,active:()->Unit):List<Item> {
    val pairs=verifiedPairs(items,active)
    if(pairs.isEmpty()) return items
    val paths=mutableMapOf<String,String>()
    val checked=mutableMapOf<String,String>()
    for(photo in items.filter { it.type==MediaType.PHOTO && it.key in pairs }) {
        val raw=pairs.getValue(photo.key)
        val pair=listOf(photo,raw)
        // If either destination is occupied, the ordinary guard verifies
        // or rejects the group. Never silently work around a collision.
        if(pair.any { it.file.key in camera.index }) continue
        val slots=pair.flatMap { item ->
            camera.media.filter { entry ->
                entry.type==item.type && entry.size==item.file.size &&
                    entry.ext==item.file.ext && returnPath.matches(entry.path) &&
                    checked.getOrPut(entry.key) {
                        active()
                        camera.drive.open(entry).use { transfer(it,null,entry.size) { active() } }
                    }==item.digest
            }.map { it.base }
        }.distinct()
        if(slots.isEmpty()) continue
        val slot=checkNotNull(slots.singleOrNull()) { "Multiple originals match this shot. Check the camera before copying." }
        for(item in pair) paths[item.key]=item.file.path.substringBeforeLast('/')+"/"+slot+"."+item.file.ext
    }
    return items.map { item -> paths[item.key]?.let { item.copy(file=item.file.copy(path=it)) } ?: item }
}

/** Preserve every original number. Developed JPEGs are independent photos.
 * Reuse an identical export, otherwise reserve a fresh number across the
 * entire card and batch, including orphan RAWs and capture records. */
internal fun returnDestinations(camera:Card,items:List<Item>,active:()->Unit):List<Item> {
    if(items.none { it.developed }) return items
    val original=items.filterNot { it.developed }
    val reserved=original.mapNotNullTo(hashSetOf()) { it.file.cameraNumber }
    val counts=camera.index.values.asSequence().mapNotNull { it.cameraNumber }.groupingBy { it }.eachCount()
    val taken=counts.keys.toMutableSet().apply { addAll(reserved) }
    val sameSize=camera.media.filter { it.type==MediaType.PHOTO && it.key.matches(Regex("DCIM/PICT[0-9]{4}\\.JPG")) }
        .groupBy { it.size }
    var number=taken.maxOrNull() ?: 0
    return original+items.filter { it.developed }.distinctBy { it.digest }.map { item ->
        active()
        require(item.type==MediaType.PHOTO && item.local!=null && item.card==null)
        val same=sameSize[item.file.size].orEmpty().firstOrNull { entry ->
            val slot=entry.cameraNumber
            slot !in reserved && counts[slot]==1 &&
                camera.drive.open(entry).use { transfer(it,null,entry.size) { active() } }==item.digest
        }
        val path=same?.path ?: run {
            var left=9999
            do {
                check(left-->0) { "No free photo numbers on this card." }
                number=number%9999+1
            } while(!taken.add(number))
            "DCIM/PICT"+number.toString().padStart(4,'0')+".JPG"
        }
        item.copy(file=item.file.copy(path=path))
    }
}
