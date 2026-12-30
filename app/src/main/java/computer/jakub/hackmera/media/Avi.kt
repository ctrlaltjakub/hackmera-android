package computer.jakub.hackmera.media

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Packet(val offset: Long, val length:Int, val startSample: Long = 0)
data class Pcm(val channels:Int,val bits:Int,val rate:Int) { val block=channels*bits/8 }
data class Avi(val width:Int,val height:Int,val fps:Double,val frames:List<Packet>,val audio:List<Packet>,val pcm:Pcm?) {
    val duration get() = frames.size/fps

    companion object {
        fun read(file: RandomAccessFile): Avi {
            val size=file.length()
            fun block(at:Long, count:Int):ByteBuffer {
                require(at>=0 && count<=16*1024*1024 && at+count<=size)
                file.seek(at)
                return ByteBuffer.wrap(ByteArray(count).also { file.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
            }
            fun ByteBuffer.tag(i:Int)=String(array(),i,4,Charsets.US_ASCII)
            fun ByteBuffer.num(i:Int)=getInt(i).toLong() and 0xffffffffL
            fun ByteBuffer.half(i:Int)=getShort(i).toInt() and 65535
            val h=block(0,minOf(262144L,size).toInt())
            require(h.limit()>=32 && h.tag(0)=="RIFF" && h.tag(8)=="AVI ")
            var video=""
            var sound=""
            var width=0
            var height=0
            var pcm:Pcm?=null
            var fps=0.0
            var movi=0L
            var end=0L
            var streams=0
            fun headers(start:Long,limit:Long,depth:Int) {
                require(depth<=3)
                var cursor=start
                var stream=""
                while(cursor+8<=minOf(limit,h.limit().toLong())) {
                    val key=h.tag(cursor.toInt())
                    val n=h.num(cursor.toInt()+4)
                    val at=cursor.toInt()+8
                    require(at+n<=limit)
                    cursor=at+n+n%2
                    if(key=="LIST" && n>=4 && at+4<=h.limit()) {
                        when(h.tag(at)) {
                            "movi" -> { movi=at.toLong();end=cursor;return }
                            "hdrl","strl" -> headers(at+4L,at+n,depth+1)
                        }
                    } else if(at+n<=h.limit()) {
                        if(key=="strh" && n>=32) {
                            val id=(streams++).toString().padStart(2,'0')
                            stream=h.tag(at)
                            if(stream=="vids") {
                                video=id;fps=h.num(at+24).toDouble()/h.num(at+20)
                            } else if(stream=="auds") sound=id
                        } else if(key=="strf" && stream=="vids" && n>=20) {
                            width=h.getInt(at+4);height=h.getInt(at+8)
                            require(h.tag(at+16).uppercase()=="MJPG") { "Unsupported AVI codec." }
                        } else if(key=="strf" && stream=="auds" && n>=16) {
                            val format=Pcm(h.half(at+2),h.half(at+14),h.getInt(at+4))
                            if(h.half(at)==1 && format.channels in 1..2 && format.bits in listOf(8,16) &&
                                format.rate in 8000..96000) pcm=format
                        }
                    }
                }
            }
            headers(12,size,0)
            require(movi>0 && video.isNotEmpty() && width in 1..4096 && height in 1..4096 && fps in 1.0..120.0)
            val pictures=mutableListOf<Packet>()
            val audio=mutableListOf<Packet>()
            var cursor=end
            repeat(16) {
                val header=block(cursor,8)
                val count=header.num(4)
                cursor+=8
                if(header.tag(0)!="idx1") { cursor+=count+count%2;return@repeat }
                require(count<=16*1024*1024 && count%16==0L)
                val index=block(cursor,count.toInt())
                var origin=-1L
                var samples=0L
                val format=pcm
                for(at in 0 until count.toInt() step 16) {
                    val id=index.tag(at)
                    val offset=index.num(at+8)
                    val len=index.getInt(at+12)
                    val frame=id==video+"dc" || id==video+"db"
                    if(!frame && id!=sound+"wb") continue
                    if(len==0) {
                        if(frame && pictures.isNotEmpty()) pictures.add(pictures.last())
                        continue
                    }
                    if(origin<0) origin=if(offset>=movi+4) 0 else movi
                    val p=offset+origin+8
                    require(p>=movi+12 && p+len<=end && len in 1..16*1024*1024)
                    if(frame) pictures.add(Packet(p,len))
                    else if(format!=null && len%format.block==0) {
                        audio.add(Packet(p,len,samples))
                        samples+=len/format.block
                    }
                }
                require(pictures.isNotEmpty())
                return Avi(width,height,fps,pictures,audio,pcm)
            }
            error("Video index missing or incomplete.")
        }
    }
}
fun RandomAccessFile.bytes(packet:Packet):ByteArray {
    seek(packet.offset)
    return ByteArray(packet.length).also {readFully(it)}
}
