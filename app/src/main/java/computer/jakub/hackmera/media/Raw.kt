package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.Capture
import computer.jakub.hackmera.film.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Raw(val packed: ByteArray, val capture: Capture?) {
    companion object {
        const val MAX=8*1024*1024
        internal const val WIDTH=1280
        internal const val HEIGHT=720
        private const val size=1_152_000
        private const val stored=1_164_800
        private const val problem="Choose a complete RAW file from your Charmera."
        private val description=Regex("""Hackmera([12])/(800|960)/(\d{2})/([ A-Z0-9.\-?]{19})/([a-f0-9]{32}(?:[a-f0-9]{80})?)""")
        fun description(text: String): Capture? = runCatching {
            if(text.startsWith(DEVELOPED_TAG)) return developedCapture(text)
            val m=description.matchEntire(text)?.groupValues ?: return null
            val width=m[2].toInt()
            val mode=m[3].toInt()
            val legacy=m[1]=="1"
            require(mode in 0..27 && m[5].length==(if (legacy) 32 else 112))
            val values=m[5].chunked(2).map { it.toInt(16).toByte().toInt() }
            val name=originals.getOrNull(mode) ?: m[4].trim()
            require(name.isNotEmpty())
            Capture(mode,width,name,if(mode<12) null else List(56) { values.getOrElse(it){0} }.also(::checkLook),true,legacy=legacy)
        }.getOrNull()

        fun decode(bytes: ByteArray): Raw {
            require(bytes.size<2 || bytes[0]!=0xff.toByte() || bytes[1]!=0xd8.toByte()) {
                "This is a JPEG. Choose a Charmera RAW file."
            }
            require(bytes.size in size..MAX) { problem }
            val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun int(p: Int) = b.getInt(p)
            fun short(p: Int) = b.getShort(p).toInt() and 65535
            fun text(p: Int,n: Int)=String(bytes,p,n,Charsets.US_ASCII)
            when(text(0,4)) {
                "CR10" -> {
                    val end=32+stored
                    require(bytes.size==end+16 && int(4)==1 && int(8)==WIDTH && int(12)==HEIGHT &&
                        int(16)==8 && int(20)==1600 && int(28)==stored && text(end,4)=="END!" &&
                        int(end+4)==checksum(bytes,32,end) && int(end+8)==int(24) && int(end+12)==stored) {
                        "This RAW file is incomplete or damaged."
                    }
                    return Raw(bytes.copyOfRange(32,32+size),null)
                }
                "RF16" -> {
                    fun guard(p:Int,n:Int)=(p until p+n step 4).all { int(it)==0xa516a516.toInt() }
                    require(bytes.size==1_165_376 && int(4)==1 && int(8)==512 && int(12)==bytes.size &&
                        int(16)==0 && int(20)==31 && int(24)==WIDTH && int(28)==HEIGHT && int(32)==1600 &&
                        int(36)==728 && int(40)==544 && int(44)==stored && int(48)==512 && int(52)==1_165_344 &&
                        listOf(0x64,0x68,0x70,0x74,0x78).all { int(it)==0 } && int(0x6c)==1 &&
                        int(0x184)==1 && int(0x188)==0xa0 && guard(512,32) && guard(1_165_344,32) &&
                        guard(544+size,12_800) && (0 until 720).none { guard(544+1600*it,1600) }) {
                        "This RAW capture did not finish."
                    }
                    return Raw(bytes.copyOfRange(544,544+size),null)
                }
            }
            require(int(0)==0x002a4949) { problem }
            val offset=int(4)
            require(offset in 8..bytes.size-2)
            val count=short(offset)
            require(count in 1..128 && offset+2+count*12<=bytes.size)
            val positions=(0 until count).map { offset+2+it*12 }.associateBy { short(it) }
            require(positions.size==count)
            fun field(id:Int) = int((positions[id]?:error(problem))+8)
            val start=field(273)
            require(field(256)==WIDTH && field(257)==HEIGHT && field(258)==16 && field(259)==1 &&
                field(262)==32803 && field(33422)==0x00010102 && int(positions.getValue(273)+4)==1 &&
                field(279)==1_843_200 && start>=offset+2+count*12 && start<=bytes.size-1_843_200 &&
                field(50717) in setOf(1007,1023)) { problem }
            val cap = positions[270]?.let { tag ->
                val n=int(tag+4)
                val p=int(tag+8)
                if (short(tag+2)==2 && (n==70 || n==150) && p in 0..start-n && bytes[p+n-1]==0.toByte())
                    description(text(p,n-1)) else null
            }
            val packed=ByteArray(size)
            var pixel=start
            var pos=0
            while(pos<packed.size) {
                val a=short(pixel)
                val g1=short(pixel+2)
                val g2=short(pixel+4)
                val r=short(pixel+6)
                require(a or g1 or g2 or r <= 1023) { "A sensor sample is out of range." }
                packed[pos++]=a.toByte()
                packed[pos++]=(a ushr 8 or (g1 shl 2)).toByte()
                packed[pos++]=(g1 ushr 6 or (g2 shl 4)).toByte()
                packed[pos++]=(g2 ushr 4 or (r shl 6)).toByte()
                packed[pos++]=(r ushr 2).toByte()
                pixel+=8
            }
            return Raw(packed,cap)
        }
    }
}
