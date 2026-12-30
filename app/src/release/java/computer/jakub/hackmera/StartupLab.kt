package computer.jakub.hackmera

import android.app.Application
import android.hardware.usb.UsbDevice
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope

/** Test-camera restart support is deliberately absent from release builds. */
@Suppress("UNUSED_PARAMETER")
internal class StartupLab(app:Application,scope:CoroutineScope,callback:String) {
    val count=0
    fun observe(devices:List<UsbDevice>) {}
    fun stop() {}
}

@Suppress("UNUSED_PARAMETER")
@Composable internal fun startupPanel(hub:Hub)=false
