package computer.jakub.hackmera.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.net.toUri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import computer.jakub.hackmera.camera.MediaType
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val ALPHA10_CAMERA="DCIM/Camera/"
internal val Item.rollEligible get()=local!=null && type!=MediaType.RAW && galleryMime!=null
internal fun Item.galleryDirectory()=if(type==MediaType.VIDEO) "Movies/Hackmera/" else "Pictures/Hackmera/"

// Charmera puts a colon between date and time. Hackmera can read this,
// but other apps may fall back to the date the photo was imported.
// Write a standard local timestamp before making a new shared copy visible.
private fun Item.forRoll(cache:File,copy:GalleryCopy,roll:Boolean=true,priorOffset:ZoneOffset?=null,
                         action:(GalleryCopy)->Unit) {
    val tags=if(type==MediaType.PHOTO) open().buffered().use { ExifInterface(it) } else null
    val date=tags?.captureDate()
    if(tags==null || (date==null && (!roll || file.modified<=0)) ||
        (date!=null && tags.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)==date.format(clock))) {
        action(copy)
        return
    }
    val temp=File.createTempFile("dated-",".jpg",cache)
    try {
        temp.outputStream().use(copy::write)
        val zone=tags.savedOffset() ?: priorOffset ?: ZoneId.systemDefault()
        val whenTaken=date?.atZone(zone) ?: Instant.ofEpochMilli(file.modified).atZone(zone)
        ExifInterface(temp).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,whenTaken.format(clock))
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                whenTaken.format(DateTimeFormatter.ofPattern("xxx",Locale.ROOT)))
            saveAttributes()
        }
        val size=temp.length()
        val hash=temp.inputStream().use { transfer(it,null,size) }
        action(GalleryCopy(temp,size,hash,copy.receipt))
    } finally { temp.delete() }
}

private fun ExifInterface.savedOffset()=getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
    ?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }

internal val Item.galleryMime:String? get()=when(file.ext) {
    "JPG","JPEG" -> "image/jpeg"
    "DNG" -> "image/x-adobe-dng"
    "AVI" -> "video/avi"
    "MP4" -> "video/mp4"
    "MOV" -> "video/quicktime"
    else -> null
}

internal class GalleryCopy(private val source:File,private val size:Long,private val digest:String,val receipt:File) {
    // Keep an interrupted write out of the original's directory. It must
    // never invalidate the private file inventory or orphan a visible copy.
    fun record(cache:File,uri:Uri)=record(cache,uri.toString().toByteArray())

    private fun record(cache:File,bytes:ByteArray) {
        val temp=File.createTempFile("roll-",".uri",cache)
        try {
            temp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            Files.move(temp.toPath(),receipt.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    // Link a verified pending row before Android makes it visible. A restart
    // can then resume publication instead of creating an untracked duplicate.
    fun publish(cache:File,uri:Uri,commit:()->Unit) {
        val previous=if(receipt.isFile) {
            if(receipt.length()>4096) throw GalleryException(GalleryIssue.LINK)
            receipt.readBytes()
        } else null
        record(cache,uri)
        try { commit() }
        catch(e:Exception) {
            if(previous==null) receipt.delete() else record(cache,previous)
            throw e
        }
    }

    fun write(output:OutputStream) {
        if(source.openPayload(size).use { transfer(it,output,size) }!=digest) throw GalleryException(GalleryIssue.READ)
    }

    private fun matches(input:InputStream):Boolean = transfer(input,null,size)==digest

    // A provider can reuse a URI, or another app may have edited the file.
    // Only the expected bytes count as already shared. Never replace that URI.
    fun alreadyShared(open:(String)->InputStream?):Boolean = receipt.isFile && runCatching {
        open(receipt.readText())?.use(::matches)
    }.getOrNull()==true

    fun matchesBytes(resolver:ContentResolver,uri:Uri,bytes:Long):Boolean =
        bytes==size && checkNotNull(resolver.openInputStream(uri)).use(::matches)

    fun save(resolver:ContentResolver,uri:Uri) {
        checkNotNull(resolver.openOutputStream(uri)).use(::write)
        if(!checkNotNull(resolver.openInputStream(uri)).use(::matches)) throw GalleryException(GalleryIssue.VERIFY)
    }
}

// Older exports may contain the capture time and/or an orientation tag.
// Recreate the exact export, even after travelling. An offset alone or
// matching just the decoded pixels cannot authorise a change.
internal fun GalleryCopy.matchesExport(context:Context,item:Item,uri:Uri,bytes:Long):Boolean {
    val resolver=context.contentResolver
    if(matchesBytes(resolver,uri,bytes)) return true
    if(item.type!=MediaType.PHOTO) return false
    val offset=runCatching {
        resolver.openInputStream(uri)?.buffered()?.use { ExifInterface(it).savedOffset() }
    }.getOrNull()
    var match=false
    item.forRoll(context.cacheDir,this,priorOffset=offset) { dated ->
        match=dated!==this && dated.matchesBytes(resolver,uri,bytes)
    }
    return match
}

internal fun Item.matchesGalleryName(candidate:String):Boolean {
    val name=file.name
    if(candidate.equals(name,true)) return true
    return Regex(Regex.escape(name.substringBeforeLast('.'))+" [(][1-9][0-9]*[)]"+
        Regex.escape("."+name.substringAfterLast('.')),RegexOption.IGNORE_CASE).matches(candidate)
}

/** Only shared JPEGs get a rotation tag. Keep the camera originals and their
 * capture records unchanged. Receipts identify the exact exported orientation. */
internal fun Item.withGalleryCopy(cache:File,turns:Int,save:(GalleryCopy)->Unit) {
    val original=checkNotNull(local)
    require(turns in 0..3 && galleryMime!=null)
    if(turns==0 || type!=MediaType.PHOTO) {
        save(GalleryCopy(original,file.size,digest,File(original.parentFile,"public")))
        return
    }
    val temp=File.createTempFile("publish-",".jpg",cache)
    try {
        temp.outputStream().use { output ->
            check(open().use { transfer(it,output,file.size) }==digest) { "The phone copy changed." }
        }
        writeOrientation(temp,turns)
        val size=temp.length()
        val hash=temp.inputStream().use { transfer(it,null,size) }
        save(GalleryCopy(temp,size,hash,File(original.parentFile,"public-$turns")))
    } finally { temp.delete() }
}

private fun Uri.galleryRow(video:Boolean):Boolean {
    val volume=pathSegments.firstOrNull() ?: return false
    if(volume!="external" && volume!="external_primary") return false
    val base=if(video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
    val id=lastPathSegment?.toLongOrNull() ?: return false
    return id>0 && ContentUris.withAppendedId(base,id)==this
}

internal fun File.galleryUri(video:Boolean):Uri {
    if(!isFile || length() !in 1..512) throw GalleryException(GalleryIssue.LINK)
    val uri=readText().toUri()
    if(!uri.galleryRow(video) && !galleryDocument(uri.toString(),video)) throw GalleryException(GalleryIssue.LINK)
    return uri
}

internal fun galleryQuery(context:Context,uri:Uri,columns:Array<String>)=
    if(Build.VERSION.SDK_INT>=30) context.contentResolver.query(uri,columns,Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE)
    },null)
    else context.contentResolver.query(uri,columns,null,null,null)

/** Trash is a reversible user decision. Never replace, move, or remove
 * a trashed row automatically, even when a rotation has changed. */
internal fun Item.galleryInTrash(context:Context):Boolean {
    if(Build.VERSION.SDK_INT<30) return false
    val directory=local?.parentFile ?: return false
    for(receipt in galleryReceipts(directory)) {
        if(!receipt.exists()) continue
        val uri=receipt.galleryUri(type==MediaType.VIDEO)
        if(uri.authority!=MediaStore.AUTHORITY) continue
        galleryQuery(context,uri,arrayOf(MediaColumns.IS_TRASHED,MediaColumns.OWNER_PACKAGE_NAME))?.use {
            if(it.moveToFirst() && it.getInt(0)!=0 && it.getString(1)==context.packageName) return true
        }
    }
    return false
}

internal fun Item.galleryReceipts(directory:File)=
    (0..(if(type==MediaType.PHOTO) 3 else 0)).map { File(directory,if(it==0) "public" else "public-$it") }

// Undo can bring back an obsolete receipt while another import of the
// same bytes still owns the live copy. Never prefer an absent row to it.
internal fun Item.hasGalleryRow(context:Context):Boolean =
    galleryReceipts(checkNotNull(local?.parentFile)).any { receipt ->
        receipt.isFile && receipt.galleryUri(type==MediaType.VIDEO).authority==MediaStore.AUTHORITY &&
            checkNotNull(galleryQuery(context,receipt.galleryUri(type==MediaType.VIDEO),
            arrayOf(MediaColumns._ID))).use { it.moveToFirst() }
    }

/** Only verified gallery copies can cause a private original to move back
 * out of Recently deleted if the user taps Restore in their gallery. */
internal fun Item.restoredInGallery(context:Context):Boolean {
    val receipts=galleryReceipts(checkNotNull(local?.parentFile))
    val receipt=receipts.singleOrNull { it.isFile } ?: return false
    val uri=receipt.galleryUri(type==MediaType.VIDEO)
    var match=false
    withGalleryCopy(context.cacheDir,receipts.indexOf(receipt)) { copy ->
        match=ownedRow(context,this,copy,uri)?.pending==false
    }
    return match
}

/** A published row alone cannot resolve an interrupted sync. Verify the
 * requested export without changing the row, the source or its receipts. */
internal fun Item.gallerySyncVerified(context:Context,turns:Int):Boolean {
    val receipts=galleryReceipts(checkNotNull(local?.parentFile))
    val receipt=receipts.singleOrNull { it.isFile } ?: return false
    val angle=if(type==MediaType.VIDEO) 0 else turns
    if(receipt!=receipts[angle]) return false
    val uri=receipt.galleryUri(type==MediaType.VIDEO)
    val link=payload()?.public
    if(link!=null && link.uri!=uri.toString()) throw GalleryException(GalleryIssue.LINK)
    // withGalleryCopy reads and verifies the source for rotated photos.
    // At zero turns it only supplies the expected digest.
    if(angle==0 && open().use { transfer(it,null,file.size) }!=digest)
        throw GalleryException(GalleryIssue.READ)
    withGalleryCopy(context.cacheDir,angle) { copy ->
        val row=ownedRow(context,this,copy,uri) ?: throw GalleryException(GalleryIssue.LINK)
        if(row.pending) throw GalleryException(GalleryIssue.WRITE)
        if(row.path!=galleryDirectory()) throw GalleryException(GalleryIssue.MOVED)
    }
    if(!galleryDateMatches(context,uri,takenAt())) throw GalleryException(GalleryIssue.DATE)
    return true
}

/** Private originals retain exact image bytes. Share only JPEGs and movies. */
internal fun expose(context:Context,item:Item,turns:Int,roll:Boolean=false,separate:Boolean=false,allowed:()->Boolean):Uri {
    require(item.rollEligible) { "RAW files stay in Hackmera. Use Save original to export one." }
    check(Build.VERSION.SDK_INT>=29) { "Use Save gallery copy on Android 8 or 9." }
    val blocked="This file stays private. Review the NSFW option in Settings."
    check(allowed()) { blocked }
    val video=item.type==MediaType.VIDEO
    val type=checkNotNull(item.galleryMime) { "This RAW format stays private. Use Save original to export it." }
    val store=if(video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val resolver=context.contentResolver
    var published:Uri?=null
    item.withGalleryCopy(context.cacheDir,turns) { copy ->
        val taken=item.takenAt()
        if(copy.receipt.exists()) {
            // If cleanup of an older rotation failed or the user already
            // restored the file, the requested copy may be here already.
            val existing=try {
                val uri=copy.receipt.galleryUri(video)
                ownedRow(context,item,copy,uri)?.let { uri to it }
            } catch(e:GalleryException) {
                if(!separate || !e.issue.separate) throw e
                null
            } catch(e:SecurityException) {
                if(!separate) throw e
                null
            }
            if(existing!=null) {
                val (uri,row)=existing
                check(allowed()) { blocked }
                row.placeInFolder(context,uri,item.galleryDirectory())
                alignGalleryDate(context,uri,taken)
                published=uri
                return@withGalleryCopy
            }
        }

        val info=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,item.file.name)
            put(MediaStore.MediaColumns.MIME_TYPE,type)
            put(MediaStore.MediaColumns.RELATIVE_PATH,item.galleryDirectory())
            if(taken>0) put(MediaColumns.DATE_TAKEN,taken)
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val dest=checkNotNull(resolver.insert(store,info))
        try {
            item.forRoll(context.cacheDir,copy,roll) { it.save(resolver,dest) }
            prepareGalleryDate(context,dest,taken)
            check(allowed()) { blocked }
            copy.publish(context.cacheDir,dest) {
                check(resolver.update(dest,ContentValues().apply { put(MediaColumns.IS_PENDING,0) },null,null)==1)
                check(allowed()) { blocked }
            }
        } catch (e:Exception) {
            resolver.delete(dest,null,null)
            throw e
        }
        // Keep a verified copy if only the date needs a retry.
        published=dest
        alignGalleryDate(context,dest,taken)
    }
    return checkNotNull(published)
}

// A receipt is only a hint. Bind a move or deletion to the very same
// provider generation, owner, path, name, size and verified bytes. Android
// appends " (n)" to avoid overwriting unrelated photos with the same name.
private data class OwnedRow(val where:String,val values:Array<String>) {
    val path get()=values[1]
    val pending get()=values[3]=="1"

    fun remove(context:Context,uri:Uri) {
        check(context.contentResolver.delete(uri,where,values)==1)
        check(galleryQuery(context,uri,arrayOf(MediaColumns._ID))?.use { it.count==0 }==true)
    }

    fun placeInFolder(context:Context,uri:Uri,folder:String) {
        if(path==folder && !pending) return
        val change=ContentValues().apply {
            if(path!=folder) put(MediaColumns.RELATIVE_PATH,folder)
            if(pending) put(MediaColumns.IS_PENDING,0)
        }
        check(context.contentResolver.update(uri,change,where,values)==1)
    }
}

private fun ownedRow(context:Context,item:Item,copy:GalleryCopy?,uri:Uri,
                     link:PhonePayload.PublicFile?=null):OwnedRow? {
    if(galleryDocument(uri.toString(),item.type==MediaType.VIDEO)) return null
    check(uri.galleryRow(item.type==MediaType.VIDEO))
    val resolver=context.contentResolver
    val version=if(Build.VERSION.SDK_INT>=30) MediaColumns.GENERATION_MODIFIED else MediaColumns.DATE_MODIFIED
    val columns=arrayOf(MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.RELATIVE_PATH,MediaColumns.DISPLAY_NAME,
        MediaColumns.IS_PENDING,MediaColumns.SIZE,version)
    val fields=if(Build.VERSION.SDK_INT>=30) columns+MediaColumns.IS_TRASHED else columns
    val row=checkNotNull(galleryQuery(context,uri,fields)).use { cursor ->
        if(cursor.count==0) return null
        check(cursor.count==1 && cursor.moveToFirst())
        if(Build.VERSION.SDK_INT>=30 && cursor.getInt(columns.size)!=0 && cursor.getString(0)==context.packageName)
            throw GalleryException(GalleryIssue.TRASH)
        Array(columns.size) { index ->
            cursor.getString(index) ?: if(cursor.getInt(3)==1 && (index==4 || columns[index]==MediaColumns.DATE_MODIFIED))
                null else throw GalleryException(GalleryIssue.LINK)
        }
    }
    if(row[0]!=context.packageName || row[3] !in setOf("0","1")) throw GalleryException(GalleryIssue.LINK)
    if((row[1]!=item.galleryDirectory() && row[1]!=ALPHA10_CAMERA) ||
        !item.matchesGalleryName(checkNotNull(row[2]))) throw GalleryException(GalleryIssue.MOVED)
    // Until Android publishes a pending row, its indexed size and modification
    // time may both be null. Verify the actual file length and bytes instead.
    val size=row[4]?.toLong() ?: resolver.openFileDescriptor(uri,"r")?.use { it.statSize }
        ?: throw GalleryException(GalleryIssue.LINK)
    if(copy!=null) {
        if(copy.receipt.readText()!=uri.toString()) throw GalleryException(GalleryIssue.LINK)
        if(!copy.matchesExport(context,item,uri,size)) throw GalleryException(GalleryIssue.CHANGED)
    } else {
        // A compacted alias can hold the verified original link with no
        // separate orientation receipt. Only the exact stored name, path,
        // gallery hash AND reconstructed camera hash can stand in for it.
        if(link==null || link.uri!=uri.toString() || link.name!=row[2] ||
            row[1]!=item.galleryDirectory() || link.patch.sharedSize!=size)
            throw GalleryException(GalleryIssue.LINK)
        val input=checkNotNull(resolver.openInputStream(uri))
        if(link.patch.open(input).use { transfer(it,null,item.file.size) }!=item.digest)
            throw GalleryException(GalleryIssue.CHANGED)
    }
    val where=columns.indices.joinToString(" AND ") { i ->
        columns[i]+if(row[i]==null) " IS NULL" else "=?"
    }
    return OwnedRow(where,row.filterNotNull().toTypedArray())
}

/** Move only existing, verified alpha10 copies. A folder change must
 * never recreate files removed by the user or publish unfinished copies. */
internal fun moveGalleryCopy(context:Context,item:Item,move:Boolean=true,allowed:()->Boolean) {
    if(Build.VERSION.SDK_INT<29 || !item.rollEligible) return
    for(turns in 0..(if(item.type==MediaType.PHOTO) 3 else 0)) {
        val receipt=File(item.local!!.parentFile,if(turns==0) "public" else "public-$turns")
        if(!receipt.isFile) continue
        val uri=receipt.galleryUri(item.type==MediaType.VIDEO)
        item.withGalleryCopy(context.cacheDir,turns) { copy ->
            val row=ownedRow(context,item,copy,uri) ?: return@withGalleryCopy
            if(!row.pending && allowed()) {
                if(move && row.path==ALPHA10_CAMERA) row.placeInFolder(context,uri,item.galleryDirectory())
                alignGalleryDate(context,uri,item.takenAt())
            }
        }
    }
}

/** A deleted original's receipts are part of its undo record and must stay
 * byte-for-byte intact until the original is restored. */
internal fun withdrawShared(context:Context,item:Item,keep:Uri?=null,retainReceipts:Boolean=false,
                            link:PhonePayload.PublicFile?=null):Int {
    val local=item.local ?: return 0
    if(Build.VERSION.SDK_INT<29 || item.galleryMime==null) return 0
    if(link!=null && !item.hasSharedReceipt() && keep==null) {
        return try {
            val uri=Uri.parse(link.uri)
            val row=ownedRow(context,item,null,uri,link) ?: return 1
            row.remove(context,uri)
            0
        } catch(_:Exception) { 1 }
    }
    var uncertain=0
    for(turns in 0..(if(item.type==MediaType.PHOTO) 3 else 0)) {
        val receipt=File(local.parentFile,if(turns==0) "public" else "public-$turns")
        if(!receipt.isFile) continue
        try {
            check(receipt.length() in 1..512)
            val uri=receipt.readText().toUri()
            if(uri==keep) continue
            if(link!=null && link.uri==uri.toString()) {
                // This covers exact exports from older versions as well,
                // even if today's EXIF writer would produce a different
                // header. Both stored hashes must still match.
                val row=ownedRow(context,item,null,uri,link) ?: throw GalleryException(GalleryIssue.LINK)
                row.remove(context,uri)
            } else item.withGalleryCopy(context.cacheDir,turns) { copy ->
                val row=ownedRow(context,item,copy,uri)
                // A missing row on a restored installation may belong to
                // the previous app and be invisible under scoped storage.
                // Keep its receipt and never claim it was safely hidden.
                if(row==null && keep==null) throw GalleryException(GalleryIssue.LINK)
                row?.remove(context,uri)
            }
            if(!retainReceipts) check(receipt.delete())
        } catch(_:Exception) { uncertain++ }
    }
    return uncertain
}

/** Publish and verify the replacement before retiring a previous orientation.
 * Never delete a row another app has changed, even when the name still fits. */
internal fun syncRollItem(context:Context,item:Item,turns:Int,allowed:()->Boolean):Uri {
    val uri=expose(context,item,turns,roll=true,allowed=allowed)
    if(withdrawShared(context,item,keep=uri)!=0) throw GalleryException(GalleryIssue.RETIRE)
    return uri
}

internal fun writeOrientation(temp:File,turns:Int) {
    require(turns in 1..3)
    // Gallery renders the encoded pixels plus the requested quarter turns.
    // Set the corresponding absolute EXIF value without recompressing pixels.
    val orientation=when(turns) {
        1 -> ExifInterface.ORIENTATION_ROTATE_90
        2 -> ExifInterface.ORIENTATION_ROTATE_180
        else -> ExifInterface.ORIENTATION_ROTATE_270
    }
    ExifInterface(temp).apply {
        setAttribute(ExifInterface.TAG_ORIENTATION,orientation.toString())
        saveAttributes()
    }
    check(ExifInterface(temp).getAttributeInt(ExifInterface.TAG_ORIENTATION,0)==orientation)
}

internal fun Item.hasSharedReceipt():Boolean {
    val directory=local?.parentFile ?: return false
    return File(directory,"public").isFile || type==MediaType.PHOTO &&
        (1..3).any { File(directory,"public-$it").isFile }
}

internal fun Item.sharedLink():String?=local?.parentFile?.let { dir ->
    galleryReceipts(dir).singleOrNull { it.isFile }?.galleryUri(type==MediaType.VIDEO)?.toString()
}
