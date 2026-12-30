package computer.jakub.hackmera

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.runtime.*
import computer.jakub.hackmera.ui.*
import kotlinx.coroutines.*

/** Debug-only control interface. Do not query disk, webcam or remote modes. */
internal class StartupLab(
    private val app:Application, private val scope:CoroutineScope, private val callback:String
) {
    private val usb=app.getSystemService(UsbManager::class.java)
    private var device:UsbDevice?=null
    private var session:StartupSession?=null
    private var task:Job?=null
    private var generation=0
    var count by mutableIntStateOf(0)
        private set
    var permission by mutableStateOf(false)
        private set
    var working by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var report by mutableStateOf<StartupSession.Report?>(null)
        private set

    private fun supported(d:UsbDevice)=runCatching {
        d.productName=="Hackmera startup lab" && d.interfaceCount==1 && d.getInterface(0).let {
            it.interfaceClass==255 && it.interfaceSubclass==0 && it.interfaceProtocol==0 &&
                it.endpointCount==0
        }
    }.getOrDefault(false)

    fun observe(devices:List<UsbDevice>) {
        val matches=devices.filter(::supported)
        val current=matches.singleOrNull()
        val granted=current!=null && usb?.hasPermission(current)==true
        if(current!=device || !granted && permission) {
            stop()
            session=null
            message=null
        }
        device=current
        count=matches.size
        permission=granted
    }

    fun stop() {
        generation++
        task?.cancel()
        report=null
        working=false
        message=null
    }

    fun request() {
        val current=device ?: return
        val intent=Intent(callback).setPackage(app.packageName)
        runCatching {
            val result=PendingIntent.getBroadcast(app,7,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            usb.requestPermission(current,result)
        }.onFailure { message="Unable to request access. Check the USB connection." }
    }

    private class Port(private val port:UsbDeviceConnection):StartupSession.Wire {
        override fun readReport():ByteArray? {
            val bytes=ByteArray(256)
            val n=port.controlTransfer(0xc0,StartupSession.STATUS,1,StartupSession.TAG,bytes,bytes.size,350)
            return if(n<=0) null else bytes.copyOf(n)
        }
        override fun requestRestart(command:ByteArray):Boolean {
            require(command.size==40)
            return port.controlTransfer(0x40,StartupSession.RESTART,1,StartupSession.TAG,command,40,800)==40
        }
    }

    fun read(file:Uri?=null)=communicate(file,false)
    fun restart()=communicate(null,true)

    private fun communicate(file:Uri?,restart:Boolean) {
        val current=device ?: return
        if(!permission || working || task?.isCompleted==false) return
        val previous=report
        if(restart && previous?.ready!=true) return
        val original=session
        val epoch=++generation
        working=true
        message=null
        task=scope.launch {
            try {
                val (key,next)=withContext(Dispatchers.IO) {
                    val key=if(file!=null) {
                        val bytes=ByteArray(StartupSession.SIZE)
                        checkNotNull(app.contentResolver.openInputStream(file)).buffered().use { stream ->
                            java.io.DataInputStream(stream).readFully(bytes)
                            require(stream.read()==-1)
                        }
                        StartupSession.parse(bytes)
                    } else checkNotNull(original)
                    require(key.vendor==current.vendorId && key.product==current.productId)
                    ensureActive()
                    check(usb.hasPermission(current) && supported(current))
                    val connection=checkNotNull(usb.openDevice(current))
                    try {
                        val port=Port(connection)
                        val result=if(restart) key.restart(port,checkNotNull(previous)) else key.read(port)
                        key to result
                    } finally { connection.close() }
                }
                if(epoch==generation) {
                    session=key
                    report=next
                    if(restart) message="Restart confirmed. Build ${next.build} ran."
                }
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(_:Exception) {
                if(epoch==generation) {
                    report=null
                    if(file!=null) session=null
                    message=if(restart) "Restart unconfirmed. Read the report before trying again."
                        else "No matching startup report. Check the test session and cable."
                }
            } finally { if(epoch==generation) working=false }
        }
    }
    fun hasSession()=session!=null
}

@Composable internal fun startupPanel(hub:Hub):Boolean {
    val lab=hub.startup
    if(lab.count==0) return false
    val chooser=rememberLauncherForActivityResult(OpenDocument()) { uri -> if(uri!=null) lab.read(uri) }
    val ready=!lab.working && hub.busy==null && !hub.live.transferring && !hub.live.syncing
    val report=lab.report
    Panel(background=Ink) {
        SmallLabel("USB TEST")
        Title("Camera startup")
        when {
            lab.count>1 -> Copy("Connect just one test camera.")
            !lab.permission -> {
                Copy("Allow Hackmera to read the test camera’s startup report.")
                Action("Allow USB access",Mark.Usb,ready,Gold,lab::request)
            }
            report==null -> {
                Copy("Choose the session file that came with this test build. It stays on your phone.")
                if(lab.hasSession()) Action("Read report",Mark.Refresh,ready,Gold) { lab.read() }
                Action("Open session file",Mark.Upload,ready,if(lab.hasSession()) Mint else Gold) {
                    chooser.launch(arrayOf("*/*"))
                }
            }
            else -> {
                Copy("Start ${report.cycle+1} · Build ${report.build} ran")
                Copy(when {
                    !report.ready -> "This session can’t restart again. Keep the report for inspection."
                    report.staged -> "Build 2 is ready for one trial. Keep USB connected while it starts."
                    report.build==2 -> "The trial ran. Restart to return to build 1."
                    else -> "Restart the test software and check that build 1 comes back."
                })
                if(report.ready) Action(if(lab.working) "Checking startup…" else "Restart camera",
                    Mark.Refresh,ready,Gold,lab::restart)
            }
        }
        lab.message?.let { Copy(it) }
    }
    return true
}
