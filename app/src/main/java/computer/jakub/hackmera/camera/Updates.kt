package computer.jakub.hackmera.camera

import android.app.Application
import android.net.Uri
import android.content.SharedPreferences
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * Only a small signed header is checked on connection. Everything that
 * can start an update is downstream of Hub.updateCamera's explicit consent.
 */
internal class Updates(
    private val app:Application,private val prefs:SharedPreferences,private val live:LiveUsb,
    scope:CoroutineScope
) {
    private val catalog=runCatching {
        app.assets.open("updates/approved.json").bufferedReader().use { ReleaseCatalog.bundled(it.readText()) }
    }.getOrNull()
    val qualified get()=live.updatePort?.hardware?.let { catalog?.supports(it) }==true
    var automatic by mutableStateOf(prefs.getBoolean("releaseChecks",true))
        private set
    var pending by mutableStateOf(saved())
        private set
    var checking by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var offer by mutableStateOf<FirmwareInfo?>(null)
        private set
    private var local:Firmware?=null
    private var refresh by mutableIntStateOf(0)
    private var offlineRead=false
    private var fileTarget:Target?=null
    private data class Target(val hardware:Hardware,val seq:Long,val build:Long)
    private fun target()=live.updatePort?.let { Target(it.hardware,it.sequence,it.activeBuild) }
    private var localTarget:Target?=null

    init {
        scope.launch {
            var lastRequest=0
            snapshotFlow { Triple(target(),automatic,refresh) }.collectLatest { (current,enabled,request)->
                val manual=lastRequest!=request
                lastRequest=request
                offer=null
                message=null
                checking=false
                if(current==null || catalog?.supports(current.hardware)!=true) return@collectLatest
                val imported=local
                if(imported!=null && current==localTarget) {
                    offer=imported.info
                    message="Signed file verified on this phone."
                    return@collectLatest
                }
                if(offlineRead || !enabled && !manual) return@collectLatest
                checking=true
                try {
                    val info=withContext(Dispatchers.IO) { catalog.latest(current.hardware) }
                    if(current!=target() || offlineRead || localTarget==current) return@collectLatest
                    if(info.build>current.build) offer=info
                    else message="This camera is up to date."
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) {
                    if(!offlineRead && localTarget!=current) message="Couldn’t verify an update. Check your connection or use a signed file."
                } finally {
                    checking=false
                }
            }
        }
    }

    fun allowChecks(enabled:Boolean) {
        automatic=enabled
        prefs.edit().putBoolean("releaseChecks",enabled).apply()
    }
    fun checkNow() {
        local=null
        localTarget=null
        refresh++
    }
    fun selectFile() { fileTarget=target() }
    suspend fun open(uri:Uri):Firmware {
        val wanted=checkNotNull(fileTarget) { "Check the camera again before choosing a file." }
        val release=checkNotNull(catalog)
        withContext(Dispatchers.Main.immediate) { offlineRead=true }
        try {
            val value=checkNotNull(app.contentResolver.openInputStream(uri)).use { release.offline(wanted.hardware,it) }
            require(value.info.build>wanted.build) { "Choose a newer signed release." }
            withContext(Dispatchers.Main.immediate) {
                check(target()==null || target()==wanted) { "The connection changed. Open the file again." }
                local=value
                localTarget=wanted
                if(target()==wanted) {
                    offer=value.info
                    message="Signed file verified on this phone."
                }
            }
            return value
        } finally { withContext(NonCancellable+Dispatchers.Main.immediate) { offlineRead=false } }
    }

    suspend fun obtain(hw:Hardware,wanted:FirmwareInfo):Firmware {
        val release=checkNotNull(catalog)
        val selected=withContext(Dispatchers.Main.immediate) {
            check(wanted==offer && live.updatePort?.hardware==hw && release.supports(hw)) {
                "Check the camera and release again."
            }
            local?.takeIf { it.info==wanted && localTarget==target() }
        }
        return selected ?: release.download(hw,wanted)
    }

    private fun saved()=prefs.getString("review",null)?.let { runCatching { Review.read(it) }.getOrNull() }
    fun remember(review:Review) {
        // Save before asking the camera to display the confirmation screen.
        check(prefs.edit().putString("review",review.serialize()).commit()) {
            "The phone couldn’t save update progress. The camera has not been asked to install."
        }
    }
    fun recover() { pending=saved() }
    fun dismiss() {
        prefs.edit().remove("review").apply()
        pending=null
    }
}
