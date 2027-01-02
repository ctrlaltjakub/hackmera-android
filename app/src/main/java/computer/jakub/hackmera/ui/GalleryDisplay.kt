package computer.jakub.hackmera.ui

import androidx.lifecycle.ViewModel
import computer.jakub.hackmera.camera.Card
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.media.Item
import java.lang.ref.WeakReference

/**
 * Presentation only. Never hand a pending association to the viewer, imports,
 * privacy changes or deletion. Keep a single generation of lightweight keys,
 * without retaining the USB drive, a media stream or any thumbnail.
 */
internal class GalleryDisplay:ViewModel() {
    internal data class Pending(
        val deferredRaw:Set<String>,
        val pairedPhotos:Set<String>,
        val labels:Map<String,GalleryTags>
    )

    private data class Identity(val key:String,val token:String,val path:String?,
                                val record:Entry?,val recordDigest:String)
    private fun identity(item:Item)=Identity(item.key,item.file.token,item.local?.path,item.record,item.recordDigest)
    private fun groups(items:List<Item>)=items.groupBy { it.group }
        .mapValues { (_,members) -> members.mapTo(hashSetOf(),::identity) }

    private class Previous(val members:Map<String,Set<Identity>>,val paired:Set<String>)
    private var phone:Previous?=null
    private var camera:Previous?=null
    private var source=WeakReference<Card>(null)
    private var labels=emptyMap<String,GalleryTags>()

    fun verified(card:Card?,local:List<Item>,remote:List<Item>,pairs:Set<String>,pending:Pending) {
        phone=Previous(groups(local),pairs)
        camera=if(card==null) null else Previous(groups(remote),pairs)
        source=WeakReference(card)
        // The labels load separately. Retain dates only for this generation.
        labels=pending.labels
    }

    fun labeled(data:Map<String,GalleryTags>) { labels=data }

    fun pending(card:Card?,local:List<Item>,remote:List<Item>):Pending {
        val deferred=hashSetOf<String>()
        val paired=hashSetOf<String>()
        val retained=hashMapOf<String,GalleryTags>()
        fun compare(before:Previous?,items:List<Item>) {
            for((group,members) in items.groupBy { it.group }) {
                val previous=before?.members?.get(group)
                val unchanged=previous!=null && previous.size==members.size &&
                    members.all { identity(it) in previous && (it.card!=null || it.digest.isNotEmpty()) }
                val possible=members.any { it.type==MediaType.PHOTO && !it.isInternal }
                for(item in members) {
                    val wasPaired=unchanged && item.key in checkNotNull(before).paired
                    if(unchanged) labels[item.key]?.let { retained[item.key]=it }
                    if(item.type==MediaType.PHOTO && wasPaired) paired+=item.key
                    // A RAW without a JPEG is immediately visible. For a new
                    // candidate wait for evidence before adding a second tile.
                    if(item.type==MediaType.RAW && !item.isInternal && possible && (!unchanged || wasPaired))
                        deferred+=item.key
                }
            }
        }
        compare(phone,local)
        compare(camera.takeIf { source.get()===card },remote)
        return Pending(deferred,paired,retained)
    }
}
