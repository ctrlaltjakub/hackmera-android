package computer.jakub.hackmera

import android.app.Application
import computer.jakub.hackmera.camera.CameraReport
import computer.jakub.hackmera.camera.LiveUsb

@Suppress("UNUSED_PARAMETER")
internal class ConnectionTrace(app:Application) {
    fun usb(storage:Boolean,remote:Boolean,startup:Boolean) {}
    fun live(stage:LiveUsb.Stage) {}
    fun probe(port:android.hardware.usb.UsbDeviceConnection,link:CameraReport,current:()->Boolean) {}
    fun picking() {}
    fun cancelled() {}
    fun reading(auto:Boolean) {}
    fun failed(error:Exception) {}
    fun linked(write:Boolean,known:Boolean,space:Boolean,photos:Int,raw:Int,video:Int) {}
    fun disconnected(user:Boolean) {}
}
