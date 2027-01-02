package computer.jakub.hackmera.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import computer.jakub.hackmera.camera.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

// Keep the card name short. The prefix only locates a candidate. The complete
// digest inside the marker identifies the unedited photo or video bytes.
private val identity=Regex("[0-9a-f]{64}")
private val marker=Regex("""DCIM/HMPRIV/[0-9A-F]{8}\.HMP""")
internal val Entry.privacyMarker get()=!directory && marker.matches(key)
internal fun privacyPath(hash:String):String {
    require(identity.matches(hash))
    return "DCIM/HMPRIV/${hash.take(8).uppercase()}.HMP"
}
internal fun privacyBytes(hash:String)="Hackmera NSFW 1 $hash\r\n".toByteArray()
private const val INVALID="Can’t verify the privacy marker. Check the card before sharing this file."

internal fun Drive.readPrivacy(file:Entry):String {
    check(file.privacyMarker && file.size in 1..128) { INVALID }
    val data=read(file,128)
    val hash=data.decodeToString().substringAfterLast(' ').trimEnd()
    check(identity.matches(hash) && file.key==privacyPath(hash) &&
        data.contentEquals(privacyBytes(hash))) { INVALID }
    return hash
}

/** Private marks outlive an import, deletion or a card swap. An unmarked
 * card can never revoke a phone mark. Reads for Compose use memory only. */
internal class PhotoPrivacy(private val folder:File) {
    private var phone by mutableStateOf<Set<String>?>(null)
    private var seen by mutableStateOf<Map<String,String?>>(emptyMap())

    @Synchronized fun load():Set<String> {
        phone?.let { return it }
        val names=if(folder.exists()) {
            check(Files.isDirectory(folder.toPath(),NOFOLLOW_LINKS))
            checkNotNull(folder.list()).filterTo(hashSetOf()) { identity.matches(it) }
        } else emptySet()
        phone=names
        return names
    }

    // Once a RAW moves to the phone its JPEG can stay on the camera. Keep
    // just the two content identities in private storage. A reused camera
    // number must never transfer a mark or authorize an unmark.
    private val pairs=File(folder,".moved")
    @Synchronized fun movedPartners():Map<String,Set<String>> = movedPhotoPartners(pairs)

    @Synchronized fun rememberPair(raw:String,jpeg:String) {
        require(identity.matches(raw) && identity.matches(jpeg))
        check(pairs.mkdirs() || Files.isDirectory(pairs.toPath(),NOFOLLOW_LINKS))
        val pair=File(pairs,"$raw-$jpeg")
        check(pair.createNewFile() || Files.isRegularFile(pair.toPath(),NOFOLLOW_LINKS))
        val both=setOf(raw,jpeg)
        if(load().any { it in both }) change(both,true)
    }

    // Only the exact private receipt can connect a missing RAW to a JPEG
    // still on the camera. Never infer the relationship from a file number.
    @Synchronized fun movedPair(raw:String,jpeg:String):Boolean {
        require(identity.matches(raw) && identity.matches(jpeg))
        val receipt=File(pairs,"$raw-$jpeg")
        return Files.isDirectory(folder.toPath(),NOFOLLOW_LINKS) &&
            Files.isDirectory(pairs.toPath(),NOFOLLOW_LINKS) &&
            Files.isRegularFile(receipt.toPath(),NOFOLLOW_LINKS) && Files.size(receipt.toPath())==0L
    }

    /** Expand protection only. Automatic deletion, recovery and clearing
     * privacy still apply exclusively to the user's reviewed originals. */
    @Synchronized fun includingMovedPartners(hashes:Set<String>):Set<String> {
        if(!pairs.exists()) return hashes
        check(Files.isDirectory(pairs.toPath(),NOFOLLOW_LINKS))
        val result=hashes.toMutableSet()
        for(name in checkNotNull(pairs.list())) {
            val raw=name.substringBefore('-')
            val jpeg=name.substringAfter('-')
            if(!identity.matches(raw) || !identity.matches(jpeg)) continue
            if(raw in hashes) result.add(jpeg)
            if(jpeg in hashes) result.add(raw)
        }
        return result
    }

    // A developed file can stay in Studio after the drive is disconnected.
    // Consult the mark every time, including after a change in Gallery.
    fun markedFrame(key:String):Boolean? {
        if(!key.startsWith("original:")) return false
        val hash=key.removePrefix("original:")
        return lookup(hash)
    }

    private fun lookup(hash:String,source:Card?=null):Boolean? {
        val known=phone ?: return null
        if(!identity.matches(hash)) return null
        if(hash in known) return true
        val path=privacyPath(hash)
        val marks=seen
        if(path !in marks && source?.index?.containsKey(path)!=true) return false
        return marks[path]?.let { it==hash }
    }

    fun marked(item:Item,rotationKey:String?=null):Boolean? {
        // An imported original keeps its privacy even if its extension changed.
        val hash=item.digest.ifEmpty { rotationKey?.removePrefix("original:").orEmpty() }
        // A poster contains just the beginning of a movie. Skip reading the
        // whole clip over USB only if neither device has any possible mark.
        if(item.type==MediaType.VIDEO && hash.isEmpty() && phone?.isEmpty()==true &&
            seen.isEmpty() && item.card?.files?.none { it.privacyMarker }==true) return false
        return lookup(hash,item.card)
    }

    fun canPublish(item:Item,allowNsfw:Boolean)=item.rollEligible &&
        identity.matches(item.digest) &&
        when(marked(item)) {
            null -> false
            true -> allowNsfw
            false -> true
        }

    // Load only the tiny metadata files. Never read every photograph at
    // connection time. A damaged marker leaves its thumbnail concealed.
    fun observe(card:Card,local:()->List<Item>) {
        val entries=card.files.filter { it.privacyMarker }
        val found=entries.associate { it.key to runCatching { card.drive.readPrivacy(it) }.getOrNull() }
        seen=found
        if(found.isEmpty()) return
        val hashes=includingMovedPartners(found.values.filterNotNull().toSet())
        val existing=local().mapNotNull { it.digest.takeIf(hashes::contains) }.toSet()
        if(existing.isNotEmpty()) change(existing,true)
    }

    /** Consult the actual source again before publishing a private import.
     * Includes ZIP restores and duplicate originals skipped by auto-import. */
    fun imported(card:Card,hash:String) {
        val entry=card.index[privacyPath(hash)] ?: return
        if(card.drive.readPrivacy(entry)==hash) change(setOf(hash),true)
    }

    fun file(hash:String):File {
        require(identity.matches(hash))
        return File(folder,hash)
    }

    @Synchronized fun change(hashes:Set<String>,marked:Boolean) {
        val known=load().toMutableSet()
        // Even if storage fills mid-operation, retain protection for the
        // entire selection in memory. Report failure so the user can retry.
        if(marked) known.addAll(hashes)
        try {
            for(hash in hashes) {
                val target=file(hash)
                val bytes=privacyBytes(hash)
                if(target.exists()) {
                    check(Files.isRegularFile(target.toPath(),NOFOLLOW_LINKS) &&
                        target.length()==bytes.size.toLong() && target.readBytes().contentEquals(bytes))
                    if(!marked) check(target.delete())
                } else if(marked) {
                    check(folder.mkdirs() || folder.isDirectory)
                    val temp=File.createTempFile(".mark-",".tmp",folder)
                    try {
                        FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
                        check(temp.readBytes().contentEquals(bytes) && temp.renameTo(target))
                    } finally { temp.delete() }
                }
                if(!marked) known.remove(hash)
            }
            if(!marked) seen=seen.filterValues { it !in hashes }
        } finally { phone=known }
    }
}
