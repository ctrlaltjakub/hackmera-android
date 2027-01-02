package computer.jakub.hackmera.media

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore.MediaColumns
import computer.jakub.hackmera.LibraryStore
import computer.jakub.hackmera.camera.prefix
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import org.json.JSONObject

/**
 * A local entry is either the original file (including in-flight imports), or
 * a small receipt. Only swap the two after independently reading the result.
 * Receipts are kept directly beside the capture record, so a directory move
 * is still enough to put a photo in Recently deleted.
 */
internal data class PhonePayload(val size:Long,val digest:String,val public:PublicFile?=null,
                                 val area:String="") {
    init {
        require(size>0 && hash.matches(digest))
        require(area in listOf("","RAW","Private","Backups"))
        require(public==null || area.isEmpty())
        require(public==null || public.patch.sharedSize-public.patch.skip+public.patch.prefix.size==size)
    }

    data class PublicFile(val uri:String,val name:String,val video:Boolean,val patch:OriginalPatch) {
        init {
            require(!video || patch.skip==0 && patch.prefix.isEmpty())
            require(name.isNotEmpty() && name.length<=255 && !name.contains('/') && !name.contains('\\') &&
                name!="." && name!=".." && name.none { it.code<32 })
            require(Regex("content://media/(external|external_primary)/"+
                (if(video) "video" else "images")+"/media/[1-9][0-9]{0,18}").matches(uri) ||
                galleryDocument(uri,video,name))
        }
        val directory get()=if(video) "Movies/Hackmera" else "Pictures/Hackmera"
        fun json()=JSONObject().put("uri",uri).put("name",name).put("video",video).put("patch",patch.json())
        companion object {
            fun read(obj:JSONObject)=PublicFile(obj.getString("uri"),obj.getString("name"),
                obj.getBoolean("video"),OriginalPatch.fromJson(obj.getJSONObject("patch")))
        }
    }

    fun open():InputStream {
        val app=checkNotNull(application)
        val resolver=app.contentResolver
        if(public!=null) {
            val stream=computer.jakub.hackmera.GalleryGrants(app).openShared(public)
            return public.patch.open(stream)
        }
        val tree=checkNotNull(LibraryStore.tree(app)) { "Reconnect Documents/Hackmera to access the library." }
        val subdir=if(area.isBlank()) "" else "$area/"
        val id="primary:Documents/Hackmera/"+subdir+"HM-file-$digest.bin"
        val stream=checkNotNull(resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree,id)))
        try {
            check(stream.prefix(header.size).contentEquals(header))
            return stream
        } catch(e:Exception) { stream.close();throw e }
    }

    fun verify() {
        check(open().use { transfer(it,null,size) }==digest) { "Couldn’t verify the stored original. The previous file was kept." }
    }

    private fun bytes():ByteArray {
        val data=JSONObject().put("size",size).put("digest",digest).put("area",area)
        public?.let { data.put("public",it.json()) }
        val encoded=magic+data.toString().toByteArray()
        check(encoded.size<=MAX-1)
        return if(encoded.size.toLong()==size) encoded+32.toByte() else encoded
    }

    fun write(file:File,time:Long) {
        val bytes=bytes()
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
        check(file.setLastModified(time))
        check(file.readBytes().contentEquals(bytes))
    }

    // The writer must hold the gallery lock. A lost permission, edited
    // gallery row or full disk leaves the source untouched.
    fun replace(file:File,time:Long=file.lastModified()) {
        val before=read(file)
        if(before!=null && before.bytes().contentEquals(bytes())) return
        check(file.isFile && file.lastModified()==time)
        val length=file.length()
        check(file.openPayload(size).use { transfer(it,null,size) }==digest)
        val temp=scratch(".link-")
        try {
            write(temp,time)
            verify()
            check(file.length()==length && file.lastModified()==time)
            Files.move(temp.toPath(),file.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    fun materialize(file:File) {
        val previous=file.lastModified()
        val temp=scratch(".local-")
        try {
            copy(temp)
            check(temp.setLastModified(previous))
            check(read(file)?.bytes()?.contentEquals(bytes())==true)
            Files.move(temp.toPath(),file.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    private fun copy(dest:File) {
        check(dest.usableSpace>size+4L*1024*1024) { "Free some space on this phone to move the original safely." }
        open().use { src ->
            FileOutputStream(dest).use {
                check(transfer(src,it,size)==digest)
                it.fd.sync()
            }
        }
        check(dest.inputStream().use { transfer(it,null,size) }==digest)
    }

    companion object {
        private const val MAX=108*1024
        private val hash=Regex("[0-9a-f]{64}")
        private val magic="Hackmera storage 2\n".toByteArray()
        private val header="Hackmera library 1\n".toByteArray()
        @Volatile private var application:Context?=null
        @Synchronized fun enable(app:Context) {
            if(application!=null) return
            val context=app.applicationContext
            // Both directories are internal app storage. Never leave a
            // partial materialisation beside the permanent gallery record.
            File(context.cacheDir,"library-scratch").listFiles()?.forEach { if(it.isFile) it.delete() }
            application=context
        }
        private fun scratch(prefix:String):File {
            val folder=File(checkNotNull(application).cacheDir,"library-scratch")
            check(folder.isDirectory || folder.mkdirs() || folder.isDirectory)
            return File.createTempFile(prefix,null,folder)
        }
        fun read(file:File,expected:Long?=null):PhonePayload? {
            val length=file.length()
            if(length==expected || length !in (magic.size+1L)..MAX.toLong()) return null
            return file.inputStream().use { input ->
                if(!input.prefix(magic.size).contentEquals(magic)) return null
                val obj=JSONObject(input.prefix(MAX).decodeToString())
                PhonePayload(obj.getLong("size"),obj.getString("digest"),
                    obj.optJSONObject("public")?.let(PublicFile::read),obj.optString("area",""))
                    .also { require(expected==null || it.size==expected) }
            }
        }

        fun publicCopy(context:Context,item:Item,uri:Uri):PhonePayload {
            val resolver=context.contentResolver
            val columns=arrayOf(MediaColumns.DISPLAY_NAME,MediaColumns.SIZE,MediaColumns.OWNER_PACKAGE_NAME,
                MediaColumns.RELATIVE_PATH,MediaColumns.IS_PENDING)
            val (name,length)=checkNotNull(galleryQuery(context,uri,columns)).use {
                check(it.moveToFirst() && it.getString(2)==context.packageName &&
                    it.getString(3)==item.galleryDirectory() && it.getInt(4)==0)
                it.getString(0) to it.getLong(1)
            }
            val patch=OriginalPatch.verified(item::open,item.file.size,item.digest,
                { checkNotNull(resolver.openInputStream(uri)) },length)
            return PhonePayload(item.file.size,item.digest,PublicFile(uri.toString(),name,
                item.type==computer.jakub.hackmera.camera.MediaType.VIDEO,patch))
        }

        fun <T> zip(file:File,block:(File)->T):T {
            val receipt=read(file) ?: return block(file)
            val temp=scratch("archive-")
            try { receipt.copy(temp);return block(temp) } finally { temp.delete() }
        }
    }
}

internal fun File.openPayload(size:Long):InputStream {
    val input=inputStream()
    return try {
        if(input.channel.size()==size) input
        else {
            input.close()
            val receipt=PhonePayload.read(this,size) ?: return inputStream()
            receipt.open()
        }
    } catch(e:Exception) { input.close();throw e }
}
internal fun Item.payload():PhonePayload?=local?.let { PhonePayload.read(it,file.size) }
internal fun Item.materialize() { payload()?.materialize(checkNotNull(local)) }
