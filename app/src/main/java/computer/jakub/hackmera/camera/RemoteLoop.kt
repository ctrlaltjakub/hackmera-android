package computer.jakub.hackmera.camera

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Keep the file and playback state fixed across moving video frames.
 * Legacy screens and static selections retain the pixel check. */
internal data class RemoteTarget(val session:Int,val command:Int,val mode:Int,val controls:Int,val navigation:Boolean,
                                 val menuCursor:Int?,val galleryPlace:Int,val shortcuts:Int,val pixelHash:Int?)
internal val RemoteScreen.gestureTarget get()=RemoteTarget(session,command,mode,controls,navigation,
    menuCursor,galleryPlace,shortcuts,when(mode) {
        2 -> if(menuCursor==null) hash else null
        6 -> if(gallery==RemoteGallery.PLAYING || gallery==RemoteGallery.PAUSED) null else hash
        9,10,11,12,13 -> hash
        else -> null
    })

/** DECLINED means no OUT request was sent. SENT confirms only the USB
 * transfer. Both SENT and UNCERTAIN retire the Remote connection. */
enum class RemoteFiles { SENDING, SENT, UNCERTAIN, DECLINED }

/** All control transfers happen on one worker. Only the displayed session
 * can submit a key. An action expires if the phone stalls while drawing. */
class RemoteLoop {
    private sealed class Request(val seen:RemoteScreen) {
        private val at=System.nanoTime()
        fun current(screen:RemoteScreen)=seen.gestureTarget==screen.gestureTarget &&
            System.nanoTime()-at<=750_000_000L
        class Press(screen:RemoteScreen,val key:RemoteKey,val held:Boolean):Request(screen)
        class Files(screen:RemoteScreen):Request(screen)
    }
    private val gestures=Channel<Request>(1)
    private val filesQueued=AtomicBoolean(false)
    fun press(screen:RemoteScreen,key:RemoteKey,held:Boolean) =
        !filesQueued.get() && screen.supports(key,held) && gestures.trySend(Request.Press(screen,key,held)).isSuccess

    fun switchToFiles(screen:RemoteScreen):Boolean {
        if(!screen.canSwitchToFiles || !filesQueued.compareAndSet(false,true)) return false
        if(gestures.trySend(Request.Files(screen)).isSuccess) return true
        filesQueued.set(false)
        return false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(wire:RemoteWire,onFiles:(RemoteFiles)->Unit={},show:(RemoteScreen,String?)->Unit) {
        val context=currentCoroutineContext()
        val link=RemoteLink(wire,checkActive={ context.ensureActive() })
        var waiting:Long?=null
        var waitingForUs=false
        var lastNotice:String?=null
        var until=0L
        fun ms()=TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
        fun text(s:String?) {
            lastNotice=s
            until=ms()+2400
        }
        try {
            while(true) {
                currentCoroutineContext().ensureActive()
                val start=ms()
                val screen=link.read()
                if(screen.result==1) {
                    if(waiting==null) waiting=start
                    if(ms()-waiting>3000) throw IOException("The camera is still busy. Check it before pressing another button.")
                } else {
                    if(waitingForUs) text(when(screen.result) {
                        3 -> "The camera was busy. Try again."
                        4 -> "The screen changed. Try again."
                        5 -> "Confirm on the camera."
                        else -> null
                    })
                    waitingForUs=false
                    waiting=null
                }
                show(screen,lastNotice?.takeIf { ms()<until })
                // Select exactly one winner. A cancellable timeout around receive()
                // can consume a press, then discard it if the worker wakes up late.
                val event=select<Request?> {
                    gestures.onReceive { it }
                    onTimeout((80-(ms()-start)).coerceAtLeast(0)) { null }
                } ?: continue
                currentCoroutineContext().ensureActive()
                if(event is Request.Files) {
                    // Refresh even on a pixel cache hit. The host can only use
                    // this new offer if the displayed Menu selection still matches.
                    val next=if(screen.canSwitchToFiles && event.current(screen)) link.read() else screen
                    if(!next.canSwitchToFiles || !event.current(next)) {
                        filesQueued.set(false)
                        onFiles(RemoteFiles.DECLINED)
                        text("The screen changed. Return to Menu to switch to files.")
                        show(next,lastNotice)
                        continue
                    }
                    onFiles(RemoteFiles.SENDING)
                    val delivered=try {
                        link.switchToFiles(next)
                    } catch(e:CancellationException) {
                        throw e
                    } catch(_:Exception) {
                        false
                    }
                    onFiles(if(delivered) RemoteFiles.SENT else RemoteFiles.UNCERTAIN)
                    return
                }
                check(event is Request.Press)
                if(!screen.supports(event.key,event.held) || !event.current(screen)) {
                    text("The screen changed. Try again.")
                    // No camera command will complete this press. Release the
                    // pending UI state immediately, even on a slow USB link.
                    show(screen,lastNotice)
                    continue
                }
                link.press(screen,event.key,event.held)
                waitingForUs=true
            }
        } finally { gestures.close() }
    }
}
