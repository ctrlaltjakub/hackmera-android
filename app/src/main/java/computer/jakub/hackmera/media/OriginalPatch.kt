package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.hex
import computer.jakub.hackmera.camera.prefix
import org.json.JSONObject
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Base64

/** EXIF edits can change the length of the JPEG header. Retain the camera
 * header only, with the position at which the shared file becomes identical.
 * Unchanged JPEGs and movies have an empty header and no bytes to skip. */
internal data class OriginalPatch(val skip:Int,val prefix:ByteArray,val sharedSize:Long,val sharedHash:String) {
    init {
        require(skip in 0..LIMIT && prefix.size<=LIMIT && sharedSize>skip && hash.matches(sharedHash))
        val common=sharedSize-skip
        require(common<=Long.MAX_VALUE-prefix.size)
        if(skip!=0 || prefix.isNotEmpty()) require(common>=64 && common>=prefix.size)
    }

    override fun equals(other:Any?)=other is OriginalPatch && skip==other.skip &&
        sharedSize==other.sharedSize && sharedHash==other.sharedHash && prefix.contentEquals(other.prefix)

    override fun hashCode()=31*(31*(31*skip+prefix.contentHashCode())+sharedSize.hashCode())+sharedHash.hashCode()

    fun json():JSONObject=JSONObject().put("skip",skip).put("prefix",Base64.getEncoder().encodeToString(prefix))
        .put("sharedSize",sharedSize).put("sharedHash",sharedHash)

    // Hash even the bytes hidden by the restored header. Keep mark/reset above
    // this stream so a decoder rereading buffered bytes never hashes them twice.
    fun open(input:InputStream):InputStream {
        val source=DigestInputStream(input,MessageDigest.getInstance("SHA-256"))
        try {
            if(skip>0 && source.prefix(skip).size!=skip) throw GalleryException(GalleryIssue.CHANGED)
        } catch(e:Exception) {
            source.close()
            throw e
        }
        return object:InputStream() {
            private val saved=prefix.inputStream()
            private var remaining=sharedSize-skip
            private val one=ByteArray(1)

            override fun read()=if(read(one,0,1)<0) -1 else one[0].toInt() and 255

            override fun read(b:ByteArray,off:Int,len:Int):Int {
                if(len==0) return 0
                if(saved.available()>0) return saved.read(b,off,len)
                if(remaining==0L) return -1
                val count=source.read(b,off,minOf(len.toLong(),remaining).toInt())
                if(count<=0) throw GalleryException(GalleryIssue.CHANGED)
                if(remaining==count.toLong() && (source.read()!=-1 || source.messageDigest.digest().hex()!=sharedHash))
                    throw GalleryException(GalleryIssue.CHANGED)
                remaining-=count
                return count
            }

            override fun available()=(saved.available()+minOf(remaining,source.available().toLong()))
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            override fun close()=source.close()
        }.buffered()
    }

    companion object {
        private const val LIMIT=64*1024
        private val hash=Regex("[0-9a-f]{64}")

        fun fromJson(json:JSONObject):OriginalPatch {
            val skip=json.getLong("skip")
            val encoded=json.getString("prefix")
            require(skip in 0L..LIMIT.toLong() && encoded.length<=(LIMIT+2)/3*4)
            return OriginalPatch(skip.toInt(),Base64.getDecoder().decode(encoded),
                json.getLong("sharedSize"),json.getString("sharedHash"))
        }

        fun verified(original:()->InputStream,size:Long,digest:String,
                     shared:()->InputStream,sharedSize:Long):OriginalPatch {
            require(size>0 && sharedSize>0 && hash.matches(digest))
            // Align samples from the end. Any difference outside these samples
            // will fail the full reconstruction check below.
            val tail=(maxOf(size,sharedSize)-LIMIT).coerceAtLeast(0)
            require(tail<=minOf(size,sharedSize))
            if(original().use { transfer(it,null,size) }!=digest) throw GalleryException(GalleryIssue.READ)
            val sharedHash=shared().use { transfer(it,null,sharedSize) }
            if(size==sharedSize && digest==sharedHash) return OriginalPatch(0,byteArrayOf(),size,digest)

            fun sample(open:()->InputStream,length:Long)=open().use { input ->
                val count=(length-tail).toInt()
                input.prefix(count).also { check(it.size==count) }
            }
            val before=sample(original,size)
            val after=sample(shared,sharedSize)
            var keep=before.size
            var skip=after.size
            while(keep>0 && skip>0 && before[keep-1]==after[skip-1]) { keep--;skip-- }
            val patch=OriginalPatch(skip,before.copyOf(keep),sharedSize,sharedHash)
            if(patch.open(shared()).use { transfer(it,null,size) }!=digest)
                throw GalleryException(GalleryIssue.CHANGED)
            return patch
        }
    }
}
