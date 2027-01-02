package computer.jakub.hackmera

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import computer.jakub.hackmera.media.GalleryException
import computer.jakub.hackmera.media.GalleryIssue
import computer.jakub.hackmera.media.PhonePayload
import computer.jakub.hackmera.media.galleryQuery
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

internal class GalleryPermission(val directory:String):
    IllegalStateException("Choose $directory on this phone to reconnect your gallery.")

/** Reinstallation can leave photos visible in the system gallery but inaccessible
 * to the new installation. Ask for each affected Hackmera folder separately. */
internal class GalleryGrants(private val context:Context) {
    private val resolver=context.contentResolver
    private val authority="com.android.externalstorage.documents"
    private val access=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun root(directory:String):String {
        require(directory=="Pictures/Hackmera" || directory=="Movies/Hackmera")
        return "primary:$directory"
    }

    private fun granted(directory:String):Uri? {
        val tree=DocumentsContract.buildTreeDocumentUri(authority,root(directory))
        return resolver.persistedUriPermissions.firstOrNull {
            it.uri==tree && it.isReadPermission && it.isWritePermission
        }?.uri
    }

    fun picker(directory:String)=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUri(authority,root(directory)))
        addFlags(access or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    fun accept(directory:String,tree:Uri) {
        require(tree==DocumentsContract.buildTreeDocumentUri(authority,root(directory))) {
            "Choose $directory on this phone."
        }
        try {
            resolver.takePersistableUriPermission(tree,access)
            if(granted(directory)==null) throw GalleryPermission(directory)
        } catch(_:SecurityException) { throw GalleryPermission(directory) }
    }

    private enum class Row { OWNED, OTHER, MISSING, OWN_TRASH, TRASH, PENDING, CHANGED }

    // The provider can reuse an ID after a database rebuild. A successful
    // open of that ID alone cannot identify the original gallery file.
    private fun row(file:PhonePayload.PublicFile):Row {
        if(Build.VERSION.SDK_INT<29) return Row.MISSING
        val columns=arrayOf(MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.VOLUME_NAME,
            MediaColumns.RELATIVE_PATH,MediaColumns.DISPLAY_NAME,MediaColumns.SIZE,MediaColumns.IS_PENDING)
        val fields=if(Build.VERSION.SDK_INT>=30) columns+MediaColumns.IS_TRASHED else columns
        return try {
            val rows=galleryQuery(context,Uri.parse(file.uri),fields) ?: return Row.MISSING
            rows.use {
                if(!it.moveToFirst()) return Row.MISSING
                if(it.count!=1) throw GalleryException(GalleryIssue.LINK)
                val owned=it.getString(0)==context.packageName
                when {
                    it.getString(1)!=MediaStore.VOLUME_EXTERNAL_PRIMARY ||
                        it.getString(2)!=file.directory+"/" || it.getString(3)!=file.name -> Row.MISSING
                    it.getInt(5)!=0 -> Row.PENDING
                    it.isNull(4) || it.getLong(4)!=file.patch.sharedSize -> Row.CHANGED
                    Build.VERSION.SDK_INT>=30 && it.getInt(6)!=0 -> if(owned) Row.OWN_TRASH else Row.TRASH
                    owned -> Row.OWNED
                    else -> Row.OTHER
                }
            }
        } catch(_:SecurityException) { Row.MISSING }
        catch(_:IllegalArgumentException) { Row.MISSING }
    }

    private fun readable(file:PhonePayload.PublicFile):InputStream?=try {
        resolver.openInputStream(Uri.parse(file.uri))
    } catch(_:SecurityException) { null }
    catch(_:IOException) { null }
    catch(_:IllegalArgumentException) { null }

    fun reconnect(files:List<PhonePayload.PublicFile>) {
        for((directory,entries) in files.groupBy { it.directory }) {
            // Once the folder is granted, a missing individual file must not
            // send the user back to the same picker indefinitely.
            if(granted(directory)!=null) continue
            for(file in entries.distinctBy { it.uri to it.name }) {
                when(row(file)) {
                    Row.MISSING -> throw GalleryPermission(directory)
                    Row.OWNED,Row.OTHER -> {
                        val accessible=try { readable(file)?.use { it.read()>=0 }==true }
                            catch(_:IOException) { false }
                            catch(_:SecurityException) { false }
                        if(!accessible) throw GalleryPermission(directory)
                    }
                    // A grant cannot repair an edit or restore Trash.
                    else -> Unit
                }
            }
        }
    }

    // The normal case needs one row query and one stream. Only consult folder
    // grants for an inaccessible or recycled ID. OriginalPatch checks the
    // complete shared bytes, including any EXIF header it replaces.
    fun isLive(file:PhonePayload.PublicFile):Boolean=when(row(file)) {
        Row.OWNED,Row.OTHER -> true
        Row.MISSING -> inheritedFile(file)!=null
        else -> false
    }

    fun openShared(file:PhonePayload.PublicFile):InputStream {
        when(row(file)) {
            Row.OWNED,Row.OTHER -> readable(file)?.let { return it }
            Row.MISSING -> Unit
            // Undo needs the exact trashed row. A new file can already have
            // taken the same name in the folder, so never fall back by name.
            Row.OWN_TRASH -> return readable(file) ?: throw GalleryException(GalleryIssue.TRASH)
            Row.TRASH -> throw GalleryException(GalleryIssue.TRASH)
            Row.PENDING -> throw GalleryException(GalleryIssue.LINK)
            Row.CHANGED -> throw GalleryException(GalleryIssue.CHANGED)
        }
        val tree=granted(file.directory) ?: throw GalleryPermission(file.directory)
        val uri=document(tree,file) ?: throw FileNotFoundException(file.name)
        return resolver.openInputStream(uri) ?: throw FileNotFoundException(file.name)
    }

    /** A document is a candidate only. The caller must still check its bytes
     * before acting. MediaStore remains authoritative for app-owned rows. */
    fun inheritedFile(file:PhonePayload.PublicFile):Uri? {
        val tree=granted(file.directory) ?: return null
        return when(row(file)) {
            Row.OTHER -> document(tree,file)
            Row.MISSING -> document(tree,file)?.takeIf { unownedPath(file) }
            else -> null
        }
    }

    // A recycled ID tells us nothing about the document's current owner.
    // Before allowing a folder-based mutation, exclude a newer app-owned
    // row for this path. Ordinary reads never need this additional query.
    private fun unownedPath(file:PhonePayload.PublicFile):Boolean {
        if(Build.VERSION.SDK_INT<29) return false
        val volume=MediaStore.VOLUME_EXTERNAL_PRIMARY
        val store=if(file.video) MediaStore.Video.Media.getContentUri(volume)
            else MediaStore.Images.Media.getContentUri(volume)
        val where=MediaColumns.OWNER_PACKAGE_NAME+"=? AND "+MediaColumns.RELATIVE_PATH+"=? AND "+
            MediaColumns.DISPLAY_NAME+"=?"
        val args=arrayOf(context.packageName,file.directory+"/",file.name)
        return try {
            resolver.query(store,arrayOf(MediaColumns._ID),where,args,null)?.use { it.count==0 }==true
        } catch(_:SecurityException) { false }
    }

    private fun document(tree:Uri,file:PhonePayload.PublicFile):Uri? {
        val id=root(file.directory)+"/"+file.name
        val uri=DocumentsContract.buildDocumentUriUsingTree(tree,id)
        val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE,Document.COLUMN_MIME_TYPE)
        return try {
            resolver.query(uri,columns,null,null,null)?.use {
                if(it.count==1 && it.moveToFirst() && it.getString(0)==id && it.getString(1)==file.name &&
                    !it.isNull(2) && it.getLong(2)==file.patch.sharedSize && it.getString(3)!=Document.MIME_TYPE_DIR)
                    uri else null
            }
        } catch(_:SecurityException) { null }
        catch(_:IOException) { null }
        catch(_:IllegalArgumentException) { null }
    }
}
