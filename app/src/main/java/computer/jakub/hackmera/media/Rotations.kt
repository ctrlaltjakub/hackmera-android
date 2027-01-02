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

    private fun id(key:String)=key.toByteArray().sha256()
    private fun alias(from:String)=linked[from] ?: prefs.getString("photo:$from",null)
    private fun target(key:String)=id(key).let { alias(it) ?: it }

    private fun read(at:String)=turns[at] ?: prefs.getInt("rotation:$at",0)
    @Synchronized fun get(key:String)=read(target(key))

    @Synchronized fun recover(key:String,value:Int) {
        require(value in 0..3)
        val at=target(key)
        if(read(at)==value) return
        check(prefs.edit().putInt("rotation:$at",value).commit())
        turns[at]=value
    }

    @Synchronized fun rotate(key:String,partner:String?=null):Set<String> {
        val at=target(key)
        val n=(read(at)+1)%4
        val edit=prefs.edit()
        val other=partner?.let(::target) ?: prefs.getString("pairTurn:$at",null)
        if(partner!=null && other!=null)
            edit.putString("pairTurn:$at",other).putString("pairTurn:$other",at)
        for(photo in listOfNotNull(at,other)) {
            turns[photo]=n
            edit.putInt("rotation:$photo",n)
        }
        edit.apply()
        return listOfNotNull(at,other).toSet()
    }

    @Synchronized fun affected(key:String,changed:Set<String>)=target(key) in changed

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
                    val n=read(from)
                    turns[to]=n
                    prefs.edit().putInt("rotation:$to",n).apply()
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
