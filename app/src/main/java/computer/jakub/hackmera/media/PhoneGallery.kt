package computer.jakub.hackmera.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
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
import java.time.ZoneOffset
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private const val ALPHA10_CAMERA="DCIM/Camera/"
private val clock=DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
internal fun ExifInterface.captureDate()=listOf(ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_DATETIME).firstNotNullOfOrNull { tag ->
    val t=getAttribute(tag) ?: return@firstNotNullOfOrNull null
    runCatching { LocalDateTime.parse(t.replaceRange(10,11," "),clock) }.getOrNull()
}

private fun Item.takenAt():Long {
    if(type==MediaType.PHOTO) runCatching {
        open().buffered().use { ExifInterface(it).captureDate() }
    }.getOrNull()?.let { return it.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
    return file.modified
}

internal val Item.rollEligible get()=local!=null && type!=MediaType.RAW && galleryMime!=null
private fun Item.galleryDirectory()=if(type==MediaType.VIDEO) "Movies/Hackmera/" else "Pictures/Hackmera/"

// MediaStore scans the file after it becomes visible and drops DATE_TAKEN
// if there is no embedded date. For a JPEG, add the same fallback time as
// the Hackmera timeline to the public copy only. UTC makes the verified
// export reproducible after changing the phone's time zone.
private fun Item.forRoll(cache:File,copy:GalleryCopy,action:(GalleryCopy)->Unit) {
    if(type!=MediaType.PHOTO || file.modified<=0 ||
        open().buffered().use { ExifInterface(it).captureDate()!=null }) {
        action(copy)
        return
    }
    val temp=File.createTempFile("dated-",".jpg",cache)
    try {
        temp.outputStream().use(copy::write)
        ExifInterface(temp).apply {
            val utc=Instant.ofEpochMilli(file.modified).atOffset(ZoneOffset.UTC)
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,utc.format(clock))
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,"+00:00")
            saveAttributes()
        }
        val size=temp.length()
        val hash=temp.inputStream().use { transfer(it,null,size) }
        action(GalleryCopy(temp,size,hash,copy.receipt))
    } finally { temp.delete() }
}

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
    fun record(cache:File,uri:Uri) {
        val temp=File.createTempFile("roll-",".uri",cache)
        try {
            temp.outputStream().use { out ->
                out.write(uri.toString().toByteArray())
                out.fd.sync()
            }
            Files.move(temp.toPath(),receipt.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    fun write(output:OutputStream) {
        check(source.inputStream().use { transfer(it,output,size) }==digest) { "The phone copy changed." }
    }

    private fun matches(input:InputStream):Boolean = transfer(input,null,size)==digest

    // A provider can reuse a URI, or another app may have edited the file.
    // Only the expected bytes count as already shared. Never replace that URI.
    fun alreadyShared(open:(String)->InputStream?):Boolean = receipt.isFile && runCatching {
        open(receipt.readText())?.use(::matches)
    }.getOrNull()==true

    fun save(resolver:ContentResolver,uri:Uri) {
        checkNotNull(resolver.openOutputStream(uri)).use(::write)
        check(checkNotNull(resolver.openInputStream(uri)).use(::matches)) { "Couldn’t verify the gallery copy." }
    }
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

/** Private storage remains the master. Only explicitly opted-in imports are copied to MediaStore. */
internal fun expose(context:Context,item:Item,turns:Int,roll:Boolean=false,allowed:()->Boolean):Uri {
    require(item.rollEligible) { "RAW files stay in Hackmera. Use Save original to export one." }
    check(Build.VERSION.SDK_INT>=29) { "Use Save gallery copy on Android 8 or 9." }
    val blocked="This photo stays private. Review the NSFW option in Settings."
    check(allowed()) { blocked }
    val video=item.type==MediaType.VIDEO
    val type=checkNotNull(item.galleryMime) { "This RAW format stays private. Use Save original to export it." }
    val store=if(video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val resolver=context.contentResolver
    var published:Uri?=null
    item.withGalleryCopy(context.cacheDir,turns) { copy ->
        val taken=item.takenAt()
        if(copy.receipt.isFile && copy.receipt.length() in 1..512) {
            val uri=Uri.parse(copy.receipt.readText())
            if(uri.galleryRow(video)) {
                val row=ownedRow(context,item,copy,uri)
                if(row!=null) {
                    check(allowed()) { blocked }
                    row.placeInFolder(context,uri,item.galleryDirectory())
                    published=uri
                    return@withGalleryCopy
                }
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
            if(roll) item.forRoll(context.cacheDir,copy) { it.save(resolver,dest) }
            else copy.save(resolver,dest)
            check(allowed()) { blocked }
            copy.record(context.cacheDir,dest)
            check(allowed()) { blocked }
            check(resolver.update(dest,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null)==1)
            published=dest
        } catch (e:Exception) {
            resolver.delete(dest,null,null)
            throw e
        }
    }
    return checkNotNull(published)
}

// A receipt is only a hint. Bind a move or deletion to the very same
// provider generation, owner, path, name, size and verified bytes. Android
// appends " (n)" to avoid overwriting unrelated photos with the same name.
private data class OwnedRow(val where:String,val values:Array<String>) {
    val path get()=values[1]
    val pending get()=values[3]=="1"

    fun placeInFolder(context:Context,uri:Uri,folder:String) {
        if(path==folder && !pending) return
        val change=ContentValues().apply {
            if(path!=folder) put(MediaColumns.RELATIVE_PATH,folder)
            if(pending) put(MediaColumns.IS_PENDING,0)
        }
        check(context.contentResolver.update(uri,change,where,values)==1)
    }
}

private fun ownedRow(context:Context,item:Item,copy:GalleryCopy,uri:Uri):OwnedRow? {
    check(uri.galleryRow(item.type==MediaType.VIDEO))
    val resolver=context.contentResolver
    val version=if(Build.VERSION.SDK_INT>=30) MediaColumns.GENERATION_MODIFIED else MediaColumns.DATE_MODIFIED
    val columns=arrayOf(MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.RELATIVE_PATH,MediaColumns.DISPLAY_NAME,
        MediaColumns.IS_PENDING,MediaColumns.SIZE,version)
    val row=checkNotNull(resolver.query(uri,columns,null,null,null)).use { cursor ->
        if(cursor.count==0) return null
        check(cursor.count==1 && cursor.moveToFirst())
        Array(columns.size) { checkNotNull(cursor.getString(it)) }
    }
    val name=item.file.name
    val numbered=Regex(Regex.escape(name.substringBeforeLast('.'))+" [(][1-9][0-9]*[)]"+
        Regex.escape("."+name.substringAfterLast('.')),RegexOption.IGNORE_CASE)
    check(row[0]==context.packageName && (row[1]==item.galleryDirectory() || row[1]==ALPHA10_CAMERA) &&
        (row[2].equals(name,true) || numbered.matches(row[2])) && row[3] in setOf("0","1"))
    fun matches(expected:GalleryCopy)=expected.alreadyShared { if(it==uri.toString()) resolver.openInputStream(uri) else null }
    if(!matches(copy)) {
        // Both the old and new locations can contain dated sync copies.
        check(item.type==MediaType.PHOTO)
        item.forRoll(context.cacheDir,copy) { dated -> check(dated!==copy && matches(dated)) }
    }
    return OwnedRow(columns.joinToString(" AND ") { "$it=?" },row)
}

/** Move only existing, verified alpha10 copies. A folder change must
 * never recreate files removed by the user or publish unfinished copies. */
internal fun moveGalleryCopy(context:Context,item:Item,allowed:()->Boolean) {
    if(Build.VERSION.SDK_INT<29 || !item.rollEligible) return
    for(turns in 0..(if(item.type==MediaType.PHOTO) 3 else 0)) {
        val receipt=File(item.local!!.parentFile,if(turns==0) "public" else "public-$turns")
        if(!receipt.isFile) continue
        check(receipt.length() in 1..512)
        val uri=Uri.parse(receipt.readText())
        item.withGalleryCopy(context.cacheDir,turns) { copy ->
            val row=ownedRow(context,item,copy,uri) ?: return@withGalleryCopy
            if(row.path==ALPHA10_CAMERA && !row.pending && allowed())
                row.placeInFolder(context,uri,item.galleryDirectory())
        }
    }
}

/** A deleted original's receipts are part of its undo record and must stay
 * byte-for-byte intact until the original is restored. */
internal fun withdrawShared(context:Context,item:Item,keep:Uri?=null,retainReceipts:Boolean=false):Int {
    val local=item.local ?: return 0
    if(Build.VERSION.SDK_INT<29 || item.galleryMime==null) return 0
    var uncertain=0
    for(turns in 0..(if(item.type==MediaType.PHOTO) 3 else 0)) {
        val receipt=File(local.parentFile,if(turns==0) "public" else "public-$turns")
        if(!receipt.isFile) continue
        try {
            check(receipt.length() in 1..512)
            val uri=Uri.parse(receipt.readText())
            if(uri==keep) continue
            item.withGalleryCopy(context.cacheDir,turns) { copy ->
                val row=ownedRow(context,item,copy,uri)
                if(row!=null) check(context.contentResolver.delete(uri,row.where,row.values)==1)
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
    check(withdrawShared(context,item,keep=uri)==0) {
        "An earlier gallery copy changed. Check your phone gallery."
    }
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
