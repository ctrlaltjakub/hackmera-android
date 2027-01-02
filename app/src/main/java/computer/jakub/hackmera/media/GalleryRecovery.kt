package computer.jakub.hackmera.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import computer.jakub.hackmera.GalleryGrants
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.camera.prefix
import java.util.Locale


// Only direct, camera-named files in these two albums qualify for discovery.
// Android's numbered suffix is a search hint, never a proof of identity.
private val capture=Regex("""(?i)(PICT|MOVI?|VID)([0-9]{4})(?: [(][1-9][0-9]*[)])?[.](jpg|jpeg|avi|mp4|mov)""")
internal fun albumOriginal(name:String,video:Boolean):String? {
    val (prefix,number,ext)=capture.matchEntire(name)?.destructured ?: return null
    if(video==ext.startsWith("j",true) || !video && !prefix.equals("PICT",true)) return null
    return "$prefix$number.$ext"
}

// Files from an earlier installation can be invisible to MediaStore, even
// after Android grants access to the album. Accept only the exact SAF path.
// No external IDs, other storage volumes or arbitrary content providers.
internal fun galleryDocument(uri:String,video:Boolean,expected:String?=null):Boolean {
    val album=if(video) "Movies" else "Pictures"
    val name=uri.substringAfterLast("%2F").replace("%20"," ")
    if(expected!=null && name!=expected || albumOriginal(name,video)==null) return false
    val root="primary%3A$album"
    val path="$root%2FHackmera"
    return listOf(path,root).any { tree ->
        uri=="content://com.android.externalstorage.documents/tree/$tree/document/$path%2F"+name.replace(" ","%20")
    }
}

private const val PRIOR="recovered-gallery"
private val Item.fromAlbum get()=source==PRIOR

/** Restore shared rows left by releases without an index. A provisional
 * entry points at the public bytes until a verified camera original can
 * replace it. The public file is never rewritten by this migration. */
@RequiresApi(29)
internal class GalleryRecovery(
    private val context:Context, private val photos:Collection,
    private val rotation:(String,Int)->Unit, private val allowed:(Item)->Boolean
) {
    private val resolver=context.contentResolver
    private val grants=GalleryGrants(context)
    private fun open(uri:Uri)=checkNotNull(resolver.openInputStream(uri))
    private fun link(candidate:GalleryGrants.Candidate,video:Boolean):String {
        val folder=if(video) "Movies/Hackmera/" else "Pictures/Hackmera/"
        val volume=MediaStore.VOLUME_EXTERNAL_PRIMARY
        val base=if(video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        val fields=arrayOf(MediaColumns._ID)
        val where=MediaColumns.OWNER_PACKAGE_NAME+"=? AND "+MediaColumns.RELATIVE_PATH+"=? AND "+
            MediaColumns.DISPLAY_NAME+"=? AND "+MediaColumns.SIZE+"=? AND "+MediaColumns.IS_PENDING+"=0"
        val args=arrayOf(context.packageName,folder,candidate.name,candidate.size.toString())
        return checkNotNull(resolver.query(base,fields,where,args,null)).use {
            check(it.count<=1)
            if(it.moveToFirst()) ContentUris.withAppendedId(base,it.getLong(0)).toString()
            else candidate.uri.toString()
        }
    }

    private fun modified(uri:Uri):Long=resolver.query(uri,arrayOf(Document.COLUMN_LAST_MODIFIED),null,null,null)
        ?.use { if(it.moveToFirst()) it.getLong(0).coerceAtLeast(0) else 0L } ?: 0L

    private fun recognized(doc:Uri,video:Boolean):Boolean {
        val head=open(doc).use { it.prefix(12) }
        if(head.size<12) return false
        if(!video) return head[0]==(-1).toByte() && head[1]==(-40).toByte() && head[2]==(-1).toByte()
        return head.decodeToString(0,4)=="RIFF" && head.decodeToString(8,12)=="AVI " ||
            head.decodeToString(4,8) in setOf("ftyp","moov","mdat","wide")
    }

    private fun orientation(uri:Uri):Pair<Int,Long?> = open(uri).buffered().use {
        val tags=ExifInterface(it)
        (tags.rotationDegrees/90) to tags.captureMillis()
    }

    // Allow only the original bytes or one of the exact exports this
    // app can produce. For cameras without EXIF a FAT timestamp may have
    // changed zones. Recreate that export with the saved time as well.
    private fun match(item:Item,doc:Uri,size:Long):Int? {
        val (turns,time)=if(item.type==MediaType.PHOTO) orientation(doc) else 0 to null
        for(angle in listOf(0,turns).distinct()) {
            var matched=false
            item.withGalleryCopy(context.cacheDir,angle) { copy ->
                matched=copy.matchesExport(context,item,doc,size) ||
                    (time!=null && time!=item.file.modified &&
                        copy.matchesExport(context,item.copy(file=item.file.copy(modified=time)),doc,size))
            }
            if(matched) return angle
        }
        return null
    }

    private fun bind(item:Item,doc:Uri,name:String,size:Long,uri:String,turns:Int) {
        val patch=OriginalPatch.verified(item::open,item.file.size,item.digest,{ open(doc) },size)
        val ref=PhonePayload.PublicFile(uri,name,item.type==MediaType.VIDEO,patch)
        val payload=PhonePayload(item.file.size,item.digest,ref)
        payload.verify()
        item.withGalleryCopy(context.cacheDir,turns) { copy ->
            copy.record(context.cacheDir,Uri.parse(uri))
            for(old in item.galleryReceipts(checkNotNull(item.local?.parentFile)))
                if(old!=copy.receipt && old.isFile) check(old.delete())
        }
        payload.replace(checkNotNull(item.local))
        if(item.type==MediaType.PHOTO) rotation(item.rotationKey,turns)
    }

    fun restore(active:()->Unit):Boolean {
        val current=photos.scan(migrate=false)
        val known=current.mapNotNull { item ->
            val linked=item.payload()?.public ?: return@mapNotNull null
            if(item.sharedLink()==linked.uri) linked.video to linked.name else null
        }.toHashSet()
        val byName=current.filter { it.rollEligible }.groupBy { it.file.name.lowercase(Locale.ROOT) }
        val digests=current.mapTo(hashSetOf()) { it.digest }
        var changed=false
        for(video in listOf(false,true)) {
            val folder=if(video) "Movies/Hackmera" else "Pictures/Hackmera"
            for(candidate in grants.candidates(folder)) {
                active()
                val (doc,name,bytes)=candidate
                val original=albumOriginal(name,video) ?: continue
                if(bytes<=0L || (video to name) in known || !recognized(doc,video)) continue
                val possible=byName[original.lowercase(Locale.ROOT)].orEmpty()
                val attached=possible.firstNotNullOfOrNull { item ->
                    match(item,doc,bytes)?.let { item to it }
                }
                if(attached!=null) {
                    val (item,turns)=attached
                    // No implicit deletion of pre-existing duplicate files or
                    // republishing a file whose privacy state changed.
                    if(!allowed(item) || item.payload()?.public!=null && item.hasSharedReceipt()) continue
                    bind(item,doc,name,bytes,link(candidate,video),turns)
                } else {
                    val hash=open(doc).use { transfer(it,null,bytes) { active() } }
                    if(!digests.add(hash)) continue
                    val entry=Entry("Recovered/$original",hash,bytes,modified(doc))
                    photos.checkSpace(bytes)
                    val item=photos.store(Item(entry,source=PRIOR),hash,null,active) { open(doc) }
                    bind(item,doc,name,bytes,link(candidate,video),0)
                    active()
                }
                changed=true
            }
        }
        return changed
    }

    // The old export and the new capture need not have identical headers.
    // Replace only the provisional record, after the camera original can
    // be reconstructed and the stored digest checks out.
    fun adopt(item:Item,all:List<Item>):Boolean {
        if(item.fromAlbum || item.hasSharedReceipt() || item.payload()?.public!=null) return false
        for(prior in all) {
            if(!prior.fromAlbum || prior.local?.isFile!=true || !item.matchesGalleryName(prior.file.name)) continue
            val shared=prior.payload()?.public ?: continue
            val uri=grants.inheritedFile(shared) ?: Uri.parse(shared.uri)
            val turns=match(item,uri,shared.patch.sharedSize) ?: continue
            prior.payload()!!.verify()
            bind(item,uri,shared.name,shared.patch.sharedSize,shared.uri,turns)
            photos.retireMissingLink(prior)
            return true
        }
        return false
    }
}
