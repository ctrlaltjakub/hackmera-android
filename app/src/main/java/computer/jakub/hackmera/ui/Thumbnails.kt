package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.camera.MediaType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

private val pool=Semaphore(3)
private const val MiB=1024*1024

internal class PhoneThumbnails:ViewModel() {
    val previews=Thumbnails(shared=true)
}

/** A decoded working set plus compressed previews of earlier screens. Both
 * are memory-only. No second photo library survives deletions or app exit. */
internal class Thumbnails(private val shared:Boolean=false) {
    private val budget=(Runtime.getRuntime().maxMemory()/10).coerceIn(8L*MiB,32L*MiB).toInt()
    private val decoded=object:LruCache<String,Developed>(if(shared)budget else budget/2) {
        override fun sizeOf(key:String,value:Developed)=value.bitmap?.allocationByteCount ?: 256
    }
    private val encoded=object:LruCache<String,ByteArray>(if(shared)budget/3 else 1) {
        override fun sizeOf(key:String,value:ByteArray)=value.size
    }
    fun get(key:String)=decoded.get(key)
    fun retain(items:List<Item>) {
        val keep=items.mapTo(HashSet(),Item::key)
        decoded.snapshot().keys.filterNot(keep::contains).forEach(decoded::remove)
        encoded.snapshot().keys.filterNot(keep::contains).forEach(encoded::remove)
    }
    private val locks=Array(17) { kotlinx.coroutines.sync.Mutex() }
    suspend fun load(item:Item):Developed {
        val id=item.key
        val lock=locks[(id.hashCode() and Int.MAX_VALUE)%locks.size]
        lock.lock()
        try {
            get(id)?.let { return it }
            val saved=encoded.get(id)
            val image=saved?.let { BitmapFactory.decodeByteArray(it,0,it.size) }
            val result=if(image!=null) Developed(image,rotationKey=item.rotationKey) else try {
                item.develop(true).run {
                    val original=bitmap
                    val largest=original?.let { maxOf(it.width,it.height) } ?: 0
                    if(original==null || largest<=288) this else {
                        val scale=288f/largest
                        copy(bitmap=Bitmap.createScaledBitmap(original,
                            (original.width*scale).roundToInt().coerceAtLeast(1),
                            (original.height*scale).roundToInt().coerceAtLeast(1),true))
                    }
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { return Developed(null) }
            currentCoroutineContext().ensureActive()
            result.bitmap?.prepareToDraw()
            decoded.put(id,result)
            if(image==null && shared && result.bitmap!=null && item.digest.isNotEmpty()) {
                val bytes=ByteArrayOutputStream()
                if(result.bitmap.compress(Bitmap.CompressFormat.JPEG,87,bytes)) encoded.put(id,bytes.toByteArray())
            }
            return result
        } finally { lock.unlock() }
    }
}

@Composable internal fun image(item:Item, thumb:Boolean,cache:Thumbnails?=null): Developed? {
    val result by key(cache,item.key,thumb) {
        produceState<Developed?>(cache?.get(item.key)) {
            if(value!=null)return@produceState
            value=withContext(Dispatchers.IO){
                pool.withPermit {
                    if(thumb && cache!=null) cache.load(item)
                    else try { item.develop(thumb).also { it.bitmap?.prepareToDraw() } }
                    catch(e:CancellationException) { throw e }
                    catch(_:Exception) { Developed(null) }
                }
            }
        }
    }
    return result
}

/** Keep the three pages in the viewer, not inside individual pager slots.
 * A swipe can move a neighbor into the center while its read is still active.
 * The screen checks privacy independently on every draw. */
@Composable internal fun viewerImages(row:List<Item>,index:Int):Map<Int,Developed?> {
    val scope=rememberCoroutineScope()
    val loaded=remember { mutableStateMapOf<String,Developed>() }
    val reads=remember { mutableMapOf<String,Job>() }
    val pages=listOf(index,index+1,index-1).filter {
        it in row.indices && row[it].type!=MediaType.VIDEO
    }
    val ids=pages.map { row[it].key }
    LaunchedEffect(ids) {
        for(id in reads.keys.toList()) if(id !in ids) {
            reads.remove(id)?.cancel()
            loaded.remove(id)
        }
        for(i in pages) {
            val item=row[i]
            if(item.key in reads) continue
            reads[item.key]=scope.launch {
                val frame=withContext(Dispatchers.IO) {
                    pool.withPermit {
                        try { item.develop(false).also { it.bitmap?.prepareToDraw() } }
                        catch(e:CancellationException) { throw e }
                        catch(_:Exception) { Developed(null) }
                    }
                }
                ensureActive()
                loaded[item.key]=frame
            }
        }
    }
    return pages.associateWith { loaded[row[it].key] }
}

/** Warm one screen ahead on the phone without polling card files, queuing
 * hundreds of jobs on a fling, or blocking the visible cells. */
@Composable internal fun WarmThumbnails(grid:LazyGridState,shown:List<Item>,cache:Thumbnails) {
    LaunchedEffect(grid,shown,cache) {
        val positions=shown.mapIndexed { i,item-> item.key to i }.toMap()
        snapshotFlow {
            val visible=grid.layoutInfo.visibleItemsInfo
            val start=visible.firstNotNullOfOrNull { positions[it.key as? String] }
            val last=visible.asReversed().firstNotNullOfOrNull { positions[it.key as? String] }
            start to last
        }.distinctUntilChanged().collectLatest { (first,last) ->
            if(first==null || last==null)return@collectLatest
            delay(65)
            withContext(Dispatchers.IO) {
                val next=(last+1)..minOf(last+12,shown.lastIndex)
                val previous=first-1 downTo maxOf(0,first-6)
                for(index in next+previous) {
                    ensureActive()
                    val item=shown[index]
                    if(cache.get(item.key)==null) pool.withPermit { cache.load(item) }
                }
            }
        }
    }
}
