package computer.jakub.hackmera.media

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal val clock=DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss",Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val dateTags=listOf(
    ExifInterface.TAG_DATETIME_ORIGINAL to ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
    ExifInterface.TAG_DATETIME_DIGITIZED to ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
    ExifInterface.TAG_DATETIME to ExifInterface.TAG_OFFSET_TIME
)

private fun ExifInterface.shotDate()=dateTags.firstNotNullOfOrNull { (tag,offset) ->
    val value=getAttribute(tag) ?: return@firstNotNullOfOrNull null
    val date=runCatching { LocalDateTime.parse(value.replaceRange(10,11," "),clock) }
        .getOrNull() ?: return@firstNotNullOfOrNull null
    val zone=getAttribute(offset)?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }
    date to (zone ?: ZoneId.systemDefault())
}

internal fun ExifInterface.captureDate()=shotDate()?.first
internal fun ExifInterface.captureMillis()=shotDate()?.let { (date,zone) ->
    date.atZone(zone).toInstant().toEpochMilli()
}

internal fun Item.takenAt():Long {
    if(galleryMime=="image/jpeg" || file.ext=="DNG") runCatching {
        open().buffered().use { ExifInterface(it).captureMillis() }
    }.getOrNull()?.let { return it }
    return file.modified
}

// DATE_TAKEN is rebuilt from the file during scanning. Android uses the
// actual file's modification time when a camera didn't write a date tag.
private data class IndexedTime(val path:String,val modified:Long,val taken:Long) {
    fun correct(ms:Long)=(if(taken>0) taken/1000 else modified)==ms/1000
}

private fun indexedTime(context:Context,uri:Uri,pending:Boolean=false):IndexedTime? {
    val columns=arrayOf(MediaColumns.DATA,MediaColumns.DATE_MODIFIED,MediaColumns.DATE_TAKEN,
        MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.IS_PENDING,MediaColumns.RELATIVE_PATH)
    return context.contentResolver.query(uri,columns,null,null,null)?.use { c ->
        if(!c.moveToFirst() || c.getString(3)!=context.packageName || (c.getInt(4)==1)!=pending ||
            c.getString(5) !in setOf("Pictures/Hackmera/","Movies/Hackmera/","DCIM/Camera/")) return null
        IndexedTime(c.getString(0) ?: return null,c.getLong(1),c.getLong(2))
    }
}

internal fun galleryDateMatches(context:Context,uri:Uri,time:Long)=
    time<=0 || indexedTime(context,uri)?.correct(time)==true

// Give galleries that read a new file immediately the right fallback time,
// especially for AVI. Recheck after publication even if the provider hides
// pending files or blocks direct access.
internal fun prepareGalleryDate(context:Context,uri:Uri,time:Long) {
    if(time<=0 || Build.VERSION.SDK_INT<29) return
    runCatching {
        val state=indexedTime(context,uri,pending=true) ?: return
        val file=File(state.path)
        if(file.isFile) file.setLastModified(time)
    }
}

/** Only after checking the exact published bytes and owner. Never guess a
 * path from a filename or set an app-private original's timestamp. */
internal fun alignGalleryDate(context:Context,uri:Uri,time:Long) {
    if(time<=0 || Build.VERSION.SDK_INT<29) return
    val state=indexedTime(context,uri) ?: throw GalleryException(GalleryIssue.DATE)
    if(state.modified==time/1000 && state.correct(time)) return
    val file=File(state.path)
    // Android 10 scoped storage may permit only the content URI.
    val applied=try {
        file.isFile && (file.lastModified()/1000==time/1000 || file.setLastModified(time))
    } catch(_:SecurityException) { false }
    if(!applied) {
        if(state.correct(time)) return
        throw GalleryException(GalleryIssue.DATE)
    }
    val scanned=CountDownLatch(1)
    MediaScannerConnection.scanFile(context,arrayOf(state.path),null) { _,_ -> scanned.countDown() }
    scanned.await(3,TimeUnit.SECONDS)
    if(indexedTime(context,uri)?.correct(time)!=true) throw GalleryException(GalleryIssue.DATE)
}
