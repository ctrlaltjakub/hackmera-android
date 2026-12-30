package computer.jakub.hackmera.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import computer.jakub.hackmera.camera.MediaType
import java.io.File
import java.io.InputStream
import java.io.OutputStream

internal val Item.galleryMime:String? get()=when(file.ext) {
    "JPG","JPEG" -> "image/jpeg"
    "DNG" -> "image/x-adobe-dng"
    "AVI" -> "video/avi"
    "MP4" -> "video/mp4"
    "MOV" -> "video/quicktime"
    else -> null
}

internal class GalleryCopy(private val source:File,private val size:Long,private val digest:String,val receipt:File) {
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
 * capture records unchanged. Each orientation can be shared once independently. */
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
internal fun expose(context:Context,item:Item,turns:Int,allowed:()->Boolean):Uri {
    check(Build.VERSION.SDK_INT>=29) { "Use Save gallery copy on Android 8 or 9." }
    val blocked="This photo stays private. Review the NSFW option in Settings."
    check(allowed()) { blocked }
    val video=item.type==MediaType.VIDEO
    val type=checkNotNull(item.galleryMime) { "This RAW format stays private. Use Save original to export it." }
    val store=if(video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val resolver=context.contentResolver
    var published:Uri?=null
    item.withGalleryCopy(context.cacheDir,turns) { copy ->
        if(copy.alreadyShared {
            val uri=Uri.parse(it)
            check(uri.galleryRow(video))
            published=uri
            resolver.openInputStream(uri)
        }) return@withGalleryCopy

        val info=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,item.file.name)
            put(MediaStore.MediaColumns.MIME_TYPE,type)
            put(MediaStore.MediaColumns.RELATIVE_PATH,(if(video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES)+"/Hackmera")
            if(item.file.modified>0) put(MediaStore.MediaColumns.DATE_TAKEN,item.file.modified)
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val dest=checkNotNull(resolver.insert(store,info))
        try {
            copy.save(resolver,dest)
            check(allowed()) { blocked }
            check(resolver.update(dest,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null)==1)
            copy.receipt.writeText(dest.toString())
            published=dest
        } catch (e:Exception) {
            resolver.delete(dest,null,null)
            throw e
        }
    }
    return checkNotNull(published)
}

/** Only after explicit confirmation. A receipt alone cannot establish
 * ownership. Leave moved, edited, missing or unverifiable copies alone. */
internal fun withdrawShared(context:Context,item:Item):Int {
    val local=item.local ?: return 0
    if(Build.VERSION.SDK_INT<29 || item.type==MediaType.VIDEO || item.galleryMime==null) return 0
    val resolver=context.contentResolver
    val version=if(Build.VERSION.SDK_INT>=30) MediaColumns.GENERATION_MODIFIED else MediaColumns.DATE_MODIFIED
    val columns=arrayOf(MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.RELATIVE_PATH,MediaColumns.DISPLAY_NAME,
        MediaColumns.IS_PENDING,MediaColumns.SIZE,version)
    var uncertain=0
    for(turns in 0..(if(item.type==MediaType.PHOTO) 3 else 0)) {
        val receipt=File(local.parentFile,if(turns==0) "public" else "public-$turns")
        if(!receipt.isFile) continue
        try {
            check(receipt.length() in 1..512)
            val uri=Uri.parse(receipt.readText())
            check(uri.galleryRow(false))
            val row=checkNotNull(resolver.query(uri,columns,null,null,null)).use { cursor ->
                if(cursor.count==0) return@use null
                check(cursor.count==1 && cursor.moveToFirst())
                Array(columns.size) { checkNotNull(cursor.getString(it)) }
            } ?: continue
            check(row[0]==context.packageName && row[1]=="Pictures/Hackmera/" &&
                row[2]==item.file.name && row[3]=="0")
            item.withGalleryCopy(context.cacheDir,turns) { copy ->
                check(copy.alreadyShared {
                    if(it==uri.toString()) resolver.openInputStream(uri) else null
                })
                // Require the same owner, location, size and generation at deletion.
                check(resolver.delete(uri,columns.joinToString(" AND ") { "$it=?" },row)==1)
            }
            receipt.delete()
        } catch(_:Exception) { uncertain++ }
    }
    return uncertain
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
