package computer.jakub.hackmera.update

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import computer.jakub.hackmera.BuildConfig
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*

internal data class AppUpdateState(
    val installed:String=BuildConfig.VERSION_NAME,
    val available:AppRelease?=null,
    val checking:Boolean=false,
    val checked:Boolean=false,
    val progress:Int?=null,
    val waitingForPermission:Boolean=false,
    val installing:Boolean=false,
    val error:String?=null,
    val development:Boolean=BuildConfig.DEBUG
) {
    val busy get()=checking || progress!=null || waitingForPermission || installing
}

/** Separate from camera software. Only a Settings tap starts an APK transfer. */
internal class AppUpdates(
    private val app:Application,
    private val scope:CoroutineScope,
    private val blocked:()->String?
) {
    private val prefs=app.getSharedPreferences("app-updates",Context.MODE_PRIVATE)
    private val apk=File(app.cacheDir,"app-update/Hackmera.apk")
    private var launch:((Intent,Boolean)->Unit)?=null
    private var granted=false
    var showingSettings=false
    var state by mutableStateOf(AppUpdateState(
        available=if(BuildConfig.DEBUG) null else cachedOffer(prefs.getString("offer",null),BuildConfig.VERSION_NAME),
        checked=prefs.getString("checked",null)==BuildConfig.VERSION_NAME
    ))
        private set

    fun resume(start:(Intent,Boolean)->Unit) {
        launch=start
        if(state.development) return
        if(granted) {
            granted=false
            // Android can return the permission result before onResume.
            if(state.available!=null && showingSettings) update()
        } else if(dueForCheck(state.installed,prefs.getString("version",null),
            prefs.getLong("attempt",0),System.currentTimeMillis())) check()
    }

    fun pause() { launch=null }
    fun dismissError() { state=state.copy(error=null) }

    fun check() {
        if(state.development || state.busy) return
        state=state.copy(checking=true,error=null)
        prefs.edit {
            putString("version",state.installed)
            putLong("attempt",System.currentTimeMillis())
            remove("checked")
        }
        scope.launch {
            try {
                val latest=withContext(Dispatchers.IO) {
                    if(state.available==null) apk.delete()
                    ReleaseFeed.latest()
                }
                val offer=latest.takeIf { ReleaseFeed.isNewer(it.version,state.installed) }
                prefs.edit {
                    putString("offer",offer?.saved())
                    putString("checked",state.installed)
                }
                state=state.copy(available=offer,checking=false,checked=true)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                // A failed refresh must not erase a known update or claim we're up to date.
                state=state.copy(checking=false,checked=false,
                    error=(e as? ReleaseProblem)?.message ?:
                        "Couldn’t check GitHub for updates. Check your connection and try again.")
            }
        }
    }

    fun update() {
        val offer=state.available ?: return
        if(state.development || state.busy || !showingSettings || launch==null) return
        blocked()?.let { fail(it);return }
        state=state.copy(progress=0,error=null)
        scope.launch {
            try {
                val trusted=withContext(Dispatchers.IO) {
                    val directory=checkNotNull(apk.parentFile)
                    check(directory.isDirectory || directory.mkdirs())
                    // A retry or the return trip from Android Settings can reuse a
                    // verified private copy. Always recheck after leaving the app.
                    if(!matches(offer)) {
                        apk.delete()
                        val storage=app.getSystemService(StorageManager::class.java)
                        val space=runCatching { requireNotNull(storage).getAllocatableBytes(storage.getUuidForPath(directory)) }
                            .getOrElse { android.os.StatFs(directory.path).availableBytes }
                        if(space<offer.size+2_000_000L) throw NoSpace()
                        val parent=currentCoroutineContext()
                        ReleaseFeed.download(offer,apk) { percent ->
                            parent.ensureActive()
                            if(state.progress!=percent) state=state.copy(progress=percent)
                        }
                    }
                    verifiedPackage(offer.version)
                }
                if(!trusted) {
                    apk.delete()
                    fail("This APK doesn’t match your installed app or phone. Nothing was installed. Check for updates again.")
                    return@launch
                }
                offerToAndroid()
            } catch(e:CancellationException) { throw e }
            catch(e:ReleaseProblem) { fail(e.message ?: "Check for updates and try again.") }
            catch(_:NoSpace) { fail("Free up space on your phone and try again.") }
            catch(_:Exception) {
                fail("Couldn’t download and verify Hackmera. Check your connection and try again.")
            }
        }
    }

    private class NoSpace:Exception()

    private fun matches(offer:AppRelease):Boolean {
        if(!apk.isFile || apk.length()!=offer.size) return false
        val sha=MessageDigest.getInstance("SHA-256")
        apk.inputStream().buffered().use { stream ->
            val buffer=ByteArray(32*1024)
            while(true) {
                val count=stream.read(buffer)
                if(count<0) break
                sha.update(buffer,0,count)
            }
        }
        return sha.digest().toHexString()==offer.sha256
    }

    @Suppress("DEPRECATION")
    private fun verifiedPackage(expected:String):Boolean {
        val pm=app.packageManager
        val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        fun PackageInfo.identity():ApkIdentity {
            val signers=if(Build.VERSION.SDK_INT>=28) signingInfo?.apkContentsSigners else signatures
            val fingerprints=signers.orEmpty().map {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString()
            }.toSet()
            return ApkIdentity(packageName,versionName,PackageInfoCompat.getLongVersionCode(this),
                fingerprints,applicationInfo?.minSdkVersion ?: Int.MAX_VALUE)
        }
        val installed=pm.getPackageInfo(app.packageName,flags)
        val candidate=pm.getPackageArchiveInfo(apk.path,flags) ?: return false
        return acceptsUpdate(installed.identity(),candidate.identity(),expected,Build.VERSION.SDK_INT)
    }

    @Suppress("DEPRECATION")
    private fun offerToAndroid() {
        val start=launch
        if(start==null || !showingSettings) {
            state=state.copy(progress=null)
            return
        }
        blocked()?.let { fail(it);return }
        try {
            if(!app.packageManager.canRequestPackageInstalls()) {
                state=state.copy(progress=null,waitingForPermission=true)
                start(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,("package:"+app.packageName).toUri()),true)
            } else {
                val uri=FileProvider.getUriForFile(app,app.packageName+".share",apk)
                state=state.copy(progress=null,installing=true)
                start(Intent(Intent.ACTION_INSTALL_PACKAGE,uri).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    putExtra(Intent.EXTRA_RETURN_RESULT,true)
                },false)
            }
        } catch(_:Exception) {
            fail("Android couldn’t open the installer. You can also download the APK from Hackmera on GitHub.")
        }
    }

    fun permissionResult() {
        if(!state.waitingForPermission) return
        state=state.copy(waitingForPermission=false)
        if(!app.packageManager.canRequestPackageInstalls()) {
            fail("Android needs permission to install this update. Tap Update Hackmera to try again.")
        } else if(launch!=null) update() else granted=true
    }

    fun installerResult(code:Int) {
        if(!state.installing) return
        state=state.copy(installing=false)
        if(code!=Activity.RESULT_OK && code!=Activity.RESULT_CANCELED)
            fail("Android couldn’t install this update. Check your phone’s storage and try again.")
    }

    private fun fail(message:String) {
        state=state.copy(progress=null,waitingForPermission=false,installing=false,error=message)
    }
}
