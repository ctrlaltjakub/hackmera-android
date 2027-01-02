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

internal data class LibraryResult(val restored:Boolean,val originals:Int,val backups:Int,val films:Int)

/** Access to the phone library is independent of every camera grant. No data
 * under this tree can grant permission to communicate with a USB device. */
internal class LibraryStore(private val context:Context) {
    companion object {
        private val serial=Mutex()
        private const val authority="com.android.externalstorage.documents"
        private const val documents="primary:Documents"
        private const val library="$documents/Hackmera"
        private const val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        internal fun accepts(tree:Uri):Boolean=runCatching {
            tree.scheme=="content" && tree.authority==authority && DocumentsContract.isTreeUri(tree) &&
                DocumentsContract.getTreeDocumentId(tree) in setOf(documents,library)
        }.getOrDefault(false)
    }

    private val saved=context.getSharedPreferences("library-store",Context.MODE_PRIVATE)
    private val settings=LibraryPreferences(context)
    private val resolver=context.contentResolver
    val folder:Uri? get()=saved.getString("tree",null)?.let(Uri::parse)?.takeIf(::accepts)
    fun watch(onChange:()->Unit):()->Unit=settings.watch(onChange)

    fun picker()=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        // DocumentsUI falls back to the last location for nonexistent paths.
        // Only suggest the child when it is visible to us.
        val existing=runCatching {
            java.io.File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOCUMENTS),"Hackmera").isDirectory
        }.getOrDefault(false)
        putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri(authority,if(existing) library else documents))
        addFlags(flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    suspend fun connect(tree:Uri,progress:(String)->Unit={}):LibraryResult=withContext(Dispatchers.IO) {
        serial.withLock {
            require(accepts(tree)) { "Choose Documents or Documents/Hackmera on this phone." }
            val old=folder
            resolver.takePersistableUriPermission(tree,flags)
            try {
                mirror(tree,true,progress).also {
                    if(old!=null && old!=tree) release(old)
                }
            } finally {
                if(tree!=folder) release(tree)
            }
        }
    }

    suspend fun sync(progress:(String)->Unit={}):LibraryResult=withContext(Dispatchers.IO) {
        serial.withLock {
            mirror(checkNotNull(folder) { "Choose Documents to reconnect your library." },false,progress)
        }
    }

    private suspend fun mirror(tree:Uri,connect:Boolean,progress:(String)->Unit):LibraryResult {
        val scope=currentCoroutineContext()
        val files=PhoneFolder(resolver,tree,connect)
        val transfer=LibraryMirror(context.noBackupFilesDir,files,progress) { scope.ensureActive() }
        return transfer.run(saved.getString("revision",null),connect,settings::snapshot,settings::merge) { revision ->
            check(saved.edit().putString("tree",tree.toString()).putString("revision",revision).commit()) {
                "Couldn’t remember this phone folder. Reconnect it to try again."
            }
        }
    }

    private fun release(tree:Uri) {
        runCatching { resolver.releasePersistableUriPermission(tree,flags) }
    }
    fun disconnect() {
        check(serial.tryLock()) { "Wait for the phone library to finish saving." }
        try {
            val old=folder
            // Remember which copy this installation last wrote. Resuming the
            // same folder must not bring back files deleted while disconnected.
            saved.edit().remove("tree").apply()
            old?.let(::release)
        } finally { serial.unlock() }
    }

    /** Access only direct children of the exact primary Documents/Hackmera
     * folder. URI ids, like display names, must match at creation and rename. */
    private class PhoneFolder(val resolver:ContentResolver,val tree:Uri,create:Boolean):LibraryVolume {
        private fun uri(id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
        private val root=uri(library)
        private fun file(name:String)=uri("$library/$name")
        override val files=mutableMapOf<String,Long>()
        init {
            val directory=DocumentsContract.getTreeDocumentId(tree)
            if(directory==documents && !exists()) {
                check(create) { "Your Hackmera folder is missing. Reconnect it in Settings." }
                val result=DocumentsContract.createDocument(resolver,uri(documents),Document.MIME_TYPE_DIR,"Hackmera")
                check(result==root) { "Couldn’t create Documents/Hackmera. Choose that folder on this phone." }
            }
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,library)
            val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_MIME_TYPE)
            checkNotNull(resolver.query(children,columns,null,null,null)).use { rows ->
                check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false))
                while(rows.moveToNext()) {
                    if(rows.getString(3)==Document.MIME_TYPE_DIR) continue
                    val name=rows.getString(1)
                    if(!name.startsWith("HM-")) continue
                    check(rows.getString(0)=="$library/$name" && !rows.isNull(2) &&
                        files.put(name,rows.getLong(2))==null)
                }
            }
        }
        private fun exists():Boolean {
            // ExternalStorageProvider rejects even a metadata query on a missing
            // descendant. Enumerate the approved parent before creating it.
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,documents)
            val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE)
            checkNotNull(resolver.query(children,columns,null,null,null)).use { rows ->
                check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false))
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
            val uri=checkNotNull(DocumentsContract.createDocument(resolver,root,"application/octet-stream",temp))
            check(uri==file(temp))
            try {
                val handle=checkNotNull(resolver.openFileDescriptor(uri,"wt"))
                ParcelFileDescriptor.AutoCloseOutputStream(handle).use { stream ->
                    write(stream)
                    stream.fd.sync()
                }
                read(uri).use(verify)
                check(DocumentsContract.renameDocument(resolver,uri,name)==file(name)) {
                    "Android couldn’t finish the phone library copy. Check your storage."
                }
                files[name]=size
            } catch(e:Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver,uri) }
                throw e
            }
        }
        override fun remove(name:String) {
            if(name in files && DocumentsContract.deleteDocument(resolver,file(name))) files.remove(name)
        }
    }
}
