package computer.jakub.hackmera

import android.net.LocalSocket
import android.net.LocalSocketAddress
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.ui.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class) class RemoteTest {
    @get:Rule val test=createAndroidComposeRule<RemoteActivity>()

    private val legacyKeys=listOf(RemoteKey.POWER,RemoteKey.SHUTTER,RemoteKey.UP,RemoteKey.DOWN,RemoteKey.PLAY)

    @Test fun offline() {
        test.onNodeWithText("Remote paused").assertExists()
        test.onNodeWithText("Try again").performClick()
        test.onNodeWithText("Close remote").assertExists()
        test.onNodeWithContentDescription("Shutter").assertDoesNotExist()
    }


    private fun awaitWindow() {
        // Phones can recreate the activity in landscape after the first frame.
        // On tablets and split screens the system can keep portrait. Exercise
        // every target in that window instead of assuming rotation is allowed.
        // A semantics query waits for the next frame of the Compose
        // root. On API 26 rotation can detach that root during the wait.
        // Observe the active window directly until it owns focus instead.
        test.waitUntil(8000) {
            var ready=false
            test.activityRule.scenario.onActivity { activity ->
                val view=activity.window.decorView
                val flexible=activity.resources.configuration.smallestScreenWidthDp>=600 ||
                    activity.isInMultiWindowMode
                ready=view.isAttachedToWindow && view.hasWindowFocus() &&
                    view.width>0 && view.height>0 && (flexible || view.width>view.height)
            }
            ready
        }
    }

    @Test fun mirroredGeometry() {
        awaitWindow()
        val frame=RemoteScreen(1,1,1,2,false,0,0,ByteArray(25600))
        val commands=mutableListOf<RemoteKey>()
        test.runOnUiThread {
            test.activity.setContent {
                Theme { RemoteFace(frame,false,null,{}) { key,held ->
                    Assert.assertFalse(held)
                    commands.add(key)
                } }
            }
        }
        val root=test.onRoot().fetchSemanticsNode().boundsInRoot
        val lcd=test.onNodeWithContentDescription("Camera screen · Menu").fetchSemanticsNode().boundsInRoot
        Assert.assertEquals(root.center.x,lcd.center.x,1f)
        Assert.assertEquals(root.center.y,lcd.center.y,1f)
        Assert.assertEquals(2*lcd.height,lcd.width,1f)
        val shell=test.onNodeWithTag("camera shell").fetchSemanticsNode().boundsInRoot
        Assert.assertEquals(shell.width*30/66,lcd.width,1f)
        Assert.assertEquals(shell.height*15/28,lcd.height,1f)
        test.onNodeWithContentDescription("Back to menu").assertDoesNotExist()
        val positions=legacyKeys.map { key->
            val outside=test.onNodeWithContentDescription(key.label).assertIsDisplayed()
            val rect=outside.fetchSemanticsNode().boundsInRoot
            Assert.assertTrue(rect.width>=test.density.density*48-1 && rect.height>=test.density.density*48-1)
            Assert.assertFalse(rect.overlaps(lcd))
            Assert.assertEquals(rect,rect.intersect(root))
            val embedded=test.onNodeWithTag("body/"+key.name).assertIsDisplayed()
            embedded.performTouchInput { click() }
            outside.performTouchInput { click() }
            rect
        }
        positions.forEachIndexed { index,rect ->
            for(other in positions.take(index)) Assert.assertFalse(rect.overlaps(other))
        }
        for((a,b) in listOf(RemoteKey.UP to RemoteKey.DOWN,RemoteKey.DOWN to RemoteKey.PLAY)) {
            val gap=positions[b.ordinal].top-positions[a.ordinal].bottom
            Assert.assertTrue("Button gap $gap px",gap>=test.density.density*15-1)
        }
        test.runOnIdle { Assert.assertEquals(legacyKeys.flatMap { listOf(it,it) },commands) }
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Use the remote").assertIsDisplayed()
        test.onNodeWithText("Tap Shutter to open it.",substring=true).assertExists()
        test.onNodeWithText("Hold Up",substring=true).assertDoesNotExist()
        test.onNodeWithText("Got it").performClick()
    }

    /** Test-only pipe to an isolated lab. No production transport uses sockets. */
    private class SocketWire(s:LocalSocket):RemoteWire {
        val input=DataInputStream(s.inputStream)
        val output=DataOutputStream(s.outputStream)
        fun request(op:Int,value:Int,index:Int,size:Int) {
            output.writeByte(op)
            output.writeShort(value)
            output.writeShort(index)
            output.writeShort(size)
        }
        override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
            request(request,value,index,size)
            return ByteArray(size).also { input.readFully(it) }
        }
        override fun send(bytes:ByteArray)=transfer(0x57,bytes)
        override fun sendFiles(bytes:ByteArray)=transfer(0x58,bytes)
        private fun transfer(op:Int,bytes:ByteArray):Boolean {
            request(op,1,0,bytes.size)
            output.write(bytes)
            return input.read()==1
        }
    }

    /** The guest checks native storage after the socket closes. No drive
     * is attached to Android, so the visible app must still be waiting. */
    private fun hybridFiles(wire:RemoteWire) {
        // Boot the ARM simulator outside the real worker's USB deadline.
        wire.read(0x55,1,0,64)
        val loop=RemoteLoop()
        val first=AtomicReference<RemoteScreen>()
        val failed=AtomicReference<Throwable>()
        val states=mutableListOf<RemoteFiles>()
        val run=CoroutineScope(Dispatchers.IO).launch {
            try {
                loop.run(wire,onFiles={
                    states+=it
                    check(it!=RemoteFiles.DECLINED) { "Files offer expired" }
                }) { screen,_ ->
                    check(screen.canSwitchToFiles && screen.mode==2 && screen.command==0)
                    first.compareAndSet(null,screen)
                }
            } catch(t:Throwable) { failed.set(t) }
        }
        try {
            test.waitUntil(45000) {
                failed.get()?.let { throw it }
                first.get()!=null
            }
            val shown=checkNotNull(first.get())
            var waiting by mutableStateOf(false)
            test.runOnUiThread {
                test.activity.setContent { Theme {
                    if(waiting) WaitingForFiles(false) {}
                    else RemoteContent(shown,false,null,null,RemoteVideo.NONE,{},{},{
                        check(loop.switchToFiles(shown))
                        waiting=true
                    }) { _,_ -> error("Files must never send a camera button") }
                } }
            }
            test.onNodeWithContentDescription("Camera screen · Menu").assertIsDisplayed()
            test.onNodeWithText("Switch to files").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click() }
            test.waitUntil(45000) { run.isCompleted }
            failed.get()?.let { throw it }
            Assert.assertEquals(listOf(RemoteFiles.SENDING,RemoteFiles.SENT),states)
            test.onNodeWithText("Switching to files…").assertIsDisplayed()
            test.onNodeWithText("Switch to files").assertDoesNotExist()
            test.onNodeWithContentDescription("Camera screen · Menu").assertDoesNotExist()
            test.onNodeWithContentDescription("Shutter").assertDoesNotExist()
        } finally { run.cancel() }
    }

    /** Opt in via tools/remote-test.py on a disposable Android emulator.
     * Each guest transfer advances the virtual camera. Use one snapshot per
     * gesture and keep the simulator's wall time out of the USB deadline. */
    @Test fun hybridLinked() {
        val args=InstrumentationRegistry.getArguments()
        val name=args.getString("remoteSocket")
        val mode=args.getString("hybrid")
        Assume.assumeTrue(name!=null && (mode=="photo" || mode=="video" || mode=="navigation" || mode=="files"))
        awaitWindow()
        LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(name,LocalSocketAddress.Namespace.ABSTRACT))
            socket.soTimeout=120000
            val wire=SocketWire(socket)
            if(mode=="files") return@use hybridFiles(wire)
            val link=RemoteLink(wire,nanoTime={ 0L })
            var screen by mutableStateOf(link.read())
            val taps=mutableListOf<Triple<RemoteScreen,RemoteKey,Boolean>>()
            test.runOnUiThread {
                test.activity.setContent {
                    val shown=screen
                    Theme { RemoteFace(shown,false,null,{}) { key,held ->
                        taps.add(Triple(shown,key,held))
                    } }
                }
            }
            fun button(key:RemoteKey)=test.onNodeWithContentDescription(
                if(key==RemoteKey.BACK && screen.mode in listOf(6,11)) "Back" else key.label
            )
            fun verify(expectedMode:Int,command:Int) {
                val shown=screen
                Assert.assertEquals(expectedMode,shown.mode)
                Assert.assertEquals(command,shown.command)
                Assert.assertEquals(if(command==0) 0 else 2,shown.result)
                Assert.assertTrue(shown.limited && shown.ready)
                test.waitForIdle()
                test.onNodeWithContentDescription("Camera screen · "+shown.name).assertIsDisplayed()
                test.onNodeWithContentDescription("Power").assertDoesNotExist()
                for(key in RemoteKey.entries.filter { it!=RemoteKey.POWER }) {
                    val button=button(key).assertIsDisplayed()
                    if(shown.supports(key)) button.assertIsEnabled().assertHasClickAction()
                    else button.assertIsNotEnabled()
                }
            }
            fun tap(key:RemoteKey,expectedMode:Int?=null,hold:Boolean=false):RemoteScreen {
                val duration=if(hold) checkNotNull(key.holdMs(screen.mode))+120 else 0L
                button(key).assertIsEnabled().performTouchInput {
                    if(hold) longClick(durationMillis=duration) else click()
                }
                val (shown,pressed,held)=test.runOnIdle { taps.single().also { taps.clear() } }
                Assert.assertSame(screen,shown)
                Assert.assertEquals(key,pressed)
                Assert.assertEquals(hold,held)
                // Keep both blocking pipe operations off the Android UI thread.
                link.press(shown,pressed,held)
                val next=link.read()
                test.runOnIdle { screen=next }
                verify(expectedMode ?: next.mode,shown.command+1)
                return next
            }
            verify(2,0)
            if(mode=="navigation") {
                hybridNavigation { key,held -> tap(key,hold=held) }
                return@use
            }
            if(mode=="video") {
                tap(RemoteKey.PLAY,4)
                tap(RemoteKey.SHUTTER,5)
                tap(RemoteKey.SHUTTER,4)
            } else {
                tap(RemoteKey.PLAY,3)
                tap(RemoteKey.SHUTTER,3)
            }
            // Read and verify the actual returned menu before closing the pipe.
            tap(RemoteKey.BACK,2)
        }
    }

    @Test fun linked() {
        val args=InstrumentationRegistry.getArguments()
        val name=args.getString("remoteSocket")
        Assume.assumeTrue(name!=null)
        awaitWindow()
        val preview=args.getString("preview")?.toLongOrNull() ?: 0L
        val loop=RemoteLoop()
        val state=AtomicReference<RemoteScreen>()
        val failed=AtomicReference<Throwable>()
        val socket=LocalSocket()
        socket.connect(LocalSocketAddress(name,LocalSocketAddress.Namespace.ABSTRACT))
        socket.soTimeout=45000
        val wire=SocketWire(socket)
        var screen by mutableStateOf<RemoteScreen?>(null)
        test.runOnUiThread {
            test.activity.setContent {
                Theme { RemoteFace(screen,false,null,{}) { key,held ->
                    check(loop.press(checkNotNull(screen),key,held))
                } }
            }
        }
        val run=CoroutineScope(Dispatchers.IO).launch {
            try { loop.run(wire) { s,_ ->
                state.set(s)
                if(screen?.command!=s.command || screen?.hash!=s.hash) screen=s
            } } catch(t:Throwable) { failed.set(t) }
        }
        try {
            var n=0
            fun wait(mode:Int) {
                test.waitUntil(45000) {
                    failed.get()?.let { throw it }
                    state.get()?.let { it.command==n && it.result!=1 && it.mode==mode }==true
                }
                test.waitForIdle()
                test.onNodeWithContentDescription("Camera screen · "+state.get().name).assertIsDisplayed()
            }
            fun tap(key:RemoteKey,mode:Int,long:Boolean=false) {
                val hold=if(long) checkNotNull(key.holdMs(state.get().mode))+120 else 0
                val node=test.onNodeWithContentDescription(key.label).assertIsDisplayed()
                node.performTouchInput { if(long) longClick(durationMillis=hold) else click() }
                n++
                wait(mode)
            }
            wait(2)
            for(k in legacyKeys) test.onNodeWithContentDescription(k.label)
                .assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            if(preview>0) Thread.sleep(preview)
            tap(RemoteKey.UP,2)
            tap(RemoteKey.PLAY,9)
            tap(RemoteKey.POWER,2)
            tap(RemoteKey.DOWN,2)
            tap(RemoteKey.SHUTTER,3)
            if(preview>0) Thread.sleep(preview)
            tap(RemoteKey.UP,3)
            tap(RemoteKey.PLAY,3,true)
            tap(RemoteKey.UP,11,true)
            tap(RemoteKey.SHUTTER,3)
            tap(RemoteKey.SHUTTER,3)
            tap(RemoteKey.POWER,2)
            tap(RemoteKey.DOWN,2)
            tap(RemoteKey.SHUTTER,4)
            tap(RemoteKey.SHUTTER,5)
            tap(RemoteKey.SHUTTER,4)
            Assert.assertEquals(n,state.get().command)
        } finally {
            run.cancel()
            socket.close()
        }
    }
}
