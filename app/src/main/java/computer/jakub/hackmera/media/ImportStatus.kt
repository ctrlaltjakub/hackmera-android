package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.Card
import computer.jakub.hackmera.camera.Capture
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only a hint for drawing badges and selecting new files. Scoped to one
 * inspected card and phone index. A write/move never trusts this cache. */
internal class ImportStatus {
    private val lock=Mutex()
    private var camera:Card?=null
    private var library:List<Item>?=null
    private val checked=hashMapOf<String,Pair<String,Boolean>>()

    suspend fun scan(items:List<Item>,phone:List<Item>,stars:Boolean,
                     active:()->Boolean,found:(Item,String,Boolean)->Unit) {
        val known=phone.groupBy { it.digest }
        val sizes=phone.mapTo(hashSetOf()) { it.file.size }
        val job=currentCoroutineContext()
        fun guard() {
            job.ensureActive()
            if(!active()) throw CancellationException("Camera changed")
        }
        for(item in items) {
            guard()
            if(item.file.size<=0) continue
            val result=if(!stars && item.file.size !in sizes) "" to false else lock.withLock {
                if(camera!==item.card || library!==phone) {
                    checked.clear()
                    camera=item.card
                    library=phone
                }
                checked[item.key] ?: withContext(Dispatchers.IO) {
                    try {
                        guard()
                        val hash=item.open().use { transfer(it,null,item.file.size) { guard() } }
                        val record=item.captureBytes()?.takeIf { Capture.fromRecord(it,item.file.size)!=null }
                        val match=known[hash].orEmpty().any { local ->
                            (record==null || record.contentEquals(local.captureBytes())) &&
                                local.open().use { transfer(it,null,item.file.size) { guard() } }==hash
                        }
                        hash to match
                    } catch(e:CancellationException) { throw e }
                    catch(_:Exception) { null }
                }?.also { checked[item.key]=it }
            }
            guard()
            if(result!=null) found(item,result.first,result.second)
            yield()
        }
    }
}
