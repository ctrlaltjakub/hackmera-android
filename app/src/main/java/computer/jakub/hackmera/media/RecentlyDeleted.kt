package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.sha256
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

private const val RETENTION=30L*24*60*60*1000
private const val INVALID="This deleted original changed. Reopen Recently deleted."
private const val CONFLICT="An original is already in your phone library. No copy was replaced."
private val ticket=Regex("""([0-9]{1,14})-[0-9a-f]{32}-[0-9a-f]{64}""")
private val token=Regex("[0-9a-f]{64}")
private val Collection.bin get()=File(folder,".deleted")

@ConsistentCopyVisibility
internal data class DeletedOriginal internal constructor(val id:String,val item:Item,val deletedAt:Long) {
    val expiresAt=deletedAt+RETENTION
}

// Keep the deletion date independent of the capture date and file timestamps.
// Bind it to this exact private directory, including its import and share
// receipts. A renamed or recycled entry cannot silently expire earlier.
private fun ticketId(prefix:String,item:Item,receipts:Map<String,String>):String {
    val record=buildString {
        appendLine(prefix)
        appendLine(item.file.token)
        appendLine(item.digest)
        appendLine(item.recordDigest)
        for((name,digest) in receipts.toSortedMap()) appendLine("$name=$digest")
    }
    return prefix+"-"+record.toByteArray().sha256()
}

private fun File.directory()=Files.isDirectory(toPath(),NOFOLLOW_LINKS)
private fun File.moveTo(destination:File) {
    check(directory() && !Files.exists(destination.toPath(),NOFOLLOW_LINKS)) { CONFLICT }
    Files.move(toPath(),destination.toPath(),ATOMIC_MOVE)
}

/** One same-volume rename hides the whole private original. Never copy a
 * movie to make an undo record or leave its capture metadata behind. */
internal fun Collection.trash(target:DeletionTarget):DeletedOriginal {
    val item=target.item
    val source=checkNotNull(item.local?.parentFile)
    check(folder.directory() && (bin.mkdir() || bin.directory()))
    val now=System.currentTimeMillis()
    val id=ticketId("$now-"+UUID.randomUUID().toString().replace("-",""),item,target.receipts)
    val holder=File(bin,id)
    check(holder.mkdir())
    val next=File(holder,source.name)
    try {
        source.moveTo(next)
    } catch(e:Exception) {
        holder.delete() // Only an empty directory we just created.
        throw e
    }
    return DeletedOriginal(id,item.copy(local=File(next,"original")),now)
}

private fun Collection.readDeleted(holder:File):DeletedOriginal? {
    val id=holder.name
    val time=ticket.matchEntire(id)?.groupValues?.get(1)?.toLongOrNull() ?: return null
    if(!holder.directory()) return null
    val dir=holder.listFiles()?.singleOrNull() ?: return null
    if(!token.matches(dir.name) || !dir.directory() ||
        dir.listFiles()?.all { Files.isRegularFile(it.toPath(),NOFOLLOW_LINKS) }!=true) return null
    val stored=Collection(holder)
    val item=stored.scan(migrate=false).singleOrNull() ?: return null
    if(ticketId(id.substringBeforeLast('-'),item,stored.privateReceipts(item))!=id) return null
    return DeletedOriginal(id,item,time)
}

private fun Collection.inventory():List<DeletedOriginal> {
    if(!folder.directory() || !bin.directory()) return emptyList()
    return bin.listFiles().orEmpty().mapNotNull { holder ->
        runCatching { readDeleted(holder) }.getOrNull()
    }
}

internal fun Collection.recentlyDeleted():List<DeletedOriginal> {
    val now=System.currentTimeMillis()
    return inventory().filter { it.expiresAt>now }.sortedByDescending { it.deletedAt }
}

private fun Collection.checkDeleted(entry:DeletedOriginal):DeletionTarget {
    check(ticket.matches(entry.id) && folder.directory() && bin.directory()) { INVALID }
    val holder=File(bin,entry.id)
    check(readDeleted(holder)==entry) { INVALID }
    return Collection(holder).deletionTarget(entry.item)
}

/** Preflight the whole request. An explicit reimport or a second deletion
 * can already own the same destination. Never merge or replace either. */
internal fun Collection.recoverDeleted(items:List<DeletedOriginal>,forget:(List<Item>)->Unit={}):Int =
    synchronized(this) {
        val now=System.currentTimeMillis()
        val destinations=hashSetOf<File>()
        val moves=items.map { entry ->
            check(entry.expiresAt>now) { "This original has expired." }
            val item=checkDeleted(entry).item
            val dest=File(folder,item.file.token)
            check(destinations.add(dest) && !Files.exists(dest.toPath(),NOFOLLOW_LINKS)) { CONFLICT }
            checkNotNull(item.local?.parentFile) to dest
        }
        var moved=0
        try {
            for((source,dest) in moves) {
                source.moveTo(dest)
                moved++
            }
            if(moved>0) forget(items.map { it.item })
        } catch(e:Exception) {
            // A failed preference update must leave Undo available.
            for((source,dest) in moves.take(moved).asReversed())
                runCatching { dest.moveTo(source) }.onFailure { e.addSuppressed(it) }
            throw e
        }
        moves.forEach { (source,_) -> source.parentFile?.delete() }
        moved
    }

private fun DeletionTarget.purge() {
    val original=checkNotNull(item.local)
    val dir=checkNotNull(original.parentFile)
    check(original.delete())
    if(record!=null) check(File(dir,"shot.hmr").delete())
    for(name in receipts.keys) check(File(dir,name).delete())
    check(dir.delete())
    dir.parentFile?.delete()
}

internal fun Collection.purgeDeleted(items:List<DeletedOriginal>):Int=synchronized(this) {
    check(items.distinctBy { it.id }.size==items.size) { INVALID }
    val targets=items.map { checkDeleted(it) }
    targets.forEach { it.purge() }
    targets.size
}

/** No recursive deletion. A damaged or unrecognised entry is left alone
 * and cannot prevent clean, expired entries from being reclaimed. */
internal fun Collection.purgeExpired(now:Long=System.currentTimeMillis()):Int=synchronized(this) {
    inventory().count { entry ->
        entry.expiresAt<=now && runCatching { checkDeleted(entry).purge() }.isSuccess
    }
}
