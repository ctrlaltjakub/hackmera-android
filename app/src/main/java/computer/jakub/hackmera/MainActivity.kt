package computer.jakub.hackmera

import android.content.*
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.LaunchedEffect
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
    private var requestedStep:LibraryStep?=null
    private val libraryPicker=registerForActivityResult(StartActivityForResult()) {
        val request=requestedStep ?: hub.phoneLibrary.step
        requestedStep=null
        hub.phoneLibrary.choose(request,if(it.resultCode==RESULT_OK) it.data?.data else null)
    }
    internal fun chooseLibrary() {
        val library=hub.phoneLibrary
        if(!library.available) return
        val request=library.step
        if(request.directory==null) {
            library.choose(request,null)
            return
        }
        requestedStep=request
        hub.phoneFolderPending=true
        runCatching { libraryPicker.launch(library.picker(request)) }.onFailure {
            requestedStep=null
            hub.phoneFolderPending=false
            hub.problem="Couldn’t open the folder. Make sure the Files app is enabled."
        }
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
        requestedStep=LibraryStep.entries.firstOrNull {
            it.directory!=null && it.name==savedInstanceState?.getString("requestedLibraryStep")
        }
        if(requestedStep!=null) hub.phoneFolderPending=true
        if(savedInstanceState?.getBoolean("showLibrarySetup")==true) hub.phoneLibrary.showSetup=true
        hub.phoneLibrary.start()
        savedInstanceState?.let { hub.restorePicker(it.getString("presentedCard"),it.getString("pickerCard")) }
        if(android.os.Build.VERSION.SDK_INT>=30) stopWatching=observeVolumes(this,hub::refreshUsb)
        enableEdgeToEdge()
        setContent {
            Hackmera(hub)
            if(hub.phoneLibrary.restart && hub.resumed) LaunchedEffect(hub) {
                // Start with a new ViewModel so all in-memory views (including
                // privacy and trash) agree with the restored originals.
                startActivity(Intent(this@MainActivity,MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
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
        outState.putString("requestedLibraryStep",requestedStep?.name)
        outState.putBoolean("showLibrarySetup",hub.phoneLibrary.showSetup)
        outState.putString("presentedCard",hub.presentedCard)
        outState.putString("pickerCard",hub.pickerCard)
        super.onSaveInstanceState(outState)
    }
    override fun onStart() {
        super.onStart()
        hub.observing(true)
    }
    override fun onResume() {
        super.onResume()
        hub.phoneLibrary.resume()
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
