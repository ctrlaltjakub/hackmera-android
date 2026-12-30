package computer.jakub.hackmera.media

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import computer.jakub.hackmera.camera.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID

/** An explicit grant per file. Never grant another app access to an original,
 * the whole photo library, or the user's camera drive. */
internal class Sharing(private val context:Context) {
    private val root=File(context.cacheDir,"outgoing")
    fun expire(now:Long=System.currentTimeMillis()) {
        root.listFiles()?.filter { it.lastModified()<now-24*60*60*1000L }?.forEach { it.deleteRecursively() }
    }

    suspend fun prepare(items:List<Item>,privacy:PhotoPrivacy,turns:(String)->Int,
                        active:(Item)->Unit,progress:(Float)->Unit):Intent {
        require(items.isNotEmpty() && items.size<=100) { "Share up to 100 files at a time." }
        expire()
        val out=File(root,UUID.randomUUID().toString())
        check(out.mkdirs())
        val job=currentCoroutineContext()
        val uris=ArrayList<Uri>()
        val mimes=mutableSetOf<String>()
        try {
            for((i,item) in items.withIndex()) {
                fun guard() { job.ensureActive();active(item) }
                guard()
                val name=item.file.name.checkedName()
                val dir=File(out,i.toString())
                check(dir.mkdir())
                val target=File(dir,name)
                require(item.file.size>0 && item.file.size<dir.usableSpace-4*1024*1024) {
                    "Not enough phone space for a temporary copy, or the original is empty."
                }
                val digest=item.open().use { input ->
                    target.outputStream().use { transfer(input,it,item.file.size) { guard() } }
                }
                check((item.digest.isEmpty() || item.digest==digest) &&
                    target.inputStream().use { transfer(it,null,item.file.size) { guard() } }==digest) {
                    "A file changed before sharing. Check your selection."
                }
                item.card?.let { privacy.imported(it,digest) }
                val key="original:$digest"
                check(privacy.markedFrame(key)==false && privacy.marked(item,key)==false) {
                    "Remove private photos from your selection before sharing."
                }
                val angle=turns(key)
                if(angle!=0 && item.type==MediaType.PHOTO) writeOrientation(target,angle)
                uris.add(FileProvider.getUriForFile(context,context.packageName+".share",target))
                mimes.add(item.galleryMime ?: "application/octet-stream")
                progress((i+1f)/items.size)
                guard()
            }
            val single=uris.size==1
            return Intent(if(single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type=mimes.singleOrNull() ?: if(mimes.all { it.startsWith("image/") }) "image/*" else "*/*"
                if(single) putExtra(Intent.EXTRA_STREAM,uris.first())
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
                clipData=ClipData.newRawUri("Hackmera",uris.first()).also { clip ->
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch(e:Exception) {
            out.deleteRecursively()
            throw e
        }
    }
}
