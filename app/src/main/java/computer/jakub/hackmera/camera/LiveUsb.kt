package computer.jakub.hackmera.camera

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.hardware.usb.UsbManager
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** Only the dedicated Hackmera disk descriptor opts into the status channel.
 * No interface claims, raw storage transfers or video requests. Clock sync and
 * signed updates require separate, explicit actions. */
class LiveUsb(private val app:Application,private val scope:CoroutineScope,
    private val stage:(Stage)->Unit={},
    private val measure:(UsbDeviceConnection,CameraReport,()->Boolean)->Unit={_,_,_->}) {
    enum class Stage {
        IDENTITY, LINK, CARD, PERMISSION_NEEDED, PERMISSION_REQUESTED,
        REQUEST_FAILED, PERMISSION_GRANTED, NO_PERMISSION, READING, READ_FAILED, READY, STOPPED
    }
    val permissionAction=app.packageName+".USB_INFO"
    private val usb=app.getSystemService(UsbManager::class.java)
    private val lock=Mutex()
    private var device:UsbDevice?=null
    @Volatile private var session=0
    var syncing by mutableStateOf(false)
        private set
    var syncMessage by mutableStateOf<String?>(null)
        private set
    private var poll:Job?=null
    var report by mutableStateOf<CameraReport?>(null)
        private set
    var updatePort by mutableStateOf<UpdatePort?>(null)
        private set
    var transferring by mutableStateOf(false)
        private set
    var permissionNeeded by mutableStateOf(false)
        private set
    var unavailable by mutableStateOf(false)
        private set
    var offered by mutableStateOf(false)
        private set

    var identity by mutableStateOf<SensorReport?>(null)
        private set
    var identityMode by mutableStateOf(false)
        private set
    internal var link by mutableStateOf<HybridStatus?>(null)
        private set
    val hardware get()=if(identityMode) identity?.hardware ?: HardwareMatch.UNKNOWN
        else link?.hardware ?: HardwareSupport.live(report,updatePort)

    private fun idReader(d:UsbDevice)=d.vendorId==0x1b3f && d.productId==0x8301 && d.productName=="Hackmera ID"
    private fun linkReader(d:UsbDevice)=d.vendorId==0x1b3f && d.productId==0x8301 && d.productName=="Hackmera Link"
    private fun supported(d:UsbDevice)=runCatching {
        (idReader(d) || linkReader(d) || d.manufacturerName=="Hackmera" && d.productName=="Hackmera Card") &&
            d.interfaceCount==1 && d.getInterface(0).let {
                it.interfaceClass==UsbConstants.USB_CLASS_MASS_STORAGE &&
                    it.interfaceSubclass==6 && it.interfaceProtocol==80
            }
    }.getOrDefault(false)

    fun stop() {
        if(offered) stage(Stage.STOPPED)
        session++
        syncMessage=null
        syncing=false
        poll?.cancel()
        poll=null
        report=null
        updatePort=null
        transferring=false
        device=null
        identity=null
        identityMode=false
        link=null
        permissionNeeded=false
        unavailable=false
        offered=false
    }

    fun observe(devices:List<UsbDevice>,visible:Boolean):Boolean {
        val cameras=devices.filter(::supported)
        val candidate=cameras.singleOrNull()
        if(!visible || candidate==null || usb==null) {
            stop()
            return cameras.isNotEmpty()
        }
        if(device!=candidate || identityMode!=idReader(candidate)) stop()
        if(!offered) stage(when {
            idReader(candidate) -> Stage.IDENTITY
            linkReader(candidate) -> Stage.LINK
            else -> Stage.CARD
        })
        identityMode=idReader(candidate)
        device=candidate
        offered=true
        val previouslyNeeded=permissionNeeded
        permissionNeeded=!runCatching { usb.hasPermission(candidate) }.getOrDefault(false)
        if(permissionNeeded) {
            if(!previouslyNeeded) stage(Stage.PERMISSION_NEEDED)
            poll?.cancel()
            identity=null
            link=null
            report=null
            updatePort=null
            return true
        }
        if(poll?.isActive==true) return true
        stage(Stage.PERMISSION_GRANTED)
        poll=scope.launch {
            stage(Stage.READING)
            var first=true
            while(isActive) {
                val idOnly=identityMode
                val ticket=session
                val result=lock.withLock { withContext(Dispatchers.IO) { read(candidate,idOnly,if(first) ticket else null) } }
                ensureActive()
                if(device!=candidate || ticket!=session) break
                report=result?.camera
                updatePort=result?.port
                identity=result?.identity
                link=result?.link
                unavailable=result==null
                if(result==null) {
                    stage(Stage.READ_FAILED)
                    break
                }
                if(first) stage(Stage.READY)
                first=false
                delay(5000)
            }
        }
        return true
    }

    /** Recheck the selected device rather than trusting broadcast extras. */
    internal fun permissionReply() {
        if(offered && permissionNeeded) stage(Stage.NO_PERMISSION)
    }

    fun request() {
        val current=device ?: return
        val action=Intent(permissionAction).setPackage(app.packageName)
        runCatching {
            val callback=PendingIntent.getBroadcast(app,0,action,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            stage(Stage.PERMISSION_REQUESTED)
            usb.requestPermission(current,callback)
        }.onFailure { unavailable=true;stage(Stage.REQUEST_FAILED) }
    }

    private class Connection(private val port:UsbDeviceConnection):TimeSync.Channel,DirectUpdate.Wire {
        override fun camera()=read()
        override fun status():UpdatePort {
            val result=ByteArray(64)
            check(port.controlTransfer(0xc0,0x49,1,0,result,result.size,600)==result.size) {
                "Can’t read update status. Check the cable and reconnect."
            }
            return UpdatePort.read(result)
        }
        override fun send(request:Int,index:Int,bytes:ByteArray):Boolean {
            require(request in 0x50..0x53 && bytes.size in 1..512 && index in 0..65535)
            return port.controlTransfer(0x40,request,1,index,bytes,bytes.size,1500)==bytes.size
        }
        override fun read():CameraReport {
            val result=ByteArray(64)
            check(port.controlTransfer(0xc0,0x48,1,0,result,result.size,600)==result.size)
            return CameraReport.read(result)
        }
        override fun send(data:ByteArray):Boolean =
            port.controlTransfer(0x40,0x54,1,0,data,data.size,950)==data.size
    }

    private fun readLink(port:UsbDeviceConnection,op:Int,argument:Int):HybridStatus? {
        require(op in HybridClock.READ..HybridClock.APPLY)
        val bytes=ByteArray(64)
        val count=port.controlTransfer(0xc0,op,argument and 65535,argument ushr 16,bytes,bytes.size,950)
        return if(count==bytes.size) HybridStatus.read(bytes) else null
    }

    /** Never queue an adjustment across a permission dialog or a new connection. */
    fun syncClock() {
        val current=device ?: return
        val expected=report ?: return
        if(syncing || transferring || expected.firstYear==null || expected.ejected) return
        val hybrid=link
        if(linkReader(current) && hybrid==null)return
        val ticket=session
        syncing=true
        syncMessage=null
        scope.launch {
            try {
                val result=lock.withLock {
                    check(ticket==session)
                    withContext(Dispatchers.IO) {
                        check(usb.hasPermission(current))
                        val port=checkNotNull(usb.openDevice(current))
                        try {
                            if(hybrid!=null) {
                                check(linkReader(current))
                                val verified=HybridClock.sync(hybrid,HybridClock.Wire { op,arg ->
                                    check(ticket==session && usb.hasPermission(current))
                                    readLink(port,op,arg)
                                })
                                Reading(camera=verified.camera,link=verified)
                            } else {
                                var id=java.util.concurrent.ThreadLocalRandom.current().nextInt()
                                while(id==0 || id==expected.receipt) id++
                                Reading(camera=TimeSync.sync(expected,Connection(port),id))
                            }
                        } finally { port.close() }
                    }
                }
                if(ticket==session) {
                    report=result.camera
                    link=result.link
                    syncMessage="Camera clock verified. New photos and videos will use this local time."
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                if(ticket==session) syncMessage=if(e is IllegalStateException && e.message?.startsWith("The ")==true)
                    e.message else "Couldn’t confirm the time. Check the connection and try again."
            } finally { if(ticket==session) syncing=false }
        }
    }

    fun connectionId()=session

    /** Software operations require a fresh read, never the polling cache. */
    internal suspend fun confirmLink(id:Int,expected:HybridStatus):HybridStatus=lock.withLock {
        val current=checkNotNull(device) { "Reconnect the same camera." }
        check(session==id && !syncing && !transferring && linkReader(current) &&
            expected.hardware==HardwareMatch.SUPPORTED)
        val fresh=withContext(Dispatchers.IO) { read(current,false)?.link }
        check(session==id && current==device && fresh!=null &&
            fresh.hardware==HardwareMatch.SUPPORTED && fresh.camera.sameSession(expected.camera)) {
            "The live hardware check changed. Reconnect the same camera."
        }
        fresh
    }
    internal suspend fun confirmIdentity(id:Int,expected:SensorReport):SensorReport=lock.withLock {
        val current=checkNotNull(device) { "Reconnect the camera you checked." }
        check(session==id && identityMode && identity?.sameCheck(expected)==true &&
            expected.hardware==HardwareMatch.SUPPORTED) { "Check this camera before changing its software." }
        val fresh=withContext(Dispatchers.IO) { read(current,true)?.identity }
        check(session==id && current==device && fresh!=null && fresh.sameCheck(expected)) {
            "The live hardware check changed. Reconnect the same camera and card."
        }
        fresh
    }

    /** Called only after the phone has backed up the card. Do not retain an
     * open device handle while waiting for permission or backing up files. */
    internal suspend fun transfer(id:Int,expected:CameraReport,prepared:UpdatePort,
        image:Firmware,consent:Boolean,backedUp:Boolean,beforeApproval:(String)->Unit,
        progress:(Float)->Unit):UpdatePort = withContext(Dispatchers.Main.immediate) {
        val current=checkNotNull(device) { "Reconnect the camera to check its software." }
        check(!syncing && !transferring && id==session && updatePort==prepared &&
            report?.sameSession(expected)==true) { "The connection changed. Review the camera again." }
        transferring=true
        try {
            val result=lock.withLock {
                check(id==session && usb.hasPermission(current)) { "Allow access to this camera and try again." }
                withContext(Dispatchers.IO) {
                    fun guard() {
                        ensureActive()
                        check(id==session) { "Connection changed. Reconnect before trying again." }
                    }
                    guard()
                    val port=checkNotNull(usb.openDevice(current)) { "Android couldn’t open the camera." }
                    try {
                        DirectUpdate.transfer(expected,prepared,image,Connection(port),consent,backedUp,
                            { ticket->guard();beforeApproval(ticket);guard() }) { value->guard();progress(value) }
                    } finally { port.close() }
                }
            }
            if(id==session) updatePort=result
            result
        } finally { if(id==session) transferring=false }
    }

    private data class Reading(val camera:CameraReport?=null,val port:UpdatePort?=null,val identity:SensorReport?=null,val link:HybridStatus?=null)
    private fun read(current:UsbDevice,idOnly:Boolean,probeSession:Int?=null)=runCatching {
        if(!usb.hasPermission(current)) return@runCatching null
        val port=usb.openDevice(current) ?: return@runCatching null
        try {
            if(idOnly) {
                check(idReader(current))
                val bytes=ByteArray(64)
                check(port.controlTransfer(0xc0,0x4a,1,0x484d,bytes,bytes.size,950)==bytes.size)
                return@runCatching Reading(identity=SensorReport.live(bytes))
            }
            if(linkReader(current)) {
                val status=checkNotNull(readLink(port,HybridClock.READ,HybridClock.STATUS))
                // Optional debug counters share this validated HLK1 connection.
                // Neither a failed sample nor an unplug can approve an operation.
                if(probeSession==session && status.hardware==HardwareMatch.SUPPORTED)
                    runCatching { measure(port,status.camera) { probeSession==session } }
                return@runCatching Reading(camera=status.camera,link=status)
            }
            val wire=Connection(port)
            val camera=wire.read()
            val status=if(camera.sequence==0L) null else runCatching { wire.status() }.getOrNull()
            Reading(camera,status?.takeIf { it.matches(camera) })
        } finally { port.close() }
    }.getOrNull()
}
