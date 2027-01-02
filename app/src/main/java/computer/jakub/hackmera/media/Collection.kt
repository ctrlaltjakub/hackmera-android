package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import org.json.JSONObject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException

internal val returnPath=Regex("""(?i)(?:DCIM/PICT\d{4}\.jpe?g|RAW/PICT\d{4}\.(?:DNG|R10|RF16|RAW|BIN)|(?:VIDEO|DCIM)/(?:VID|MOV|MOVI|PICT)\d{4}\.(?:avi|mp4|mov))""")

// v008 indexes photos and movies by the same four digits. A matching
// number reserves a slot for return, but never proves the files are related.
private val numberedBase=Regex("""(?:PICT|MOVI?|VID)([0-9]{4})""")
internal val Entry.cameraNumber:Int? get()=numberedBase.matchEntire(base)?.groupValues?.get(1)?.toInt()

// Both camera writers generate this exact short JPEG name. The gallery
// also accepts root, nested and renamed photos, none of which own its HMR.
private val captureOwner=Regex("""DCIM/PICT[0-9]{4}\.JPG""")
private val Entry.capturePath:String? get()=if(captureOwner.matches(key)) "HMETA/$base.HMR" else null
private fun File.readCapture():ByteArray? {
    if(!isFile || length()!=100L) return null
    return inputStream().use { it.prefix(101) }.takeIf { it.size==100 }
}

/** A phone copy retains exact original bytes, camera path and timestamp. Public originals are read through a verified, reversible metadata patch. */
data class Item(val file: Entry, val card: Card?=null, val local: File?=null,
                val record: Entry?=null, val source: String="", val digest: String="",
                internal val recordDigest:String="") {
    val type=checkNotNull(file.type)
    val key=source+"|"+file.key+"|"+file.size+"|"+file.modified+"|"+digest
    val isInternal=file.key.startsWith("SPIDCIM/")
    val canReturnToCard get()=local!=null && card==null && returnPath.matches(file.path)
    val group=source+"|"+(if(isInternal)"internal" else if(type==MediaType.VIDEO)"movie" else "picture")+"|"+file.base
    internal val listingKey=source+"|"+file.key+"|"+file.size+"|"+file.modified
    val rotationKey=if(digest.isEmpty()) listingKey else "original:$digest"
    fun open(): InputStream = if(local!=null) local.openPayload(file.size) else requireNotNull(card).drive.open(file)
    internal fun captureBytes(): ByteArray? {
        val path=file.capturePath ?: return null
        return when {
            card!=null && record!=null && record.key==path && !record.directory && record.size==100L -> card.drive.read(record,100)
            local!=null && recordDigest.isNotEmpty() -> File(local.parentFile,"shot.hmr").readCapture()
                ?.takeIf { it.sha256()==recordDigest }
            else -> null
        }
    }
    fun shot(): Capture? = captureBytes()?.let { Capture.fromRecord(it,file.size) }
}

internal fun Card.mediaItem(file:Entry,source:String):Item {
    val record=file.capturePath?.let(index::get)?.takeIf { !it.directory && it.size==100L }
    return Item(file,card=this,record=record,source=source)
}

fun Card.items(): List<Item> {
    val source=(link?:drive.id).toByteArray().sha256()
    return media.map { mediaItem(it,source) }
}

// A failed multi-file operation may have published earlier originals. A
// read-only refresh can show them without retiring a prior restore warning
// or applying new settings from a different card.
internal fun Card.afterInterruptedReturn(releases:ReleaseIndex):Card? {
    val now=inspect(drive,releases)
    if(!now.writable || now.settingsFingerprint()!=settingsFingerprint())return null
    if(now.index==index)return null
    return now.copy(afterRestore=afterRestore)
}

class Collection(internal val folder: File) {
    internal val privacy=PhotoPrivacy(File(folder,".privacy"))

    // Update only the digest. Preserve the original timestamp, source and
    // gallery receipts when a later import supplies missing capture settings.
    @Synchronized private fun pinRecord(dir:File,digest:String) {
        val receipt=File(dir,"item.json")
        val data=JSONObject(receipt.readText())
        val previous=data.optString("recordDigest")
        if(previous==digest) return
        require(previous.isEmpty()) { "The phone’s capture settings changed." }
        val bytes=data.put("recordDigest",digest).toString().toByteArray()
        val tmp=File.createTempFile(".receipt-",".tmp",dir)
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            check(tmp.readBytes().contentEquals(bytes))
            Files.move(tmp.toPath(),receipt.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    private fun storedItem(dir:File,migrate:Boolean=true):Item {
        val receipt=File(dir,"item.json")
        require(receipt.length() in 1..8192)
        val j=JSONObject(receipt.readText())
        val path=j.getString("path")
        path.split('/').forEach { it.checkedName() }
        val data=File(dir,"original")
        val size=j.getLong("size")
        require(data.isFile && (data.length()==size || PhonePayload.read(data,size)?.digest==j.getString("digest")))
        val file=Entry(path,dir.name,size,j.getLong("modified"))
        val owner=file.capturePath
        val sidecar=File(dir,"shot.hmr")
        val pin=when {
            owner==null -> ""
            j.has("recordDigest") -> j.getString("recordDigest")
            // Earlier phone copies had no independent fingerprint. Trust only
            // an intact legacy record for this JPEG size, then pin it once.
            else -> try {
                sidecar.readCapture()?.takeIf { Capture.fromRecord(it,file.size)!=null }?.sha256()
                    ?.also { if(migrate) pinRecord(dir,it) }.orEmpty()
            } catch(_:IOException) { "" } // Keep the original accessible.
        }
        val record=if(owner!=null && pin.isNotEmpty() && sidecar.length()==100L)
            Entry(owner,sidecar.name,100,sidecar.lastModified()) else null
        return Item(file,local=data,record=record,source=j.getString("source"),digest=j.getString("digest"),recordDigest=pin)
    }

    private fun Item.checkStoredRecord() {
        if(file.capturePath==null) return
        val present=File(checkNotNull(local).parentFile,"shot.hmr").exists()
        require(if(recordDigest.isEmpty()) !present else shot()!=null) {
            "The phone’s capture settings for ${file.name} are missing or changed. Check the original before copying."
        }
    }

    /** A RAW move needs a readable, indexed private original right up to
     * the card deletion. A stale digest or a loose file is not a backup. */
    internal fun confirmRaw(item:Item,hash:String,active:()->Unit) {
        check(item.card==null && item.type==MediaType.RAW && item.digest==hash &&
            item.record==null && item.recordDigest.isEmpty() && item.file.size in 1..Raw.MAX.toLong())
        val proof=deletionTarget(item,active)
        check(proof.digest==hash && storedItem(checkNotNull(item.local?.parentFile),migrate=false)==item) {
            "The phone copy changed. Keep the RAW on the camera."
        }
    }

    fun scan(): List<Item> = scan(migrate=true)

    // Deletion review must not write even a legacy receipt before consent.
    internal fun scan(migrate:Boolean):List<Item> = folder.listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith('.') && !Files.isSymbolicLink(it.toPath()) }
        .mapNotNull { dir -> runCatching { storedItem(dir,migrate) }.getOrNull() }
        .sortedByDescending { it.file.modified }

    // Publish in scan order, including when the initial scan overlaps an
    // import. Each original is committed independently before the next one.
    private val scans=Mutex()
    internal suspend fun rescan(publish:suspend (List<Item>)->Unit) =
        scans.withLock { publish(scan()) }

    internal suspend fun <T> importing(publish:suspend (List<Item>)->Unit,work:suspend ()->T):T {
        try {
            return work()
        } finally {
            // Cancellation can leave verified originals from the start of the batch.
            withContext(NonCancellable) { rescan(publish) }
        }
    }

    fun checkSpace(bytes:Long) {
        check(folder.mkdirs() || folder.isDirectory)
        require(bytes>=0 && folder.usableSpace>=bytes+8L*1024*1024) { "Free some space on this phone before importing." }
    }

    internal data class ImportReport(val verified:Int,val empty:Int,val example:String?,val unshared:Int) {
        val summary get()=buildString {
            append(when(verified) {
                0 -> "No originals were imported."
                1 -> "Verified 1 original on your phone."
                else -> "Verified $verified originals on your phone."
            })
            if(empty==1) append(" Skipped 1 empty file ($example).")
            if(empty>1) append(" Skipped $empty empty files, including $example.")
            if(unshared>0) append(" $unshared couldn’t be added to your public gallery.")
        }
    }

    /** Direct card imports can contain empty captures after an interrupted recording.
     * Only skip a confirmed empty file. Never count an incomplete transfer as a skip. */
    internal suspend fun importCard(items:List<Item>,publish:((Item)->Unit)?=null,
                                    verified:(Item,Item)->Unit={_,_->},progress:(Float)->Unit={}):ImportReport {
        require(items.isNotEmpty() && items.all { it.card!=null })
        val size=items.sumOf { it.file.size.coerceAtLeast(0) }
        if(size>0) checkSpace(size)
        var copied=0
        var empty=0
        var example:String?=null
        var unshared=0
        for((i,source) in items.withIndex()) {
            currentCoroutineContext().ensureActive()
            if(source.file.size==0L) {
                check(source.open().use { it.read()==-1 }) { "The camera file changed. Refresh the drive before importing." }
                empty++
                if(example==null) example=source.file.name.take(64)
            } else {
                val job=currentCoroutineContext()
                val saved=import(source,checkActive={ job.ensureActive() })
                copied++
                verified(source,saved)
                currentCoroutineContext().ensureActive()
                try { publish?.invoke(saved) }
                catch(e:CancellationException) { throw e }
                catch(_:Exception) { unshared++ }
            }
            progress((i+1f)/items.size)
        }
        return ImportReport(copied,empty,example,unshared)
    }

    fun import(item: Item,expected:String?=null,recordHash:String?=null,checkActive:()->Unit={}): Item {
        checkActive()
        require(item.card!=null && item.file.size>0) { "The original isn't available." }
        return store(item,expected,recordHash,checkActive,item::open)
    }

    internal fun store(item:Item,expected:String?,recordHash:String?,checkActive:()->Unit,
                       open:()->InputStream):Item {
        check(folder.mkdirs() || folder.isDirectory)
        val pending=File(folder,".import-"+UUID.randomUUID())
        check(pending.mkdir())
        try {
            val data=File(pending,"original")
            val hash=open().use { src ->
                FileOutputStream(data).use { out ->
                    transfer(src,out,item.file.size) { checkActive() }.also { out.fd.sync() }
                }
            }
            require(expected==null || expected==hash) { "The original changed during import." }
            require(data.inputStream().use { transfer(it,null,item.file.size) { checkActive() } }==hash)
            checkActive()
            item.card?.let { privacy.imported(it,hash) }
            val staged=File(pending,"shot.hmr")
            val capture=item.captureBytes()?.also {
                require(recordHash==null || it.sha256()==recordHash) { "The capture settings changed during import." }
            }?.takeIf { Capture.fromRecord(it,item.file.size)!=null }
            val pin=capture?.sha256().orEmpty()
            if(capture!=null) {
                FileOutputStream(staged).use { it.write(capture); it.fd.sync() }
                check(staged.readCapture()?.sha256()==pin) { "Couldn’t verify the capture settings." }
            }
            val receipt=JSONObject().put("path",item.file.path).put("size",item.file.size)
                .put("modified",item.file.modified).put("source",item.source).put("digest",hash)
                .put("recordDigest",pin)
            FileOutputStream(File(pending,"item.json")).use { it.write(receipt.toString().toByteArray());it.fd.sync() }
            checkActive()
            val dest=File(folder,(item.source+item.file.key+hash).toByteArray().sha256())
            if(!dest.exists()) {
                check(pending.renameTo(dest))
                return storedItem(dest)
            }
            // A JPEG may have been imported before its capture settings became
            // available. Complete that copy without replacing a different record.
            val stored=storedItem(dest)
            require(stored.source==item.source && stored.file.key==item.file.key && stored.digest==hash &&
                stored.open().use { transfer(it,null,item.file.size) { checkActive() } }==hash) {
                "A phone copy needs review. The camera original is safe."
            }
            checkActive()
            if(capture!=null) {
                val existing=File(dest,"shot.hmr")
                require((stored.recordDigest.isEmpty() || stored.recordDigest==pin) &&
                    (!existing.exists() || capture.contentEquals(existing.readCapture()))) {
                    "Conflicting capture settings for ${item.file.name}. The previous copy was kept."
                }
                if(!existing.exists()) check(staged.renameTo(existing))
                if(stored.recordDigest.isEmpty()) pinRecord(dest,pin)
            }
            return (if(capture!=null && stored.record==null) storedItem(dest) else stored)
                .also { it.checkStoredRecord() }
        } finally { pending.deleteRecursively() }
    }

    // A companion already on the camera has no phone source. It can guard
    // a return, but can never be passed to copy() as a writable part.
    private open class Expected(val path:String,val size:Long,val hash:String) {
        val key=path.uppercase(java.util.Locale.ROOT)
        val base=key.substringAfterLast('/').substringBeforeLast('.')
    }

    private class Part(path:String,val source:File,size:Long,hash:String):Expected(path,size,hash) {

        // Verify the private original again, including bytes after the point
        // where the transfer was canceled. Never buffer a movie in memory.
        fun verifiedPrefix(length:Long):String {
            check(length in 1..size)
            val prefix=MessageDigest.getInstance("SHA-256")
            val full=MessageDigest.getInstance("SHA-256")
            val block=ByteArray(128*1024)
            var seen=0L
            source.openPayload(size).use { input ->
                while(true) {
                    val n=input.read(block)
                    if(n<0) break
                    check(n>0 && seen+n<=size)
                    full.update(block,0,n)
                    if(seen<length) prefix.update(block,0,minOf(length-seen,n.toLong()).toInt())
                    seen+=n
                }
            }
            check(seen==size && full.digest().hex()==hash)
            return prefix.digest().hex()
        }
    }

    /** Ownership lasts only for this call. Never scan for old temporary files. */
    private class ReturnBatch(card:Card,private val releases:ReleaseIndex) {
        private val drive=card.drive
        private val fingerprint=card.settingsFingerprint()
        private val known=card.index.toMutableMap()
        private val tokens=known.values.mapTo(hashSetOf()) { it.token }

        // A provider can reuse a folder URI while a large file is being read.
        // Match the link, software, permissions and inventory again before each
        // write and publication. Only our temporary file may be new.
        fun verify(temp:Entry?=null,written:Long=0):Entry? {
            val now=inspect(drive,releases)
            val changed="The camera or files changed. Check the drive before copying again."
            check(now.writable && now.settingsFingerprint()==fingerprint) { changed }
            check(now.index.size==known.size+(if(temp==null) 0 else 1) && known.all { (key,prior) ->
                val entry=now.index[key]
                // Creating a child can change its parent directory's timestamp.
                if(prior.directory) entry!=null && entry.directory &&
                    entry.path==prior.path && entry.token==prior.token
                else entry==prior
            }) { changed }
            if(temp==null) return null
            val file=checkNotNull(now.index[temp.key]) { changed }
            check(!file.directory && file.path==temp.path && file.token==temp.token && file.size==written) { changed }
            return file
        }

        private fun discard(part:Part,temp:Entry,written:Long) {
            val file=checkNotNull(verify(temp,written))
            val expected=part.verifiedPrefix(written)
            check(drive.open(file).use { transfer(it,null,written) }==expected)
            check(verify(temp,written)==file)
            drive.delete(file)
        }

        fun recheck(part:Expected,checkActive:()->Unit) {
            checkActive()
            val file=known.getValue(part.key)
            check(drive.open(file).use { transfer(it,null,part.size) { checkActive() } }==part.hash) {
                "The camera copy of ${file.name} changed. Check the drive before copying again."
            }
        }

        private fun directory(path:String):Entry {
            val parent=if('/' in path) directory(path.substringBeforeLast('/')) else null
            val name=path.substringAfterLast('/')
            val dir=drive.lookup(parent,name) ?: run {
                check(path.uppercase() !in known)
                drive.create(parent,name,true).also {
                    check(it.path.equals(path,true) && tokens.add(it.token))
                    known[it.key]=it
                }
            }
            check(dir.directory && dir.path.equals(path,true) && dir.token.isNotBlank() &&
                known[dir.key]?.token==dir.token)
            return dir
        }

        fun marker(hash:String,source:File,marked:Boolean,checkActive:()->Unit):Boolean {
            val path=privacyPath(hash)
            val entry=known[path]
            if(entry==null) {
                if(!marked) return false
                val data=privacyBytes(hash)
                copy(Part(path,source,data.size.toLong(),data.sha256()),emptyList(),checkActive)
                return true
            }
            checkActive()
            verify()
            check(drive.readPrivacy(entry)==hash) {
                "Another file uses this privacy marker. No marker was replaced."
            }
            if(marked) return false
            // Unmark only our exact companion, never an image or HMR record.
            checkActive()
            drive.delete(entry)
            known.remove(path)
            verify()
            return true
        }

        fun copy(part:Part,shot:List<Expected>,checkActive:()->Unit,priorTurn:CardTurn?=null) {
            checkActive()
            verify()
            checkActive()
            val dir=directory(part.path.substringBeforeLast('/'))
            val name=part.path.substringAfterLast('/')
            val previous=drive.lookup(dir,name)
            if(priorTurn==null) check(previous==null)
            else check(previous!=null && previous==known[part.key] && previous.rotationMarker &&
                previous.size==52L && known.values.count { it.token==previous.token }==1 &&
                (drive !is AndroidDrive || drive.removableFile(previous)))
            val tmpName="HM"+UUID.randomUUID().toString().take(6)+".TMP"
            check(drive.lookup(dir,tmpName)==null)
            val temp=drive.create(dir,tmpName)
            check(temp.path==dir.path+"/"+tmpName && !temp.directory && temp.size==0L &&
                temp.token.isNotBlank() && temp.key !in known && temp.token !in tokens)
            var written=0L
            var canceled:CancellationException?=null
            fun checkpoint() {
                try { checkActive() } catch(e:CancellationException) { canceled=e;throw e }
            }
            try {
                drive.writeNew(temp) { out ->
                    val actual=part.source.openPayload(part.size).use { input ->
                        transfer(input,out,part.size) { written+=it;checkpoint() }
                    }
                    check(actual==part.hash) { "The phone copy changed." }
                }
                check(drive.open(temp).use { transfer(it,null,part.size) { checkpoint() } }==part.hash) {
                    "Copy failed verification."
                }
                checkpoint()
                // The card can reuse a filename, length and timestamp. Check
                // only this shot's existing companions before adding a file.
                for(other in shot) if(other.key in known) recheck(other,::checkpoint)
                verify(temp,part.size)
                checkpoint()
            } catch(e:CancellationException) {
                // A failed provider operation or a failed close leaves the
                // disposition uncertain. Never attempt cleanup in those cases.
                if(e===canceled && e.suppressed.isEmpty()) {
                    try { discard(part,temp,written) } catch(_:Exception) { /* Leave uncertain files alone. */ }
                }
                throw e
            }
            // Only a verified HRT1 marker can be replaced. The new copy and
            // its associated JPEG have both been checked before this point.
            if(previous!=null) {
                check(drive.read(previous,52).contentEquals(checkNotNull(priorTurn).bytes()))
                checkpoint()
                drive.delete(previous)
                known.remove(previous.key)
                verify(temp,part.size)
            }
            // Once rename starts, only verify. A canceled operation may
            // already have published a complete, usable original.
            val saved=drive.rename(temp,name)
            check(drive.open(saved).use { transfer(it,null,part.size) }==part.hash) { "Copy failed verification." }
            known[saved.key]=saved
            tokens.add(saved.token)
            checkActive()
        }
    }

    internal fun writeTurns(card:Card,changes:List<TurnChange>,releases:ReleaseIndex,active:()->Unit) {
        if(changes.isEmpty()) return
        val batch=ReturnBatch(card,releases)
        check(folder.mkdirs() || folder.isDirectory)
        for((photo,previous,desired) in changes) {
            active()
            check(card.index[photo.key]==photo && photo.capturePath!=null && photo.size==desired.size)
            val path="HMETA/${photo.base}.ROT"
            val bytes=desired.bytes()
            val file=File.createTempFile(".turn-",".tmp",folder)
            try {
                file.writeBytes(bytes)
                batch.copy(Part(path,file,bytes.size.toLong(),bytes.sha256()),
                    listOf(Expected(photo.path,photo.size,desired.digest)),active,previous)
            } finally { file.delete() }
        }
        batch.verify()
    }

    /** A mark takes effect on the phone first. Clearing a mark reverses the
     * order so a failed card operation cannot expose the phone copy. */
    internal fun changePrivacy(items:List<Item>,card:Card?,marked:Boolean,releases:ReleaseIndex,
                               onMarked:(Set<String>)->Unit={},checkActive:()->Unit={}):Int {
        require(items.isNotEmpty() && items.all { (it.card==null || it.card===card) &&
            it.file.size>0 })
        val batch=card?.let { ReturnBatch(it,releases) }
        batch?.verify()
        val hashes=privacyHashes(items,checkActive)
        checkActive()
        val protection=if(marked) privacy.includingMovedPartners(hashes.keys) else emptySet()
        if(marked) {
            privacy.change(protection,true)
            onMarked(protection)
        }
        val matched=if(card!=null && batch!=null)
            writePrivacy(card,batch,hashes,protection,marked,checkActive) else 0
        checkActive()
        if(!marked) privacy.change(hashes.keys,false)
        return matched
    }

    /** Reconcile existing phone marks after a disconnected edit. No image
     * transfers, unmarks or withdrawals of shared copies are authorized. */
    internal fun syncPrivacy(items:List<Item>,card:Card,releases:ReleaseIndex,checkActive:()->Unit={}):Int {
        require(card.writable && items.isNotEmpty() && items.all {
            it.card==null && it.local!=null && it.file.size>0 && it.digest.isNotEmpty()
        })
        checkActive()
        val batch=ReturnBatch(card,releases)
        batch.verify()
        val hashes=privacyHashes(items,checkActive)
        val marked=privacy.load()
        check(marked.containsAll(hashes.keys)) { "Privacy changed. Review the selected files again." }
        val protection=privacy.includingMovedPartners(hashes.keys).intersect(marked)
        return writePrivacy(card,batch,hashes,protection,true,checkActive)
    }

    private fun privacyHashes(items:List<Item>,checkActive:()->Unit):Map<String,Item> {
        return items.associate { item ->
            checkActive()
            item.card?.let { check(it.index[item.file.key]==item.file) }
            val digest=item.open().use { transfer(it,null,item.file.size) { checkActive() } }
            check(item.digest.isEmpty() || item.digest==digest) { "A file changed. Reopen Gallery." }
            digest to item
        }
    }

    // An automatic move leaves the RAW's marker on the card. Only an
    // explicit unmark of that private RAW can clear it. Require the same
    // source, an empty slot and the exact JPEG recorded during the move.
    private fun movedRawMarker(card:Card,item:Item,hash:String,checkActive:()->Unit):Boolean {
        if(item.type!=MediaType.RAW || !item.canReturnToCard || item.file.key in card.index ||
            privacyPath(hash) !in card.index) return false
        if(listOfNotNull(card.drive.id,card.link).none { it.toByteArray().sha256()==item.source }) return false
        val jpeg=card.index["DCIM/${item.file.base}.JPG"] ?: return false
        if(jpeg.type!=MediaType.PHOTO || jpeg.size<=0) return false
        val partner=card.drive.open(jpeg).use { transfer(it,null,jpeg.size) { checkActive() } }
        if(!privacy.movedPair(hash,partner)) return false
        confirmRaw(item,hash,checkActive)
        return true
    }

    private fun writePrivacy(card:Card,batch:ReturnBatch,hashes:Map<String,Item>,protection:Set<String>,
                             marked:Boolean,checkActive:()->Unit):Int {
        var matched=0
        val bySize=card.media.groupBy { it.type to it.size }
        val checked=hashMapOf<String,String>()
        fun matches(entry:Entry,hash:String):Boolean {
            checkActive()
            return checked.getOrPut(entry.key) {
                card.drive.open(entry).use { transfer(it,null,entry.size) { checkActive() } }
            }==hash
        }
        for((hash,item) in hashes) {
            checkActive()
            if(item.card==null) {
                // A verified original may be numbered differently on the other device.
                val preferred=card.index[item.file.key]
                val present=(preferred!=null && preferred.type==item.type && preferred.size==item.file.size &&
                    matches(preferred,hash)) || bySize[item.type to item.file.size].orEmpty().any { matches(it,hash) }
                if(!present && (marked || !movedRawMarker(card,item,hash,checkActive))) continue
            }
            batch.marker(hash,privacy.file(hash),marked,checkActive)
            matched++
        }
        // After a move the partner may be the only original left on
        // this card. Use its number only to narrow the candidates.
        val partners=protection-hashes.keys
        if(partners.isNotEmpty()) {
            val numbers=hashes.values.mapTo(hashSetOf()) { it.file.base }
            for(file in card.media) {
                if(file.base !in numbers || file.type==MediaType.VIDEO || file.size<=0 ||
                    !returnPath.matches(file.path)) continue
                checkActive()
                val hash=card.drive.open(file).use { transfer(it,null,file.size) { checkActive() } }
                if(hash !in partners) continue
                batch.marker(hash,privacy.file(hash),true,checkActive)
                matched++
            }
        }
        batch.verify()
        return matched
    }

    // Automatic RAW moves can leave both the JPEG and its capture record
    // exclusively on the camera. A shared file number is never sufficient.
    private fun movedCompanions(card:Card,raw:Item,active:()->Unit):List<Expected> {
        val jpeg=card.index["DCIM/${raw.file.base}.JPG"] ?: return emptyList()
        // GallerySources preserves the drive ID for pre-link originals.
        if(jpeg.type!=MediaType.PHOTO || jpeg.size<=0 ||
            listOfNotNull(card.drive.id,card.link).none { it.toByteArray().sha256()==raw.source }) return emptyList()
        val hash=card.drive.open(jpeg).use { transfer(it,null,jpeg.size) { active() } }
        if(!privacy.movedPair(raw.digest,hash)) return emptyList()
        confirmRaw(raw,raw.digest,active)
        val photo=card.mediaItem(jpeg,raw.source)
        val guards=mutableListOf(Expected(jpeg.path,jpeg.size,hash))
        val record=card.index[jpeg.capturePath]
        if(record!=null) {
            val data=photo.captureBytes() ?: return emptyList()
            val shot=Capture.fromRecord(data,jpeg.size) ?: return emptyList()
            if(!shot.withRaw || shot.target!=BuildFamily.EARLY) return emptyList()
            guards.add(Expected(record.path,record.size,data.sha256()))
        }
        if(verifiedPairs(listOf(raw,photo),active)[raw.key]!=photo) return emptyList()
        return guards
    }

    /** Return a missing original only. Companion sidecars travel with the JPEG. No firmware path can enter. */
    fun returnTo(card: Card, items: List<Item>, releases: ReleaseIndex,
                 checkActive:()->Unit={}):Int {
        require(items.isNotEmpty() && card.writable) { "Choose a writable camera card without a pending update." }
        val fresh=inspect(card.drive,releases)
        require(fresh.writable && fresh.settingsFingerprint()==card.settingsFingerprint() &&
            fresh.media.associateBy { it.key }==card.media.associateBy { it.key }) {
            "The drive changed. Check it first."
        }
        val batch=ReturnBatch(fresh,releases)
        val parts=mutableListOf<Part>()
        for (item in items) {
            checkActive()
            require(item.local!=null && item.canReturnToCard) {
                "Only original camera files with their original numbering can go back."
            }
            require(item.open().use { transfer(it,null,item.file.size) { checkActive() } }==item.digest)
            parts.add(Part(item.file.path,item.local,item.file.size,item.digest))
            item.checkStoredRecord()
            if(item.recordDigest.isNotEmpty()) {
                val f=File(item.local.parentFile,"shot.hmr")
                parts.add(Part(checkNotNull(item.file.capturePath),f,100L,item.recordDigest))
            }
        }
        val shots=items.groupBy { requireNotNull(it.file.cameraNumber) }
        for(group in shots.values) {
            checkActive()
            require(singleReturnShot(group)) {
                "Conflicting originals for ${group.first().file.base}. Select one shot and its matching RAW. Nothing was copied."
            }
        }
        val drive=fresh.drive
        // Preflight every conflict before creating anything. An identical
        // earlier copy or one completed part of a pair is safe to resume.
        val guards=shots.values.mapNotNull { it.singleOrNull() }
            .filter { it.type==MediaType.RAW }.flatMap { movedCompanions(fresh,it,checkActive) }
        val expected=(parts+guards).associateBy { it.key }
        val done=hashSetOf<String>()
        for(other in fresh.files) {
            if(other.cameraNumber !in shots || other.key.startsWith("SPIDCIM/") ||
                (other.type==null && other.ext!="HMR")) continue
            checkActive()
            val proposed=expected[other.key]
            require(proposed!=null && proposed.size==other.size &&
                drive.open(other).use { transfer(it,null,other.size) { checkActive() } }==proposed.hash) {
                "Number ${other.base} is already in use for a different file. Nothing was replaced."
            }
            done.add(other.key)
        }
        val missing=parts.filter { it.key !in done }
        val privateHashes=items.map { it.digest }.toSet().filter { hash ->
            privacy.imported(fresh,hash)
            hash in privacy.load()
        }
        val size=missing.sumOf { it.size }
        val markers=privateHashes.count { privacyPath(it) !in fresh.index }
        require((fresh.freeBytes ?: Long.MAX_VALUE)>=size+(missing.size+markers)*65536L) { "Not enough space on the card." }
        // Publish the protection before any original, even when resuming an
        // interrupted copy or a previous transfer skipped identical photos.
        for(hash in privateHashes) batch.marker(hash,privacy.file(hash),true,checkActive)
        // Each validated shot contains at most one JPEG, RAW and record.
        val byShot=expected.values.groupBy { it.base }
        for(part in missing.sortedBy { it.path.startsWith("DCIM/",true) })
            batch.copy(part,byShot.getValue(part.base),checkActive)
        // New files already passed a full read after rename. Only skipped
        // originals still depend on a match made before the transfer.
        for(key in done) batch.recheck(expected.getValue(key),checkActive)
        checkActive()
        batch.verify()
        return missing.size+markers
    }
}
