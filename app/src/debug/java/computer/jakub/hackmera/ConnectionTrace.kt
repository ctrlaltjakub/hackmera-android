package computer.jakub.hackmera

import android.app.Application
import android.os.SystemClock
import computer.jakub.hackmera.camera.CameraReport
import computer.jakub.hackmera.camera.LiveUsb
import java.io.File
import java.util.concurrent.Executors

/** Debug builds only. No identifiers, paths, media, settings or exceptions.
 * This works offline when the phone's USB port is in use by the camera. */
internal class ConnectionTrace(app:Application) {
    private val dir=app.noBackupFilesDir
    private val worker=Executors.newSingleThreadExecutor()
    private fun record(text:String) {
        val t=SystemClock.elapsedRealtime()
        worker.execute {
            runCatching {
                val path=File(dir,"connection.log")
                if(path.length()>12_000) path.writeText("")
                path.appendText("$t $text\n")
            }
        }
    }
    fun usb(storage:Boolean,remote:Boolean,startup:Boolean)=
        record("usb=${storage || remote || startup} storage=$storage remote=$remote startup=$startup")
    fun live(stage:LiveUsb.Stage)=record("live=$stage")
    fun probe(port:android.hardware.usb.UsbDeviceConnection,link:CameraReport,current:()->Boolean) {
        LinkProbe.sample(link,current,::record) { value,packet ->
            port.controlTransfer(0xc0,0x4b,value,0x484d,packet,packet.size,500)
        }
    }
    fun picking()=record("folder requested")
    fun cancelled()=record("folder cancelled")
    fun reading(auto:Boolean)=record("reading auto=$auto")
    fun failed(error:Exception)=record("failed "+error.javaClass.simpleName)
    fun linked(write:Boolean,known:Boolean,space:Boolean,photos:Int,raw:Int,video:Int)=
        record("linked write=$write known=$known space=$space photos=$photos raw=$raw videos=$video")
    fun disconnected(user:Boolean)=record("disconnected user=$user")
}
