package computer.jakub.hackmera.media

import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import java.io.FileNotFoundException
import java.io.IOException

internal data class GalleryFailure(
    val item:Item,val reason:String,val remedy:String,
    val canSaveSeparate:Boolean=false,val inTrash:Boolean=false
)

/** Persist the kind and original digest only. No paths, provider exceptions or thumbnails. */
internal enum class GalleryIssue(val reason:String,val remedy:String,val separate:Boolean=false) {
    TRASH("The phone gallery copy is in Trash.",
        "Restore it in your gallery and retry. Keep in Trash skips this file while it’s there. The original is still in Hackmera.",true),
    CHANGED("The phone gallery copy has been edited or replaced.",
        "Keep the edited file and save a separate copy, or restore the original gallery copy and retry.",true),
    MOVED("The phone gallery copy has moved or been renamed.",
        "Move it back to the Hackmera folder with its original name and retry, or save a separate copy.",true),
    LINK("Hackmera can’t verify the link to the gallery copy.",
        "After reinstalling, Android can block access to earlier copies. Check the Hackmera album first. Save a separate copy to sync future changes.",true),
    FULL("Your phone is out of space.","Free up phone storage and retry."),
    PERMISSION("Android blocked access to the gallery copy.",
        "Check that phone storage is available and retry. You can also save a separate copy.",true),
    DATE("The file was saved, but Android didn’t keep the photo or video date.",
        "Wait for your gallery to finish indexing and retry. Your original is safe."),
    READ("Hackmera couldn’t read the original.",
        "Try opening it in Hackmera. If the file is damaged, import it again from the camera or a backup."),
    WRITE("Gallery sync didn’t finish.",
        "Check this file in your phone gallery and tap Retry. Hackmera checks for an existing copy first."),
    VERIFY("The saved copy didn’t match the original.",
        "Check free space on your phone and retry. Hackmera kept the original."),
    RETIRE("The new copy is ready, but an older rotation couldn’t be removed.",
        "Check the older copy in your gallery. If you want to keep it, unlink it by saving separately.",true);

    fun describe(item:Item)=GalleryFailure(item,reason,remedy,separate,this==TRASH)
}
internal class GalleryException(val issue:GalleryIssue):IOException(issue.reason)
internal fun Exception.galleryIssue():GalleryIssue {
    val causes=generateSequence<Throwable>(this) { it.cause }.take(8).toList()
    return when {
        causes.any { it is SQLiteFullException || it is ErrnoException && it.errno==OsConstants.ENOSPC ||
            it.message?.contains("ENOSPC")==true || it.message?.contains("no space left",true)==true } -> GalleryIssue.FULL
        this is GalleryException -> issue
        this is SecurityException -> GalleryIssue.PERMISSION
        this is FileNotFoundException -> GalleryIssue.READ
        else -> GalleryIssue.WRITE
    }
}
