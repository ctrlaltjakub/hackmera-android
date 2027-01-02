package computer.jakub.hackmera

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import computer.jakub.hackmera.media.GalleryException
import computer.jakub.hackmera.media.GalleryIssue
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.OriginalPatch
import computer.jakub.hackmera.media.PhonePayload
import computer.jakub.hackmera.media.galleryDocument
import computer.jakub.hackmera.media.galleryQuery
import computer.jakub.hackmera.media.galleryReceipts
import computer.jakub.hackmera.media.matchesExport
import computer.jakub.hackmera.media.matchesGalleryName
import computer.jakub.hackmera.media.rollEligible
import computer.jakub.hackmera.media.sharedLink
import computer.jakub.hackmera.media.withGalleryCopy
import computer.jakub.hackmera.camera.MediaType
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

// Android can keep the row ID while moving a file into a mirrored trash
// directory. That location is valid for verified undo reads only.
internal fun albumLocation(path:String?,directory:String,trashed:Boolean):Boolean =
    path=="$directory/" || trashed && path==".trash-storage/$directory/"

internal class GalleryPermission(val directory:String):
    IllegalStateException("Reconnect $directory on this phone in Settings to let Hackmera manage earlier copies.")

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

    // On a fresh phone the Hackmera album may not exist yet. Android can
    // grant the immediate parent instead. Never enumerate its other albums
    // for recovery, or accept a storage root, subfolder or removable card.
    private fun trees(directory:String):List<Uri> {
        val child=root(directory)
        return listOf(child,child.substringBefore('/')).map { DocumentsContract.buildTreeDocumentUri(authority,it) }
    }

    fun granted(directory:String):Uri? {
        val allowed=trees(directory)
        val permissions=resolver.persistedUriPermissions
        return allowed.firstOrNull { tree ->
            permissions.any { it.uri==tree && it.isReadPermission && it.isWritePermission }
        }
    }

    fun picker(directory:String)=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        val child=root(directory)
        val parent=directory.substringBefore('/')
        val existing=runCatching {
            File(Environment.getExternalStoragePublicDirectory(parent),"Hackmera").isDirectory
        }.getOrDefault(false)
        putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri(authority,if(existing) child else child.substringBefore('/')))
        addFlags(access or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    fun accept(directory:String,tree:Uri) {
        require(tree in trees(directory)) {
            "Choose $directory or ${directory.substringBefore('/')} on this phone."
        }
        try {
            // Validate using the temporary picker permission before keeping
            // access. Under a parent grant create only the exact child.
            ensureDirectory(tree,directory)
            resolver.takePersistableUriPermission(tree,access)
            if(granted(directory)==null) throw GalleryPermission(directory)
        } catch(_:SecurityException) { throw GalleryPermission(directory) }
    }

    private fun ensureDirectory(tree:Uri,directory:String) {
        val id=root(directory)
        val parent=DocumentsContract.getTreeDocumentId(tree)
        val target=DocumentsContract.buildDocumentUriUsingTree(tree,id)
        val fields=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE)
        val direct=parent==id
        val query=if(direct) target else DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent)
        val exists=resolver.query(query,fields,null,null,null)?.use { rows ->
            check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) &&
                rows.extras.getString(DocumentsContract.EXTRA_ERROR)==null) { "Wait for $directory to load and try again." }
            var found=false
            while(rows.moveToNext()) {
                if(!direct && !rows.getString(1).equals("Hackmera",true)) continue
                check(!found && rows.getString(0)==id && rows.getString(1)=="Hackmera" &&
                    rows.getString(2)==Document.MIME_TYPE_DIR) { "Check the folder named $directory and try again." }
                found=true
            }
            found
        } ?: throw GalleryPermission(directory)
        if(exists) return
        if(direct) throw GalleryPermission(directory)
        val parentUri=DocumentsContract.buildDocumentUriUsingTree(tree,parent)
        check(DocumentsContract.createDocument(resolver,parentUri,Document.MIME_TYPE_DIR,"Hackmera")==target) {
            "Couldn’t create $directory. Choose that folder on this phone."
        }
    }

    data class Candidate(val uri:Uri,val name:String,val size:Long)

    /** A listing grants no authority to adopt or delete a file. The caller
     * must verify the exact exported bytes against the original. */
    fun candidates(directory:String):List<Candidate> {
        val tree=granted(directory) ?: throw GalleryPermission(directory)
        val id=root(directory)
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
        val fields=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE,Document.COLUMN_MIME_TYPE)
        try {
            return resolver.query(children,fields,null,null,null)?.use { rows ->
                check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) &&
                    rows.extras.getString(DocumentsContract.EXTRA_ERROR)==null) { "Wait for $directory to load and try again." }
                buildList {
                    while(rows.moveToNext()) {
                        if(rows.getString(3)==Document.MIME_TYPE_DIR) continue
                        val name=rows.getString(1) ?: throw GalleryPermission(directory)
                        if(name.startsWith('.')) continue
                        check(name.isNotEmpty() && '/' !in name && '\\' !in name && name.none { it.code<32 } &&
                            rows.getString(0)=="$id/$name" && !rows.isNull(2) && rows.getLong(2)>=0) {
                            "Couldn’t check all previous files in $directory."
                        }
                        add(Candidate(DocumentsContract.buildDocumentUriUsingTree(tree,"$id/$name"),name,rows.getLong(2)))
                    }
                }
            } ?: throw GalleryPermission(directory)
        } catch(_:SecurityException) { throw GalleryPermission(directory) }
        catch(_:FileNotFoundException) { throw GalleryPermission(directory) }
    }

    // A previous install’s URI can be invisible in MediaStore even *before*
    // deletion. Only a successful second listing of the actual album proves
    // the file is gone. Check one directory per batch, even for large albums.
    fun unconfirmedRemovals(files:List<PhonePayload.PublicFile>):List<String> =
        files.groupBy { it.directory }.flatMap { (directory,expected) ->
            val remaining=try { candidates(directory).mapTo(hashSetOf()) { it.name.lowercase() } }
                catch(_:Exception) { null }
            expected.map { it.name }.filter { name ->
                remaining==null || name.startsWith('.') || name.lowercase() in remaining
            }
        }

    private enum class Row { OWNED, OTHER, MISSING, OWN_TRASH, TRASH, PENDING, CHANGED }

    // The provider can reuse an ID after a database rebuild. A successful
    // open of that ID alone cannot identify the original gallery file.
    private fun row(file:PhonePayload.PublicFile):Row {
        if(Build.VERSION.SDK_INT<29 || Uri.parse(file.uri).authority!=MediaStore.AUTHORITY) return Row.MISSING
        val columns=arrayOf(MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.VOLUME_NAME,
            MediaColumns.RELATIVE_PATH,MediaColumns.DISPLAY_NAME,MediaColumns.SIZE,MediaColumns.IS_PENDING)
        val fields=if(Build.VERSION.SDK_INT>=30) columns+MediaColumns.IS_TRASHED else columns
        return try {
            val rows=galleryQuery(context,Uri.parse(file.uri),fields) ?: return Row.MISSING
            rows.use {
                if(!it.moveToFirst()) return Row.MISSING
                if(it.count!=1) throw GalleryException(GalleryIssue.LINK)
                val owned=it.getString(0)==context.packageName
                val trashed=Build.VERSION.SDK_INT>=30 && it.getInt(6)!=0
                when {
                    it.getString(1)!=MediaStore.VOLUME_EXTERNAL_PRIMARY ||
                        !albumLocation(it.getString(2),file.directory,trashed) || it.getString(3)!=file.name -> Row.MISSING
                    it.getInt(5)!=0 -> Row.PENDING
                    it.isNull(4) || it.getLong(4)!=file.patch.sharedSize -> Row.CHANGED
                    trashed -> if(owned) Row.OWN_TRASH else Row.TRASH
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
                    // A read permission for photographs (or the system picker)
                    // does not allow this install to delete older exports.
                    // Reconnect once with both grants before adopting them.
                    Row.MISSING,Row.OTHER -> throw GalleryPermission(directory)
                    Row.OWNED -> {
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

    // Check access to *all* selected rows before materialising even the
    // first one. Materialising replaces the public reference with bytes
    // and would otherwise discard the only path back to a previous install.
    fun requireRemoval(files:List<PhonePayload.PublicFile>) {
        for(file in files.distinct()) when(row(file)) {
            Row.OWNED -> Unit
            Row.OTHER,Row.MISSING -> {
                if(granted(file.directory)==null) throw GalleryPermission(file.directory)
                check(inheritedFile(file)!=null) { "Check ${file.name} in your phone gallery. It may have moved or changed." }
            }
            Row.OWN_TRASH,Row.TRASH -> error("Restore ${file.name} from your phone gallery’s Trash and try again.")
            Row.PENDING -> error("Wait for ${file.name} to finish saving and try again.")
            Row.CHANGED -> error("The gallery copy of ${file.name} changed. Check it before trying again.")
        }
    }

    // A previous process may have stopped between copying the original
    // into private storage and removing the public document. Rebuild only
    // the link pinned by this record. Never search for a lookalike or rely
    // on a reused document name to authorise removal.
    fun interruptedLink(item:Item,allowAbsent:Boolean=false):PhonePayload.PublicFile? {
        if(!item.rollEligible) return null
        val saved=item.sharedLink() ?: return null
        val video=item.type==MediaType.VIDEO
        if(!galleryDocument(saved,video)) return null
        val directory=if(video) "Movies/Hackmera" else "Pictures/Hackmera"
        val tree=granted(directory) ?: throw GalleryPermission(directory)
        val name=DocumentsContract.getDocumentId(Uri.parse(saved)).substringAfterLast('/')
        fun changed():Nothing {
            if(allowAbsent) throw GalleryException(GalleryIssue.CHANGED)
            error("Check $name in your phone gallery. Its earlier copy may have moved or changed.")
        }
        if(!item.matchesGalleryName(name)) changed()
        val candidate=document(tree,directory,name)
        if(candidate==null && allowAbsent) {
            // A failed direct lookup can be a revoked permission or a
            // changed file. Only a successful listing proves absence.
            if(candidates(directory).none { it.name.equals(name,true) }) return null
        }
        if(candidate==null) changed()
        val receipts=item.galleryReceipts(checkNotNull(item.local?.parentFile))
        val turns=receipts.indexOfFirst { it.isFile && it.readText()==saved }
        if(turns<0) changed()
        item.withGalleryCopy(context.cacheDir,turns) { copy ->
            if(!copy.matchesExport(context,item,candidate.uri,candidate.size)) changed()
        }
        val patch=OriginalPatch.verified(item::open,item.file.size,item.digest,
            { checkNotNull(resolver.openInputStream(candidate.uri)) },candidate.size)
        return PhonePayload.PublicFile(saved,name,video,patch)
    }

    // Undo restores the original first, with its old URI receipt. If a
    // stopped delete left that document on disk, reconnect it instead of
    // inserting a second row. A replacement keeps its own bytes untouched.
    fun resumeExisting(item:Item) {
        val link=interruptedLink(item,allowAbsent=true) ?: return
        if(inheritedFile(link)==null) throw GalleryException(GalleryIssue.LINK)
        PhonePayload(item.file.size,item.digest,link).replace(checkNotNull(item.local))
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

    private fun document(tree:Uri,file:PhonePayload.PublicFile):Uri? =
        document(tree,file.directory,file.name)?.takeIf { it.size==file.patch.sharedSize }?.uri

    private fun document(tree:Uri,directory:String,name:String):Candidate? {
        val id=root(directory)+"/"+name
        val uri=DocumentsContract.buildDocumentUriUsingTree(tree,id)
        val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE,Document.COLUMN_MIME_TYPE)
        return try {
            resolver.query(uri,columns,null,null,null)?.use {
                if(it.count==1 && it.moveToFirst() && it.getString(0)==id && it.getString(1)==name &&
                    !it.isNull(2) && it.getLong(2)>0 && it.getString(3)!=Document.MIME_TYPE_DIR)
                    Candidate(uri,name,it.getLong(2)) else null
            }
        } catch(_:SecurityException) { null }
        catch(_:IOException) { null }
        catch(_:IllegalArgumentException) { null }
    }
}
