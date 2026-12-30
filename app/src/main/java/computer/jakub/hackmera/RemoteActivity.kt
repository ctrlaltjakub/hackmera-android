package computer.jakub.hackmera

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal fun isRemote(d:UsbDevice)=runCatching {
    d.manufacturerName=="Hackmera" && d.productName=="Hackmera Remote" &&
        d.interfaceCount==1 && d.getInterface(0).let {
            it.interfaceClass==255 && it.interfaceSubclass==0x48 &&
                it.interfaceProtocol==1 && it.endpointCount==0
        }
}.getOrDefault(false)

private class Pipe(private val usb:UsbDeviceConnection):RemoteWire {
    override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
        val data=ByteArray(size)
        if(usb.controlTransfer(0xc0,request,value,index,data,size,650)!=size)
            throw IOException("Screen disconnected. Check the cable and camera before trying again.")
        return data
    }
    override fun send(bytes:ByteArray)=
        usb.controlTransfer(0x40,0x57,1,0,bytes,bytes.size,650)==bytes.size

    override fun sendFiles(bytes:ByteArray)=
        usb.controlTransfer(0x40,0x58,1,0,bytes,bytes.size,650)==bytes.size
}

private const val CHECK_RECORDING="Check the camera screen. If it’s still recording, press the camera’s shutter once to stop."

@Composable
internal fun RemoteContent(screen:RemoteScreen?,busy:Boolean,note:String?,failure:String?,video:RemoteVideo,
                           close:()->Unit,retry:()->Unit,switchFiles:(()->Unit)?=null,press:(RemoteKey,Boolean)->Unit) {
    if(failure!=null) {
        Box(Modifier.fillMaxSize().background(Paper).displayCutoutPadding(),contentAlignment=Alignment.Center) {
            Column(Modifier.widthIn(max=500.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Title("Remote paused")
                if(video!=RemoteVideo.NONE) Copy("$CHECK_RECORDING Wait for saving to finish before reconnecting.")
                Copy(failure)
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Button(onClick=retry) { Text("Try again") }
                    TextButton(onClick=close) { Text("Close remote") }
                }
            }
        }
        return
    }

    var leaving by remember { mutableStateOf(false) }
    fun exit() {
        if(video==RemoteVideo.POSSIBLE) leaving=true else close()
    }
    BackHandler(enabled=video==RemoteVideo.POSSIBLE && !leaving) { exit() }
    RemoteFace(screen,busy || leaving,note,::exit,switchFiles,press)
    if(leaving) AlertDialog(
        onDismissRequest={ leaving=false },
        title={ Text("Close remote?") },
        text={ Text("Closing the remote won’t stop recording. $CHECK_RECORDING") },
        confirmButton={ TextButton(onClick=close) { Text("Close remote") } },
        dismissButton={ TextButton(onClick={ leaving=false }) { Text("Stay") } }
    )
}

@Composable
internal fun WaitingForFiles(timedOut:Boolean,close:()->Unit) {
    Box(Modifier.fillMaxSize().background(Paper).displayCutoutPadding(),contentAlignment=Alignment.Center) {
        Column(Modifier.widthIn(max=450.dp).verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(timedOut) {
                Title("Still waiting for the drive")
                Copy("If you see USB, close Remote and check the Camera tab. Otherwise stop any recording, wait for saving to finish, then unplug. Return to SELECT MODE and reconnect once.")
            } else {
                CircularProgressIndicator()
                Title("Switching to files…")
                Copy("Keep the camera connected.")
            }
            TextButton(onClick=close) { Text("Close remote") }
        }
    }
}

/** Separate activity so leaving the remote restores the previous window and orientation. */
class RemoteActivity:ComponentActivity() {
    private val usb by lazy { getSystemService(UsbManager::class.java) }
    private val action by lazy { packageName+".USB_REMOTE" }
    private var screen by mutableStateOf<RemoteScreen?>(null)
    private var failure by mutableStateOf<String?>(null)
    private var note by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var video by mutableStateOf(RemoteVideo.NONE)
    private val lock=Mutex()
    private var run:Job?=null
    private var loop:RemoteLoop?=null
    // A delivered request isn't a drive. Wait for Android's independent
    // storage observation, then let Camera handle its normal checks.
    private var waiting by mutableStateOf(false)
    private var timedOut by mutableStateOf(false)
    private var fileWait:Job?=null
    private var active=false
    private val access=RemoteAccess()
    private val receiver=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent) {
            if(!active) return
            if(!waiting) connect()
            else if(timedOut && intent.action==UsbManager.ACTION_USB_DEVICE_ATTACHED && driveAppeared()) finish()
        }
    }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val saved=savedInstanceState?.getString("remoteVideo")
        video=RemoteVideo.entries.firstOrNull { it.name==saved } ?: RemoteVideo.NONE
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window,window.decorView).apply {
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        ContextCompat.registerReceiver(this,receiver,IntentFilter().apply {
            addAction(action)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        },ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent { Theme {
            val shown=screen
            val worker=loop
            if(waiting) WaitingForFiles(timedOut,::finish)
            else RemoteContent(shown,busy,note,failure,video,::finish,{ connect(retry=true) },{
                if(shown!=null && worker!=null) requestFiles(worker,shown)
            }) { key,held ->
                if(shown?.ready==true && !busy && !waiting && loop===worker && worker?.press(shown,key,held)==true) {
                    busy=true
                    video=video.queued(key)
                }
            }
        } }
    }

    private fun requestFiles(worker:RemoteLoop,shown:RemoteScreen) {
        if(!active || waiting || busy || loop!==worker || !shown.canSwitchToFiles ||
            video==RemoteVideo.POSSIBLE || !worker.switchToFiles(shown)) return
        waiting=true
        timedOut=false
        fileWait=lifecycleScope.launch {
            val start=android.os.SystemClock.elapsedRealtime()
            while(active && waiting && loop===worker) {
                delay(250)
                val found=withContext(Dispatchers.IO) { driveAppeared() }
                if(found && waiting && active && loop===worker) {
                    finish()
                    return@launch
                }
                if(android.os.SystemClock.elapsedRealtime()-start>=8000) {
                    // A late attachment will still be seen by the receiver.
                    // Don't keep the display or the polling loop running.
                    timedOut=true
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    return@launch
                }
            }
        }
    }

    private fun driveAppeared()=runCatching {
        val devices=usb?.deviceList?.values?.toList().orEmpty()
        devices.none(::isRemote) && cameraAddress(devices)!=null
    }.getOrDefault(false)

    override fun onSaveInstanceState(outState:Bundle) {
        outState.putString("remoteVideo",video.name)
        super.onSaveInstanceState(outState)
    }

    private fun stop(keepSelection:Boolean=false) {
        fileWait?.cancel()
        fileWait=null
        if(!keepSelection) access.stopped()
        run?.cancel()
        run=null
        loop=null
        screen=null
        busy=false
        note=null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun connect(retry:Boolean=false) {
        try {
            val manager=checkNotNull(usb)
            val selected=manager.deviceList.values.filter(::isRemote)
            val device=selected.singleOrNull()
            val decision=access.select(device?.deviceName,device!=null && manager.hasPermission(device),retry)
            if(decision==RemoteAccess.Action.KEEP) return
            stop(keepSelection=true)
            failure=null
            if(device==null) {
                failure=if(selected.isEmpty()) "Camera disconnected. To reconnect, close Remote and open Camera remote."
                    else "Connect only one camera in remote mode."
                return
            }
            if(decision==RemoteAccess.Action.RETRY) {
                failure="Allow USB access to view and control the camera."
                return
            }
            if(decision==RemoteAccess.Action.ASK) {
                note="Allow USB access on this phone"
                manager.requestPermission(device,PendingIntent.getBroadcast(this,device.deviceId,
                    Intent(action).setPackage(packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                return
            }
            val worker=RemoteLoop()
            loop=worker
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            run=lifecycleScope.launch(Dispatchers.IO) {
                try {
                    lock.withLock {
                        val conn=manager.openDevice(device) ?: throw IOException("Couldn’t open the camera. Check USB access.")
                        try {
                            worker.run(Pipe(conn),onFiles={ state ->
                                runOnUiThread {
                                    if(loop===worker) when(state) {
                                        RemoteFiles.DECLINED -> {
                                            fileWait?.cancel()
                                            waiting=false
                                            busy=false
                                        }
                                        RemoteFiles.SENDING -> { screen=null;note=null }
                                        RemoteFiles.SENT,RemoteFiles.UNCERTAIN -> Unit
                                    }
                                }
                            }) { next,info ->
                                runOnUiThread {
                                    if(loop===worker) {
                                        if(screen?.command!=next.command || info!=null || !next.ready) busy=false
                                        video=video.observed(next,busy)
                                        screen=next
                                        note=info
                                    }
                                }
                            }
                        } finally { conn.close() }
                    }
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) {
                    withContext(Dispatchers.Main) {
                        if(loop===worker) {
                            waiting=false
                            failure=if(e is IOException) e.message ?: "Camera disconnected." else "Couldn’t communicate with this camera."
                            stop()
                        }
                    }
                }
            }
        } catch(_:Exception) {
            stop()
            failure="Android couldn’t open this USB device. Check the connection and try again."
        }
    }

    override fun onResume() { super.onResume();active=true;connect() }
    override fun onPause() {
        active=false
        // Android can launch Camera itself when storage appears. Do not
        // leave a dead Remote window behind it or replay a request.
        if(waiting && !isFinishing) finish()
        stop()
        super.onPause()
    }
    override fun onDestroy() { unregisterReceiver(receiver);super.onDestroy() }
}
