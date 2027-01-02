package computer.jakub.hackmera.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import computer.jakub.hackmera.camera.MediaType
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import org.json.JSONObject

/** A public URI in a restored folder is a hint, never permission to erase a
 * private original. Only this installation's verified exports can authorize
 * an external removal. This ledger never travels with the portable library. */
internal class GalleryMirror(private val context:Context) {
    private val ledger=context.getSharedPreferences("gallery-ledger",Context.MODE_PRIVATE)
    private val resolver=context.contentResolver
    private val stores=listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)

    private data class Row(val generation:Long,val trashed:Boolean,val pending:Boolean)
    private data class Link(val uri:Uri,val version:String,val generation:Long)

    enum class State { UNLINKED, PRESENT, TRASHED, REMOVED, UNCERTAIN }

    fun changes()=callbackFlow {
        val observer=object:ContentObserver(null) {
            override fun onChange(selfChange:Boolean) { trySend(Unit) }
        }
        // Some providers notify only Files, others report individual rows.
        for(uri in stores+MediaStore.Files.getContentUri("external"))
            runCatching { resolver.registerContentObserver(uri,true,observer) }
        trySend(Unit) // Recheck after returning from the system gallery.
        awaitClose { runCatching { resolver.unregisterContentObserver(observer) } }
    }.conflate()

    private fun version():String? {
        if(Build.VERSION.SDK_INT<29 || Environment.getExternalStorageState()!=Environment.MEDIA_MOUNTED ||
            MediaStore.VOLUME_EXTERNAL_PRIMARY !in MediaStore.getExternalVolumeNames(context)) return null
        return (if(Build.VERSION.SDK_INT>=30) MediaStore.getVersion(context,MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.getVersion(context))?.takeIf { it.isNotBlank() }
    }

    private fun read(uri:Uri):Map<Long,Row> {
        if(Build.VERSION.SDK_INT<29) throw GalleryException(GalleryIssue.PERMISSION)
        val fields=arrayOf(MediaColumns._ID,MediaColumns.IS_PENDING)
        val columns=if(Build.VERSION.SDK_INT>=30) fields+arrayOf(MediaColumns.GENERATION_ADDED,MediaColumns.IS_TRASHED) else fields
        val args=Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,MediaColumns.OWNER_PACKAGE_NAME+"=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,arrayOf(context.packageName))
            if(Build.VERSION.SDK_INT>=30) {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE)
            }
        }
        return checkNotNull(resolver.query(uri,columns,args,null)).use { rows ->
            buildMap {
                while(rows.moveToNext()) {
                    val generation=if(Build.VERSION.SDK_INT>=30) rows.getLong(2) else 0L
                    val trash=Build.VERSION.SDK_INT>=30 && rows.getInt(3)==1
                    put(rows.getLong(0),Row(generation,trash,rows.getInt(1)!=0))
                }
            }
        }
    }

    fun verified(item:Item,uri:Uri):Boolean {
        val row=read(uri)[ContentUris.parseId(uri)] ?: throw GalleryException(GalleryIssue.LINK)
        if(row.trashed) throw GalleryException(GalleryIssue.TRASH)
        if(row.pending) throw GalleryException(GalleryIssue.LINK)
        val current=version() ?: throw GalleryException(GalleryIssue.PERMISSION)
        val link=JSONObject().put("uri",uri.toString()).put("version",current).put("generation",row.generation).toString()
        if(ledger.getString(item.digest,null)==link && !ledger.contains("trashed:"+item.digest)) return false
        ledger.edit().putString(item.digest,link).remove("trashed:"+item.digest).apply()
        return true
    }

    private fun link(item:Item):Link? {
        val data=ledger.getString(item.digest,null)?.let(::JSONObject) ?: return null
        val receipt=item.galleryReceipts(checkNotNull(item.local?.parentFile)).filter { it.exists() }.singleOrNull() ?: return null
        val uri=receipt.galleryUri(item.type==MediaType.VIDEO)
        if(uri.toString()!=data.getString("uri")) return null
        return Link(uri,data.getString("version"),data.getLong("generation"))
    }

    fun forget(item:Item) {
        ledger.edit().remove(item.digest).remove("trashed:"+item.digest).apply()
    }

    fun rememberTrash(entries:List<DeletedOriginal>) {
        if(entries.isNotEmpty())
            ledger.edit().putStringSet("trashed:"+entries.first().item.digest,entries.mapTo(hashSetOf()) { it.id }).apply()
    }

    fun fromExternalTrash(entry:DeletedOriginal)=
        entry.id in ledger.getStringSet("trashed:"+entry.item.digest,null).orEmpty()

    /** A user choosing Undo in Hackmera is also asking to restore their
     * linked row. Do not touch the system bin for an untrusted receipt. */
    fun undo(item:Item) {
        if(Build.VERSION.SDK_INT<30 || Snapshot(direct=true).state(item)!=State.TRASHED) return
        val proof=link(item) ?: return
        val args=Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_ONLY)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                MediaColumns.OWNER_PACKAGE_NAME+"=? AND "+MediaColumns.GENERATION_ADDED+"=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(context.packageName,proof.generation.toString()))
        }
        val changes=android.content.ContentValues().apply { put(MediaColumns.IS_TRASHED,0) }
        if(resolver.update(proof.uri,changes,args)!=1) throw GalleryException(GalleryIssue.TRASH)
    }

    private fun missing(uri:Uri):Boolean {
        // An edited or reclassified item may disappear from Images or Video
        // while still present in Files. Include pending and trashed rows.
        val files=MediaStore.Files.getContentUri(uri.pathSegments.first(),ContentUris.parseId(uri))
        return listOf(uri,files).all { ref ->
            checkNotNull(galleryQuery(context,ref,arrayOf(MediaColumns._ID))).use { it.count==0 }
        }
    }

    /** Bulk-read only the app's row IDs and generations once per observer
     * batch. Recheck a removal directly just before changing private storage. */
    inner class Snapshot(private val direct:Boolean=false) {
        private val database by lazy { version() }
        private val rows=mutableMapOf<Uri,Map<Long,Row>>()
        fun state(item:Item):State {
            if(!item.rollEligible || item.card!=null || !item.hasSharedReceipt()) return State.UNLINKED
            return try {
                val proof=link(item) ?: return State.UNLINKED
                if(database!=proof.version) return State.UNCERTAIN
                val uri=proof.uri
                val source=if(direct) uri else if(item.type==MediaType.VIDEO) stores[1] else stores[0]
                val row=rows.getOrPut(source) { read(source) }[ContentUris.parseId(uri)]
                when {
                    row==null -> if(missing(uri) && version()==proof.version) State.REMOVED else State.UNCERTAIN
                    row.pending || row.generation!=proof.generation -> State.UNCERTAIN
                    row.trashed -> State.TRASHED
                    else -> State.PRESENT
                }
            } catch(_:Exception) { State.UNCERTAIN }
        }
    }
}
