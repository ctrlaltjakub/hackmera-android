package computer.jakub.hackmera.media

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.camera.hex
import computer.jakub.hackmera.camera.sha256
import java.io.InputStream
import java.security.MessageDigest

/** Hash the encoded original as it is decoded, before scaling or development.
 * A listing can be reused by an unrelated shot, even with the same timestamp.
 * InputStream's default skip reads through this wrapper and counts those bytes. */
internal fun <T> Item.readImage(decode:(InputStream)->T):Pair<T,String> = open().use { source ->
    val hash=MessageDigest.getInstance("SHA-256")
    var size=0L
    val stream=object:InputStream() {
        override fun read()=source.read().also { if(it>=0) { hash.update(it.toByte()); size++ } }
        override fun read(b:ByteArray,off:Int,len:Int)=source.read(b,off,len).also {
            if(it>0) { hash.update(b,off,it); size+=it }
        }
    }
    val image=decode(stream)
    // JPEG decoders can stop at the end marker before the stream ends.
    val tail=ByteArray(8192)
    while(true) {
        val n=stream.read(tail)
        if(n<0)break
        check(n!=0) { "The drive stopped responding." }
    }
    val actual=hash.digest().hex()
    check((file.size<0 || size==file.size) && (digest.isEmpty() || digest==actual)) {
        "This original changed. Reopen the gallery."
    }
    image to "original:$actual"
}

/** Only an unambiguous match carries an edit into another file. Never keep
 * a permanent relationship based on the camera's reusable file number. */
internal fun Item.partnerRotation(candidates:List<Item>):String? {
    val group=candidates.filter { it.group==this.group }
    val other=verifiedPairs(group)[key] ?: return null
    return other.readImage { Unit }.second
}

/** Keep edits with verified originals. Reading a card listing should not require
 * reading the full contents of every image. Associate a listing with its phone
 * original only after verifying a transfer, even if a number gets reused. */
internal class Rotations(private val prefs:SharedPreferences) {
    private val linked=mutableStateMapOf<String,String>()
    private val turns=mutableStateMapOf<String,Int>()
    private val cardTurns=mutableStateMapOf<String,Int>()
    private val hash=Regex("[0-9a-f]{64}")
    // ID -> full partner digest. A null value vetoes an ambiguous old link.
    private var moved=emptyMap<String,String?>()

    private fun id(key:String)=key.toByteArray().sha256()
    private fun original(digest:String)=id("original:$digest")
    private fun digest(key:String)=key.takeIf { it.startsWith("original:") }
        ?.removePrefix("original:")?.takeIf(hash::matches)
    private fun alias(from:String)=linked[from] ?: prefs.getString("photo:$from",null)
    private fun target(key:String)=id(key).let { if(key.startsWith("original:")) it else alias(it) ?: it }

    private fun read(at:String)=turns[at] ?: prefs.getInt("rotation:$at",cardTurns[at] ?: prefs.getInt("cardTurn:$at",0))
    @Synchronized fun get(key:String)=read(target(key))

    // One absolute value per original, including an explicit reset to zero.
    // Keep an inverse index for edits made directly on the card, even when
    // the original was never imported. Legacy IDs cannot be inverted and
    // must be matched against independently verified originals instead.
    private fun save(edit:SharedPreferences.Editor,at:String,value:Int,digest:String?,revision:Long) {
        turns[at]=value
        cardTurns.remove(at)
        edit.putInt("rotation:$at",value).putLong("turnRevision:$at",revision).remove("cardTurn:$at")
        if(digest!=null) edit.putString("turnDigest:$at",digest)
    }

    // A public JPEG without an orientation tag carries no edit. An explicit
    // zero in a verified .ROT backup, however, records a deliberate reset.
    fun recover(key:String,value:Int)=recoverValue(key,value,false)
    fun recoverArchive(key:String,value:Int)=recoverValue(key,value,true)

    @Synchronized private fun recoverValue(key:String,value:Int,archive:Boolean) {
        require(value in 0..3)
        val at=target(key)
        // An older gallery export can turn up during a retry or a reinstall.
        // It is a fallback, never evidence of a more recent user action.
        if(value==0 && !archive || prefs.contains("rotation:$at") || prefs.contains("cardTurn:$at")) return
        val edit=prefs.edit()
        save(edit,at,value,digest(key),0L)
        check(edit.commit())
    }

    @Synchronized fun rotate(key:String,partner:String?=null):Set<String> {
        val at=target(key)
        val n=(read(at)+1)%4
        val revision=prefs.getLong("turnRevision",0L)+1
        val edit=prefs.edit().putLong("turnRevision",revision)
        val other=when {
            partner!=null -> target(partner)
            at in moved -> moved[at]?.let(::original)
            else -> prefs.getString("pairTurn:$at",null)?.takeIf { prefs.getString("pairTurn:$it",null)==at }
        }
        if(partner!=null && other!=null)
            edit.putString("pairTurn:$at",other).putString("pairTurn:$other",at)
        save(edit,at,n,digest(key),revision)
        if(other!=null) save(edit,other,n,if(partner!=null) digest(partner) else moved[at],revision)
        edit.apply()
        return listOfNotNull(at,other).toSet()
    }

    @Synchronized fun affected(key:String,changed:Set<String>)=target(key) in changed

    // Before card markers, edits could outlive a camera-only picture without
    // storing its full digest. Only scan for these when Gallery is opened.
    // A migrated listing alias can't be an original ID.
    private fun unindexed():MutableSet<String> {
        val saved=prefs.all
        val missing=mutableSetOf<String>()
        for(name in saved.keys) if(name.startsWith("rotation:")) {
            val at=name.removePrefix("rotation:")
            if("turnDigest:$at" !in saved && "photo:$at" !in saved) missing+=at
        }
        return missing
    }

    fun needsCandidates(phone:List<Item>):Boolean {
        val missing=unindexed()
        for(item in phone) {
            if(missing.isEmpty()) return false
            if(item.type!=MediaType.VIDEO && hash.matches(item.digest)) missing.remove(original(item.digest))
        }
        return missing.isNotEmpty()
    }

    fun matchCandidates(candidates:Set<String>):Boolean {
        if(candidates.isEmpty()) return false
        val missing=unindexed()
        val edit=prefs.edit()
        var matched=false
        for(digest in candidates) {
            if(missing.isEmpty()) break
            if(!hash.matches(digest)) continue
            val at=original(digest)
            if(!missing.remove(at)) continue
            edit.putString("turnDigest:$at",digest)
            matched=true
        }
        if(matched) edit.apply()
        return matched
    }

    /** A snapshot for one sync attempt, keyed by original bytes. A successful
     * transfer to one card must not consume another card's pending edits.
     * Replaying the same snapshot is harmless when the marker already agrees. */
    fun forCard(phone:List<Item>,candidates:Set<String> = emptySet()):Map<String,Int> {
        val snapshot=prefs.all
        if(snapshot.keys.none { it.startsWith("rotation:") }) return emptyMap()
        val result=mutableMapOf<String,Int>()
        fun include(digest:String) {
            if(digest in result || !hash.matches(digest)) return
            val angle=snapshot["rotation:"+original(digest)] as? Int ?: return
            if(angle in 0..3) result[digest]=angle
        }
        for((name,value) in snapshot) if(name.startsWith("turnDigest:") && value is String) include(value)
        for(item in phone) if(item.type!=MediaType.VIDEO) include(item.digest)
        candidates.forEach(::include)
        return result
    }

    /** A card may refresh a previous card angle. It cannot revoke an explicit
     * phone edit, and its own markers are never queued as local changes. */
    @Synchronized fun adoptCard(edits:Map<String,Int>):Set<String> {
        require(edits.all { (digest,value) -> hash.matches(digest) && value in 0..3 })
        val changed=mutableSetOf<String>()
        val edit=prefs.edit()
        fun adopt(at:String,angle:Int) {
            if(prefs.contains("rotation:$at")) return
            if(read(at)!=angle) changed+=at
            if(!prefs.contains("cardTurn:$at") || read(at)!=angle) {
                edit.putInt("cardTurn:$at",angle)
                cardTurns[at]=angle
            }
        }
        for((digest,angle) in edits) {
            val at=original(digest)
            adopt(at,angle)
            val other=moved[at] ?: continue
            if(other !in edits && !prefs.contains("rotation:$at")) adopt(original(other),angle)
        }
        edit.apply()
        return changed
    }

    /** Run on an I/O thread after loading or moving RAW files. Only a
     * unique receipt for both original files can join a split pair. */
    fun linkMoved(privacy:PhotoPrivacy):Set<String> {
        val seen=privacy.movedPartners()
        val links=seen.entries.associate { (digest,others) ->
            original(digest) to others.singleOrNull()?.takeIf {
                it!=digest && seen[it]?.singleOrNull()==digest
            }
        }
        val changed=mutableSetOf<String>()
        synchronized(this) {
            moved=links
            val edit=prefs.edit()
            for((at,partner) in links) {
                if(partner==null) continue
                val other=original(partner)
                val angle=read(at)
                if(prefs.contains("rotation:$at")) {
                    // A turn can precede this scan. Preserve the latest choice
                    // across restart without guessing from a camera timestamp.
                    val revision=prefs.getLong("turnRevision:$at",0L)
                    if(prefs.contains("rotation:$other") &&
                        prefs.getLong("turnRevision:$other",0L)>=revision) continue
                    if(read(other)!=angle) changed+=other
                    save(edit,other,angle,partner,revision)
                } else if(prefs.contains("cardTurn:$at") && !prefs.contains("rotation:$other") &&
                    !prefs.contains("cardTurn:$other")) {
                    if(read(other)!=angle) changed+=other
                    cardTurns[other]=angle
                    edit.putInt("cardTurn:$other",angle)
                }
            }
            edit.apply()
        }
        return changed
    }

    /** Batch the preference writes for an import. Only verified pairs enter the
     * batch. Gallery exports in the same import can use each edit immediately. */
    inner class Transfers {
        private var changes:SharedPreferences.Editor?=null
        private fun edit()=changes ?: prefs.edit().also { changes=it }

        fun verified(camera:Item,phone:Item) {
            if(camera.type==MediaType.VIDEO || camera.type!=phone.type ||
                camera.file.size!=phone.file.size || phone.digest.isEmpty()) return
            val from=id(camera.listingKey)
            val to=id(phone.rotationKey)
            synchronized(this@Rotations) {
                val previous=alias(from)
                if(previous==to)return
                // Carry a camera edit across its first import. A reused card
                // number must never move a previous photo's edit to a new one.
                if(previous==null && prefs.contains("rotation:$from") &&
                    !prefs.contains("rotation:$to") && !turns.containsKey(to)) {
                    val now=prefs.edit()
                    save(now,to,read(from),digest(phone.rotationKey),prefs.getLong("turnRevision:$from",0L))
                    now.apply()
                }
                linked[from]=to
                edit().putString("photo:$from",to)
            }
        }

        fun flush() {
            changes?.apply()
            changes=null
        }
    }

    /** Before verified copies had their own keys, phone and card used the same
     * listing. Retain an existing edit only when it has a single owner. */
    @Synchronized fun migrate(items:List<Item>) {
        if(prefs.getBoolean("photo-rotations-upgraded",false)) return
        val pending=Transfers()
        val candidates=items.filter { it.type!=MediaType.VIDEO && it.digest.isNotEmpty() &&
            prefs.contains("rotation:"+id(it.listingKey)) }
        for(group in candidates.groupBy { it.listingKey }.values) {
            val item=group.singleOrNull() ?: continue
            if(alias(id(item.listingKey))==null) pending.verified(item,item)
        }
        pending.flush()
        prefs.edit().putBoolean("photo-rotations-upgraded",true).apply()
    }
}
