package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.Card
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.camera.Capture
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Display hints scoped to one inspected card and one phone index.
 * Never used to authorize a write, a move or a deletion. */
internal class ImportStatus {
    private val lock=Mutex()
    private var camera:Card?=null
    private var library:List<Item>?=null
    private class Match(val hash:String,val phone:Item?,val imported:Boolean)
    private val checked=hashMapOf<String,Match>()

    suspend fun scan(items:List<Item>,phone:List<Item>,stars:Boolean,
                     active:()->Boolean,found:(Item,String,Boolean)->Unit) =
        match(items,phone,stars,active) { item, m -> if(m!=null) found(item,m.hash,m.imported) }

    suspend fun copies(items:List<Item>,phone:List<Item>,active:()->Boolean,found:(Item,String,Item?)->Unit) =
        match(items,phone,true,active) { item,m -> found(item,m?.hash.orEmpty(),m?.phone) }

    // One byte comparison supplies both sides of the timeline. Keep a
    // verified photo together even if its capture record still needs importing.
    suspend fun gallery(items:List<Item>,phone:List<Item>,stars:Boolean,legacyTurns:Boolean=false,
                        active:()->Boolean,found:(Item,String,Item?,Boolean)->Unit) =
        match(items,phone,stars,active,legacyTurns=legacyTurns) { item,m -> if(m!=null) found(item,m.hash,m.phone,m.imported) }

    // Work on just the size/type buckets requested. One scan even if every
    // RAW file has the same length. Unknown is never presented as absent.
    suspend fun onCamera(items:List<Item>,cardItems:List<Item>,phone:List<Item>,active:()->Boolean,
                         linked:(Item,Item)->Unit,found:(Item,String,Boolean)->Unit) {
        val wanted=items.groupBy { it.type to it.file.size }
        val paths=items.mapTo(hashSetOf()) { it.file.key }
        val remaining=cardItems.filter { it.type to it.file.size in wanted }
            .sortedByDescending { it.file.key in paths }
        val counts=remaining.groupingBy { it.type to it.file.size }.eachCount().toMutableMap()
        val unresolved=mutableSetOf<String>()
        val failed=mutableSetOf<Pair<MediaType,Long>>()
        for((bucket,locals) in wanted) {
            if(bucket !in counts) locals.forEach { found(it,it.digest,false) }
            else locals.forEach { unresolved.add(it.key) }
        }
        match(remaining,phone,true,active,finished={ unresolved.isEmpty() }) { item,m ->
            val bucket=item.type to item.file.size
            val locals=wanted.getValue(bucket)
            if(m==null) failed.add(bucket)
            else if(m.phone!=null) {
                linked(item,m.phone)
                // Only this particular phone file was verified.
                if(unresolved.remove(m.phone.key)) found(m.phone,m.hash,true)
            }
            counts[bucket]=counts.getValue(bucket)-1
            if(counts[bucket]==0 && bucket !in failed)
                for(local in locals) if(unresolved.remove(local.key)) found(local,local.digest,false)
        }
    }

    private suspend fun match(items:List<Item>,phone:List<Item>,always:Boolean,
                              active:()->Boolean,finished:()->Boolean={false},legacyTurns:Boolean=false,found:(Item,Match?)->Unit) {
        val known=phone.groupBy { it.digest }
        val sizes=phone.mapTo(hashSetOf()) { it.file.size }
        val job=currentCoroutineContext()
        fun guard() {
            job.ensureActive()
            if(!active()) throw CancellationException("Camera changed")
        }
        for(item in items) {
            if(finished()) break
            guard()
            if(item.file.size<=0) { if(always) found(item,null);continue }
            val check=always || legacyTurns && item.type!=MediaType.VIDEO
            val result=if(!check && item.file.size !in sizes) Match("",null,false) else lock.withLock {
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
                        val candidates=known[hash].orEmpty().filter { it.type==item.type && it.file.size==item.file.size }
                        val local=candidates.sortedWith(compareByDescending<Item> { it.file.key==item.file.key }
                            .thenByDescending { it.source==item.source }).firstOrNull { other ->
                            val settings=other.captureBytes()
                            if(other.recordDigest.isNotEmpty() && settings==null ||
                                record!=null && settings!=null && !record.contentEquals(settings)) false
                            else other.open().use { input -> transfer(input,null,item.file.size) { guard() } }==hash
                        }
                        Match(hash,local,local!=null && (record==null || record.contentEquals(local.captureBytes())))
                    } catch(e:CancellationException) { throw e }
                    catch(_:Exception) { null }
                }?.also { checked[item.key]=it }
            }
            guard()
            found(item,result)
            yield()
        }
    }
}
