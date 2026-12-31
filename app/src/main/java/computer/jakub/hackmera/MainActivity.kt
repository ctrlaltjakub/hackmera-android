package computer.jakub.hackmera

import android.content.*
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.core.content.ContextCompat
import computer.jakub.hackmera.ui.Hackmera

class MainActivity : ComponentActivity() {
    private val hub by viewModels<Hub>()
    private val grantInstalls=registerForActivityResult(StartActivityForResult()) {
        hub.appUpdates.permissionResult()
    }
    private val installApk=registerForActivityResult(StartActivityForResult()) {
        hub.appUpdates.installerResult(it.resultCode)
    }
    private val devices = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            hub.refreshUsb()
            if(intent.action==hub.live.permissionAction) hub.live.permissionReply()
        }
    }
    private var stopWatching:(()->Unit)?=null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(savedInstanceState?.getBoolean("cameraFolderPending")==true) hub.folders.begin()
        if(android.os.Build.VERSION.SDK_INT>=30) stopWatching=observeVolumes(this,hub::refreshUsb)
        enableEdgeToEdge()
        setContent { Hackmera(hub) }
        ContextCompat.registerReceiver(this,devices,IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        },ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this,devices,IntentFilter().apply {
            addAction(hub.live.permissionAction)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        },
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        hub.refreshUsb()
    }
    override fun onSaveInstanceState(outState:Bundle) {
        outState.putBoolean("cameraFolderPending",hub.folders.pending)
        super.onSaveInstanceState(outState)
    }
    override fun onStart() {
        super.onStart()
        hub.observing(true)
    }
    override fun onResume() {
        super.onResume()
        hub.resumed=true
        hub.appUpdates.resume { intent, permission ->
            if(permission) grantInstalls.launch(intent) else installApk.launch(intent)
        }
    }
    override fun onPause() {
        hub.resumed=false
        hub.appUpdates.pause()
        super.onPause()
    }
    override fun onStop() {
        hub.observing(false)
        super.onStop()
    }
    override fun onDestroy() {
        stopWatching?.invoke()
        unregisterReceiver(devices)
        super.onDestroy()
    }
}
