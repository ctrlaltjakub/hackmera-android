package computer.jakub.hackmera

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LibraryResult(val restored:Boolean,val originals:Int,val backups:Int,val films:Int,val unavailable:Int=0)

/** Access to the phone library is independent of every camera grant. No data
 * under this tree can grant permission to communicate with a USB device. */
internal class LibraryStore(private val context:Context) {
    companion object {
        private val serial=Mutex()
        private const val authority="com.android.externalstorage.documents"
        private const val documents="primary:Documents"
        private const val library="$documents/Hackmera"
        private const val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        fun tree(context:Context):Uri?=context.getSharedPreferences("library-store",Context.MODE_PRIVATE)
            .getString("tree",null)?.let(Uri::parse)?.takeIf(::accepts)
        internal fun accepts(tree:Uri):Boolean=runCatching {
            tree==DocumentsContract.buildTreeDocumentUri(authority,documents) ||
                tree==DocumentsContract.buildTreeDocumentUri(authority,library)
        }.getOrDefault(false)
    }

    private val saved=context.getSharedPreferences("library-store",Context.MODE_PRIVATE)
    private val settings=LibraryPreferences(context)
    private val resolver=context.contentResolver
    private val folder get()=tree(context)
    fun watch(onChange:()->Unit):()->Unit=settings.watch(onChange)

    // Keep an incomplete choice separate from the committed tree. In
    // particular, a cancelled Pictures or Movies picker must not enable
    // autosaving over a library we haven't read yet.
    private fun granted(tree:Uri)=resolver.persistedUriPermissions.any {
        it.uri==tree && it.isReadPermission && it.isWritePermission
    }

    fun authorized():Uri? {
        val opening=saved.getString("opening",null)?.let(Uri::parse)?.takeIf(::accepts)
        return (opening ?: folder)?.takeIf(::granted)
    }

    fun accept(tree:Uri) {
        require(accepts(tree)) { "Choose Documents or Documents/Hackmera on this phone." }
        resolver.takePersistableUriPermission(tree,flags)
        check(granted(tree)) { "Allow access to Documents/Hackmera to continue." }
        check(saved.edit().putString("opening",tree.toString()).remove("setup-complete").commit())
    }

    // Older versions saved 'tree' and 'revision' without checking the
    // gallery folders. Finish that migration once, even on an in-place update.
    val completed get()=saved.getBoolean("setup-complete",false) &&
        !saved.contains("opening") && saved.contains("revision") && folder!=null

    fun complete() {
        check(folder!=null && authorized()==folder && saved.contains("revision"))
        check(saved.edit().remove("opening").putBoolean("setup-complete",true).commit())
    }

    fun invalidate() { saved.edit().remove("setup-complete").apply() }

    fun picker()=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        // DocumentsUI falls back to the last location for nonexistent paths.
        // Only suggest the child when it is visible to us.
        val existing=runCatching {
            java.io.File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOCUMENTS),"Hackmera").isDirectory
        }.getOrDefault(false)
        putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri(authority,if(existing) library else documents))
        addFlags(Companion.flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    suspend fun connect(progress:(String)->Unit={}):LibraryResult=withContext(Dispatchers.IO) {
        serial.withLock {
            val tree=checkNotNull(authorized()) { "Choose Documents to reconnect your library." }
            val old=folder
            mirror(tree,true,progress).also { if(old!=null && old!=tree) release(old) }
        }
    }

    suspend fun sync(progress:(String)->Unit={}):LibraryResult=withContext(Dispatchers.IO) {
        serial.withLock {
            val tree=checkNotNull(folder?.takeIf(::granted)) { "Choose Documents to reconnect your library." }
            mirror(tree,false,progress)
        }
    }

    private suspend fun mirror(tree:Uri,connect:Boolean,progress:(String)->Unit):LibraryResult {
        val scope=currentCoroutineContext()
        val files=PhoneFolder(resolver,tree,connect,GalleryGrants(context),saved)
        val transfer=LibraryMirror(context.noBackupFilesDir,files,progress) { scope.ensureActive() }
        return synchronized(rollLock) {
            // Android can stop the process between the final rename and
            // the preference commit. Resume only our exact pending index.
            val pending=saved.getString("publishing",null)?.takeIf { it in files.files }
            val expected=if(connect) saved.getString("revision",null) else pending ?: saved.getString("revision",null)
            transfer.run(expected,connect,settings::snapshot,settings::merge) { revision ->
                check(saved.edit().remove("publishing").putString("tree",tree.toString()).putString("revision",revision).commit()) {
                    "Couldn’t remember this phone folder. Reconnect it to try again."
                }
            }
        }
    }

    private fun release(tree:Uri) {
        runCatching { resolver.releasePersistableUriPermission(tree,flags) }
    }
    /** Access only direct children of the exact primary Documents/Hackmera
     * folder. URI ids, like display names, must match at creation and rename. */
    private class PhoneFolder(val resolver:ContentResolver,val tree:Uri,create:Boolean,private val grants:GalleryGrants,
                              private val saved:android.content.SharedPreferences):LibraryVolume {
        override val primary=true
        override fun reconnect(files:List<computer.jakub.hackmera.media.PhonePayload.PublicFile>)=grants.reconnect(files)
        private val sections=setOf("RAW","Private","Backups")
        private val folders=mutableSetOf<String>()
        private val locations=mutableMapOf<String,String>()
        override fun area(name:String)=locations[name].orEmpty()
        private fun id(area:String)=if(area.isEmpty()) library else "$library/$area"
        private fun uri(id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
        private val root=uri(library)
        private fun file(name:String)=uri(id(area(name))+"/$name")
        override val files=mutableMapOf<String,Long>()
        init {
            val directory=DocumentsContract.getTreeDocumentId(tree)
            if(directory==documents && !exists()) {
                check(create) { "Your Hackmera folder is missing. Reconnect it in Settings." }
                val result=DocumentsContract.createDocument(resolver,uri(documents),Document.MIME_TYPE_DIR,"Hackmera")
                check(result==root) { "Couldn’t create Documents/Hackmera. Choose that folder on this phone." }
            }
            scan("")
            for(section in folders) scan(section)
            // Clean up just the temporary name recorded by this installation.
            // Never use a filename prefix alone to claim someone else's file.
            saved.getString("writing",null)?.let { pending ->
                if(Regex("HM-writing-[0-9a-f-]{36}[.]bin").matches(pending)) remove(pending)
                check(saved.edit().remove("writing").commit())
            }
        }
        private fun scan(area:String) {
            val parent=id(area)
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent)
            val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_MIME_TYPE)
            checkNotNull(resolver.query(children,columns,null,null,null)).use { rows ->
                check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) &&
                    rows.extras.getString(DocumentsContract.EXTRA_ERROR)==null) {
                    "Wait for Documents/Hackmera to finish loading, then try again."
                }
                while(rows.moveToNext()) {
                    val name=rows.getString(1)
                    if(rows.getString(3)==Document.MIME_TYPE_DIR) {
                        if(area.isEmpty() && name in sections && rows.getString(0)=="$parent/$name") folders+=name
                        continue
                    }
                    if(!name.startsWith("HM-") || area.isNotEmpty() && !name.startsWith("HM-file-")) continue
                    check(rows.getString(0)=="$parent/$name" && !rows.isNull(2) &&
                        files.put(name,rows.getLong(2))==null)
                    locations[name]=area
                }
            }
        }
        override fun organize(name:String,area:String) {
            require(area in sections && name in files && area(name).isEmpty())
            val directory=uri(id(area))
            if(area !in folders) {
                check(DocumentsContract.createDocument(resolver,root,Document.MIME_TYPE_DIR,area)==directory)
                folders+=area
            }
            val moved=try { DocumentsContract.moveDocument(resolver,file(name),root,directory) }
                catch(_:UnsupportedOperationException) { return }
            if(moved==null) return
            check(moved==uri(id(area)+"/$name"))
            locations[name]=area
        }
        private fun exists():Boolean {
            // ExternalStorageProvider rejects even a metadata query on a missing
            // descendant. Enumerate the approved parent before creating it.
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,documents)
            val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE)
            checkNotNull(resolver.query(children,columns,null,null,null)).use { rows ->
                check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) &&
                    rows.extras.getString(DocumentsContract.EXTRA_ERROR)==null) {
                    "Wait for Documents to finish loading, then try again."
                }
                while(rows.moveToNext()) {
                    if(rows.getString(0)!=library) continue
                    check(rows.getString(1)==Document.MIME_TYPE_DIR) {
                        "A file named Hackmera is already in Documents. Rename that file and try again."
                    }
                    return true
                }
                return false
            }
        }

        private fun read(uri:Uri)=checkNotNull(resolver.openInputStream(uri))
        override fun read(name:String)=read(file(name))
        override fun publish(name:String,size:Long,write:(OutputStream)->Unit,verify:(InputStream)->Unit) {
            check(name !in files)
            val temp="HM-writing-${UUID.randomUUID()}.bin"
            check(saved.edit().putString("writing",temp).commit())
            val uri=checkNotNull(DocumentsContract.createDocument(resolver,root,"application/octet-stream",temp))
            check(uri==file(temp))
            try {
                val handle=checkNotNull(resolver.openFileDescriptor(uri,"wt"))
                ParcelFileDescriptor.AutoCloseOutputStream(handle).use { stream ->
                    write(stream)
                    stream.fd.sync()
                }
                read(uri).use(verify)
                if(name.startsWith("HM-index-")) check(saved.edit().putString("publishing",name).commit())
                check(DocumentsContract.renameDocument(resolver,uri,name)==file(name)) {
                    "Android couldn’t finish the phone library copy. Check your storage."
                }
                files[name]=size
                saved.edit().remove("writing").apply()
            } catch(e:Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver,uri) }
                throw e
            }
        }
        override fun remove(name:String) {
            if(name in files) {
                check(DocumentsContract.deleteDocument(resolver,file(name))) {
                    "Couldn’t remove the old library file. Reconnect Documents/Hackmera to retry."
                }
                files.remove(name)
            }
        }
    }
}
