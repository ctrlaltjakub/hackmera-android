package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first

/** Each step is derived from Android's current grants. Finishing the last
 * picker alone doesn't mean an existing library was recovered successfully. */
internal enum class LibraryStep(val directory:String?=null) {
    DOCUMENTS("Documents/Hackmera"), PICTURES("Pictures/Hackmera"), MOVIES("Movies/Hackmera"), CHECK, READY;

    companion object {
        fun next(documents:Boolean,publicGallery:Boolean,pictures:Boolean,movies:Boolean,completed:Boolean)=when {
            !documents -> DOCUMENTS
            publicGallery && !pictures -> PICTURES
            publicGallery && !movies -> MOVIES
            !completed -> CHECK
            else -> READY
        }
    }
}

/** One writer per activity ViewModel. Changes arriving during a copy are
 * coalesced into a second pass instead of cancelling the current write. */
internal class LibrarySession(app:Application,private val hub:Hub,private val scope:CoroutineScope) {
    private val store=LibraryStore(app)
    private val grants=GalleryGrants(app)
    init { computer.jakub.hackmera.media.PhonePayload.enable(app) }
    private val prefs=app.getSharedPreferences("library-setup",Context.MODE_PRIVATE)
    private val changes=Channel<Unit>(Channel.CONFLATED)
    var started by mutableStateOf(false)
        private set
    var restoring by mutableStateOf(false)
        private set
    var step by mutableStateOf(LibraryStep.DOCUMENTS)
        private set
    var showSetup by mutableStateOf(false)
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

    // MainActivity starts the session synchronously, before any camera reads.
    // Isolated Hubs without a phone-library session have no portable storage.
    val ready get()=!started || step==LibraryStep.READY && !restoring && !restart
    private val idle get()=hub.galleryReady && !working && hub.busy==null && !hub.cameraPickerPending &&
        !hub.live.transferring && !hub.live.syncing && hub.studioExport==null
    val available get()=idle && !restoring && !hub.phoneFolderPending

    private fun access():LibraryStep {
        val gallery=hub.galleryPublic
        fun granted(step:LibraryStep)=gallery && runCatching { grants.granted(checkNotNull(step.directory))!=null }
            .getOrDefault(false)
        return LibraryStep.next(runCatching { store.authorized()!=null }.getOrDefault(false),
            gallery,granted(LibraryStep.PICTURES),granted(LibraryStep.MOVIES),store.completed)
    }

    fun resume() {
        if(!started || restoring || restart || hub.phoneFolderPending) return
        val current=access()
        if(current!=LibraryStep.READY && store.completed) store.invalidate()
        // A provider can retain a grant to a directory that was removed.
        // Keep the requested replacement folder visible on returning from Files.
        if(current!=LibraryStep.CHECK || step.directory==null || problem==null) step=current
        if(!ready) waiting=false
    }

    fun requireReady():Boolean {
        if(ready) resume()
        if(!ready) showSetup=true
        return ready
    }

    fun picker(request:LibraryStep)=when(request) {
        LibraryStep.DOCUMENTS -> store.picker()
        LibraryStep.PICTURES,LibraryStep.MOVIES -> grants.picker(checkNotNull(request.directory))
        else -> error("The library is ready to check.")
    }

    fun start() {
        if(started) return
        started=true
        resume()
        if(ready && prefs.getBoolean("restored",false)) {
            prefs.edit().remove("restored").apply()
            hub.note("Phone library restored.")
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
                    if(!ready) continue
                    delay(450)
                    snapshotFlow { available }.first { it }
                    while(changes.tryReceive().isSuccess) Unit
                    if(!ready) continue
                    waiting=false
                    working=true
                    status="Saving library…"
                    try {
                        saved(store.sync { status=it })
                        hub.refreshLibraryBackups()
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
        if(!started || !ready) return
        waiting=true
        changes.trySend(Unit)
    }

    // A destructive RAW move cannot rely on the delayed saver. It is called
    // inside an import task, so waiting for hub.busy to clear would deadlock.
    suspend fun checkpoint() {
        if(!started) return
        try {
            check(ready && access()==LibraryStep.READY) { "Reconnect your phone library before syncing." }
            saved(store.sync())
        } catch(cancelled:CancellationException) {
            throw cancelled
        } catch(e:Exception) {
            failed(e)
            throw e
        }
    }

    private fun saved(result:LibraryResult) {
        val count=result.unavailable
        problem=if(count==0) null else
            "Couldn’t reopen $count gallery ${if(count==1) "file" else "files"}. Restore ${if(count==1) "it" else "them"} to the original Hackmera folder and reconnect. Your other files are saved."
        status=if(problem==null) "Up to date" else ""
    }

    private fun failed(e:Exception) {
        store.invalidate()
        step=when(e) {
            is GalleryPermission -> LibraryStep.entries.firstOrNull { it.directory==e.directory } ?: access()
            is SecurityException -> access().takeUnless { it==LibraryStep.CHECK } ?: LibraryStep.DOCUMENTS
            else -> access()
        }
        status=""
        waiting=false
        problem=when(e) {
            is SecurityException -> "Allow access to the folder again to save your library."
            is IllegalArgumentException,is IllegalStateException -> e.message?.takeUnless {
                it=="Check failed." || it=="Failed requirement." || it=="Required value was null."
            }
            else -> null
        } ?: "Couldn’t save your library. Check free space and folder access, then try again."
    }

    fun choose(request:LibraryStep,tree:Uri?) {
        val cancelled=request.directory!=null && tree==null
        if(!cancelled) restoring=true
        hub.phoneFolderPending=false
        if(cancelled) return
        problem=null
        status="Checking folder access…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    when(request) {
                        LibraryStep.DOCUMENTS -> store.accept(checkNotNull(tree))
                        LibraryStep.PICTURES,LibraryStep.MOVIES -> grants.accept(checkNotNull(request.directory),checkNotNull(tree))
                        LibraryStep.READY,LibraryStep.CHECK -> store.invalidate()
                    }
                }
                step=access()
                if(step.directory!=null) return@launch
                // The picker can return before the first scan finishes after
                // process recreation. Keep USB reads paused during the handoff.
                snapshotFlow { idle }.first { it }
                finishSetup()
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(e:Exception) {
                failed(e)
            } finally {
                if(!restart) restoring=false
            }
        }
    }

    private suspend fun finishSetup() {
        step=LibraryStep.CHECK
        status="Looking for your library…"
        var result:LibraryResult?=null
        var failure:Exception?=null
        hub.runTask("Opening phone library",{
            try {
                hub.reconcileBeforeSetup()
                val opened=store.connect { status=it }
                status="Checking existing photos and videos…"
                val adopted=hub.galleryPublic && hub.recoverPhoneGallery()
                val checked=if(adopted) store.sync { status=it } else opened
                check(access().directory==null) { "Reconnect the missing folder to finish." }
                store.complete()
                checked.copy(restored=opened.restored || adopted)
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(e:Exception) {
                failure=e
                null
            }
        }) { result=it }
        snapshotFlow { hub.busy }.first { it==null }
        failure?.let { throw it }
        val completed=result
        if(completed==null) {
            store.invalidate()
            problem="Library setup didn’t finish. Check the folders and try again."
            return
        }
        saved(completed)
        showSetup=false
        if(completed.restored || completed.originals>0 || hub.phone.isNotEmpty()) {
            // Reload the privacy, recipes and gallery caches before backfill.
            if(completed.restored) prefs.edit().putBoolean("restored",true).apply()
            restart=true
        } else {
            step=access()
            restoring=false
            hub.note("Phone library connected.")
            requestSave()
        }
    }
}
