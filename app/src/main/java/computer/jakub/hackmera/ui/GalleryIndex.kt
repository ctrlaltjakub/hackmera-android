package computer.jakub.hackmera.ui

import androidx.exifinterface.media.ExifInterface
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.Raw
import computer.jakub.hackmera.media.captureDate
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

/** Only an exact byte match from ImportStatus can collapse two rows.
 * The camera may have reused a filename, or received the same image back
 * under a new number. Resolve each physical key to the displayed original
 * so a shortcut, selection or viewer survives the comparison. */
internal class GalleryMerge(
    phone:List<Item>,camera:List<Item>,verified:Map<String,Item>,
    links:Map<String,Item>,cameraChecks:Map<String,ImportCheck>
) {
    // Include both sources before collapsing an imported file into its alias.
    val pairedKeys=verified.keys.toSet()
    val items:List<Item>
    val pairs:Map<String,Item>
    val checks:Map<String,ImportCheck>
    private val aliases=mutableMapOf<String,String>()
    fun resolve(key:String)=aliases[key] ?: key
    // The badge describes this file. A JPEG still exists on both devices
    // after moving just its RAW to the phone. Import actions check both.
    private val copies=links.toMap()
    fun present(item:Item):Boolean?=if(item.key in copies) true else checks[item.key]?.saved
    fun phoneCopy(item:Item):Item?=copies[item.key]

    init {
        val matched=links.values.mapTo(hashSetOf()) { it.key }
        val unknown=camera.filter { it.key !in cameraChecks }.mapTo(hashSetOf()) { it.type to it.file.size }
        checks=buildMap {
            putAll(cameraChecks)
            for(item in phone) {
                val found=item.key in matched
                if(found || item.type to item.file.size !in unknown)
                    put(item.key,ImportCheck(item.digest,found))
            }
        }
        // Prefer the local file for fast scrolling and viewing. If a camera
        // pair is only partly imported, keep it together on its original
        // device so "Import missing RAW" operates on the right companion.
        for(item in camera.sortedByDescending { it.key in verified || cameraChecks[it.key]?.saved==false }) {
            val local=links[item.key] ?: continue
            val keepCamera=local.key !in verified &&
                (item.key in verified || cameraChecks[item.key]?.saved==false)
            val prior=aliases[local.key]
            if(prior!=null) aliases[item.key]=prior
            else if(keepCamera) aliases[local.key]=item.key
            else aliases[item.key]=local.key
        }
        items=(phone+camera).filterNot { it.key in aliases }
        pairs=verified.filter { (key,other) -> key !in aliases && other.key !in aliases }
    }
}

/** A partial pair needs both originals for the card's number/identity check.
 * The confirmation and size estimate describe only files that would be added. */
internal data class CameraReturn(val originals:List<Item>,val missing:List<Item>)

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

    fun cameraReturn(items:List<Item>):CameraReturn? {
        val selected=originals(items)
        if(selected.any { it.key !in imports }) return null
        return CameraReturn(selected.filter { saved(it)==false },selected.filter { imports[it.key]?.saved==false })
    }

    fun importBatch(items:List<Item>,newOnly:Boolean,grouped:Boolean):List<Item> {
        if(newOnly)return missing(items,grouped)
        // Include companions even in a type filter, but never import a
        // verified copy again under a new camera name. Failed checks can
        // still be retried manually once the scan has finished.
        return originals(items).filter { imports[it.key]?.saved!=true }
    }
}
