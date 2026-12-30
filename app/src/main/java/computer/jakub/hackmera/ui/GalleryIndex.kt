package computer.jakub.hackmera.ui

import androidx.exifinterface.media.ExifInterface
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.Raw
import java.time.LocalDateTime

/** A displayed shot is still backed by individually verified originals. */
internal data class GalleryTags(
    val date:LocalDateTime?=null, val look:String?=null, val model:String?=null
)

internal fun Item.galleryTags():GalleryTags {
    if(type==MediaType.VIDEO || type==MediaType.RAW && file.ext!="DNG")return GalleryTags()
    val record=if(type==MediaType.PHOTO) runCatching { shot() }.getOrNull() else null
    val tags=runCatching { open().buffered().use { ExifInterface(it) } }.getOrNull()
    val recipe=record ?: tags?.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)?.let(Raw::description)
    val profile=recipe?.target?.label
    val model=tags?.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.length in 1..80 }
    val look=recipe?.let { (if(it.mode>=12)"Film simulation · " else "Camera filter · ")+it.name }
    return GalleryTags(tags?.captureDate(),look,profile ?: model)
}

internal data class ImportCheck(val hash:String,val saved:Boolean)

internal class GalleryIndex(
    val pairs:Map<String,Item>,
    val imports:Map<String,ImportCheck> = emptyMap(),
    private val starred:Set<String> = emptySet()
) {
    fun inCategory(item:Item,type:MediaType?)=when {
        type!=null -> item.type==type
        item.type==MediaType.RAW -> item.key !in pairs
        else -> true
    }

    fun matchesName(item:Item,term:String,grouped:Boolean)=item.file.name.contains(term,true) ||
        grouped && pairs[item.key]?.file?.name?.contains(term,true)==true

    fun favorite(item:Item):Boolean {
        fun marked(i:Item)=(i.digest.ifEmpty { imports[i.key]?.hash.orEmpty() }).let { it.isNotEmpty() && it in starred }
        return marked(item) || pairs[item.key]?.let(::marked)==true
    }

    /** A half-imported pair still needs attention. A failed check is unknown. */
    fun saved(item:Item,grouped:Boolean=true):Boolean? {
        val own=imports[item.key]?.saved ?: return null
        if(!grouped)return own
        val pair=pairs[item.key] ?: return own
        val other=imports[pair.key]?.saved ?: return null
        return own && other
    }

    fun originals(items:List<Item>):List<Item> =
        items.flatMap { listOfNotNull(it,pairs[it.key]) }.distinctBy { it.key }

    fun missing(items:List<Item>,grouped:Boolean=true)=
        (if(grouped) originals(items) else items).filter { imports[it.key]?.saved==false }

    fun importBatch(items:List<Item>,newOnly:Boolean,grouped:Boolean):List<Item> {
        if(newOnly)return missing(items,grouped)
        // The regular batch includes companions even in a type filter.
        // An unknown check must still allow a manual retry.
        return if(items.all { saved(it)==true }) emptyList() else originals(items)
    }
}
