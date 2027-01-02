package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first

/** One writer per activity ViewModel. Changes arriving during a copy are
 * coalesced into a second pass instead of cancelling the current write. */
internal class LibrarySession(app:Application,private val hub:Hub,private val scope:CoroutineScope) {
    private val store=LibraryStore(app)
    private val grants=GalleryGrants(app)
    private var opening:Uri?=null
    var needed by mutableStateOf<String?>(null)
        private set
    init { computer.jakub.hackmera.media.PhonePayload.enable(app) }
    private val prefs=app.getSharedPreferences("library-setup",Context.MODE_PRIVATE)
    private val changes=Channel<Unit>(Channel.CONFLATED)
    var started=false
        private set
    var restoring by mutableStateOf(false)
        private set
    var linked by mutableStateOf(store.folder!=null)
        private set
    var dismissed by mutableStateOf(prefs.getBoolean("dismissed",false))
        private set
    var working by mutableStateOf(false)
        private set
    var waiting by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf("")
        private set
    var restart by mutableStateOf(false)
        private set
    private val ready get()=hub.galleryReady && !working && !restoring && hub.busy==null && !hub.cameraPickerPending &&
        !hub.live.transferring && !hub.live.syncing && hub.studioExport==null
    val available get()=ready && !hub.phoneFolderPending
    fun picker()=needed?.let(grants::picker) ?: store.picker()
    fun dismiss() {
        dismissed=true
        prefs.edit().putBoolean("dismissed",true).apply()
    }

    fun start() {
        if(started) return
        started=true
        if(prefs.getBoolean("restored",false)) {
            prefs.edit().remove("restored").apply()
            hub.note("Library restored from Documents/Hackmera.")
        }
        scope.launch {
            val stop=store.watch { requestSave() }
            try {
                launch {
                    snapshotFlow {
                        listOf(hub.phone,hub.deleted,hub.backups,hub.galleryRevision)
                    }.collect { requestSave() }
                }
                for(event in changes) {
                    if(!linked || restoring) continue
                    delay(450)
                    snapshotFlow { available }.first { it }
                    while(changes.tryReceive().isSuccess) Unit
                    if(!linked || restoring) continue
                    waiting=false
                    working=true
                    status="Saving library…"
                    try {
                        val saved=store.sync { status=it }
                        hub.refreshLibraryBackups()
                        problem=if(saved.unavailable==0) null else
                            "Couldn’t reopen ${saved.unavailable} gallery file(s). Restore them to their original Hackmera folder and reconnect. Your other files are saved."
                        status=if(problem==null) "Up to date" else ""
                    } catch(cancelled:CancellationException) {
                        throw cancelled
                    } catch(e:Exception) {
                        failed(e)
                    } finally {
                        working=false
                    }
                }
            } finally { stop() }
        }
    }

    fun requestSave() {
        if(!linked || restoring) return
        waiting=true
        changes.trySend(Unit)
    }

    private fun failed(e:Exception) {
        linked=store.folder!=null
        status=""
        problem=when(e) {
            is SecurityException -> "Allow access to Documents/Hackmera again to save your library."
            is IllegalArgumentException,is IllegalStateException -> e.message
            else -> null
        } ?: "Couldn’t save the library. Check free space and access to Documents/Hackmera, then retry."
    }

    fun choose(tree:Uri?) {
        // Check before releasing the picker. A camera plugged in during
        // this choice can wait until the library handoff is complete.
        val canOpen=ready
        hub.phoneFolderPending=false
        if(tree==null) {
            needed=null
            opening=null
            return
        }
        val original=if(needed!=null && opening!=null) {
            try { grants.accept(checkNotNull(needed),tree) }
            catch(e:Exception) { failed(e);return }
            checkNotNull(opening)
        } else tree
        if(!LibraryStore.accepts(original)) {
            problem="Choose Documents or Documents/Hackmera on this phone."
            return
        }
        if(!canOpen) {
            problem="Wait for the current task to finish, then choose the folder again."
            return
        }
        problem=null
        opening=original
        needed=null
        restoring=true
        status="Checking for a saved library…"
        var result:LibraryResult?=null
        hub.runTask("Opening phone library",{
            try { store.connect(original) { status=it } }
            catch(e:GalleryPermission) { needed=e.directory;null }
        }) { result=it }
        scope.launch {
            snapshotFlow { hub.busy }.first { it==null }
            linked=store.folder!=null
            val completed=result
            if(needed!=null) {
                restoring=false
                problem="Android needs access to ${needed} to reopen your existing files. Choose Use this folder, then Allow."
                return@launch
            }
            opening=null
            if(completed?.restored==true) {
                // Reload all consumers (including privacy and recipe caches)
                // together. No new snapshot may use the pre-restore state.
                prefs.edit().putBoolean("restored",true).apply()
                restart=true
            } else {
                restoring=false
                status=if(completed!=null) "Up to date" else ""
                if(completed!=null) {
                    dismiss()
                    hub.note("Library saved in Documents/Hackmera.")
                    requestSave()
                } else problem="Library setup didn’t finish. Check the folder and try again."
            }
        }
    }
}
