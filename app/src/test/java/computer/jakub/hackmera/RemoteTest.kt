package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.RemoteKey.*
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class RemoteTest {
    private fun le(b:ByteArray)=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun crc(b:ByteArray,n:Int)=CRC32().apply { update(b,0,n) }.value.toInt()
    private inner class Fixture:RemoteWire {
        var frame=0
        var session=7
        var command=0
        var result=0
        var mode=2
        var locked=false
        var controls=0
        var menuTag=0
        var navigationTag=0
        var galleryPlace=0
        var shortcutTag=0
        var shortcuts=0
        var filesTag=0
        var filesSent=0
        val pixels=ByteArray(25600)
        var lastKey=-1
        var lastHeld=-1
        var lose=false
        var presses=0
        var pages=0
        var corrupt=-1
        var stamp=0
        override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
            if(request==0x56) {
                assertEquals(512,size)
                assertEquals(frame and 65535,value)
                pages++
                return pixels.copyOfRange(512*index,512*(index+1)).also { if(corrupt==index) it[23]=17 }
            }
            assertEquals(0x55,request)
            assertEquals(64,size)
            assertEquals(1,value)
            assertEquals(0,index)
            val b=ByteArray(64)
            le(b).apply {
                put("HMR1".toByteArray())
                putInt(session);putInt(++frame)
                putInt(crc(pixels,pixels.size))
                putShort(1);putShort(160);putShort(80)
                put(mode.toByte());put(if(locked) 1 else 0)
                putInt(++stamp);putInt(command);put(result.toByte())
                put(35,controls.toByte())
                putInt(36,menuTag)
                putInt(40,navigationTag)
                putInt(44,galleryPlace)
                putInt(48,shortcutTag)
                putInt(52,shortcuts)
                putInt(56,filesTag)
                putInt(60,crc(b,60))
            }
            if(corrupt==50) b[20]=0
            return b
        }
        override fun sendFiles(bytes:ByteArray):Boolean {
            filesSent++
            assertEquals(24,bytes.size)
            val packet=le(bytes)
            assertEquals(0x31464d48,packet.int)
            assertEquals(session,packet.int)
            assertEquals(frame,packet.int)
            assertEquals(if(command==-1) 1 else command+1,packet.int)
            assertEquals(2 shl 16,packet.int)
            assertEquals(crc(bytes,20),packet.int)
            return !lose
        }
        override fun send(bytes:ByteArray):Boolean {
            assertEquals(24,bytes.size)
            val cmd=le(bytes)
            assertEquals(0x314b4d48,cmd.int)
            assertEquals(session,cmd.int)
            assertEquals(frame,cmd.int)
            command=if(command==-1) 1 else command+1
            assertEquals(command,cmd.int)
            assertEquals(mode,bytes[18].toInt())
            assertEquals(crc(bytes,20),cmd.getInt(20))
            lastKey=bytes[16].toInt()
            lastHeld=bytes[17].toInt()
            presses++
            result=1
            return !lose
        }
    }

    private fun filesMenu()=Fixture().apply {
        controls=0x9e
        menuTag=0x31534d01
        navigationTag=0x31564e48
        shortcutTag=0x31534b48
        shortcuts=0x1000
        filesTag=0x31464d48
    }

    @Test fun filesRequireAllMarkersOnAnIdleMenu() {
        fun denied(change:Fixture.()->Unit) {
            val f=filesMenu().apply(change)
            val link=RemoteLink(f)
            val screen=link.read()
            assertFalse(screen.canSwitchToFiles)
            assertFalse(RemoteLoop().switchToFiles(screen))
            assertThrows(IllegalArgumentException::class.java) { link.switchToFiles(screen) }
            assertEquals(0,f.filesSent+f.presses)
        }
        denied { filesTag=0 }
        denied { filesTag=-1 }
        denied { shortcutTag=0 }
        denied { navigationTag=0 }
        denied { shortcuts=0 }
        denied { menuTag=0 }
        denied { menuTag=0x31534d04 }
        denied { controls=0x90 }
        denied { locked=true }
        denied { command=4;result=1 }
        denied { mode=3;controls=0xbe;menuTag=0 }
        denied { mode=5;controls=0x82;menuTag=0;shortcuts=0 }
        val f=filesMenu().apply { command=-1;result=2;lose=true }
        val link=RemoteLink(f)
        val old=link.read()
        f.menuTag=0x31534d03
        val current=link.read()
        assertTrue(old.canSwitchToFiles && current.canSwitchToFiles)
        assertThrows(IllegalArgumentException::class.java) { link.switchToFiles(old) }
        assertFalse(link.switchToFiles(current))
        assertThrows(IllegalStateException::class.java) { link.read() }
        assertThrows(IllegalArgumentException::class.java) { link.switchToFiles(current) }
        assertThrows(IllegalArgumentException::class.java) { link.press(current,PLAY,false) }
        assertEquals(1,f.filesSent)
        assertEquals(0,f.presses)
    }

    @Test(timeout=4000) fun filesRefreshOnceThenRetireEvenWhenTheReplyIsLost()=runBlocking {
        for(outcome in 0..2) {
            val f=filesMenu().apply { lose=outcome==1 }
            val wire=object:RemoteWire by f {
                override fun sendFiles(bytes:ByteArray):Boolean {
                    val ok=f.sendFiles(bytes)
                    if(outcome==2) throw IOException("Detached")
                    return ok
                }
            }
            val loop=RemoteLoop()
            val states=mutableListOf<RemoteFiles>()
            lateinit var shown:RemoteScreen
            loop.run(wire,onFiles={ states+=it }) { screen,_ ->
                assertEquals(1,screen.frame)
                shown=screen
                assertTrue(loop.switchToFiles(screen))
                assertFalse(loop.switchToFiles(screen))
                assertFalse(loop.press(screen,PLAY,false))
                f.pixels[23]=7 // The selected icon can blink on the fresh frame.
            }
            assertEquals(listOf(RemoteFiles.SENDING,
                if(outcome==0) RemoteFiles.SENT else RemoteFiles.UNCERTAIN),states)
            assertEquals(2,f.frame)
            assertEquals(1,f.filesSent)
            assertEquals(0,f.presses)
            assertFalse(loop.switchToFiles(shown))
            assertFalse(loop.press(shown,PLAY,false))
        }
    }

    @Test(timeout=5000) fun changedFilesOfferIsDeclinedWithoutReplayingOnTheNextMenu()=runBlocking {
        suspend fun declined(change:Fixture.()->Unit) {
            val f=filesMenu()
            val loop=RemoteLoop()
            val states=mutableListOf<RemoteFiles>()
            val done=CompletableDeferred<Unit>()
            val job=launch {
                loop.run(f,onFiles={ states+=it }) { screen,_ ->
                    when(screen.frame) {
                        1 -> {
                            assertTrue(loop.switchToFiles(screen))
                            f.change()
                        }
                        2 -> {
                            assertEquals(listOf(RemoteFiles.DECLINED),states)
                            f.menuTag=0x31534d01
                            f.filesTag=0x31464d48
                            f.locked=false
                        }
                        else -> {
                            assertTrue(screen.canSwitchToFiles)
                            done.complete(Unit)
                        }
                    }
                }
            }
            try { withTimeout(2000) { done.await() } } finally { job.cancelAndJoin() }
            assertEquals(0,f.filesSent+f.presses)
        }
        declined { menuTag=0x31534d02 }
        declined { filesTag=0 }
        declined { locked=true }
        declined { command=2;result=2 }
    }

    @Test(timeout=4000) fun closingRemoteBeforeFilesTransferCancelsIt()=runBlocking {
        val f=filesMenu()
        val loop=RemoteLoop()
        val job=launch {
            loop.run(f,onFiles={ cancel() }) { screen,_ -> assertTrue(loop.switchToFiles(screen)) }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0,f.filesSent+f.presses)
    }

    @Test fun allButtonMasksRequireTheMarkerAndOnlyTheTapsOfThatMode() {
        val pixels=ByteArray(25600)
        for(mode in RemoteScreen.names.indices) {
            val possible=when(mode) {
                2 -> setOf(SHUTTER,UP,DOWN,PLAY)
                3 -> setOf(SHUTTER,UP,DOWN,BACK)
                4 -> setOf(SHUTTER,BACK)
                5 -> setOf(SHUTTER)
                else -> emptySet()
            }
            for(mask in 1..255) {
                val screen=RemoteScreen(7,1,1,mode,false,0,0,pixels,mask)
                val advertised=possible.filter { mask and (1 shl it.ordinal)!=0 }
                val valid=0x80+advertised.sumOf { 1 shl it.ordinal }==mask
                assertTrue(screen.limited)
                assertEquals(valid && advertised.isNotEmpty(),screen.ready)
                for(key in RemoteKey.entries) {
                    assertEquals(valid && key in advertised,screen.supports(key))
                    assertFalse(screen.supports(key,true))
                }
            }
        }
    }

    @Test fun navigationMasksPermitOnlyAdvertisedKeysAndOnePhotoHold() {
        val pixels=ByteArray(25600)
        for(mode in RemoteScreen.names.indices) {
            val possible=when(mode) {
                2 -> setOf(SHUTTER,UP,DOWN,PLAY)
                3 -> setOf(SHUTTER,UP,DOWN,PLAY,BACK)
                4 -> setOf(SHUTTER,BACK)
                5 -> setOf(SHUTTER)
                6 -> setOf(SHUTTER,UP,DOWN,BACK)
                11 -> setOf(UP,DOWN,PLAY,BACK)
                else -> emptySet()
            }
            val menu=if(mode==2) 0x31534d03 else 0
            for(mask in 0..255) {
                val screen=RemoteScreen(7,1,1,mode,false,0,0,pixels,mask,menu,0x31564e48,
                    if(mode==6) 0x30000 else 0)
                val advertised=possible.filter { mask and (1 shl it.ordinal)!=0 }
                val valid=0x80+advertised.sumOf { 1 shl it.ordinal }==mask
                assertTrue(screen.limited)
                assertEquals(valid && advertised.isNotEmpty(),screen.ready)
                for(key in RemoteKey.entries) {
                    val enabled=valid && key in advertised
                    assertEquals(enabled,screen.supports(key))
                    assertEquals(enabled && mode==3 && key==UP && PLAY in advertised,screen.supports(key,true))
                }
            }
        }
    }

    @Test fun shortcutsRequireAnExplicitOfferOnThatFrame() {
        for(mode in listOf(2,3,4,11)) {
            val f=Fixture().apply {
                this.mode=mode
                controls=when(mode) { 2 -> 0x9e; 3 -> 0xbe; 4 -> 0xa2; else -> 0xbc }
                if(mode==2) menuTag=0x31534d02
                navigationTag=0x31564e48
            }
            val key=if(mode==11) SHUTTER else PLAY
            val held=mode==2 || mode==3
            val link=RemoteLink(f)
            val old=link.read()
            assertFalse(old.supports(key,held))
            f.shortcutTag=0x31534b48
            f.shortcuts=if(held) 0x1000 else 1 shl key.ordinal
            val screen=link.read()
            assertNotEquals(old.gestureTarget,screen.gestureTarget)
            assertEquals(old.controls,screen.controls)
            for(k in RemoteKey.entries) for(long in listOf(false,true)) {
                val offered=k==key && held==long
                assertEquals(offered || old.supports(k,long),screen.supports(k,long))
            }
            link.press(screen,key,held)
            assertEquals(key.ordinal,f.lastKey)
            assertEquals(if(held) 1 else 0,f.lastHeld)
            assertFalse(link.read().ready)
            f.result=2
            f.locked=true
            assertFalse(link.read().ready)
            f.locked=false
            f.shortcuts=0
            assertFalse(link.read().supports(key,held))
            f.shortcutTag=0
            assertFalse(link.read().ready)
        }
        // Unrestricted cameras never had a Menu hold for Play.
        assertFalse(RemoteLink(Fixture()).read().supports(PLAY,true))
    }

    @Test fun contradictoryShortcutsNeverAuthorizeKeysOrRestorePower() {
        val f=Fixture().apply { shortcutTag=0x31534b48 }
        val link=RemoteLink(f)
        assertFalse(link.read().ready)
        f.navigationTag=0x31564e48
        fun rejected(mode:Int,controls:Int,extra:Int,place:Int=0) {
            f.mode=mode
            f.controls=controls
            f.shortcuts=extra
            f.galleryPlace=place
            val screen=link.read()
            assertTrue(screen.limited)
            assertFalse(screen.ready)
        }
        rejected(3,0xbe,0x1001) // Power
        rejected(3,0xae,0x1000) // Play missing
        rejected(4,0x82,16) // transitional Video
        rejected(5,0x82,16) // Recording
        rejected(6,0xae,0x1000,0x3002f) // Delete
        rejected(11,0xbc,0x1000)
        f.shortcutTag=-1
        rejected(3,0xbe,0x1000)
        f.shortcutTag=0
        rejected(3,0xbe,0x1000)
        f.navigationTag=0
        rejected(3,0,0)
        assertEquals(0,f.presses)
    }

    @Test(timeout=4000) fun shortcutChangesCancelEvenAnUnchangedTap()=runBlocking {
        val f=Fixture().apply {
            mode=3
            controls=0xbe
            navigationTag=0x31564e48
            shortcutTag=0x31534b48
            shortcuts=0x1000
        }
        checkTapAfterRedraw(f,PLAY,motion=false,expected=false) { shortcuts=0 }
    }

    @Test fun galleryRequiresTheMarkedFileStateAndOnlyItsAdvertisedControls() {
        val f=Fixture().apply { mode=6; navigationTag=0x31564e48 }
        val link=RemoteLink(f)
        for((place,allowed) in listOf(
            0x40000 to 0x20, 0x10000 to 0x2c, 0x3002f to 0x2e,
            0x3270f to 0x2e, 0x12710 to 0, 0x32710 to 0,
            0x04030001 to 0x22, 0x0c030001 to 0x22,
            0 to 0, 0x40001 to 0, 0x3ffff to 0, 0x20001 to 0,
            0x04010001 to 0, 0x08030001 to 0, -1 to 0
        )) {
            f.galleryPlace=place
            for(mask in 0..255) {
                f.controls=mask
                val screen=link.read()
                assertTrue(screen.limited)
                val taps=if((mask and allowed.inv())==0x80) mask and allowed else 0
                assertEquals(taps!=0,screen.ready)
                for(key in RemoteKey.entries) {
                    assertEquals((taps and (1 shl key.ordinal))!=0,screen.supports(key))
                    assertFalse(screen.supports(key,true))
                }
            }
        }
        f.galleryPlace=0x30000
        f.mode=3
        f.controls=0xae
        assertFalse(link.read().ready) // A Gallery selection cannot authorize a Photo tap.
        f.mode=6
        f.navigationTag=0
        f.controls=0
        val missing=RemoteLink(f)
        assertFalse(missing.read().ready)
        f.galleryPlace=0
        assertFalse(missing.read().ready) // No fallback to unrestricted controls.
        assertEquals(0,f.presses)
    }

    @Test fun oneFileGalleryAcceptsBackAndOnlyOffersShutterForVideo() {
        val f=Fixture().apply { mode=6;navigationTag=0x31564e48;galleryPlace=0x10000;controls=0xa0 }
        val link=RemoteLink(f)
        val photo=link.read()
        assertEquals(listOf(BACK),RemoteKey.entries.filter { photo.supports(it) })
        f.galleryPlace=0x30000
        f.controls=0xa2
        val movie=link.read()
        assertEquals(listOf(SHUTTER,BACK),RemoteKey.entries.filter { movie.supports(it) })
        assertEquals(RemoteGallery.VIDEO,movie.gallery)
        link.press(movie,SHUTTER,false)
        assertEquals(SHUTTER.ordinal,f.lastKey)
    }

    @Test fun navigationRequiresConsistentTagsAndCannotDowngradeToEitherPreviousProfile() {
        val f=Fixture().apply { navigationTag=0x31564e48; controls=0x9e }
        val link=RemoteLink(f)
        fun viewOnly() {
            val screen=link.read()
            assertTrue(screen.limited)
            assertFalse(screen.ready)
            for(key in RemoteKey.entries) for(held in listOf(false,true))
                assertThrows(IllegalArgumentException::class.java) { link.press(screen,key,held) }
        }
        viewOnly() // Even on the first frame a Menu selection is required.
        f.menuTag=0x31534d04
        viewOnly()
        f.menuTag=0x31534d03
        assertTrue(link.read().supports(PLAY))
        f.mode=3
        f.controls=0xbe
        viewOnly() // A Menu selection does not belong on Photo.
        f.menuTag=0
        f.locked=true
        viewOnly()
        f.locked=false
        for(tag in listOf(0x484e5631,0x31564e49,-1,0)) {
            f.navigationTag=tag
            for(mask in listOf(0,0xae,0xbe)) {
                f.controls=mask
                viewOnly()
            }
        }
        f.navigationTag=0x31564e48
        assertTrue(link.read().supports(UP,true))
        assertEquals(0,f.presses)
        assertEquals(50,f.pages)

        val unknown=Fixture().apply { navigationTag=-1 }
        val other=RemoteLink(unknown)
        assertFalse(other.read().ready)
        unknown.navigationTag=0
        assertFalse(other.read().ready)
    }

    @Test fun navigationWritesOnlyTheIntendedTapOrHold() {
        val f=Fixture().apply { navigationTag=0x31564e48 }
        val link=RemoteLink(f)
        fun press(mode:Int,mask:Int,key:RemoteKey,held:Boolean=false,place:Int=0) {
            f.menuTag=if(mode==2) 0x31534d03 else 0
            f.galleryPlace=place
            f.mode=mode
            f.controls=mask
            val screen=link.read()
            link.press(screen,key,held)
            assertEquals(key.ordinal,f.lastKey)
            assertEquals(if(held) 1 else 0,f.lastHeld)
            assertFalse(link.read().ready)
            f.result=2
        }
        press(2,0x9e,PLAY)
        press(11,0xbc,UP)
        press(11,0xbc,PLAY)
        press(11,0xbc,BACK)
        press(3,0xbe,UP,true)
        press(11,0xbc,BACK)
        press(3,0xbe,PLAY)
        press(6,0xac,DOWN,place=0x10001)
        press(6,0xae,SHUTTER,place=0x30002)
        press(6,0xa2,SHUTTER,place=0x04030002)
        press(6,0xa2,SHUTTER,place=0x0c030002)
        press(6,0xa2,BACK,place=0x04030002)
        press(6,0xac,BACK,place=0x10001)
        press(2,0x9e,SHUTTER)
        assertEquals(14,f.presses)
    }

    @Test fun onlyAllowedTapsReachTheWireAndBackIsAlwaysFive() {
        val f=Fixture().apply { controls=0x9e }
        val link=RemoteLink(f)
        var count=0
        for((mode,mask,allowed) in listOf(
            Triple(2,0x9e,listOf(SHUTTER,UP,DOWN,PLAY)),
            Triple(3,0xae,listOf(SHUTTER,UP,DOWN,BACK)),
            Triple(4,0xa2,listOf(SHUTTER,BACK)),
            Triple(5,0x82,listOf(SHUTTER)),
            Triple(3,0xa0,listOf(BACK)),
            Triple(6,0x80,emptyList())
        )) {
            f.mode=mode
            f.controls=mask
            for(key in RemoteKey.entries) {
                val shot=link.read()
                assertThrows(IllegalArgumentException::class.java) { link.press(shot,key,true) }
                if(key in allowed) {
                    link.press(shot,key,false)
                    assertEquals(if(key==BACK) 5 else key.ordinal,f.lastKey)
                    assertEquals(0,f.lastHeld)
                    count++
                    f.result=2
                } else assertThrows(IllegalArgumentException::class.java) { link.press(shot,key,false) }
                assertEquals(count,f.presses)
            }
        }
        assertEquals(50,f.pages)
    }

    @Test fun invalidControlsStillMirrorButCannotDowngradeToLegacy() {
        val f=Fixture().apply { mode=3;controls=0xae }
        val link=RemoteLink(f)
        val first=link.read()
        f.locked=true
        assertFalse(link.read().supports(BACK))
        f.locked=false
        for(mask in listOf(0,0x02,0x83,0xc2,0x92,0x80)) {
            f.controls=mask
            val shot=link.read()
            assertSame(first.pixels,shot.pixels)
            assertTrue(shot.limited)
            assertFalse(shot.ready)
            for(key in RemoteKey.entries) assertThrows(IllegalArgumentException::class.java) {
                link.press(shot,key,false)
            }
        }
        f.corrupt=50
        assertThrows(IOException::class.java) { link.read() }
        f.corrupt=-1
        f.controls=0
        assertFalse(link.read().ready)
        f.controls=0xa0
        assertTrue(link.read().supports(BACK))
        assertEquals(0,f.presses)
    }

    @Test fun onlyConsistentMenuIdsCanAuthorizeMarkedTaps() {
        val f=Fixture().apply { menuTag=0x31534d01 }
        val link=RemoteLink(f)
        fun viewOnly() {
            val screen=link.read()
            assertTrue(screen.limited)
            assertFalse(screen.ready)
            for(key in RemoteKey.entries) assertThrows(IllegalArgumentException::class.java) {
                link.press(screen,key,false)
            }
        }
        viewOnly() // Missing byte 35 must not expose legacy Power.
        f.menuTag=0
        viewOnly()
        f.controls=0x9e
        for(tag in listOf(0x31534d00,0x31534d04,0x31524d01,-1)) {
            f.menuTag=tag
            viewOnly()
        }
        f.menuTag=0x31534d03
        for(mask in listOf(0x9e,0x82,0x90,0x0c,0x8d)) {
            f.controls=mask
            viewOnly()
        }
        f.controls=0x8c
        val other=link.read()
        assertEquals(listOf(UP,DOWN),RemoteKey.entries.filter { other.supports(it) })
        f.mode=3
        f.controls=0xae
        f.menuTag=0x31534d01
        viewOnly()
        f.menuTag=0
        assertTrue(link.read().supports(BACK))
        f.mode=2
        f.controls=0x9e
        viewOnly() // No downgrade to pixel matching on this link.
        f.locked=true
        f.controls=0x80
        f.menuTag=0x31534d02
        viewOnly()
        f.controls=0x9e
        viewOnly()
        f.locked=false
        val video=link.read()
        assertEquals(2,video.menuCursor)
        assertTrue(video.supports(PLAY))
        assertFalse(video.supports(PLAY,true))
        assertEquals(0,f.presses)
    }

    @Test fun menuIdsCannotCollideWithPixelHashesOrReplaceGestureGuards() {
        val pixels=ByteArray(25600)
        fun target(tag:Int=0x31534d01,hash:Int=1,session:Int=7,command:Int=0,controls:Int=0x9e)=
            RemoteScreen(session,1,hash,2,false,command,if(command==0) 0 else 2,pixels,controls,tag).gestureTarget
        for(hash in listOf(1,0x31534d01)) assertNotEquals(target(),target(tag=0,hash=hash))
        assertNotEquals(target(),target(session=8))
        assertNotEquals(target(),target(command=1))
        assertNotEquals(target(),target(controls=0x90))
        val menu=RemoteScreen(7,1,1,2,false,0,0,pixels,0x9e,0x31534d01,0x31564e48)
        assertNotEquals(target(),menu.gestureTarget) // Same keys, different camera profile.
        for(mode in listOf(2,6,9,10,11,12,13)) {
            fun old(hash:Int)=RemoteScreen(7,1,hash,mode,false,0,0,pixels).gestureTarget
            assertNotEquals(old(1),old(2))
        }
    }

    private suspend fun checkTapAfterRedraw(f:Fixture,key:RemoteKey,motion:Boolean,expected:Boolean,
                                            redraw:Fixture.()->Unit)=coroutineScope {
        val loop=RemoteLoop()
        val done=CompletableDeferred<Unit>()
        lateinit var down:RemoteScreen
        val job=launch {
            loop.run(f) { screen,note ->
                when {
                    screen.frame==1 -> {
                        down=screen
                        f.redraw()
                        if(motion) f.pixels[38]=1
                    }
                    note!=null -> {
                        assertFalse(expected)
                        done.complete(Unit)
                    }
                    screen.frame==2 -> {
                        assertEquals(motion,screen.hash!=down.hash)
                        assertTrue(loop.press(down,key,false))
                    }
                    else -> {
                        assertTrue(expected)
                        assertEquals(key.ordinal,f.lastKey)
                        done.complete(Unit)
                    }
                }
            }
        }
        try { withTimeout(1500) { done.await() } } finally { job.cancelAndJoin() }
        assertEquals(if(expected) 1 else 0,f.presses)
    }

    @Test(timeout=6000) fun playUsesTheLatestFrameOnlyIfTheMenuSelectionIsStillCurrent()=runBlocking {
        suspend fun checkPlay(initial:Int,next:Int,pulse:Boolean,expected:Boolean) {
            val f=Fixture().apply { controls=0x9e;menuTag=initial }
            checkTapAfterRedraw(f,PLAY,pulse,expected) { menuTag=next }
        }
        checkPlay(0x31534d01,0x31534d01,pulse=true,expected=true)
        checkPlay(0x31534d01,0x31534d02,pulse=false,expected=false)
        checkPlay(0,0,pulse=true,expected=false) // 0.3.5
    }

    @Test(timeout=6000) fun videoTapsSurviveMotionButNeverFollowAnotherFileOrPlaybackState()=runBlocking {
        val playing=0x04030002
        val paused=0x0c030002
        suspend fun checkTap(key:RemoteKey,initial:Int,next:Int,motion:Boolean,expected:Boolean) {
            val f=Fixture().apply { mode=6;controls=0xa2;navigationTag=0x31564e48;galleryPlace=initial }
            checkTapAfterRedraw(f,key,motion,expected) { galleryPlace=next }
        }
        checkTap(SHUTTER,playing,playing,motion=true,expected=true)
        checkTap(BACK,paused,paused,motion=true,expected=true)
        checkTap(SHUTTER,playing,paused,motion=false,expected=false)
        checkTap(BACK,playing,playing+1,motion=false,expected=false)
    }

    @Test fun legacyZeroSupportsPowerAndHoldsButNeverBack() {
        val f=Fixture().apply { mode=3 }
        val link=RemoteLink(f)
        val first=link.read()
        assertFalse(first.limited)
        assertThrows(IllegalArgumentException::class.java) { link.press(first,BACK,false) }
        link.press(first,POWER,false)
        assertEquals(0,f.lastKey)
        assertEquals(0,f.lastHeld)
        f.result=2
        link.press(link.read(),UP,true)
        assertEquals(2,f.lastKey)
        assertEquals(1,f.lastHeld)
    }

    @Test(timeout=4000) fun changedControlsCancelAPressEvenWhenTheKeyRemainsAllowed()=runBlocking {
        val f=Fixture().apply { mode=3;controls=0x82 }
        val loop=RemoteLoop()
        val done=CompletableDeferred<Unit>()
        var first=true
        val job=launch {
            loop.run(f) { screen,note ->
                if(first) {
                    first=false
                    assertFalse(loop.press(screen,POWER,false))
                    assertFalse(loop.press(screen,SHUTTER,true))
                    val old=RemoteScreen(screen.session,screen.frame,screen.hash,screen.mode,
                        false,screen.command,0,screen.pixels,0xae)
                    assertTrue(loop.press(old,SHUTTER,false))
                } else if(note!=null) done.complete(Unit)
            }
        }
        try { withTimeout(2000) { done.await() } } finally { job.cancelAndJoin() }
        assertEquals(0,f.presses)
    }

    @Test fun picturesCanNeverBePartial() {
        for(i in 0..50) {
            val f=Fixture().apply { corrupt=i }
            assertThrows(IOException::class.java) { RemoteLink(f).read() }
        }
        val f=Fixture()
        f.frame=65535
        val link=RemoteLink(f)
        val before=link.read()
        val after=link.read()
        assertSame(before.pixels,after.pixels)
        assertEquals(50,f.pages)
        assertThrows(IllegalArgumentException::class.java) { link.press(before,SHUTTER,false) }
        f.session++
        assertThrows(IOException::class.java) { link.read() }
    }

    @Test(timeout=4000) fun changedSelectionReleasesPressBeforeNextRead()=runBlocking {
        val f=Fixture()
        val loop=RemoteLoop()
        val done=CompletableDeferred<Unit>()
        var count=0
        val job=launch {
            loop.run(f) { screen,note ->
                if(count++==0) {
                    val stale=RemoteScreen(screen.session,screen.frame,screen.hash xor 1,screen.mode,
                        false,screen.command,0,screen.pixels)
                    check(loop.press(stale,PLAY,false))
                } else if(note!=null) {
                    // The notice remains on screen across refreshes. Only its
                    // first appearance must precede the next USB frame.
                    if(!done.isCompleted) assertEquals(1,screen.frame)
                    assertEquals(0,f.presses)
                    done.complete(Unit)
                }
            }
        }
        try { withTimeout(2000) { done.await() } } finally { job.cancelAndJoin() }
    }

    @Test fun neverResendAnUnconfirmedPress() {
        val f=Fixture().apply { lose=true;mode=3;result=2;command=-1 }
        val link=RemoteLink(f)
        val before=link.read()
        assertThrows(IOException::class.java) { link.press(before,SHUTTER,false) }
        assertThrows(IllegalArgumentException::class.java) { link.press(before,SHUTTER,false) }
        assertFalse(link.read().ready)
        assertEquals(1,f.command)
        f.result=2
        assertTrue(link.read().ready)
        assertEquals(1,f.presses)
    }

    @Test fun inputLockedDuringSaveAndPhysicalPress() {
        val f=Fixture()
        val link=RemoteLink(f)
        f.locked=true
        assertThrows(IllegalArgumentException::class.java) { link.press(link.read(),PLAY,false) }
        f.locked=false
        f.mode=16
        assertFalse(link.read().ready)
        f.mode=3
        assertThrows(IllegalArgumentException::class.java) { link.press(link.read(),SHUTTER,true) }
        link.press(link.read(),PLAY,true)
        f.command=2
        assertThrows(IOException::class.java) { link.read() }
    }


    @Test(timeout=5000) fun closingRemoteDuringFirstPageStopsBeforeTheNextTransfer()=runBlocking {
        val fixture=Fixture()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val wire=object:RemoteWire by fixture {
            override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
                val data=fixture.read(request,value,index,size)
                if(request==0x56 && index==0) {
                    entered.countDown()
                    check(release.await(3,TimeUnit.SECONDS))
                }
                return data
            }
        }
        val job=launch(Dispatchers.IO) {
            RemoteLoop().run(wire) { _,_ -> fail("A cancelled frame was displayed") }
        }
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS))
        } finally {
            job.cancel()
            release.countDown()
            job.join()
        }
        assertEquals(1,fixture.pages)
    }

    @Test fun oneDeadlineCoversStatusAllPagesAndTheFinalTransfer() {
        for((header,page,count) in listOf(Triple(1500,0,0),Triple(600,300,3),Triple(0,30,50))) {
            val fixture=Fixture()
            var elapsed=0L
            val wire=object:RemoteWire by fixture {
                override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
                    elapsed+=if(request==0x55) header else page
                    return fixture.read(request,value,index,size)
                }
            }
            val link=RemoteLink(wire,nanoTime={ TimeUnit.MILLISECONDS.toNanos(elapsed) })
            assertThrows(IOException::class.java) { link.read() }
            assertEquals(count,fixture.pages)
        }
    }

    @Test fun lateCachedScreenCannotAuthorizeAPress() {
        val fixture=Fixture()
        var elapsed=0L
        var delay=0L
        val wire=object:RemoteWire by fixture {
            override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
                if(request==0x55) elapsed+=delay
                return fixture.read(request,value,index,size)
            }
        }
        val link=RemoteLink(wire,nanoTime={ TimeUnit.MILLISECONDS.toNanos(elapsed) })
        val first=link.read()
        delay=1499
        val cached=link.read()
        assertSame(first.pixels,cached.pixels)
        delay=1500
        assertThrows(IOException::class.java) { link.read() }
        assertThrows(IllegalArgumentException::class.java) { link.press(cached,SHUTTER,false) }
        assertEquals(50,fixture.pages)
        assertEquals(0,fixture.presses)
    }

    @Test(timeout=7000) fun buttonArrivingJustAsPollTimesOut() {
        val worker=Executors.newSingleThreadExecutor()
        val f=Fixture().apply { mode=3 }
        val link=RemoteLoop()
        val entered=CountDownLatch(1)
        val queued=CountDownLatch(1)
        val view=AtomicReference<RemoteScreen>()
        worker.asCoroutineDispatcher().use { io ->
            runBlocking {
                val job=launch(io) {
                    link.run(f) { s,_ ->
                        if(view.compareAndSet(null,s)) {
                            // Stall the receiving thread after it suspended for a press.
                            // The shutter is already delivered when the poll deadline fires.
                            worker.execute {
                                entered.countDown()
                                check(queued.await(2,TimeUnit.SECONDS))
                                Thread.sleep(180)
                            }
                        }
                    }
                }
                check(entered.await(2,TimeUnit.SECONDS))
                check(link.press(view.get(),SHUTTER,false))
                queued.countDown()
                delay(480)
                job.cancelAndJoin()
            }
        }
        assertEquals(1,f.presses)
    }

    @Test(timeout=120000) fun realArmControlTransfers() {
        val python=System.getenv("HACKMERA_TEST_ARM_PYTHON")
        val dir=System.getenv("HACKMERA_TEST_FIRMWARE")
        Assume.assumeTrue(python!=null && dir!=null)
        val p=ProcessBuilder(python,"tests/volume_arm.py","--remote-bridge")
            .directory(File(checkNotNull(dir)).absoluteFile.parentFile)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val output=DataOutputStream(p.outputStream)
        val input=DataInputStream(p.inputStream)
        val wire=object:RemoteWire {
            fun message(op:Int,value:Int,index:Int,size:Int) {
                output.writeByte(op)
                output.writeShort(value)
                output.writeShort(index)
                output.writeShort(size)
            }
            override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
                message(request,value,index,size)
                output.flush()
                return ByteArray(size).also { input.readFully(it) }
            }
            override fun send(bytes:ByteArray):Boolean {
                message(0x57,1,0,bytes.size)
                output.write(bytes)
                output.flush()
                return input.read()==1
            }
        }
        try {
            // Emulator startup and instruction replay do not run in real time.
            val link=RemoteLink(wire,nanoTime={ 0L })
            var screen=link.read()
            assertEquals(2,screen.mode)
            assertSame(screen.pixels,link.read().also { screen=it }.pixels)
            fun press(key:RemoteKey,mode:Int,long:Boolean=false) {
                val n=screen.command
                link.press(screen,key,long)
                screen=link.read()
                assertEquals(2,screen.result)
                assertEquals(n+1,screen.command)
                assertEquals(mode,screen.mode)
            }
            press(UP,2)
            press(PLAY,9)
            press(POWER,2)
            press(DOWN,2)
            press(SHUTTER,3)
            press(PLAY,3,true)
            press(UP,11,true)
            press(POWER,3)
            press(POWER,2)
            output.close()
            assertTrue(p.waitFor(10,TimeUnit.SECONDS))
            assertEquals(0,p.exitValue())
        } finally { p.destroyForcibly() }
    }
}
