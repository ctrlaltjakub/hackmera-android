package computer.jakub.hackmera.camera

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Phone-only receipts. A restore can leave the old boot log, settings and
 * module intact. None of those files can retire an owner's confirmation. */
internal class RestoreHistory(private val directory:File) {
    private companion object {
        val lock=Any()
        val linkFormat=Regex("Hackmera [a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")
        val recordFormat=Regex("[a-f0-9]{64} [a-f0-9]{64}|[a-f0-9]{64} -")
        const val ERROR="Couldn’t verify the restore history on this phone. Leave the card files in place."
    }

    private class Key(card:Card) {
        val drive=card.drive.id.also { require(it.isNotBlank()) }.toByteArray().sha256()
        val link=card.link?.takeIf(linkFormat::matches)?.toByteArray()?.sha256()
        val record="$drive ${link ?: "-"}"
        fun matches(value:String)=value.substringBefore(' ')==drive ||
            link!=null && value.substringAfter(' ')==link
    }

    // The filename checks the complete record so truncated data cannot silently
    // clear a warning. A partial write is never visible as a completed receipt.
    private fun receipts():List<Pair<File,String>> {
        if(Files.notExists(directory.toPath())) return emptyList()
        val entries=directory.listFiles() ?: throw IOException(ERROR)
        return entries.filter { it.extension=="returned" }.map { file ->
            val data=file.inputStream().use { it.prefix(130) }
            val record=data.decodeToString()
            check(recordFormat.matches(record) && data.sha256()==file.nameWithoutExtension) { ERROR }
            file to record
        }
    }

    fun applies(card:Card):Boolean = synchronized(lock) {
        try {
            val key=Key(card)
            receipts().any { key.matches(it.second) }
        } catch (_:Exception) {
            true // Unreadable private history must not enable an update.
        }
    }

    /** Call before removing the active restore file, only for a confirmed restore. */
    fun remember(card:Card) = synchronized(lock) {
        val value=Key(card).record
        val previous=receipts().any { it.second==value }
        invalidate(value)
        if(previous) return@synchronized
        check(directory.mkdirs() || directory.isDirectory) { ERROR }
        val data=value.toByteArray()
        val dest=File(directory,data.sha256()+".returned")
        val pending=File.createTempFile("saving-",".part",directory)
        try {
            FileOutputStream(pending).use { it.write(data);it.fd.sync() }
            Files.move(pending.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE)
            check(receipts().any { it.second==value }) { ERROR }
        } finally { pending.delete() }
    }

    private fun ownerFile(record:String)=File(directory,record.toByteArray().sha256()+".owner")
    internal fun awaitingReinstall():Boolean=synchronized(lock) {
        !Files.notExists(directory.toPath()) && directory.listFiles()?.any { it.extension=="owner" }!=false
    }
    private fun invalidate(record:String) {
        val proof=ownerFile(record)
        check(Files.notExists(proof.toPath()) || proof.delete()) { ERROR }
    }
    private fun exact(card:Card):String {
        val key=Key(card)
        check(OwnerReinstall.enabled && key.link!=null &&
            receipts().singleOrNull { key.matches(it.second) }?.second==key.record) { ERROR }
        return key.record
    }
    // A conservative restore warning may be written *before* cleanup. It
    // cannot itself authorize a flash, even with an exact card match.
    internal fun authorize(card:Card,proof:String,record:File) = synchronized(lock) {
        val dest=ownerFile(exact(card))
        check(proof.matches(Regex("[a-f0-9]{64}")) && Files.notExists(dest.toPath()) &&
            HybridRestore.cleanedReceipt(record,proof)) { ERROR }
        // Both paths are private files on this phone. Commit the permission
        // and retire the pending restore in the same atomic rename.
        Files.move(record.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE)
        check(authorized(card,proof)) { ERROR }
    }
    internal fun authorized(card:Card,proof:String):Boolean = synchronized(lock) {
        runCatching {
            val file=ownerFile(exact(card))
            proof.length==64 && if(file.length()==64L) file.readText()==proof
                else HybridRestore.cleanedReceipt(file,proof)
        }.getOrDefault(false)
    }
    internal fun consume(card:Card,proof:String) = synchronized(lock) {
        check(authorized(card,proof)) { ERROR }
        invalidate(exact(card))
    }

    /** The caller must have a matching live Hackmera startup. A drive OR a
     * marker is enough to warn, but neither can retire a different card.
     * Preserve the original anonymous receipt after supersession. */
    fun retire(card:Card):Boolean = synchronized(lock) {
        val key=Key(card)
        val found=receipts().singleOrNull { key.matches(it.second) } ?: return@synchronized false
        if(found.second!=key.record || card.link!=null && key.link==null) return@synchronized false
        invalidate(key.record)
        val file=found.first
        val archived=File(directory,file.nameWithoutExtension+".confirmed")
        Files.move(file.toPath(),archived.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        true
    }
}
