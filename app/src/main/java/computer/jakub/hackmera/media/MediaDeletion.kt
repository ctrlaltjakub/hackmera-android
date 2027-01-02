package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

private const val CHANGED="The files changed. Reopen Gallery and review the selection."
private const val DRIVE="The camera or card changed. Reconnect and check the drive."
private const val PRIVATE="Choose originals in Hackmera’s private phone library."
private const val CAMERA="Choose numbered originals on the camera’s removable card."

// A display hint only. The plan must still verify ownership and every byte.
internal val Item.canDeleteOriginal:Boolean get()=when {
    card!=null -> local==null && returnPath.matches(file.path) && card.drive.allowsRemoval(file)
    else -> local?.name=="original" && digest.isNotEmpty()
}
private fun Drive.allowsRemoval(file:Entry)=this !is AndroidDrive || removableFile(file)

internal data class DeletionResult(
    val removed:List<Item>,val records:Int,val failure:String?,private val camera:Boolean,
    val trashed:List<DeletedOriginal> = emptyList()
) {
    val summary:String get()=buildString {
        val n=removed.size
        append(if(!camera) "Moved " else if(failure==null) "Deleted " else "Confirmed deletion of ")
        append("$n "+(if(n==1)"original" else "originals"))
        append(if(camera) " from the camera card." else " to Recently deleted for 30 days.")
        if(failure!=null) append(" $failure")
    }
}

internal fun Collection.planDeletion(
    card:Card?,selected:List<Item>,releases:ReleaseIndex,
    cameraItems:(Card)->List<Item> = { it.items() },rawOnly:Boolean=false,expandPairs:Boolean=true,checkActive:()->Unit={}
):MediaDeletion=MediaDeletion.prepare(this,card,selected,releases,cameraItems,rawOnly,expandPairs,checkActive)

internal data class DeletionTarget(val item:Item,val digest:String,val record:String?,val receipts:Map<String,String>)

// A selected file and an inferred copy are different decisions. Only infer
// the latter from the full camera bytes and the exact reviewed capture record.
// In particular, two omitted fingerprints must not turn a malformed HMR into
// evidence that neither side has one.
private data class CopyIdentity(val type:MediaType,val size:Long,val digest:String,val record:String?)
private val DeletionTarget.identity:CopyIdentity? get() {
    if(item.file.size<=0 || item.record!=null && record==null) return null
    if(item.card!=null && item.file.key=="DCIM/${item.file.base}.JPG" &&
        item.card.index["HMETA/${item.file.base}.HMR"]!=item.record) return null
    return CopyIdentity(item.type,item.file.size,digest,record)
}

private fun File.receiptHash():String {
    check(Files.isRegularFile(toPath(),NOFOLLOW_LINKS) && length() in 1..8192) { PRIVATE }
    return inputStream().use { transfer(it,null,length()) }
}

// Public gallery receipts are tiny local files containing URIs. Never open
// or remove anything at a URI, or recursively delete a directory.
private val receipts=setOf("item.json","public","public-1","public-2","public-3")
internal fun Collection.privateReceipts(item:Item):Map<String,String> {
    val dir=File(folder,(item.source+item.file.key+item.digest).toByteArray().sha256())
    check(item.local==File(dir,"original") && item.file.token==dir.name &&
        Files.isDirectory(folder.toPath(),NOFOLLOW_LINKS) && Files.isDirectory(dir.toPath(),NOFOLLOW_LINKS)) { PRIVATE }
    val files=checkNotNull(dir.listFiles()) { PRIVATE }
    val names=files.mapTo(hashSetOf()) { it.name }
    check("original" in names && "item.json" in names && ("shot.hmr" in names)==(item.record!=null)) { CHANGED }
    check((item.record!=null)==item.recordDigest.isNotEmpty()) { CHANGED }
    val result=mutableMapOf<String,String>()
    for(file in files) {
        check(Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS)) { PRIVATE }
        if(file.name=="original" || file.name=="shot.hmr") continue
        check(file.name in receipts) { PRIVATE }
        result[file.name]=file.receiptHash()
    }
    return result
}

internal fun Collection.deletionTarget(item:Item,active:()->Unit={}):DeletionTarget {
    active()
    val local=if(item.card==null) privateReceipts(item) else emptyMap()
    val hash=item.open().use { transfer(it,null,item.file.size) { active() } }
    check(item.card!=null || item.digest==hash) { CHANGED }
    val record=item.record?.let {
        check(item.card?.drive?.allowsRemoval(it)!=false) { CAMERA }
        val bytes=item.captureBytes()
        if(bytes!=null && Capture.fromRecord(bytes,item.file.size)!=null) bytes.sha256()
        else {
            // Invalid records on a card have no verified owner. Leave them
            // untouched. A damaged private receipt requires a fresh review.
            check(item.card!=null) { CHANGED }
            null
        }
    }
    return DeletionTarget(item,hash,record,local)
}

private data class DeletionReview(val targets:List<DeletionTarget>,val inferredPairs:Boolean)

private class Selection(
    val library:Collection,val card:Card?,val items:List<Item>,
    val releases:ReleaseIndex,val cameraItems:(Card)->List<Item>,val rawOnly:Boolean,val expandPairs:Boolean
) {
    private val fingerprint=card?.settingsFingerprint()

    fun verifyCard(expected:Map<String,Entry>) {
        val now=inspect(checkNotNull(card).drive,releases)
        check(now.writable && now.settingsFingerprint()==fingerprint &&
            now.index.size==expected.size && expected.all { (key,before) ->
                val after=now.index[key]
                if(before.directory) after!=null && after.directory && after.path==before.path && after.token==before.token
                else after==before
            }) { DRIVE }
    }

    fun review(active:()->Unit):DeletionReview {
        active()
        check(items.isNotEmpty()) { "Select at least one original." }
        val all=if(card!=null) {
            check(card.writable && card.drive.id.isNotBlank()) { CAMERA }
            verifyCard(card.index)
            val tokens=hashSetOf<String>()
            check(card.index.values.all { it.token.isNotBlank() && tokens.add(it.token) }) { DRIVE }
            cameraItems(card).also { list ->
                check(list.size==card.media.size && list.all {
                    it.card===card && card.index[it.file.key]==it.file && it==card.mediaItem(it.file,it.source)
                }) { DRIVE }
            }
        } else library.scan(migrate=false)
        val byKey=all.associateBy { it.key }
        check(byKey.size==all.size) { CHANGED }
        for(item in items) {
            check(item.card===card && item==byKey[item.key] && item.canDeleteOriginal) {
                if(card==null) PRIVATE else CAMERA
            }
        }
        // Pair against all candidates in these groups, even if a type or
        // date filter hid one. Never infer a partner from its number alone.
        val groups=items.mapTo(hashSetOf()) { it.group }
        val pairs=if(rawOnly || !expandPairs) emptyMap() else verifiedPairs(all.filter { it.group in groups },active)
        val expanded=linkedMapOf<String,Item>()
        for(item in items) {
            expanded[item.key]=item
            pairs[item.key]?.let { expanded[it.key]=it }
        }
        val targets=expanded.values.map {
            check(it.canDeleteOriginal && it.file.size>=0) { CHANGED }
            check(!rawOnly || it.type==MediaType.RAW && it.record==null && it.recordDigest.isEmpty()) { CHANGED }
            library.deletionTarget(it,active)
        }
        return DeletionReview(targets,expanded.values.any {
            it.type==MediaType.RAW && it.key in pairs && it.file.size==LEGACY_RAW_LENGTH
        })
    }
}

/** One reviewed source, one confirmation. Replaying a failed plan is unsafe
 * because a provider may have completed a delete before losing its reply. */
internal class MediaDeletion private constructor(
    private val selection:Selection,private val review:DeletionReview
) {
    private val targets=review.targets
    val card:Card? get()=selection.card
    val rawOnly get()=selection.rawOnly
    val items:List<Item> = Collections.unmodifiableList(targets.map { it.item })
    val hasInferredPairs=review.inferredPairs
    val records=targets.count { it.record!=null }
    val bytes=items.sumOf { it.file.size }+100L*records
    private val used=AtomicBoolean()

    companion object {
        internal fun prepare(library:Collection,card:Card?,selected:List<Item>,releases:ReleaseIndex,
                             cameraItems:(Card)->List<Item>,rawOnly:Boolean,expandPairs:Boolean,active:()->Unit):MediaDeletion {
            val originals=if(rawOnly) selected.filter { it.type==MediaType.RAW } else selected.toList()
            val selection=Selection(library,card,originals,releases,cameraItems,rawOnly,expandPairs)
            return MediaDeletion(selection,selection.review(active))
        }
    }

    fun execute(beforePrivateDelete:(List<Item>)->Unit={},checkActive:()->Unit={}):DeletionResult =
        remove(beforePrivateDelete,checkActive)

    internal fun recheck(active:()->Unit) {
        check(!used.get() && selection.review(active)==review) { CHANGED }
    }

    internal val digests get()=targets.associate { it.item.key to it.digest }
    internal val reviewed get()=targets.associateBy { it.item.key }

    // Only narrow a reviewed selection. A user declining the companion
    // must not pull it back through another pair expansion or a filename.
    internal fun retaining(picked:List<DeletionTarget>):MediaDeletion? {
        val keys=picked.mapTo(hashSetOf()) { it.item.key }
        val partners=picked.mapNotNullTo(hashSetOf()) { it.identity }
        val keep=targets.filter { it.item.key in keys || it.identity in partners &&
            picked.any { other -> other.item.card !== card && it.identity==other.identity } }
        if(keep.isEmpty()) return null
        if(keep.size==targets.size) return this
        val filtered=Selection(selection.library,card,keep.map { it.item },selection.releases,
            selection.cameraItems,rawOnly,false)
        return MediaDeletion(filtered,DeletionReview(keep,false))
    }

    /** Only for a camera-only choice with a reviewed phone side. The user
     * can also select camera-only originals in a mixed batch. Revalidate
     * the exact matches without adding or removing targets from the plan. */
    internal fun executeKeepingPhone(phone:MediaDeletion,checkActive:()->Unit={},
                                     checkSurvivor:(Item)->Unit={}):DeletionResult {
        require(card!=null && phone.card==null && selection.library===phone.selection.library &&
            phone.rawOnly==rawOnly)
        val copies=phone.targets.groupBy { it.identity }
        fun verify(target:DeletionTarget) {
            val id=target.identity ?: return
            val matches=copies[id] ?: return
            check(!phone.used.get()) { CHANGED }
            for(copy in matches) {
                check(selection.library.deletionTarget(copy.item,checkActive)==copy) { CHANGED }
                checkSurvivor(copy.item)
            }
        }
        return remove({},checkActive,verifySurvivor=::verify)
    }

    /** Check every backup before the first removal. Then reopen each one
     * immediately before its camera original would be removed. Missing keys
     * are intentionally skipped (e.g. a previous private deletion). */
    internal fun executeMove(copies:Map<String,Item>,active:()->Unit,beforeErase:()->Unit,
                             confirmed:(Int)->Unit):DeletionResult {
        check(rawOnly && card!=null)
        val saved=copies.toMap()
        val byKey=targets.associateBy { it.item.key }
        for((key,copy) in saved) {
            val target=byKey.getValue(key)
            check(copy.source==target.item.source && copy.file.key==target.item.file.key &&
                copy.file.size==target.item.file.size) { CHANGED }
            selection.library.confirmRaw(copy,target.digest,active)
        }
        return remove({},active,saved,beforeErase,confirmed)
    }

    private fun remove(beforePrivateDelete:(List<Item>)->Unit,checkActive:()->Unit,
                       backups:Map<String,Item>?=null,beforeErase:()->Unit={},afterRemoval:(Int)->Unit={},
                       verifySurvivor:((DeletionTarget)->Unit)?=null):DeletionResult {
        val camera=card
        val removed=mutableListOf<Item>()
        val trashed=mutableListOf<DeletedOriginal>()
        var count=0
        var attempted=false
        var current=""
        fun result(reason:String?)=DeletionResult(removed.toList(),count,reason,camera!=null,trashed.toList())
        if(!used.compareAndSet(false,true)) return result("This selection has expired. Review it again.")
        return try {
            // Check the whole selection before even the first mutation.
            check(selection.review(checkActive)==review) { CHANGED }
            if(verifySurvivor!=null) targets.forEach(verifySurvivor)
            checkActive()
            if(camera==null) beforePrivateDelete(items)
            val remaining=camera?.index?.toMutableMap()
            fun removeCard(target:DeletionTarget,file:Entry,hash:String,backup:Item?=null,confirmed:()->Unit) {
                val drive=checkNotNull(camera).drive
                val expected=checkNotNull(remaining)
                current=file.name
                checkActive()
                selection.verifyCard(expected)
                check(expected[file.key]==file && !file.directory && drive.allowsRemoval(file)) { DRIVE }
                check(drive.open(file).use { transfer(it,null,file.size) { checkActive() } }==hash) { CHANGED }
                if(backup!=null) {
                    selection.library.confirmRaw(backup,hash,checkActive)
                    beforeErase()
                }
                verifySurvivor?.invoke(target)
                checkActive()
                attempted=true
                drive.delete(file)
                expected.remove(file.key)
                selection.verifyCard(expected)
                confirmed()
            }
            for(target in targets) {
                val item=target.item
                current=item.file.name
                checkActive()
                if(camera!=null) {
                    val backup=backups?.get(item.key)
                    if(backups!=null && backup==null) continue
                    removeCard(target,item.file,target.digest,backup) { removed.add(item) }
                    if(target.record!=null) removeCard(target,checkNotNull(item.record),target.record) { count++ }
                    afterRemoval(removed.size)
                } else {
                    check(selection.library.deletionTarget(item,checkActive)==target) { CHANGED }
                    checkActive()
                    attempted=true
                    trashed.add(selection.library.trash(target))
                    removed.add(item)
                    if(target.record!=null) count++
                }
            }
            result(null)
        } catch(e:Exception) {
            result(when {
                attempted -> "Stopped at ${current.take(64)}. Only confirmed deletions are counted. Refresh Gallery before trying again."
                e is CancellationException -> "Deletion cancelled."
                else -> "Deletion stopped before any files were removed. Check the selection and try again."
            })
        }
    }
}

internal data class DeletionChoices(val phone:MediaDeletion?,val camera:MediaDeletion?)

/** The selection expands into verified partners on its own device only.
 * Offer a second location solely for originals we can verify on both sides.
 * Never infer a second pair from a reused number on the other device. */
internal fun Collection.deletionChoices(primary:MediaDeletion,connected:Card?,releases:ReleaseIndex,
        cameraItems:(Card)->List<Item> = { it.items() },active:()->Unit={}):DeletionChoices {
    val fromCamera=primary.card!=null
    check(!fromCamera || primary.card===connected) { DRIVE }
    if(connected==null || !connected.writable) return DeletionChoices(primary,null)
    val other=if(fromCamera) scan(migrate=false) else cameraItems(connected)
    val wanted=primary.reviewed.values.mapNotNull { it.identity }.groupingBy { it }.eachCount()
        .filterValues { it==1 }.keys
    val hashes=wanted.mapTo(hashSetOf()) { it.digest }
    val buckets=wanted.mapTo(hashSetOf()) { it.type to it.size }
    val candidates=other.filter { it.canDeleteOriginal && (it.type to it.file.size) in buckets }
    // Neither an old file number nor the same source can break a tie between
    // duplicate originals. Only one-to-one matches can extend a selection.
    val matches=candidates.mapNotNull { item ->
        active()
        if(item.card==null && item.digest !in hashes) return@mapNotNull null
        val target=deletionTarget(item,active)
        val identity=target.identity ?: return@mapNotNull null
        if(identity in wanted) identity to target else null
    }.groupBy({it.first},{it.second})
    val selected=wanted.mapNotNull { matches[it]?.singleOrNull() }
    val secondary=if(selected.isEmpty()) null else planDeletion(if(fromCamera) null else connected,
        selected.map { it.item },releases,cameraItems,primary.rawOnly,expandPairs=false,checkActive=active).also {
        check(it.reviewed==selected.associateBy { target -> target.item.key }) { CHANGED }
        primary.recheck(active)
    }
    return if(fromCamera) DeletionChoices(secondary,primary) else DeletionChoices(primary,secondary)
}

// Called only for a confirmed external deletion of the sole public original.
// Refuse to retire a local original or any unexpected directory contents.
internal fun Collection.retireMissingLink(item:Item) {
    val metadata=privateReceipts(item)
    check(item.payload()?.public!=null)
    val dir=checkNotNull(item.local?.parentFile)
    val retired=File(folder,".missing-"+java.util.UUID.randomUUID())
    Files.move(dir.toPath(),retired.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    for(name in metadata.keys+listOf("original","shot.hmr")) File(retired,name).delete()
    retired.delete()
}
