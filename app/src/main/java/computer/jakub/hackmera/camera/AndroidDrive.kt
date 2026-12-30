package computer.jakub.hackmera.camera

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** The system keeps ownership of the USB filesystem. Never detach its mass-storage driver. */
class AndroidDrive(
    private val resolver: ContentResolver,
    val tree: Uri, override val canWrite: Boolean
) : Drive {
    private val root = DocumentsContract.getTreeDocumentId(tree)
    override val id: String = tree.toString()
    private val parents = ConcurrentHashMap<String,Entry>()
    private val issued = mutableSetOf<String>()
    private val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE)

    // The folder picker can also grant access to phone folders and cloud
    // providers. Camera deletion is restricted to the removable volume root.
    internal fun removableFile(file:Entry)=removableMediaPath(tree.authority,root,file)

    private fun document(node: Entry) = DocumentsContract.buildDocumentUriUsingTree(tree,node.token)

    override fun children(folder: Entry?): List<Entry> {
        require(folder==null || folder.directory)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree,folder?.token ?: root)
        val result = mutableListOf<Entry>()
        val cursor = resolver.query(uri,fields,null,null,null) ?: error("The drive is unavailable. Reconnect USB-C.")
        cursor.use { c ->
            check(!c.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)) { "Android is still reading the drive. Try again shortly." }
            while (c.moveToNext()) {
                val name = c.getString(1) ?: error("The drive returned an empty name.")
                val file = Entry((folder?.let { it.path+"/" } ?: "")+name,c.getString(0),
                    if (c.isNull(2)) -1 else c.getLong(2),c.getLong(3),
                    c.getString(4)==Document.MIME_TYPE_DIR)
                require(file.token!=root && file.name==name && result.size<120_000)
                if (folder!=null) parents[file.token]=folder
                result.add(file)
            }
        }
        return result
    }

    override fun open(file: Entry): InputStream = resolver.openInputStream(document(file))
        ?: error("Couldn't open ${file.name}. Keep the camera connected.")

    override fun available(): Long? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree,root)
        return resolver.openFileDescriptor(uri,"r")?.use {
            val info = Os.fstatvfs(it.fileDescriptor)
            info.f_bavail * info.f_frsize
        }
    }

    override fun create(folder: Entry?, name: String, directory: Boolean): Entry {
        check(canWrite) { "Choose the camera drive and allow changes." }
        check(lookup(folder,name.checkedName())==null) { "$name already exists. The original is unchanged." }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree,folder?.token ?: root)
        val format = when {
            directory -> Document.MIME_TYPE_DIR
            name.endsWith(".jpg",true) || name.endsWith(".jpeg",true) -> "image/jpeg"
            name.endsWith(".avi",true) -> "video/avi"
            name.endsWith(".zip",true) -> "application/zip"
            else -> "application/octet-stream"
        }
        val uri = DocumentsContract.createDocument(resolver,parent,format,name) ?: error("Couldn't create $name.")
        val found = lookup(folder,name)
        check(found?.token==DocumentsContract.getDocumentId(uri) && found.name==name && found.directory==directory) {
            "The phone changed the file name. Stop and inspect the drive before disconnecting."
        }
        val result = checkNotNull(found)
        if (!directory) issued.add(result.token)
        return result
    }

    override fun rename(file: Entry, name: String): Entry {
        val parent = parents[file.token]
        check(canWrite && !file.directory && lookup(parent,name.checkedName())==null)
        val target = DocumentsContract.renameDocument(resolver,document(file),name)
            ?: error("The drive couldn't finish saving $name.")
        val out = lookup(parent,name)
        check(out?.token==DocumentsContract.getDocumentId(target) && out.name==name) { "Unexpected name after saving." }
        return checkNotNull(out)
    }

    override fun delete(file: Entry) {
        check(canWrite && !file.directory && DocumentsContract.deleteDocument(resolver,document(file))) {
            "Couldn't remove ${file.name}."
        }
    }

    override fun writeNew(file: Entry, write: (OutputStream) -> Unit) {
        check(canWrite && file.size==0L && issued.remove(file.token)) { "Only a newly created, empty file can be written." }
        val opened = resolver.openFileDescriptor(document(file),"rw") ?: error("Cannot open the drive for writing.")
        ParcelFileDescriptor.AutoCloseOutputStream(opened).use {
            require(Os.fstat(it.fd).st_size==0L)
            write(it)
            it.flush()
            it.fd.sync()
        }
    }
}

internal fun removableMediaPath(authority:String?,root:String,file:Entry):Boolean =
    authority=="com.android.externalstorage.documents" && root.matches(Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}:")) &&
        !file.directory && file.token==root+file.path
