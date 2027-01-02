package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * File numbers, dates and camera folder IDs can all be
 * reused. Remember the digest of a deleted private original across reconnects.
 * A manual import remains an explicit way to recover it.
 */
internal class AutoImports(
    private val deleted:()->Map<String,Long>,
    private val remember:(Map<String,Long>)->Boolean
) {
    fun rememberDeletion(items:List<Item>) {
        val records=items.associate { item ->
            require(item.local!=null && item.card==null && item.file.size>0 &&
                item.digest.matches(Regex("[0-9a-f]{64}")))
            item.digest to item.file.size
        }
        check(remember(records)) { "Couldn’t save your automatic import preferences. Try again." }
    }

    /** Separate opt-in. The caller must keep checking the physical camera,
     * permission, pending operations and switch, including during deletion.
     * Never publish these copies or infer a match from the file number. */
    suspend fun moveRaw(
        camera:Card,items:List<Item>,library:Collection,releases:ReleaseIndex,
        active:()->Boolean,verified:(Item,Item)->Unit,beforeErase:()->Unit={},
        checkpoint:suspend ()->Unit={},progress:(Float)->Unit={}
    ):DeletionResult {
        val job=currentCoroutineContext()
        fun checkActive() {
            job.ensureActive()
            if(!active()) throw CancellationException("Camera disconnected or RAW move stopped")
        }
        checkActive()
        check(camera.writable && !camera.afterRestore && camera.modifications.warning==null) {
            "RAW files stayed on the card. Check the camera before moving files."
        }
        val sources=listOfNotNull(camera.drive.id,camera.link).map { it.toByteArray().sha256() }
        val all=items.toList()
        check(all.size==camera.media.size && all.map { it.file.key }.toSet().size==all.size &&
            all.all { it.card===camera && it.source in sources && it.local==null && camera.index[it.file.key]==it.file })
        val candidates=all.filter { it.type==MediaType.RAW && it.canDeleteOriginal && it.file.size in 1..Raw.MAX.toLong() }
        if(candidates.isEmpty()) return DeletionResult(emptyList(),0,null,true)
        val plan=library.planDeletion(camera,candidates,releases,{ all },rawOnly=true,checkActive=::checkActive)
        val hashes=plan.digests
        val pairs=verifiedPairs(all,::checkActive)
        val skipped=deleted()
        val known=library.scan(migrate=false).associateBy { Triple(it.source,it.file.key,it.digest) }
        val copies=mutableMapOf<String,Item>()
        for((i,source) in plan.items.withIndex()) {
            checkActive()
            val hash=hashes.getValue(source.key)
            if(hash !in skipped) {
                val saved=known[Triple(source.source,source.file.key,hash)]?.also {
                    library.confirmRaw(it,hash,::checkActive)
                    library.privacy.imported(camera,hash)
                } ?: run {
                    library.checkSpace(source.file.size)
                    library.import(source,expected=hash,checkActive=::checkActive)
                }
                // A RAW extension alone does not establish that the camera
                // finished the capture. Incomplete files stay on the card.
                checkActive()
                Raw.decode(saved.open().use { it.prefix(source.file.size.toInt()) })
                checkActive()
                pairs[source.key]?.let { jpeg ->
                    val partner=jpeg.open().use { transfer(it,null,jpeg.file.size) { checkActive() } }
                    library.privacy.imported(camera,partner)
                    library.privacy.rememberPair(hash,partner)
                }
                checkActive()
                verified(source,saved)
                copies[source.key]=saved
            }
            // Copying is only the first pass. The plan rechecks the phone
            // copies, then verifies each removal against the camera index.
            progress(.6f*(i+1)/plan.items.size)
        }
        checkActive()
        // The card may hold the only uninstall-safe copy until the library
        // index and the RAWs it refers to have both been verified.
        if(copies.isNotEmpty()) checkpoint()
        checkActive()
        val result=plan.executeMove(copies,::checkActive,beforeErase) { count ->
            if(count<copies.size) progress(.6f+.4f*count/copies.size)
        }
        if(result.failure==null) progress(1f)
        return result
    }

    /** Size rules out duplicates cheaply. For a possible match, read the
     * complete camera file before skipping it or accepting a changed copy.
     * Reserve space for one new file at a time, never the entire card. */
    suspend fun copyNew(
        camera:Card,items:List<Item>,library:Collection,active:()->Boolean,
        verified:(Item,Item)->Unit,publish:((Item)->Unit)?,progress:(Float)->Unit
    ):Collection.ImportReport {
        val job=currentCoroutineContext()
        fun checkActive() {
            job.ensureActive()
            if(!active()) throw CancellationException("Camera disconnected")
        }
        checkActive()
        require(items.all { it.card===camera && it.local==null })
        val skipped=deleted()
        val known=library.scan().associateBy { it.digest }.toMutableMap()
        val sizes=known.values.mapTo(hashSetOf()) { it.file.size }
        sizes.addAll(skipped.values)
        var added=0
        var unshared=0
        var empty=0
        var example:String?=null
        for((i,item) in items.withIndex()) {
            checkActive()
            val size=item.file.size
            require(size>=0) { "The drive didn’t report all file sizes. Try reconnecting it." }
            val hash=if(size==0L || size in sizes) item.open().use { input ->
                transfer(input,null,size) { checkActive() }
            } else null
            checkActive()
            when {
                size==0L -> {
                    empty++
                    if(example==null) example=item.file.name.take(64)
                }
                hash!=null && hash in skipped -> Unit
                hash!=null && hash in known -> {
                    val saved=known.getValue(hash)
                    check(saved.open().use { transfer(it,null,size) { checkActive() } }==hash) {
                        "A phone copy needs review. The camera original is safe."
                    }
                    library.privacy.imported(camera,hash)
                }
                else -> {
                    library.checkSpace(size)
                    val saved=library.import(item,expected=hash,checkActive=::checkActive)
                    added++
                    known[saved.digest]=saved
                    sizes.add(size)
                    verified(item,saved)
                    checkActive()
                    try { publish?.invoke(saved) }
                    catch(e:CancellationException) { throw e }
                    catch(_:Exception) { unshared++ }
                }
            }
            progress((i+1f)/items.size)
        }
        return Collection.ImportReport(added,empty,example,unshared)
    }
}
