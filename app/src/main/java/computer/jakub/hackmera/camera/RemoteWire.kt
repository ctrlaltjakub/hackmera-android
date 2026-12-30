package computer.jakub.hackmera.camera

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

private const val NAVIGATION_TAG=0x31564e48 // HNV1, HMR1 bytes 40..43
private const val SHORTCUT_TAG=0x31534b48 // HKS1, HMR1 bytes 48..51
private const val FILES_TAG=0x31464d48 // HMF1, HMR1 bytes 56..59

/** HNV1 bytes 44..47 bind a Gallery frame to its file and playback state.
 * The low 16 bits contain the four digits of the selected filename. */
internal enum class RemoteGallery(val taps:Int) {
    EMPTY(0x20), PHOTO(0x2c), VIDEO(0x2e), PLAYING(0x22), PAUSED(0x22);

    companion object {
        fun read(place:Int):RemoteGallery? {
            if(place==0x40000) return EMPTY
            if((place and 0xffff)>9999) return null
            return when(place ushr 16) {
                1 -> PHOTO
                3 -> VIDEO
                0x0403 -> PLAYING
                0x0c03 -> PAUSED
                else -> null
            }
        }
    }
}

/** A gesture is atomic. The camera never has to guess about a lost release. */
enum class RemoteKey(val label:String) {
    POWER("Power"), SHUTTER("Shutter"), UP("Up"), DOWN("Down"), PLAY("Play"), BACK("Back to menu");
    fun holdMs(mode:Int):Long?=when {
        this==POWER || (this==PLAY && mode==6) -> 2000L
        this==PLAY && (mode==2 || mode==3) -> 700L
        this==UP && mode==3 -> 700L
        else -> null
    }
}

class RemoteScreen internal constructor(
    val session:Int, val frame:Int, val hash:Int, val mode:Int, val locked:Boolean,
    val command:Int, val result:Int, val pixels:ByteArray, val controls:Int=0, menuTag:Int=0, navigationTag:Int=0,
    internal val galleryPlace:Int=0,shortcutTag:Int=0,internal val shortcuts:Int=0,filesTag:Int=0
) {
    // HMR1 bytes 36..39 identify the pulsing icon on a restricted Menu.
    // Zero is the original protocol. A contradictory report is view-only.
    val limited=controls!=0 || menuTag!=0 || navigationTag!=0 || galleryPlace!=0 || shortcutTag!=0 || shortcuts!=0 || filesTag!=0
    internal val navigation=navigationTag==NAVIGATION_TAG
    internal val gallery=if(navigation && mode==6) RemoteGallery.read(galleryPlace) else null
    internal val menuCursor=if(mode==2 && (controls and 0x80)!=0 && menuTag in 0x31534d01..0x31534d03)
        menuTag and 255 else null
    // HKS1 keeps older phones' byte 35 intact. Extra taps are in byte 52,
    // extra holds in byte 53. Require the companion control on this frame.
    private val validShortcuts=when {
        shortcutTag==0 -> shortcuts==0
        shortcutTag!=SHORTCUT_TAG || !navigation -> false
        shortcuts==0 -> true
        mode==2 || mode==3 -> shortcuts==0x1000 && controls and 0x10!=0
        mode==4 -> shortcuts==0x10 && controls==0xa2 // idle Video
        mode==11 -> shortcuts==2 && controls and 0x20!=0
        else -> false
    }
    // HMR1 byte 35. A limited frame may advertise any subset for this
    // mode. An invalid bit disables the entire set, leaving the LCD live.
    private val taps=if(!limited) 0x1f else {
        val allowed=when {
            !validShortcuts || (navigationTag!=0 && !navigation) -> 0
            galleryPlace!=0 && gallery==null -> 0
            navigation && mode==2 && menuCursor==null -> 0
            menuTag!=0 && menuCursor==null -> 0
            menuCursor==3 && !navigation -> 0x0c // Older cameras only allow arrows here
            mode==2 -> 0x1e // Menu
            mode==3 -> if(navigation) 0x3e else 0x2e // Photo, optionally Play for Gallery
            mode==4 -> 0x22 // Video
            mode==5 -> 0x02 // Recording
            mode==6 -> gallery?.taps ?: 0
            navigation && mode==11 -> 0x3c // Quick settings
            else -> 0
        }
        if((controls and allowed.inv())==0x80 && allowed!=0)
            (controls and allowed) or (shortcuts and 255) else 0
    }
    val ready get()=!locked && result!=1 && mode in 2..13 && taps!=0
    // This is a one-frame offer, never a button or a persistent feature flag.
    val canSwitchToFiles=filesTag==FILES_TAG && ready && mode==2 && menuCursor!=null &&
        navigation && shortcutTag==SHORTCUT_TAG && controls==0x9e && shortcuts==0x1000
    fun supports(key:RemoteKey,held:Boolean=false)=ready && (taps and (1 shl key.ordinal))!=0 &&
        (!held || when {
            !limited -> key.holdMs(mode)!=null && !(mode==2 && key==RemoteKey.PLAY)
            key==RemoteKey.UP -> navigation && mode==3 && taps and 0x10!=0
            else -> shortcuts and (1 shl (8+key.ordinal))!=0
        })
    val name get()=when(gallery) {
        RemoteGallery.PLAYING -> "Playing"
        RemoteGallery.PAUSED -> "Paused"
        else -> names[mode]
    }
    companion object {
        internal val names=listOf("Off","Starting","Menu","Photo","Video","Recording","Gallery","Playing",
            "Paused","Settings","Clock","Quick settings","Delete","Confirm","Files","Webcam","Saving",
            "Finishing","Powering off","Review","Installing","Restart")
    }
}

interface RemoteWire {
    fun read(request:Int,value:Int,index:Int,size:Int):ByteArray
    fun send(bytes:ByteArray):Boolean
    /** Dedicated 0x58 OUT request. Never send this through the key endpoint. */
    fun sendFiles(bytes:ByteArray):Boolean=false
}

/** Serialized USB control transfers. Never retry a key, including after a lost response. */
class RemoteLink(
    private val wire:RemoteWire,
    private val nanoTime:()->Long=System::nanoTime,
    private val checkActive:()->Unit={}
) {
    private var released=false
    private var current:RemoteScreen?=null
    private var pending:Int?=null
    private var limited=false
    private var menuIds=false
    private var navigationSeen=false
    private var shortcutsSeen=false
    private fun crc(b:ByteArray,n:Int=b.size)=CRC32().apply { update(b,0,n) }.value.toInt()
    private fun little(b:ByteArray)=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun valid(ok:Boolean) {
        if(!ok) throw IOException("The camera sent an incomplete or unexpected screen.")
    }

    fun read():RemoteScreen {
        check(!released)
        val old=current
        current=null
        val started=nanoTime()
        // The camera expires gestures 1.5 s after latching the screen. Include
        // the status and every page in one budget, even on a pixel cache hit.
        fun checkpoint() {
            checkActive()
            if(nanoTime()-started>=1_500_000_000L)
                throw IOException("The camera screen took too long to load. Check the USB connection.")
        }
        checkpoint()
        val b=wire.read(0x55,1,0,64)
        valid(b.size==64)
        val info=little(b)
        val id=info.getInt(4)
        val frame=info.getInt(8)
        val hash=info.getInt(12)
        val mode=b[22].toInt()
        val command=info.getInt(28)
        val result=b[32].toInt()
        valid(info.getInt(0)==0x31524d48 && info.getInt(60)==crc(b,60) &&
            id!=0 && frame!=0 && (old==null || (old.session==id && old.frame!=frame)) &&
            info.getShort(16).toInt()==1 && info.getShort(18).toInt()==160 &&
            info.getShort(20).toInt()==80 && mode in RemoteScreen.names.indices &&
            b[23].toInt() in 0..1 && result in 0..5 && (command==0)==(result==0) &&
            (pending==null || pending==command))
        // A missing extension after it was seen on this link must never
        // restore Power or authorize a Menu press on an unknown selection.
        val advertised=b[35].toInt() and 255
        val menuTag=info.getInt(36)
        val navigationTag=info.getInt(40)
        val galleryPlace=info.getInt(44)
        val shortcutTag=info.getInt(48)
        val shortcuts=info.getInt(52)
        val filesTag=info.getInt(56)
        if(shortcutTag!=0 || shortcuts!=0 || filesTag!=0) shortcutsSeen=true
        if(navigationTag!=0 || galleryPlace!=0 || shortcutsSeen) navigationSeen=true
        if(menuTag!=0) menuIds=true
        if(advertised!=0 || menuIds || navigationSeen) limited=true
        val controls=if((limited && advertised==0) || (menuIds && mode==2 && menuTag==0) ||
            (navigationSeen && navigationTag==0) || (shortcutsSeen && shortcutTag==0)) 0x80 else advertised
        val pixels=if(old!=null && old.hash==hash) old.pixels else ByteArray(160*80*2).also {
            for(page in 0 until 50) {
                checkpoint()
                val block=wire.read(0x56,frame and 65535,page,512)
                valid(block.size==512)
                block.copyInto(it,page*512)
            }
            valid(crc(it)==hash)
        }
        checkpoint()
        if(result!=1) pending=null
        return RemoteScreen(id,frame,hash,mode,b[23].toInt()==1,command,result,pixels,
            controls,menuTag,navigationTag,galleryPlace,shortcutTag,shortcuts,filesTag).also { current=it }
    }

    private fun commandPacket(screen:RemoteScreen,magic:Int,key:Int,held:Boolean):ByteArray {
        require(current===screen && pending==null)
        val packet=ByteArray(24)
        val command=if(screen.command==-1) 1 else screen.command+1
        little(packet).apply {
            putInt(magic)
            putInt(screen.session)
            putInt(screen.frame)
            putInt(command)
            put(key.toByte())
            put(if(held) 1 else 0)
            put(screen.mode.toByte())
            put(0)
            putInt(crc(packet,20))
        }
        checkActive()
        pending=command
        return packet
    }

    /** Consume this link before attempting the transfer. Losing the response
     * is indistinguishable from the camera already switching USB modes. */
    internal fun switchToFiles(screen:RemoteScreen):Boolean {
        require(screen.canSwitchToFiles)
        val packet=commandPacket(screen,FILES_TAG,0,false)
        released=true
        current=null
        return wire.sendFiles(packet)
    }

    fun press(screen:RemoteScreen,key:RemoteKey,held:Boolean) {
        require(screen.supports(key,held))
        val packet=commandPacket(screen,0x314b4d48,key.ordinal,held)
        if(!wire.send(packet)) throw IOException("The camera didn’t confirm the press. Check its screen before trying again.")
    }
}
