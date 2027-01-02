package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.update.AppUpdates
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import org.json.JSONArray
import java.io.File

internal val rollLock=Any()

class Hub @JvmOverloads constructor(private val app: Application,enableGallery:Boolean=true,
    private val compactGallery:Boolean=false): AndroidViewModel(app) {
    internal val trace=ConnectionTrace(app)
    val live=LiveUsb(app,viewModelScope,trace::live,trace::probe)
    internal val startup=StartupLab(app,viewModelScope,live.permissionAction)
    private var foreground by mutableStateOf(false)
    internal var resumed by mutableStateOf(false)
    private var deferredRead:Job?=null
    private var preparingInstall:Job?=null
    // MainActivity can still receive volume broadcasts while covered by the
    // simulator. Keep detach bookkeeping, but defer new work until we return.
    private var previewing by mutableStateOf(false)
    internal val canPreview get()=foreground && !previewing && busy==null && !live.syncing &&
        !live.transferring && originalFiles.operation==null && !folders.pending
    internal fun openPreview(launch:()->Unit) {
        if(!canPreview || task?.isActive==true || connectionJob?.isActive==true) return
        removalCheck?.cancel()
        previewing=true
        runCatching { launch() }.onFailure {
            previewing=false
            problem="Couldn’t open the camera simulator."
        }
    }
    fun observing(on:Boolean) {
        if(on) previewing=false
        foreground=on
        if(on) refreshUsb() else {
            resumed=false
            deferredRead?.cancel()
            deferredRead=null
            removalCheck?.cancel()
            if(preparingInstall?.isActive==true) {
                preparingInstall?.cancel()
                problem="Installation preparation stopped. Reconnect and check the files before starting the camera."
            }
            installConnection=null
            installSession++
            live.stop()
            startup.stop()
        }
    }
    private val prefs = app.getSharedPreferences("workshop", Context.MODE_PRIVATE)
    internal val phoneLibrary by lazy { LibrarySession(app,this,viewModelScope) }
    internal val updates=Updates(app,prefs,live,viewModelScope)
    internal val appUpdates=AppUpdates(app,viewModelScope) { appUpdateBlock }
    internal val appUpdateBlock:String? get()=when {
        !softwareIdle || updates.pending!=null || card?.installing==true || card?.restoring==true ->
            "Finish the camera software steps first."
        busy!=null || live.syncing || live.transferring || originalFiles.operation!=null ||
            folders.pending || preparingInstall?.isActive==true ->
            "Wait for the current task to finish."
        card?.takeIf { it.installed }?.config?.let { it.settings!=settings }==true ->
            "Sync or discard your camera settings before updating the app."
        else -> null
    }
    private val resolver = app.contentResolver
    private val originalStore=OriginalStore(File(app.noBackupFilesDir,"original"))
    internal val originalFiles=OriginalFiles(originalStore,resolver,viewModelScope)
    private val releases = ReleaseIndex(asset("legacy.json"))
    private val checks = LegacyChecks(releases,File(app.noBackupFilesDir,"checks"),
        app.assets.open("checks/v008.arm").use { it.readBytes() })
    var pendingCheck by mutableStateOf(runCatching { checks.pending() }.getOrNull())
        private set
    var prepared by mutableStateOf(false)
        private set
    var recentCheck by mutableStateOf<LegacyChecks.History?>(null)
        private set
    val matchingCheck get()=card!=null && live.identityMode &&
        live.identity?.sameCheck(recentCheck?.report)==true
    private val messages = Channel<String>(Channel.UNLIMITED)
    val notices = messages.receiveAsFlow()
    val builtins = Palette.readAll(asset("palettes.json"),true)
    var palettes by mutableStateOf(runCatching {
        distinguishPalettes(Palette.readAll(prefs.getString("palettes","[]")!!),builtins)
    }.getOrDefault(emptyList()))
        private set
    var library by mutableStateOf(loadFilmLibrary(prefs))
        private set
    var active by mutableStateOf(library.firstOrNull()?.id)
    var hardwareSeen by mutableStateOf(false)
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var problem by mutableStateOf<String?>(null)
    internal var galleryRevision by mutableLongStateOf(0L)
        private set
    var card by mutableStateOf<Card?>(null,referentialEqualityPolicy())
        private set
    // Even after the previous file is removed, an interrupted final check
    // must keep its settings intact until the phone can retire its receipt.
    val cardWriteWarning get()=nonUpdateWarning ?: if(transfer.blocksWrites(transferPending))
        "Finish the card update before changing settings or adding files." else null
    private val nonUpdateWarning get()=live.report?.cardWriteWarning ?: when {
        installPending || card?.installing==true -> "Finish or cancel the first installation before changing the card."
        restorePending || card?.restoring==true -> "Finish or cancel the Kodak restore before making other changes."
        foreignProgram!=null -> "The installed software couldn’t be confirmed as Hackmera. Camera changes are disabled."
        else -> null
    }
    val canWriteCard get()=card?.writable==true && cardWriteWarning==null
    internal val settingsArchive=SettingsArchive(app)
    internal fun manualSettingsAllowed(c:Card)=card===c && busy==null && softwareIdle &&
        !paused && !ejected && cardWriteWarning==null && softwareNotice==null &&
        updates.pending==null && live.hardware!=HardwareMatch.UNSUPPORTED &&
        !live.syncing && !live.transferring
    internal fun verifyManualSettings(expected:Card,request:ManualSettings) {
        if(!manualSettingsAllowed(expected) || settingsArchive.pending!==request || !request.matches(expected)) return
        runTask("Checking copied settings",{
            val fresh=inspect(expected.drive,releases)
            request.verify(fresh)
        }) { result ->
            if(result==ManualSettings.Verification.APPLIED) {
                settingsArchive.forget()
                note("The camera loaded the exported settings and film simulations.")
            } else note("Copy verified. Restart the camera, then reconnect to check that it loaded the settings.")
        }
    }
    private val settingsDrafts=SettingsDrafts()
    private val syncPrefs=app.getSharedPreferences("settings-sync",Context.MODE_PRIVATE)
    private val receipts=SettingsReceipts({ syncPrefs.getString(it,null) }) { key,record ->
        if(record==null) syncPrefs.edit().remove(key).apply()
        else check(syncPrefs.edit().putString(key,record).commit())
    }
    internal var syncReview by mutableStateOf<SyncReview?>(null)
        private set
    var settings by mutableStateOf(Preferences())
        private set
    var saved by mutableStateOf(prefs.getString("uri",null))
        private set
    var paused by mutableStateOf(prefs.getBoolean("paused",false))
        private set
    // Android 10+ can publish app-owned rows without library-wide permissions.
    val galleryPublic=enableGallery && android.os.Build.VERSION.SDK_INT>=29
    internal var nsfwGallery by mutableStateOf(prefs.getBoolean("nsfwGallery",false))
        private set
    internal fun allowNsfwGallery(enabled:Boolean) {
        if(!phoneLibrary.requireReady()) return
        nsfwGallery=enabled
        prefs.edit().putBoolean("nsfwGallery",enabled).apply()
        if(galleryPublic) runTask("Updating phone gallery",{
            val marked=photos.scan(migrate=false).filter { it.rollEligible && isNsfw(it)==true }
            if(enabled) syncRoll(marked)
            else synchronized(rollLock) { hideFromGallery(marked) }
        }) {
            galleryRevision++
            if(it>0 && enabled) rollFailure()
            else if(it>0) problem="Some files marked as NSFW couldn’t be verified or hidden. Check your phone gallery and cloud backups."
        }
    }
    internal var automaticImport by mutableStateOf(prefs.getBoolean("automaticImport",false))
        private set
    internal var automaticClock by mutableStateOf(prefs.getBoolean("automaticClock",false))
        private set
    private val connectionSync=ConnectionSync()
    private var syncAddress by mutableStateOf<String?>(null)
    private var cameraMounted by mutableStateOf(false)
    private val deletions=app.getSharedPreferences("skipped-originals",Context.MODE_PRIVATE)
    internal val autoImports=AutoImports({ deletions.all.mapValues { (_,size)->size as Long } }) { records ->
        val changes=deletions.edit()
        for((hash,size) in records) changes.putLong(hash,size)
        changes.commit()
    }
    internal fun allowAutomaticImport(enabled:Boolean) {
        automaticImport=enabled
        if(!enabled) connectionSync.skipImport()
        prefs.edit().putBoolean("automaticImport",enabled).apply()
    }
    internal var automaticRawMove by mutableStateOf(prefs.getBoolean("moveRaw",false))
        private set
    // A user enabling Move while browsing a connected camera has consented
    // to the next attachment only. Never promote an in-flight copy to a move.
    private var moveArmed by mutableStateOf(false)
    internal fun allowAutomaticRawMove(enabled:Boolean) {
        automaticRawMove=enabled
        if(!enabled) {
            moveArmed=false
            connectionSync.skipMove()
        }
        prefs.edit().putBoolean("moveRaw",enabled).apply()
    }
    internal fun allowAutomaticClock(enabled:Boolean) {
        automaticClock=enabled
        if(!enabled) connectionSync.skipClock()
        prefs.edit().putBoolean("automaticClock",enabled).apply()
    }
    internal fun syncClock() {
        connectionSync.skipClock()
        live.syncClock()
    }
    val backupsDir = File(app.noBackupFilesDir,"backups")
    private val transferDir=File(app.noBackupFilesDir,"card-update")
    private val kit by lazy { HybridKit.load { name -> app.assets.open(name).use { it.readBytes() } } }
    private val hybrid by lazy { HybridUpdate(releases,kit,transferDir,backupsDir) }
    private val installDir=File(app.noBackupFilesDir,"first-install")
    private val installRecord=File(installDir,"install.json")
    private val installer by lazy { FirstInstall(releases,kit,originalStore,installDir,backupsDir) }
    internal var installPending by mutableStateOf(installRecord.exists())
        private set
    internal var installPhase by mutableStateOf(FirstInstall.Phase.NONE)
        private set
    internal var installConnection by mutableStateOf<InstallConnection?>(null)
        private set
    private var installSession by mutableIntStateOf(0)
    private var preparedDuring by mutableStateOf<Int?>(null)
    private var stagedOnly by mutableStateOf(false)
    internal val canCancelInstall get()=installConnection!=null && !live.offered &&
        card!=null && installPhase!=FirstInstall.Phase.RECHECK &&
        (stagedOnly || installPhase==FirstInstall.Phase.CANCELLING || preparedDuring==installSession)
    internal val canPreserveInstall get()=!ownerInstallPending && !stagedOnly && live.hardware!=HardwareMatch.UNSUPPORTED &&
        card?.let { "HACK.BIN" in it.index && "HACKMERA.DAT" in it.index }==true &&
        (installConnection!=null || live.offered)
    private val installWatch=InstallWatch()
    private var removalCheck:Job?=null
    internal var sawConnection by mutableStateOf(false)
        private set
    internal val installKey get()=Triple(installSession,installConnection,card?.drive)
    private var priorBoot by mutableStateOf<String?>(null)
    internal val ownerInstallPending get()=priorBoot!=null
    internal val installedLink get()=live.link?.takeIf {
        // Keep the history warning on the shared card until cleanup succeeds.
        // Compare the observed boot only with a fresh live USB response.
        if(ownerInstallPending) installPhase==FirstInstall.Phase.RECHECK && card?.startup?.link!=priorBoot &&
            FirstInstall.matchesStartup(card?.copy(afterRestore=false),it)
        else FirstInstall.matchesStartup(card,it)
    }
    private val stockConnection get()=foreground && !paused && hardwareSeen && sawConnection && installConnection!=null &&
        !live.offered && !live.syncing && !live.identityMode && live.hardware==HardwareMatch.UNKNOWN
    internal val firstInstallEligible get()=stockConnection && recentCheck==null && otherSoftware==null && !installPending && !restorePending && !transferPending &&
        transfer==HybridUpdate.Phase.NONE && pendingCheck==null && updates.pending==null && cardWriteWarning==null &&
        card?.let(FirstInstall::eligible)==true

    private val restoreDir=File(app.noBackupFilesDir,"restore")
    private val restored=RestoreHistory(File(app.noBackupFilesDir,"restore-history"))
    private val ownerTrial by lazy { OwnerReinstall(restored,checks,backupsDir) }
    private var ownerReady by mutableStateOf(false)
    private var ownerVerified by mutableStateOf(false)
    private val ownerConnection get()=OwnerReinstall.enabled && stockConnection && !live.transferring &&
        !ejected && updates.pending==null && pendingCheck==null && !installPending && !transferPending &&
        transfer==HybridUpdate.Phase.NONE && live.report==null && recentCheck?.backedUp==true &&
        recentCheck?.report?.hardware==HardwareMatch.SUPPORTED && card?.drive?.canWrite==true &&
        card?.problem==null && card?.modifications?.warning==null
    internal val ownerRestorePending get()=ownerReady && restorePending
    internal val canConfirmOwnerRestore get()=ownerReady && ownerConnection && restorePending &&
        restorePhase in setOf(HybridRestore.Phase.READY,HybridRestore.Phase.INTERRUPTED) && !matchingCheck
    internal val ownerReinstallEligible get()=ownerVerified && ownerConnection && softwareIdle &&
        card?.afterRestore==true && card?.writable==true && cardWriteWarning==null && softwareNotice==null
    private val restorer by lazy { HybridRestore(releases,kit,checks,originalStore,restoreDir,backupsDir) }
    internal var restoreGuide by mutableStateOf(false)
    internal var restorePhase by mutableStateOf(HybridRestore.Phase.NONE)
        private set
    internal var restorePending by mutableStateOf(File(restoreDir,"restore.json").exists())
        private set
    internal var installedProgram by mutableStateOf<InstalledProgram.Match?>(null)
        private set
    internal val matchedProgram get()=installedProgram.takeIf { matchingCheck }
    private val foreignProgram get()=when(matchedProgram) {
        InstalledProgram.Match.OTHER_MOD -> "The camera backup matches another modification. We won’t change that program."
        InstalledProgram.Match.UNKNOWN -> "The camera backup contains an unrecognized program. We can’t confirm it’s Hackmera."
        InstalledProgram.Match.ORIGINAL -> "The backup contains original Kodak v008 even though this card has Hackmera files."
        else -> null
    }
    internal val verifiedForMigration get()=matchingCheck && recentCheck?.backedUp==true &&
        matchedProgram?.identity==ProgramIdentity.HACKMERA && live.hardware==HardwareMatch.SUPPORTED
    internal val verifiedForRestore get()=matchingCheck && live.hardware==HardwareMatch.SUPPORTED &&
        HybridRestore.sourceAllowed(matchedProgram) && card?.let(HybridRestore::eligible)==true &&
        recentCheck?.backedUp==true && !transferPending && !restorePending && pendingCheck==null &&
        updates.pending==null && cardWriteWarning==null
    internal var transfer by mutableStateOf(HybridUpdate.Phase.NONE)
        private set
    internal var transferPending by mutableStateOf(File(transferDir,"transfer.json").exists())
        private set
    private val softwareIdle get()=pendingCheck==null && !installPending && !transferPending &&
        !restorePending && transfer==HybridUpdate.Phase.NONE
    internal val otherSoftware get()=(foreignProgram ?: card?.modifications?.warning)?.takeIf { softwareIdle }
    internal val softwareNotice get()=if(softwareIdle) otherSoftware ?:
        InstalledProgram.historyWarning(installedProgram,matchingCheck) else null
    internal fun closeSoftware() {
        restoreGuide=false
        transfer=transfer.onClose(transferPending)
    }
    internal val hybridOffered get()=softwareNotice==null && !installPending && !restorePending && HybridUpdate.offered(card) && pendingCheck==null && !transferPending &&
        live.hardware!=HardwareMatch.UNSUPPORTED

    internal var backups by mutableStateOf(archives())
        private set

    private var connectionJob: Job? = null
    private var task: Job? = null
    private var epoch = 0
    private val rotations=Rotations(prefs)
    private val origins=app.getSharedPreferences("gallery-sources",Context.MODE_PRIVATE)
    private val gallerySources=GallerySources({ origins.getStringSet(it,null) }) { key,entries ->
        check(origins.edit().putStringSet(key,entries).commit())
    }
    internal fun galleryItems(card:Card)=gallerySources.items(card)
    private val photos=computer.jakub.hackmera.media.Collection(File(app.noBackupFilesDir,"gallery"))
    private val mirror=GalleryMirror(app)

    // On an in-place upgrade an app-owned photo may already be in the
    // system trash. Apply only changes pinned by this install's private
    // ledger before trying to save the first index. Never publish here.
    internal suspend fun reconcileBeforeSetup() {
        if(galleryPublic && phone.isNotEmpty()) reconcileGallery(backfill=false)
    }

    internal suspend fun recoverPhoneGallery():Boolean=withContext(Dispatchers.IO) {
        if(!galleryPublic || android.os.Build.VERSION.SDK_INT<29) return@withContext false
        val job=currentCoroutineContext()
        synchronized(rollLock) {
            photos.privacy.load()
            GalleryRecovery(app,photos,rotations::recover,::canPublish).restore { job.ensureActive() }
        }
    }
    private val galleryNotes=app.getSharedPreferences("gallery-issues",Context.MODE_PRIVATE)
    private val sharing=Sharing(app)
    private val imports=ImportStatus()
    internal var deleted by mutableStateOf(emptyList<DeletedOriginal>())
        private set
    var phone by mutableStateOf(emptyList<Item>())
        private set
    internal var galleryReady by mutableStateOf(false)
        private set
    init {
        // The view model may be created inside a Compose snapshot. Post
        // once before publishing any photo state from a background worker.
        viewModelScope.launch(Dispatchers.Main) {
            val knownIssues=galleryNotes.all.keys
            withContext(Dispatchers.IO) {
                observePrivacy()
                runCatching { sharing.expire();photos.purgeExpired() }.onFailure {
                    note("Couldn’t clear expired copies. Check your phone storage.")
                }
                photos.rescan { items ->
                    rotations.migrate(items)
                    showPhone(items)
                    if(galleryPublic && phoneLibrary.ready) {
                        resumeGalleryIssues(items)
                        if(!prefs.getBoolean("hackmeraDatesMigrated",false) ||
                            !prefs.getBoolean("hackmeraFoldersMigrated",false)) repairGalleryDates(items)
                    }
                }
                if(galleryPublic && phoneLibrary.ready) reconcileGallery(backfill=true)
            }
            if(galleryFailures.any { it.item.digest !in knownIssues }) showGalleryFailures=true
            galleryReady=true
            if(galleryPublic) {
                val events=Channel<Unit>(Channel.CONFLATED)
                launch {
                    snapshotFlow { resumed }.collectLatest { active ->
                        if(active) mirror.changes().collect { events.trySend(Unit) }
                    }
                }
                for(event in events) {
                    // Coalesce gallery notifications without cancelling a
                    // half-finished move to Recently deleted when paused.
                    delay(450)
                    snapshotFlow { resumed && busy==null }.first { it }
                    events.tryReceive()
                    if(phoneLibrary.ready) withContext(Dispatchers.IO) { reconcileGallery(backfill=false) }
                }
            }
        }
    }
    internal var galleryFailures by mutableStateOf(emptyList<GalleryFailure>())
        private set
    internal var showGalleryFailures by mutableStateOf(false)

    private fun resumeGalleryIssues(items:List<Item>)=synchronized(rollLock) {
        val notes=galleryNotes.all
        galleryFailures=items.distinctBy { it.digest }.mapNotNull { item ->
            val code=notes[item.digest] ?: return@mapNotNull null
            GalleryIssue.entries.firstOrNull { it.name==code }?.takeIf { canPublish(item) }?.describe(item)
        }
    }

    private fun galleryResult(item:Item,issue:GalleryIssue?)=synchronized(rollLock) {
        val old=galleryFailures.firstOrNull { it.item.digest==item.digest }
        if(issue==null && old==null) return@synchronized
        val others=galleryFailures.filterNot { it.item.digest==item.digest }
        if(issue==null || !galleryPublic) {
            galleryNotes.edit().remove(item.digest).apply()
            galleryFailures=others
            if(others.isEmpty()) {
                earlierImportsPending=false
                showGalleryFailures=false
            }
        } else {
            galleryNotes.edit().putString(item.digest,issue.name).apply()
            galleryFailures=others+issue.describe(item)
        }
    }

    // Migrate only already-published rows. In particular, never recreate an
    // external deletion on launch. Historical copies can outlive a private
    // deletion, so correct their dates without moving or republishing them.
    private suspend fun repairGalleryDates(items:List<Item>) {
        val wasPending=earlierImportsPending
        val move=!prefs.getBoolean("hackmeraFoldersMigrated",false)
        val active=items.mapTo(hashSetOf()) { it.key }
        for(item in items+deleted.map { it.item }) {
            currentCoroutineContext().ensureActive()
            if(!galleryPublic) return
            if(!item.rollEligible || !item.hasSharedReceipt() || !canPublish(item)) continue
            val tracked=item.key in active && item.local?.parentFile?.parentFile==photos.folder
            synchronized(rollLock) {
                try {
                    if(tracked && skipTrashed(item)) return@synchronized
                    moveGalleryCopy(app,item,move && tracked) { galleryPublic && canPublish(item) }
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) {
                    if(tracked) galleryResult(item,e.galleryIssue())
                }
            }
        }
        if(galleryPublic) {
            prefs.edit().putBoolean("hackmeraFoldersMigrated",true).putBoolean("hackmeraDatesMigrated",true).apply()
            if(wasPending && galleryFailures.isNotEmpty()) showGalleryFailures=true
        }
    }

    internal var oldRawCopies by mutableStateOf(false)
        private set
    private suspend fun showPhone(items:List<Item>) {
        try { rotations.linkMoved(photos.privacy) }
        catch(e:CancellationException) { throw e }
        catch(_:Exception) { note("Couldn’t check rotations for moved RAWs. Reopen the library to retry.") }
        val hasOldRaws=items.any { it.type==MediaType.RAW && it.hasSharedReceipt() }
        val bin=photos.recentlyDeleted()
        withContext(Dispatchers.Main.immediate) { phone=items;deleted=bin;oldRawCopies=hasOldRaws }
        galleryFailures.filter { failure -> items.none { it.digest==failure.item.digest } }
            .forEach { galleryResult(it.item,null) }
    }
    // A storage error must not interrupt a camera or firmware check. Photos
    // with an unknown privacy state stay covered and cannot be published.
    private fun observePrivacy(card:Card?=null) {
        try {
            photos.privacy.load()
            if(card!=null) photos.privacy.observe(card) { photos.scan(migrate=false) }
        } catch(e:CancellationException) {
            throw e
        } catch(_:Exception) {
            note("Couldn’t load or save privacy marks. Check your phone storage and retry before sharing.")
        }
    }
    private fun <T> importTask(label:String,work:suspend ()->T,done:(T)->Unit) {
        runTask(label,{
            // The camera can appear before the restored album is in memory.
            // Wait before taking a snapshot of existing gallery links.
            if(phoneLibrary.started) {
                snapshotFlow { galleryReady }.first { it }
                check(phoneLibrary.ready) { "Reconnect your phone library before syncing." }
            }
            photos.importing(::showPhone,work)
        },done)
    }
    internal fun isNsfw(item:Item,rotationKey:String?=null)=photos.privacy.marked(item,rotationKey)
    internal fun framePrivacy(source:Frame)=photos.privacy.markedFrame(source.rotationKey)
    internal fun canPublish(item:Item)=photos.privacy.canPublish(item,nsfwGallery)

    // Called after explicit review, including the warning about existing
    // exports. Reconnecting and automatic import never remove public copies.
    internal fun setNsfw(items:List<Item>,marked:Boolean,done:()->Unit={}) {
        if(!phoneLibrary.requireReady()) return
        if(items.isEmpty()) return
        val source=items.firstNotNullOfOrNull { it.card }
        val current=card?.takeIf { canWriteCard && pendingCheck==null }
        if(source!=null && source!==current) {
            problem="Reconnect the same writable card before changing privacy marks."
            return
        }
        val withdraw=marked && !nsfwGallery
        runTask(if(marked) "Marking NSFW" else "Removing NSFW mark",{
            val job=currentCoroutineContext()
            var remaining=0
            try {
                val protected=if(!marked && galleryPublic) photos.privacy.load() else emptySet()
                val count=photos.changePrivacy(items,current,marked,releases,{ hashes ->
                    if(withdraw) synchronized(rollLock) {
                        job.ensureActive()
                        remaining+=hideFromGallery(photos.scan(migrate=false).filter { it.digest in hashes })
                    }
                }) {
                    job.ensureActive()
                    if(current!=null) requireSameCard(current)
                }
                if(protected.isNotEmpty()) {
                    val unmarked=photos.scan(migrate=false).filter { it.digest in protected && isNsfw(it)==false }
                    if(syncRoll(unmarked)>0) rollFailure()
                }
                count to remaining
            } finally {
                if(current!=null) refreshPrivacy(current)
            }
        }) { (count,remaining) ->
            if(current==null) galleryRevision++
            done()
            if(remaining>0) problem="NSFW marked. Some shared copies couldn’t be verified or removed. Check your phone gallery and cloud backups."
            else note(when {
                count==0 && marked && current!=null -> "Marked on this phone. No matching originals found on this camera."
                count==0 && marked -> "Marked on this phone. Connect the camera and tap the NSFW icon to sync privacy."
                count==0 -> "Unmarked on this phone. A mark still on a camera card can bring it back."
                source==null && count<items.size && marked ->
                    "Marked NSFW on this phone. Only matching camera files were marked."
                source==null && count<items.size ->
                    "Unmarked on this phone and on matching camera files. Other cards may still carry the mark."
                marked -> "Marked NSFW on this phone and the camera card."
                else -> "Removed the NSFW mark from this phone and the camera card."
            })
        }
    }

    private suspend fun refreshPrivacy(current:Card)=withContext(NonCancellable) {
        val fresh=runCatching { inspect(current.drive,releases) }.getOrNull()
            ?.takeIf { it.settingsFingerprint()==current.settingsFingerprint() }
            ?.copy(afterRestore=current.afterRestore)
        if(fresh!=null) observePrivacy(fresh)
        withContext(Dispatchers.Main.immediate) {
            if(card===current) {
                card=fresh
                galleryRevision++
            }
        }
    }

    internal fun syncPrivacyToCamera(expected:Card,items:List<Item>,done:()->Unit={}) {
        if(items.isEmpty() || card!==expected || !canWriteCard || pendingCheck!=null) return
        runTask("Syncing privacy to camera",{
            val job=currentCoroutineContext()
            try {
                photos.syncPrivacy(items,expected,releases) {
                    job.ensureActive()
                    requireSameCard(expected)
                }
            } finally { refreshPrivacy(expected) }
        }) { count ->
            done()
            note(when(count) {
                0 -> "No matching originals found on this camera. No files copied."
                1 -> "NSFW mark verified for 1 matching camera file."
                else -> "NSFW marks verified for $count matching camera files."
            })
        }
    }

    // Serialize receipt changes with private deletion. A slow video copy must
    // never block the UI, or resurrect an original after it moved to the bin.
    // Work under rollLock so writing an index cannot race a change of
    // ownership. Preserve every alias before retiring the shared bytes.
    private fun hideFromGallery(items:List<Item>):Int {
        val grants=GalleryGrants(app)
        val verifyBatch=mutableListOf<PhonePayload.PublicFile>()
        val receipts=mutableMapOf<File,String>()
        var unresolved=0
        for(group in items.groupBy { it.digest }.values) {
            try {
                val inherited=group.associateWith { it.payload()?.public ?: grants.interruptedLink(it) }
                grants.requireRemoval(inherited.values.filterNotNull())
                group.forEach { if(inherited[it]!=null) it.materialize() }
                val retired=hashSetOf<String>()
                for(item in group.sortedByDescending { it.hasSharedReceipt() }) {
                    val old=inherited[item]
                    val link=item.sharedLink() ?: old?.uri?.takeUnless { item.hasSharedReceipt() }
                    if(link==null || retired.add(link)) {
                        if(old==null || !removeInherited(item,old,verifyBatch)) {
                            if(withdrawShared(app,item,link=old)>0) {
                                unresolved++
                                break
                            }
                            continue
                        }
                    }
                    if(link!=null) for(receipt in item.galleryReceipts(checkNotNull(item.local?.parentFile)))
                        if(receipt.isFile && receipt.readText()==link) receipts[receipt]=link
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) {
                // One missing grant or changed file must not interrupt
                // marking this batch private on the camera as well.
                unresolved++
            }
        }
        val remaining=grants.unconfirmedRemovals(verifyBatch)
        val keep=verifyBatch.filter { it.name in remaining }.mapTo(hashSetOf()) { it.uri }
        for((receipt,link) in receipts) if(link !in keep &&
            !runCatching { receipt.readText()==link && receipt.delete() }.getOrDefault(false)) unresolved++
        return unresolved+remaining.size
    }

    private fun removeInherited(item:Item,old:PhonePayload.PublicFile,
                                verifyBatch:MutableList<PhonePayload.PublicFile>?=null,replacement:Uri?=null):Boolean {
        val grants=GalleryGrants(app)
        val uri=grants.inheritedFile(old) ?: return false
        if(replacement!=null) {
            val links=item.galleryReceipts(checkNotNull(item.local?.parentFile)).filter { it.isFile }.map { it.readText() }
            if(links.size!=2 || links.toSet()!=setOf(old.uri,replacement.toString()) ||
                item.payload()?.public?.uri!=replacement.toString()) return false
        } else if(item.hasSharedReceipt() && item.sharedLink()!=old.uri) return false
        if(!item.matchesGalleryName(old.name) || old.video!=(item.type==MediaType.VIDEO)) return false
        val resolver=app.contentResolver
        check(old.patch.open(checkNotNull(resolver.openInputStream(uri))).use {
            transfer(it,null,item.file.size)==item.digest
        })
        check(grants.inheritedFile(old)==uri)
        check(android.provider.DocumentsContract.deleteDocument(resolver,uri))
        if(verifyBatch!=null) {
            // Deletion keeps the receipts for undo. Privacy changes clear
            // them only after a successful second listing of each album.
            verifyBatch+=old
            return true
        }
        check(grants.unconfirmedRemovals(listOf(old)).isEmpty()) { "Check ${old.name} in your phone gallery." }
        item.galleryReceipts(checkNotNull(item.local?.parentFile)).filter { it.isFile && it.readText()==old.uri }
            .forEach { check(it.delete()) }
        return true
    }

    private fun compactPublic(item:Item,uri:Uri,items:List<Item>) {
        if(!(phoneLibrary.started || compactGallery) || !canPublish(item)) return
        val copies=items.filter { it.digest==item.digest && it.local?.isFile==true && it.card==null }
            .distinctBy { it.local }
        if(copies.all { it.payload()?.public?.uri==uri.toString() }) return
        if(item.sharedLink()!=uri.toString() || !item.restoredInGallery(app))
            throw GalleryException(GalleryIssue.CHANGED)
        val link=PhonePayload.publicCopy(app,item,uri)
        for(copy in copies) {
            check(canPublish(copy))
            link.replace(checkNotNull(copy.local))
        }
        galleryRevision++
    }

    private fun rollFailure() {
        earlierImportsPending=true
        prefs.edit().putBoolean("galleryBackfilled",false).apply()
        note("Some copies need attention. Open Settings → Phone gallery to review them.")
    }

    /** Reconcile only locally imported JPEGs and movies. The system gallery
     * never owns a paired RAW, the camera original or an archive. */
    private suspend fun reconcileGallery(backfill:Boolean) {
        val snapshot=mirror.Snapshot()
        val groups=phone.filter { it.rollEligible && canPublish(it) }.groupBy { it.digest }
        val job=currentCoroutineContext()
        var changed=false
        var failed=false
        fun recordFailure(item:Item,error:Exception) {
            if(error is CancellationException) throw error
            failed=true
            galleryResult(item,error.galleryIssue())
        }
        for(group in groups.values) {
            job.ensureActive()
            synchronized(rollLock) {
                if(group.any { it.local?.isFile!=true || !canPublish(it) }) return@synchronized
                val linked=group.filter { it.hasSharedReceipt() }
                val owner=linked.firstOrNull() ?: group.first()
                try {
                    when(val state=snapshot.state(owner)) {
                        GalleryMirror.State.REMOVED,GalleryMirror.State.TRASHED -> {
                            // If another private receipt exists it could still
                            // represent a live copy. Never infer a group delete.
                            if(linked.size!=1) throw GalleryException(GalleryIssue.LINK)
                            // If Android already removed the only physical file,
                            // retire its local pointers. Never infer a RAW delete.
                            if(state==GalleryMirror.State.REMOVED && group.all {
                                val link=it.payload()?.public
                                link!=null && link.uri==owner.sharedLink()
                            }) {
                                check(mirror.Snapshot(direct=true).state(owner)==state)
                                autoImports.rememberDeletion(group)
                                group.forEach { photos.retireMissingLink(it) }
                                changed=true
                                mirror.forget(owner)
                                galleryResult(owner,null)
                                return@synchronized
                            }
                            // Undo must remain possible if Android immediately
                            // empties its bin or an old Documents file is retired.
                            for(copy in group) copy.materialize()
                            val plan=photos.planDeletion(null,group,releases,expandPairs=false,
                                checkActive={job.ensureActive()})
                            val result=plan.execute(beforePrivateDelete={ items ->
                                check(mirror.Snapshot(direct=true).state(owner)==state && canPublish(owner))
                                autoImports.rememberDeletion(items)
                            },checkActive={job.ensureActive()})
                            if(result.trashed.isNotEmpty()) {
                                changed=true
                                if(state==GalleryMirror.State.TRASHED) mirror.rememberTrash(result.trashed)
                                else mirror.forget(owner)
                                galleryResult(owner,null)
                            }
                            check(result.failure==null)
                        }
                        GalleryMirror.State.UNLINKED,GalleryMirror.State.UNCERTAIN -> {
                            // Adopt pre-upgrade rows only after re-verifying
                            // their contents. An inaccessible prior URI stays
                            // unresolved until the owner chooses what to do.
                            if(backfill) syncOne(owner)
                        }
                        GalleryMirror.State.PRESENT -> if(backfill) {
                            owner.sharedLink()?.let { compactPublic(owner,Uri.parse(it),group) }
                            // A prior failure can outlive a completed publication. Check
                            // only affected items and never republish to dismiss a warning.
                            if(linked.size==1 && galleryFailures.any { it.item.digest==owner.digest } &&
                                galleryNotes.getString(owner.digest,null)!=GalleryIssue.RETIRE.name) {
                                val turns=rotation(owner.rotationKey)
                                if(owner.gallerySyncVerified(app,turns) &&
                                    mirror.Snapshot(direct=true).state(owner)==GalleryMirror.State.PRESENT &&
                                    canPublish(owner) && turns==rotation(owner.rotationKey)) {
                                    galleryResult(owner,null)
                                }
                            }
                        }
                    }
                } catch(e:Exception) { recordFailure(owner,e) }
            }
        }
        // A system Trash restore can also undo our corresponding reversible
        // move. Only revive the original ticket for a verified, unchanged row.
        val external=deleted.filter { mirror.fromExternalTrash(it) }.groupBy { it.item.digest }
        for((digest,entries) in external) {
            job.ensureActive()
            if(digest in groups) continue
            synchronized(rollLock) {
                val owner=entries.firstOrNull { it.item.hasSharedReceipt() }?.item ?: return@synchronized
                if(!canPublish(owner) || snapshot.state(owner)!=GalleryMirror.State.PRESENT) return@synchronized
                try {
                    if(owner.restoredInGallery(app)) {
                        photos.recoverDeleted(entries,::forgetDeletions)
                        changed=true
                        mirror.forget(owner)
                        syncOne(photos.scan(migrate=false).single { it.key==owner.key })
                    }
                } catch(e:Exception) {
                    if(e is CancellationException) throw e
                    note("Couldn’t restore the gallery file. Check Recently deleted in Hackmera.")
                }
            }
        }
        if(changed) photos.rescan(::showPhone)
        if(failed) rollFailure()
        else if(backfill || changed) earlierImportsPending=galleryFailures.isNotEmpty()
    }

    private fun skipTrashed(item:Item):Boolean {
        val key="trash:"+item.digest
        if(item.hasSharedReceipt() && item.galleryInTrash(app)) {
            if(galleryNotes.getBoolean(key,false)) return true
            throw GalleryException(GalleryIssue.TRASH)
        }
        if(galleryNotes.contains(key)) galleryNotes.edit().remove(key).apply()
        return false
    }

    private fun syncOne(item:Item,separate:Boolean=false,explicit:Boolean=false,recovering:List<Item> = emptyList(),
                        imported:List<Item> = emptyList()):Uri?=synchronized(rollLock) {
        if(!galleryPublic || !item.rollEligible || !canPublish(item)) return null
        check(phoneLibrary.ready) { "Finish setting up the phone library before syncing." }
        val undo=recovering.isNotEmpty()
        var target=item
        try {
            if(!undo && !separate && phoneLibrary.started && android.os.Build.VERSION.SDK_INT>=29)
                GalleryRecovery(app,photos,rotations::recover,::canPublish).adopt(item,phone)
            val candidates=(phone.asSequence()+recovering+imported+item).filter {
                it.digest==item.digest && it.rollEligible && it.local?.isFile==true && it.hasSharedReceipt()
            }.distinctBy { it.local }.toList()
            val owner=if(candidates.size>1) candidates.firstOrNull { it.hasGalleryRow(app) }
                ?: candidates.firstOrNull { it.payload()?.public!=null } ?: item
                else candidates.firstOrNull() ?: item
            target=owner
            val allowed={ galleryPublic && canPublish(owner) }
            if(owner.local?.isFile!=true) throw GalleryException(GalleryIssue.READ)
            // A missing public URI can mean either an external deletion or
            // revoked access after reinstalling. Never publish over it on
            // reconnect, retry or rotation. Reconcile only trusted links.
            if(undo) mirror.undo(owner)
            if(!separate && owner.hasSharedReceipt() && owner.payload()?.public==null)
                GalleryGrants(app).resumeExisting(owner)
            if(!undo && !separate && owner.hasSharedReceipt() && !owner.hasGalleryRow(app) &&
                owner.payload()?.public?.let { GalleryGrants(app).inheritedFile(it) }==null)
                throw GalleryException(GalleryIssue.LINK)
            val turns=rotation(owner.rotationKey)
            val linked=owner.payload()?.public
            val aliases=(phone+recovering+imported+item+owner).filter {
                it.digest==owner.digest && it.local?.isFile==true
            }.distinctBy { it.local }
            val inherited=linked?.let { GalleryGrants(app).inheritedFile(it) }
            val receipt=owner.galleryReceipts(checkNotNull(owner.local.parentFile))
                .get(if(owner.type==MediaType.VIDEO) 0 else turns)
            if(inherited!=null && !separate && receipt.isFile && receipt.readText()==linked.uri) {
                // Older installations can open these files through the
                // approved folder even though MediaStore no longer owns them.
                val existing=checkNotNull(owner.payload())
                if(explicit) existing.verify()
                for(alias in aliases) if(alias.payload()!=existing) {
                    check(canPublish(alias))
                    existing.replace(checkNotNull(alias.local))
                    galleryRevision++
                }
                galleryResult(owner,null)
                return inherited
            }
            if(linked!=null && (separate || !receipt.isFile || receipt.readText()!=linked.uri)) {
                if(inherited!=null && !separate) {
                    // A previous installation owns the current orientation.
                    // Publish the replacement first. An interrupted or full
                    // drive must leave at least one durable working file.
                    val next=expose(app,owner,turns,roll=true,allowed=allowed)
                    val replacement=PhonePayload.publicCopy(app,owner,next)
                    replacement.verify()
                    check(allowed())
                    for(copy in aliases) {
                        check(canPublish(copy))
                        replacement.replace(checkNotNull(copy.local))
                    }
                    check(removeInherited(owner,linked,replacement=next))
                    mirror.verified(owner,next)
                    galleryRevision++
                    galleryResult(owner,null)
                    return next
                }
                for(copy in aliases) if(copy.payload()?.public!=null) copy.materialize()
            }
            val result=when {
                separate -> {
                    val uri=expose(app,owner,turns,roll=true,separate=true,allowed=allowed)
                    // The user explicitly chose to leave earlier copies alone.
                    // Disconnect obsolete links only after the new copy is verified.
                    for(receipt in owner.galleryReceipts(checkNotNull(owner.local.parentFile))) {
                        if(receipt.isFile && receipt.name!=(if(turns==0 || owner.type==MediaType.VIDEO) "public" else "public-$turns"))
                            check(receipt.delete())
                    }
                    galleryNotes.edit().remove("trash:"+owner.digest).apply()
                    uri
                }
                skipTrashed(owner) -> if(explicit) throw GalleryException(GalleryIssue.TRASH) else null
                else -> syncRollItem(app,owner,turns,allowed)
            }
            if(result!=null) {
                if(mirror.verified(owner,result) && galleryReady) galleryRevision++
                compactPublic(owner,result,aliases)
                if(undo) for(other in candidates) {
                    // Recovering one of two identical imports can bring
                    // back an obsolete receipt. Keep the surviving link
                    // authoritative, without touching any public file.
                    if(other.local==owner.local || other.hasGalleryRow(app)) continue
                    for(receipt in other.galleryReceipts(checkNotNull(other.local?.parentFile)))
                        if(receipt.isFile) check(receipt.delete())
                }
            }
            galleryResult(owner,null)
            result
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) {
            galleryResult(target,e.galleryIssue())
            throw e
        }
    }

    private fun finishGalleryReview() {
        showGalleryFailures=galleryFailures.isNotEmpty()
        if(galleryPublic) {
            earlierImportsPending=showGalleryFailures
            prefs.edit().putBoolean("galleryBackfilled",!showGalleryFailures).apply()
        }
    }

    internal fun keepGalleryCopyInTrash(failure:GalleryFailure) {
        if(!galleryPublic || !failure.inTrash || failure !in galleryFailures || busy!=null) return
        galleryNotes.edit().putBoolean("trash:"+failure.item.digest,true).apply()
        galleryResult(failure.item,null)
        finishGalleryReview()
    }

    internal fun saveSeparateGalleryCopy(failure:GalleryFailure) {
        if(!failure.canSaveSeparate || failure !in galleryFailures) return
        resolveGalleryFailures(listOf(failure),separate=true)
    }

    internal fun retryGalleryFailures()=resolveGalleryFailures(galleryFailures,separate=false)
    private fun resolveGalleryFailures(request:List<GalleryFailure>,separate:Boolean) {
        if(!phoneLibrary.requireReady()) return
        if(!galleryPublic || request.isEmpty() || busy!=null) return
        runTask("Updating phone gallery",{
            val current=photos.scan(migrate=false)
            request.forEachIndexed { index,failure ->
                currentCoroutineContext().ensureActive()
                val item=current.firstOrNull { it.key==failure.item.key }
                if(item==null || !canPublish(item)) galleryResult(failure.item,null)
                else try { syncOne(item,separate) }
                catch(e:CancellationException) { throw e }
                catch(_:Exception) { /* syncOne recorded this file’s issue. */ }
                progress=(index+1f)/request.size
            }
        }) {
            finishGalleryReview()
            if(!showGalleryFailures) note(if(separate) "Separate copy saved." else "Phone gallery updated.")
        }
    }

    private suspend fun syncRoll(items:List<Item>,report:Boolean=false,undo:Boolean=false):Int {
        if(!galleryPublic || android.os.Build.VERSION.SDK_INT<29) return 0
        val groups=items.filter { it.rollEligible && canPublish(it) }.groupBy { it.digest }.values
        var failed=0
        for((index,originals) in groups.withIndex()) {
            currentCoroutineContext().ensureActive()
            if(!galleryPublic) break
            try {
                // A second card or a new file number can give one photo
                // several private originals. Reuse its existing receipt.
                val owner=originals.firstOrNull { it.hasSharedReceipt() }
                syncOne(owner ?: originals.first(),recovering=if(undo) originals else emptyList(),imported=originals)
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { failed++ }
            if(report) progress=(index+1).toFloat()/groups.size
        }
        return failed
    }

    private fun shareImports():((Item)->Unit)? {
        if(!galleryPublic || android.os.Build.VERSION.SDK_INT<29) return null
        val known=phone.filter { it.rollEligible }.groupBy { it.digest }.toMutableMap()
        return { item ->
            if(item.rollEligible) {
                val group=known.getOrPut(item.digest) { listOf(item) }
                try { syncOne(item,imported=group) }
                catch(e:Exception) { rollFailure();throw e }
            }
        }
    }
    private var automaticImportJob:Job?=null
    private var automaticMoveJob:Job?=null
    private fun importNew(camera:Card,address:String,action:ConnectionSync.Action) {
        val move=action!=ConnectionSync.Action.IMPORT
        val copy=action!=ConnectionSync.Action.MOVE
        val privateRaws=moveArmed
        val publish=shareImports()
        importTask(if(move) "Moving RAWs to this phone" else "Importing originals",{
            val links=rotations.Transfers()
            val all=galleryItems(camera)
            fun active()=phoneLibrary.ready && camera===card && syncAddress==address && cameraMounted && foreground &&
                softwareIdle && !live.transferring && !live.syncing && !paused && !ejected &&
                ConnectionSync.importReady(camera,sawConnection,live.link)
            try {
                val report=if(copy) autoImports.copyNew(camera,all,photos,{
                    automaticImport && active()
                },links::verified,publish?.let { share -> { item:Item ->
                    if(!privateRaws || item.type!=MediaType.RAW) share(item)
                } }) { progress=if(move) it*.5f else it } else null
                val result=if(move) {
                    fun sameDrive()=canWriteCard && ConnectionSync.moveReady(camera,sawConnection,live.link)
                    fun verifyAttachment() {
                        val usb=app.getSystemService(UsbManager::class.java)
                        check(sameDrive() && cameraRoot(app,camera) &&
                            cameraAddress(usb.deviceList.values.toList())==address) {
                            "RAWs stayed on the card. Open Hackmera before connecting the camera and allow access to its drive."
                        }
                    }
                    verifyAttachment()
                    try {
                        autoImports.moveRaw(camera,all,photos,releases,{
                            active() && automaticRawMove && moveArmed && sameDrive()
                        },links::verified,::verifyAttachment,checkpoint={ phoneLibrary.checkpoint() }) { progress=if(copy) .5f+it*.5f else it }
                    } finally { refreshAfterDeletion(camera) }
                } else null
                report to result
            } finally { links.flush() }
        }) { (report,result) ->
            when {
                result?.failure!=null -> problem=result.summary
                report!=null && (report.unshared>0 || report.empty>0) -> problem=report.summary
                result!=null && result.removed.isNotEmpty() -> {
                    val n=result.removed.size
                    note("Moved $n RAW "+(if(n==1)"file" else "files")+" to this phone. JPEGs stayed on the camera.")
                }
                report!=null && report.verified>0 -> note(report.summary)
            }
        }
        automaticImportJob=task
        automaticMoveJob=task.takeIf { move }
    }

    private fun forgetDeletions(originals:List<Item>) {
        val edit=deletions.edit()
        originals.forEach { edit.remove(it.digest) }
        check(edit.commit()) { "Couldn’t update your import preferences." }
    }

    internal fun recover(items:List<DeletedOriginal>) {
        if(!phoneLibrary.requireReady()) return
        importTask("Restoring to this phone",{
            synchronized(rollLock) { photos.recoverDeleted(items,::forgetDeletions) }
            val restored=items.mapTo(hashSetOf()) { it.item.digest }
            if(syncRoll(photos.scan(migrate=false).filter { it.digest in restored },undo=true)>0) rollFailure()
        }) { note("Restored to Gallery.") }
    }
    internal fun purge(items:List<DeletedOriginal>) {
        importTask("Removing permanently",{ photos.purgeDeleted(items) }) { note("Removed permanently from Hackmera.") }
    }

    internal var starred by mutableStateOf(prefs.getStringSet("stars",emptySet()).orEmpty().toSet())
        private set
    internal fun star(item:Item,key:String?,partnerKey:String?=null) {
        fun toggle(hash:String) {
            val pair=listOfNotNull(hash,partnerKey?.removePrefix("original:"))
                .filter { it.matches(Regex("[0-9a-f]{64}")) }.toSet()
            val linked=if(pair.size==1) pair+listOfNotNull(prefs.getString("starPair:$hash",null)) else pair
            starred=if(linked.any { it in starred }) starred-linked else starred+linked
            val change=prefs.edit().putStringSet("stars",starred)
            if(pair.size==2) for(member in pair) change.putString("starPair:$member",(pair-member).single())
            change.apply()
        }
        val hash=item.digest.ifEmpty { key?.removePrefix("original:").orEmpty() }
        if(hash.matches(Regex("[0-9a-f]{64}"))) toggle(hash)
        else runTask("Checking favourite",{
            check(item.card!=null && item.card===card) { "Reconnect the camera to add a favourite." }
            item.open().use { transfer(it,null,item.file.size) }
        },::toggle)
    }

    internal suspend fun checkCopies(items:List<Item>,found:(Item,String,Item?)->Unit) {
        val expected=items.firstOrNull()?.card ?: return
        val local=phone
        if(items.any { it.card!==expected }) return
        withContext(Dispatchers.Main.immediate) {
            val links=rotations.Transfers()
            try {
                imports.copies(items,local,{ expected===card && phone===local }) { item,hash,copy ->
                    if(copy!=null) links.verified(item,copy)
                    found(item,hash,copy)
                }
            } finally { links.flush() }
        }
    }

    internal suspend fun checkCameraCopies(card:Card,items:List<Item>,found:(Item,String,Boolean)->Unit) {
        val local=phone
        val current=this.card
        if(items.any { it.card!=null }) return
        withContext(Dispatchers.Main.immediate) {
            val links=rotations.Transfers()
            try {
                imports.onCamera(items,galleryItems(card),local,{ this@Hub.card===current && phone===local },
                    links::verified,found)
            } finally { links.flush() }
        }
    }

    internal suspend fun checkGallery(camera:Card,items:List<Item>,phone:List<Item>,
                                      found:(Item,String,Item?,Boolean)->Unit) {
        val current=this.card
        val local=this.phone
        val legacy=withContext(Dispatchers.IO) { rotations.needsCandidates(phone) }
        val candidates=hashSetOf<String>()
        withContext(Dispatchers.Main.immediate) {
            val links=rotations.Transfers()
            try {
                imports.gallery(items,phone,starred.isNotEmpty(),legacy,{ this@Hub.card===current && this@Hub.phone===local }) {
                    item,hash,copy,saved ->
                    if(copy!=null && current===camera) links.verified(item,copy)
                    if(legacy && item.type!=MediaType.VIDEO && hash.isNotEmpty()) candidates.add(hash)
                    found(item,hash,copy,saved)
                }
            } finally { links.flush() }
            if(current===camera && candidates.isNotEmpty() &&
                withContext(Dispatchers.IO) { rotations.matchCandidates(candidates) }) turnVersion++
        }
    }

    internal suspend fun checkImports(items:List<Item>,found:(Item,String,Boolean)->Unit) {
        val expected=items.firstOrNull()?.card ?: return
        val local=phone
        if(items.any { it.card!==expected }) return
        withContext(Dispatchers.Main.immediate) {
            imports.scan(items,local,starred.isNotEmpty(),{ expected===card && phone===local },found)
        }
    }

    internal fun share(items:List<Item>) {
        if(items.isEmpty()) return
        runTask("Preparing to share",{
            sharing.prepare(items,photos.privacy,::rotation,{ item ->
                check(item.card==null || item.card===card) { "The camera changed. Select those files again." }
            }) { progress=it }
        }) { intent ->
            app.startActivity(Intent.createChooser(intent,null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun importMedia(items: List<Item>) {
        if(!phoneLibrary.requireReady()) return
        if(items.isEmpty() || items.any { it.card==null || it.card!==card }) {
            problem="The camera changed. Select the originals again."
            return
        }
        importTask("Importing originals",{
            val publish=shareImports()
            val links=rotations.Transfers()
            try { photos.importCard(items,publish,links::verified) { progress=it } }
            finally { links.flush() }
        }) { report ->
            if(report.empty==0 && report.unshared==0) note(report.summary)
            else problem=report.summary
        }
    }
    /** Only explicit cleanup can retire pre-alpha10 RAW exports. Confirm
     * the private original again, including its bytes, before each removal. */
    internal fun removeOldRawCopies() {
        if(!oldRawCopies || android.os.Build.VERSION.SDK_INT<29) return
        importTask("Checking RAW copies",{
            val job=currentCoroutineContext()
            val candidates=photos.scan(migrate=false).filter { it.type==MediaType.RAW && it.hasSharedReceipt() }
            var skipped=0
            for((index,item) in candidates.withIndex()) {
                job.ensureActive()
                try {
                    synchronized(rollLock) {
                        photos.confirmRaw(item,item.digest) { job.ensureActive() }
                        skipped+=withdrawShared(app,item)
                    }
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) { skipped++ }
                progress=(index+1).toFloat()/candidates.size
            }
            skipped
        }) { skipped ->
            galleryRevision++
            if(skipped==0) note("RAW files kept in Hackmera. Old phone gallery copies cleared.")
            else problem="Some RAW copies couldn’t be verified or removed. Check your phone gallery. Your originals are safe."
        }
    }

    fun publishMedia(items: List<Item>,open:(Uri)->Unit={}) {
        if(!phoneLibrary.requireReady()) return
        if(items.isEmpty()) return
        runTask("Sending to phone gallery", {
            items.mapNotNull { item ->
                currentCoroutineContext().ensureActive()
                synchronized(rollLock) {
                    if(galleryPublic && item.rollEligible) try { syncOne(item,explicit=true) }
                    catch(e:CancellationException) { throw e }
                    catch(_:Exception) { null } // syncOne recorded this file’s issue.
                    else try { expose(app,item,rotation(item.rotationKey)) { canPublish(item) } }
                    catch(e:GalleryException) { error(e.issue.reason+" "+e.issue.remedy) }
                }
            }
        }) { uris ->
            if(uris.size!=items.size) {
                if(galleryFailures.isNotEmpty()) showGalleryFailures=true
                else problem="This file stays private. Review the NSFW option in Settings."
            } else if(uris.size==1) open(uris.single())
            else note("Saved to your phone gallery.")
        }
    }
    fun importBackup(file: File?=null, web: Uri?=null, document: Uri?=null) {
        if(!phoneLibrary.requireReady()) return
        importTask("Checking backup", {
            val job=currentCoroutineContext()
            val advance: (Float)->Unit = { job.ensureActive();progress=it }
            val previous=phone.mapTo(hashSetOf()) { it.digest }
            val restored=when {
                file!=null -> PhonePayload.zip(file) { RestoreMedia.zipReport(it,photos,advance) }
                web!=null -> RestoreMedia.webReport(AndroidDrive(resolver,web,false),photos,advance)
                document!=null -> {
                    val cache=File.createTempFile("archive",".zip",app.cacheDir)
                    try {
                        val limit=(app.cacheDir.usableSpace-16L*1024*1024).coerceAtLeast(0)
                        checkNotNull(resolver.openInputStream(document)).use { input ->
                            cache.outputStream().use { output ->
                                val buffer=ByteArray(128*1024)
                                var total=0L
                                while(true) {
                                    job.ensureActive()
                                    val n=input.read(buffer)
                                    if(n<0)break
                                    require(n>0 && total+n<=limit) { "Free some space on your phone to open this ZIP." }
                                    output.write(buffer,0,n)
                                    total+=n
                                }
                            }
                        }
                        RestoreMedia.zipReport(cache,photos,advance)
                    } finally { cache.delete() }
                }
                else -> error("Choose a backup first.")
            }
            for((key,angle) in restored.turns) rotations.recoverArchive(key,angle)
            if(galleryPublic && syncRoll(photos.scan(migrate=false).filter {
                it.digest !in previous || it.rotationKey in restored.turns
            })>0) rollFailure()
            if(restored.turns.isNotEmpty()) withContext(Dispatchers.Main.immediate) { turnVersion++ }
            restored
        }) { report ->
            if(report.emptyCount>0) problem="${report.summary} The backup is unchanged. See Gallery."
            else note("${report.summary} Open Gallery to view them or copy them to your camera.")
        }
    }

    internal fun returnMedia(current:Card,items:List<Item>) {
        if(card!==current || !current.writable) {
            problem="The camera changed. Review the destination and select the originals again."
            return
        }
        cardWriteWarning?.let { problem=it; return }
        runTask("Copying to camera",{
            val job=currentCoroutineContext()
            val guard:()->Unit={ job.ensureActive();requireSameCard(current) }
            val targets=returnDestinations(current,pairedDestinations(current,items,guard),guard)
            val copied=try {
                photos.returnTo(current,targets,releases) {
                    job.ensureActive()
                    check(card===current) { "The camera changed. Check the drive before copying again." }
                    cardWriteWarning?.let { error(it) }
                }
            } catch(failure:Exception) {
                if(card===current) {
                    val refreshed=runCatching { current.afterInterruptedReturn(releases) }.getOrNull()
                    if(refreshed!=null) withContext(NonCancellable+Dispatchers.Main.immediate) {
                        if(card===current) {
                            card=refreshed
                            galleryRevision++
                        }
                    }
                }
                throw failure
            }
            val updated=scan(current.drive,false)
            val recorded=runCatching { gallerySources.verifiedReturn(current,updated.value,targets) }.isSuccess
            val destinations=galleryItems(updated.value).associateBy { it.file.key }
            val links=rotations.Transfers()
            for(item in targets) destinations[item.file.key]?.let { links.verified(it,item) }
            links.flush()
            Triple(updated,copied,recorded)
        }) { (next,n,recorded) ->
            applyScan(next)
            if(!recorded) problem="Files verified. This phone couldn’t save the gallery link. Check existing imports before copying again."
            else note(if(n==0) "These originals are already on the camera. All copies verified."
                else "Files verified. Restart the camera to see them.")
        }
    }
    private fun Item.rawPreview(candidates:List<Item>,detail:Boolean):Frame {
        require(type==MediaType.RAW) { "Choose a Charmera RAW photo to edit." }
        require(file.size<=Raw.MAX) { "Unexpected size for ${file.name}." }
        val limit=file.size.takeIf { it>0 }?.toInt() ?: Raw.MAX
        var capturedAt=file.modified.takeIf { it>0 }
        val (raw,key)=readImage {
            val bytes=it.prefix(limit+1)
            if(file.ext=="DNG") runCatching {
                androidx.exifinterface.media.ExifInterface(bytes.inputStream()).captureMillis()
            }.getOrNull()?.let { time -> capturedAt=time }
            Raw.decode(bytes)
        }
        card?.let { photos.privacy.imported(it,key.removePrefix("original:")) }
        return raw.studioFrame(file.name,key,detail,partnerRotation(candidates),capturedAt)
    }
    fun preview(item:Item,candidates:List<Item> = phone,done:()->Unit) {
        val detail=settings.detail
        runTask("Developing RAW",{ item.rawPreview(candidates,detail) }) { useFrame(it);done() }
    }
    var frame by mutableStateOf<Frame?>(null)
        private set
    internal var studioExport by mutableStateOf<StudioExport?>(null)
    internal var studioSources by mutableStateOf(emptyList<Frame>())
        private set
    fun useFrame(new:Frame)=useFrames(listOf(new))
    internal fun useFrames(frames:List<Frame>) {
        require(frames.size in 1..STUDIO_LIMIT)
        studioSources=frames.toList()
        selectFrame(frames.first())
        frames.first().capture?.matchingSimulation(library)?.let { active=it.id }
    }
    internal fun selectFrame(selected:Frame) {
        if(selected in studioSources) frame=selected
    }
    internal fun previewMany(items:List<Item>,candidates:List<Item>,done:()->Unit) {
        val detail=settings.detail
        runTask("Opening RAW photos",{
            require(items.size in 1..STUDIO_LIMIT)
            items.mapIndexed { i,item ->
                currentCoroutineContext().ensureActive()
                val raw=item.rawPreview(candidates,detail)
                check(framePrivacy(raw)==false) { "Open private photos individually." }
                progress=(i+1f)/items.size
                raw
            }
        }) { useFrames(it);done() }
    }

    internal fun saveDeveloped(frames:List<Frame>,simulation:Simulation) {
        if(!phoneLibrary.requireReady()) return
        if(frames.size !in 1..STUDIO_LIMIT) return
        val copies=frames.map { it to rotation(it.rotationKey) }
        importTask("Saving developed JPEGs",{
            val job=currentCoroutineContext()
            val results=copies.mapIndexed { i,(raw,angle) ->
                job.ensureActive()
                val marked=checkNotNull(framePrivacy(raw)) { "Check this photo’s privacy before developing it." }
                check(copies.size==1 || !marked) { "Open private photos individually." }
                val bytes=StudioExport(StudioFormat.JPEG,simulation,raw,angle).encode()
                val copy=photos.develop(bytes,raw.width,simulation,raw.rotationKey,marked,raw.capturedAt) { job.ensureActive() }
                progress=(i+1f)/copies.size
                copy
            }
            if(syncRoll(results)>0) rollFailure()
            results.distinctBy { it.digest }.size
        }) { count ->
            note(if(count==1) "JPEG saved in Gallery." else "$count JPEGs saved in Gallery.")
        }
    }

    fun openRaw(card: Card, file: Entry, done: ()->Unit = {}) {
        val detail=settings.detail
        runTask("Developing RAW",{
            val items=galleryItems(card)
            items.first { it.file==file }.rawPreview(items,detail)
        }) { useFrame(it);done() }
    }

    private var turnVersion by mutableLongStateOf(0L)
    fun rotation(key:String)=rotations.get(key)
    fun rotate(key:String,partner:String?=null) {
        if(!phoneLibrary.requireReady()) return
        val changed=rotations.rotate(key,partner)
        turnVersion++
        if(!galleryPublic) return
        viewModelScope.launch(Dispatchers.IO) { publishTurns(changed) }
    }

    private suspend fun publishTurns(changed:Set<String>) {
        if(!galleryPublic || changed.isEmpty()) return
        val affected=phone.filter { it.type==MediaType.PHOTO && rotations.affected(it.rotationKey,changed) }
        if(syncRoll(affected)>0) rollFailure()
    }


    // Preparing a deletion reads the selected originals. The confirmation can
    // expire on a rescan or disconnect and can never move to another card.
    internal fun reviewDeletion(items:List<Item>, ready:(DeletionChoices)->Unit) = reviewRemoval(items,false,ready)
    internal fun reviewRawDeletion(items:List<Item>,ready:(DeletionChoices)->Unit) = reviewRemoval(items,true,ready)
    private fun reviewRemoval(items:List<Item>,rawOnly:Boolean,ready:(DeletionChoices)->Unit) {
        if(items.any { it.local!=null } && !phoneLibrary.requireReady()) return
        val current=items.firstNotNullOfOrNull { it.card }
        if(items.isEmpty() || items.any { it.card!=null && it.card!==current }) return
        runTask("Checking selected files",{
            val job=currentCoroutineContext()
            val attached=current ?: card?.takeIf { canWriteCard && pendingCheck==null }
            val guard:()->Unit={
                job.ensureActive()
                if(attached!=null) requireSameCard(attached)
            }
            photos.planGalleryRemoval(items,attached,releases,::galleryItems,rawOnly,active=guard)
        },ready)
    }

    private fun requireSameCard(current:Card) {
        check(card===current && canWriteCard && pendingCheck==null) {
            "The camera or its permissions changed. Review the files again."
        }
    }

    internal fun deleteMedia(phone:MediaDeletion?,camera:MediaDeletion?,keeping:MediaDeletion?=null,done:()->Unit) {
        if(phone==null && camera==null) return
        if((phone!=null || keeping!=null) && !phoneLibrary.requireReady()) return
        require(phone?.card==null && (camera==null || camera.card!=null))
        val current=camera?.card
        runTask("Removing selected originals",{
            val job=currentCoroutineContext()
            val guard:()->Unit={
                job.ensureActive()
                if(current!=null) requireSameCard(current)
            }
            guard()
            if(phone!=null && camera!=null) camera.recheck(guard)
            val results=mutableListOf<DeletionResult>()
            if(phone!=null) results+=photos.importing(::showPhone) {
                synchronized(rollLock) {
                    val inherited=phone.items.associate { it.key to it.payload() }
                    val grants=GalleryGrants(app)
                    val links=if(galleryPublic) phone.items.associate {
                        it.key to (inherited[it.key]?.public ?: grants.interruptedLink(it))
                    } else emptyMap()
                    grants.requireRemoval(links.values.filterNotNull())
                    val result=try {
                        // Undo needs real bytes independent of both the gallery
                        // and the active Documents library.
                        for(item in phone.items) {
                            guard()
                            inherited[item.key]?.materialize(checkNotNull(item.local))
                        }
                        phone.execute(beforePrivateDelete={ autoImports.rememberDeletion(it) },checkActive=guard)
                    } finally {
                        // A full disk, revoked permission or changed review
                        // can interrupt a batch. Restore links only for active
                        // entries whose original and gallery bytes still agree.
                        for(item in phone.items) {
                            val file=item.local ?: continue
                            if(file.isFile && file.length()==item.file.size)
                                runCatching { inherited[item.key]?.replace(file) }
                        }
                    }
                    val attempted=hashSetOf<String>()
                    val failures=mutableListOf<String>()
                    val verifyBatch=mutableListOf<PhonePayload.PublicFile>()
                    // A shared original can have several app records. Prefer
                    // the one with the orientation receipt, then fall back
                    // to the verified link when that receipt is absent.
                    if(galleryPublic) for(entry in result.trashed.sortedByDescending { it.item.hasSharedReceipt() }) {
                        val item=entry.item
                        val prior=links[item.key]
                        if(!item.rollEligible || !item.hasSharedReceipt() && prior==null) continue
                        val retired=runCatching { item.sharedLink() }.getOrNull()
                            ?: prior?.uri?.takeUnless { item.hasSharedReceipt() }
                        if(retired!=null && !attempted.add(retired)) continue
                        val surviving=this@Hub.phone.firstOrNull {
                            it.digest==item.digest && it.rollEligible && it.local?.isFile==true
                        }
                        val removed=try {
                            // Never retire a row still used by a private import.
                            if(surviving!=null) {
                                checkNotNull(retired)
                                // An alias with a compact link alone needs a
                                // new owner before this receipt is retired.
                                // In particular, syncOne must not take the
                                // rotation path and delete an inherited file
                                // still being verified for the undo record.
                                if(!surviving.hasSharedReceipt() && surviving.payload()?.public?.uri==retired)
                                    surviving.materialize()
                                val live=checkNotNull(syncOne(surviving))
                                if(live.toString()==retired || surviving.payload()?.public?.uri==retired) continue
                            }
                            prior!=null && removeInherited(item,prior,verifyBatch) ||
                                withdrawShared(app,item,retainReceipts=true,link=prior)==0
                        } catch(e:CancellationException) { throw e }
                        catch(_:Exception) { false }
                        if(!removed) failures+=item.file.name
                    }
                    failures+=grants.unconfirmedRemovals(verifyBatch)
                    if(failures.isEmpty()) result else result.copy(failure=listOfNotNull(result.failure,
                        "Couldn’t remove ${failures.first()}" +
                        (if(failures.size>1) " and ${failures.size-1} more" else "") +
                        " from the phone gallery. Check the Hackmera album for edits or missing access." +
                        (if(camera!=null) " The camera card was left unchanged." else "")).joinToString(" "))
                }
            }
            if(camera!=null && current!=null && results.none { it.failure!=null }) {
                try {
                    results+=if(phone==null && keeping!=null) camera.executeKeepingPhone(keeping,guard) { item ->
                        item.payload()?.public?.let { reference ->
                            check(GalleryGrants(app).isLive(reference)) {
                                "The phone copy changed. Check it before deleting from the camera."
                            }
                        }
                    } else camera.execute(checkActive=guard)
                }
                finally { refreshAfterDeletion(current) }
            }
            results
        }) { results ->
            done()
            val summary=results.joinToString(" ") { it.summary }
            if(results.any { it.failure!=null }) problem=summary else note(summary)
        }
    }

    private suspend fun refreshAfterDeletion(current:Card) {
        // A provider can fail even after removing a file. Refresh
        // the visible index without starting any installation task.
        withContext(NonCancellable) {
            val fresh=runCatching { inspect(current.drive,releases) }.getOrNull()
            withContext(Dispatchers.Main.immediate) {
                if(card===current) {
                    if(fresh!=null && fresh.settingsFingerprint()==current.settingsFingerprint()) {
                        card=fresh.copy(afterRestore=current.afterRestore)
                    } else {
                        card=null
                        problem="Check the camera drive again to see which files were removed."
                    }
                    galleryRevision++
                }
            }
        }
    }

    private fun archives() = SavedBackup.list(backupsDir)

    internal suspend fun refreshLibraryBackups() {
        backups=withContext(Dispatchers.IO) { archives() }
    }

    internal fun backupLock(backup:SavedBackup):String? = when {
        busy!=null || live.transferring || live.syncing -> "Wait for the current task to finish."
        !softwareIdle || updates.pending!=null -> "Finish the camera software steps before removing backups."
        // A pending restore survives replacing the app with another build.
        backup.software && (restored.awaitingReinstall() ||
            OwnerReinstall.enabled && backup.name=="Installed-software-${recentCheck?.checkId}.zip" &&
                installedProgram==InstalledProgram.Match.LAB) ->
            "Keep this software backup until the camera restore and reinstall are complete."
        else -> null
    }

    internal fun removeBackup(backup:SavedBackup) {
        backupLock(backup)?.let { problem=it; return }
        if(backup !in backups) return
        runTask("Removing backup",{
            backup.removeFrom(backupsDir)
        }) { note("Backup removed from this phone.") }
    }
    private fun asset(name:String) = app.assets.open(name).bufferedReader().use { it.readText() }
    fun note(s: String) { messages.trySend(s) }
    internal var earlierImportsPending by mutableStateOf(false)
        private set
    fun syncPhoneGallery() {
        if(!phoneLibrary.requireReady()) return
        if(busy!=null || !galleryPublic) return
        showGalleryFailures=false
        runTask("Updating phone gallery",{
            photos.privacy.load()
            reconcileGallery(backfill=false)
            val items=photos.scan(migrate=false)
            val eligible=items.filter { canPublish(it) }.mapTo(hashSetOf()) { it.digest }
            galleryFailures.filter { it.item.digest !in eligible }.forEach { galleryResult(it.item,null) }
            syncRoll(items,report=true)
        }) {
            finishGalleryReview()
            if(galleryFailures.isEmpty()) prefs.edit().putBoolean("hackmeraFoldersMigrated",true).apply()
        }
    }
    fun updateSettings(value: Preferences) { settings=value }
    fun savePalette(value: Palette?, index: Int = -1) {
        val copy=palettes.toMutableList()
        if (value==null) copy.removeAt(index)
        else if(index<0) copy.add(value) else copy[index]=value
        palettes=copy
        prefs.edit().putString("palettes",JSONArray(copy.map { it.json() }).toString()).apply()
    }
    private fun persist(list: List<Simulation>,editor:android.content.SharedPreferences.Editor=prefs.edit()) {
        library=list
        editor.putString("recipes",JSONArray(list.map { it.json() }).toString()).apply()
    }
    private var slots by mutableStateOf(FilmSlots())
    internal val filmSelection get()=slots.libraryOrder(library)
    internal fun filmSelected(item:Simulation)=card?.installed==true && item.id in slots.selected
    internal fun filmOnCamera(item:Simulation)=card?.installed==true && item.id in slots.owners
    internal val canChooseFilms get()=card?.let {
        it.installed && busy==null && pendingCheck==null && cardWriteWarning==null &&
            (canWriteCard || !it.drive.canWrite && ManualSettings.eligible(it) && manualSettingsAllowed(it))
    }==true
    internal val filmsChanged get()=card?.config?.let { slots.changed(it.films,library) }==true
    internal fun cameraFilms()=slots.payload(checkNotNull(card?.config).films,library)
    internal fun toggleFilm(item:Simulation,enabled:Boolean) {
        if(canChooseFilms && item in library) saveSlots(slots.toggle(item.id,enabled))
    }
    internal fun moveFilm(item:Simulation,delta:Int) {
        if(canChooseFilms && item in library) saveSlots(slots.move(item.id,delta))
    }

    // Only resume a draft on the exact marked card and the same camera
    // versions in the same order. An unmarked drive can only resume in-place.
    private val filmPrefs=app.getSharedPreferences("film-slots",Context.MODE_PRIVATE)
    private var slotKey:String?=null
    private fun slotKey(c:Card):String? {
        val link=c.link?.takeIf { it.isNotBlank() } ?: return null
        if(c.drive.id.isBlank()) return null
        return (listOf(c.drive.id,link,c.software.toString())+
            c.config!!.films.map { it.receipt() }).joinToString("\u0000").toByteArray().sha256()
    }
    private fun saveSlots(value:FilmSlots) {
        slots=value
        val key=slotKey ?: return
        filmPrefs.edit().putString(key,value.owners.joinToString(",")+"|"+value.selected.joinToString(",")).apply()
    }
    private fun readSlots(key:String):FilmSlots? {
        val record=filmPrefs.getString(key,null)?.split('|') ?: return null
        if(record.size!=2) return null
        val parts=record.map { it.split(',').filter(String::isNotEmpty) }
        if(parts.any { it.size>16 || it.size!=it.distinct().size }) return null
        return FilmSlots(parts[0],parts[1])
    }
    private fun bindFilms(previous:Card?,next:Card,synced:Boolean) {
        if(!next.installed) { slotKey=null;slots=FilmSlots();return }
        val camera=checkNotNull(next.config).films
        val same=previous!=null && previous.installed && previous.drive===next.drive &&
            previous.settingsFingerprint()==next.settingsFingerprint()
        slotKey=slotKey(next)
        val remembered=when {
            synced -> FilmSlots(slots.selected)
            same -> slots
            else -> slotKey?.let(::readSlots)
        }
        if(remembered!=null && remembered.owners.size==camera.size &&
            remembered.selected.all { id -> library.any { it.id==id } }) {
            saveSlots(remembered)
            return
        }
        val (bound,added)=FilmSlots.import(camera,library)
        if(added.isNotEmpty()) {
            persist(library+added)
            if(active==null) active=library.first().id
        }
        saveSlots(bound)
    }
    fun save(sim:Simulation,duplicate:Boolean=false) {
        val saved=if(duplicate) sim.copy(id=java.util.UUID.randomUUID().toString()) else sim
        val at=library.indexOfFirst { it.id==saved.id }
        persist(if(at>=0) library.toMutableList().apply { set(at,saved) } else library+saved)
        active=saved.id
    }
    fun remove(sim:Simulation) {
        if(card?.installed==true && filmSelected(sim)) saveSlots(slots.toggle(sim.id,false))
        persist(library.filterNot { it.id==sim.id })
        if(sim.id==active) active=library.firstOrNull()?.id
    }
    fun restoreExample() {
        val example=Simulation.example()
        if(library.none { it.cardId==example.cardId || it.sameLook(example) }) save(example)
    }

    private data class Opportunity(val address:String?,val blocked:Boolean,val ready:Boolean,
                                   val media:Boolean,val clock:Boolean,val move:Boolean,
                                   val turns:Card?,val revision:Long)
    private fun opportunity():Opportunity {
        val c=card
        val blocked=!softwareIdle || updates.pending!=null || live.identityMode || live.transferring ||
            live.updatePort?.stage?.let { it!=0 }==true || ConnectionSync.blocked(c)
        val ready=c!=null && cameraMounted && hardwareSeen && foreground && !previewing && !paused && !ejected &&
            busy==null && !live.syncing && problem==null && !folders.pending && live.report?.ejected!=true
        val clock=automaticClock && live.offered && !live.permissionNeeded &&
            ConnectionSync.clockReady(c,live.report,live.link,live.updatePort)
        val media=galleryReady && phoneLibrary.ready && automaticImport && c!=null && c.media.isNotEmpty() &&
            ConnectionSync.importReady(c,sawConnection,live.link)
        val move=galleryReady && phoneLibrary.ready && moveArmed && c!=null && c.raw>0 && canWriteCard &&
            ConnectionSync.moveReady(c,sawConnection,live.link)
        val turns=c?.takeIf { galleryReady && phoneLibrary.ready && canWriteCard && !blocked &&
            ready && it.photos>0 && ConnectionSync.rotationReady(it,live.link) }
        return Opportunity(syncAddress,blocked,ready,media,clock,move,turns,turnVersion)
    }
    init {
        viewModelScope.launch {
            var checked:Card?=null
            var synced:Map<String,Int>?=null
            var revision=-1L
            snapshotFlow { opportunity() }.collect { event ->
                if(event.address==null) checked=null
                val address=event.address ?: return@collect
                if(event!=opportunity()) return@collect
                when(val action=connectionSync.next(address,event.blocked,event.ready,event.media,event.clock,event.move)) {
                    ConnectionSync.Action.IMPORT,ConnectionSync.Action.MOVE,ConnectionSync.Action.IMPORT_AND_MOVE ->
                        importNew(checkNotNull(card),address,action)
                    ConnectionSync.Action.CLOCK -> {
                        val expected=card
                        runTask("Syncing camera clock",{
                            withContext(Dispatchers.Main.immediate) {
                                val now=opportunity()
                                if(now.address==address && card===expected && foreground && cameraMounted &&
                                    !now.blocked && now.clock) live.syncClock()
                            }
                            snapshotFlow { live.syncing }.first { !it }
                        }) {}
                    }
                    null -> {
                        val camera=event.turns ?: return@collect
                        if(checked===camera && revision==event.revision) return@collect
                        // Coalesce quick taps. Other work (including an import)
                        // always gets first use of the camera connection.
                        delay(350)
                        if(event!=opportunity() || card!==camera) return@collect
                        val local=phone
                        val edits=withContext(Dispatchers.IO) { rotations.forCard(local) }
                        if(event!=opportunity() || card!==camera) return@collect
                        if(checked!==camera) synced=null
                        checked=camera
                        revision=event.revision
                        // Only the first pass needs to read angles from the card.
                        // Do not re-read every photo for each tap when older camera
                        // originals (or their moved RAWs) aren't on this phone.
                        val previous=synced
                        val pending=if(previous==null) edits else edits.filter { (id,angle) -> previous[id]!=angle }
                        if(pending.isEmpty() && (previous!=null || camera.files.none { it.rotationMarker })) {
                            synced=edits
                            return@collect
                        }
                        syncTurns(camera,address,local,pending,event.revision,previous==null) {
                            checked=it
                            synced=edits
                        }
                    }
                }
            }
        }
    }

    private fun syncTurns(camera:Card,address:String,local:List<Item>,edits:Map<String,Int>,
                          revision:Long,initial:Boolean,checked:(Card?)->Unit) {
        runTask("Syncing photo rotations",{
            val job=currentCoroutineContext()
            val usb=app.getSystemService(UsbManager::class.java)
            fun attached()=cameraRoot(app,camera) && cameraAddress(usb.deviceList.values.toList())==address
            fun active() {
                job.ensureActive()
                requireSameCard(camera)
                check(cameraMounted && !paused && !ejected && softwareIdle && !live.transferring &&
                    !live.syncing && syncAddress==address && ConnectionSync.rotationReady(camera,live.link)) {
                    "Rotation saved on the phone. Reconnect the Charmera to sync."
                }
            }
            if(!attached()) return@runTask false
            val plan=camera.planTurns(local,edits,initial,::active)
            if(turnVersion!=revision) return@runTask false
            if(plan.incoming.isNotEmpty()) {
                val angles=plan.incoming.toMutableMap()
                // Verify each side separately. A RAW may share a number with
                // a different exposure, including another card's JPEG.
                for(side in listOf(local,galleryItems(camera))) {
                    val matching=side.filter { it.type==MediaType.PHOTO &&
                        (if(it.card==null) it.digest in angles else "HMETA/${it.file.base}.ROT" in camera.index) }
                    val groups=matching.mapTo(hashSetOf()) { it.group }
                    val pairs=verifiedPairs(side.filter { it.group in groups },::active)
                    for(photo in matching) {
                        val raw=pairs[photo.key] ?: continue
                        val id=photo.digest.ifEmpty { photo.readImage { Unit }.second.removePrefix("original:") }
                        val angle=angles[id] ?: continue
                        angles[raw.digest.ifEmpty { raw.readImage { Unit }.second.removePrefix("original:") }]=angle
                    }
                }
                active()
                publishTurns(rotations.adoptCard(angles))
            }
            if(turnVersion!=revision) return@runTask false
            if(plan.changes.isNotEmpty()) {
                check(attached()) { "Reconnect the Charmera to sync rotations." }
                try {
                    photos.writeTurns(camera,plan.changes,releases,::active)
                } finally {
                    refreshPrivacy(camera)
                }
            }
            true
        }) { completed -> if(completed) checked(card) }
    }

    private val volumes=VolumeTracker()
    private val cameraGrants=CameraGrants(app,saved)
    internal val folders=FolderRequests()
    internal var phoneFolderPending by mutableStateOf(false)
    private var attachedCard by mutableStateOf<CameraCard?>(null)
    internal var presentedCard by mutableStateOf<String?>(null)
        private set
    internal var pickerCard by mutableStateOf<String?>(null)
        private set
    // A prior camera can be disconnected while a different one is mounting.
    // Never offer "Reconnect" for the previous camera in that case.
    internal val reconnectTarget get()=if(hardwareSeen) attachedCard?.grant else
        saved?.takeIf { Uri.parse(it).cameraRootId()!=null }
    private val deferCameraRead get()=!resumed || busy!=null || studioExport!=null || phoneFolderPending || phoneLibrary.restoring
    internal val automaticPicker get()=attachedCard?.takeIf {
        it.shouldAsk(presentedCard,paused) && foreground && !previewing && !deferCameraRead &&
            pickerCard==null && !folders.pending && problem==null &&
            softwareIdle && updates.pending==null && originalFiles.operation==null &&
            !live.transferring && !live.syncing && !ejected && card==null && remotes==0 && startup.count==0 &&
            appUpdates.state.let { update -> !update.installing && !update.waitingForPermission && update.progress==null }
    }
    internal val cameraPickerPending get()=pickerCard!=null || automaticPicker!=null
    internal fun restorePicker(shown:String?,request:String?) {
        presentedCard=shown
        if(request!=null) {
            pickerCard=request
            folders.begin()
        }
    }
    internal fun chooseFolder(automatic:CameraCard?=null):Boolean {
        if(automatic!=null && automatic!=automaticPicker) return false
        if(phoneFolderPending || phoneLibrary.restoring || busy!=null || task?.isCompleted==false || !folders.begin()) return false
        pickerCard=automatic?.key ?: "" // Manual choices need no preselected attachment.
        presentedCard=attachedCard?.key
        trace.picking()
        return true
    }
    internal fun folderResult(uri:Uri?) {
        val expected=pickerCard?.takeIf { it.isNotEmpty() }
        pickerCard=null
        folders.finish()
        if(uri==null) {
            trace.cancelled()
            return
        }
        if(uri.phoneLibraryTree()) {
            problem="That’s the phone library. Choose the camera drive where DCIM is visible."
            return
        }
        if(expected!=null) {
            val current=attachedCard
            if(current==null || expected!=current.key || current.volume!=uri.cameraRootId() ||
                !mountedCameraVolume(app)?.uuid.equals(current.volume,ignoreCase=true)) {
                problem="Choose the connected camera drive, where DCIM is visible. Leave DCIM closed."
                return
            }
        }
        connect(uri)
    }
    private var opening:Uri?=null
    private var ejectedAddress:String?=null
    var ejected by mutableStateOf(false)
        private set
    var remotes by mutableIntStateOf(0)
        private set
    fun refreshUsb() {
        val devices=runCatching { app.getSystemService(UsbManager::class.java).deviceList.values.toList() }
            .getOrNull() ?: run {
                removalCheck?.cancel()
                sawConnection=installWatch.uncertain()
                installConnection=null
                installSession++
                cameraMounted=false
                attachedCard=null
                return
            }
        val address=cameraAddress(devices)
        // Another drive can make the selection ambiguous without actually
        // unplugging this camera. Do not rearm on its removal.
        if(address!=null || devices.none { it.deviceName==syncAddress }) {
            if(address!=syncAddress) moveArmed=address!=null && automaticRawMove
            connectionSync.observe(address,automaticImport,automaticClock,moveArmed)
            syncAddress=address
        }
        startup.observe(devices)
        remotes=devices.count(::isRemote)
        val native=live.observe(devices,foreground && !previewing && !paused)
        // Remote and ordinary storage can share a USB product number.
        val connected=native || devices.any { it.vendorId==0x1b3f && it.productId==0x8301 && !isRemote(it) }
        val was=hardwareSeen
        hardwareSeen=connected
        sawConnection=InstallConnection.observe(app,devices,installWatch)
        val target=if(foreground && !paused && connected && !native) InstallConnection.read(app,card,devices) else null
        if(target!=installConnection) {
            installSession++
            installConnection=target
        }
        trace.usb(connected,remotes>0,startup.count>0)
        // A cancelled choice stays cancelled across resume, rotation, USB
        // permission prompts and temporary mount changes on this attachment.
        if(devices.none { it.deviceName==presentedCard?.substringBefore('|') }) presentedCard=null
        val candidate=cameraGrants.attached(address,connected,sawConnection)
        // A manual rotation must reach the mounted camera even when automatic
        // import, RAW moves and clock sync are all disabled.
        cameraMounted=candidate!=null && card?.let { cameraRoot(app,it) }==true
        attachedCard=candidate
        val activeTree=opening ?: (card?.drive as? AndroidDrive)?.tree
        val switched=candidate!=null && activeTree?.cameraRootId()?.let { it!=candidate.volume }==true
        val tree=if(switched || activeTree==null) reconnectTarget?.let(Uri::parse) else activeTree
        val state=volumes.inspect(app,tree)
        // Disconnect clears the open tree. Keep the ejected state until
        // that drive returns or a different USB attachment takes its place.
        ejected=!state.available || candidate==null && address!=null && ejectedAddress==address
        ejectedAddress=address?.takeIf { ejected }
        val detached=was && !connected
        // Recheck only whether USB and the drive are both gone. Calling
        // refreshUsb here could open a drive or start another operation.
        if(!foreground || previewing || connected || !installWatch.waitingForRemoval) removalCheck?.cancel()
        else if(detached) removalCheck=viewModelScope.launch {
            installWatch.awaitRemoval { withContext(Dispatchers.IO) { InstallConnection.removal(app) } }
        }
        if ((switched || detached || ejected || state.reopen) && (card!=null || opening!=null)) disconnect(false)
        if(!foreground || previewing || detached || ejected || startup.count>0) return
        if(card==null && connectionJob?.isActive!=true) {
            val previous=folders.automatic(candidate?.grant,paused,remoteOnly=remotes>0) ?: return
            // Android can deliver the file picker's result between onStart and
            // onResume. A speculative read of a remembered (even offline) card
            // would take the task slot before the chosen file can be written.
            if(deferCameraRead) {
                if(deferredRead?.isActive!=true) deferredRead=viewModelScope.launch {
                    snapshotFlow { !deferCameraRead }.first { it }
                    // Recheck the drive and permissions in case either changed.
                    refreshUsb()
                }
                return
            }
            connect(Uri.parse(previous),automatic=true)
        }
    }

    fun connect(uri: Uri, automatic: Boolean=false) {
        if (busy!=null || task?.isCompleted==false) return
        val current=++epoch
        opening=uri
        connectionJob?.cancel()
        connectionJob=viewModelScope.launch {
            trace.reading(automatic)
            busy="Reading camera"
            try {
                val write=app.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED
                var retries=if(automatic && hardwareSeen) 6 else 0
                while(true) {
                    try {
                        val mount=volumes.inspect(app,uri)
                        check(mount.available) { "Android released the card. Reconnect USB-C." }
                        val drive=AndroidDrive(resolver,uri,mount.canWrite(write))
                        val snapshot=withContext(Dispatchers.IO) { scan(drive) }
                        if (current!=epoch) return@launch
                        if(automatic || cameraGrants.remember(uri,write)) {
                            saved=uri.toString()
                            prefs.edit().putString("uri",saved).apply()
                        } else note("Connected for this session. Android may ask for the folder again.")
                        paused=false
                        prefs.edit().putBoolean("paused",false).apply()
                        applyScan(snapshot)
                        // A read-only to writable remount can stop the original
                        // USB reader. The mount event may be Android's last one.
                        refreshUsb()
                        break
                    } catch (e: CancellationException) { throw e }
                    catch(e: Exception) {
                        if (retries--<=0) throw e
                        delay(850)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch(e: Exception) {
                trace.failed(e)
                if(!automatic || hardwareSeen) problem=message(e,"Choose the camera drive that contains DCIM.")
            } finally { if(current==epoch) { opening=null;busy=null } }
        }
    }
    fun reconnect() {
        reconnectTarget?.let { connect(Uri.parse(it)) }
    }
    private data class Scan(val value:Card,val pending:LegacyChecks.Pending?,val staged:Boolean,
        val history:LegacyChecks.History?,val result:LegacyChecks.Result?,val transfer:HybridUpdate.Phase,
        val restore:HybridRestore.Phase,val program:InstalledProgram.Match?,val install:FirstInstall.Phase,val stagedOnly:Boolean,
        val ownerReady:Boolean,val ownerVerified:Boolean,val priorBoot:String?)
    private fun restoreSafeToCheck(card:Card)=!card.restoring && card.pending.isEmpty() && !card.updating
    private fun scan(d:Drive,autoFinish:Boolean=true):Scan {
        var card=inspect(d,releases)
        val before=checks.pending()
        if(before!=null) require(d.id.toByteArray().sha256()==before.driveKey) {
            "Reconnect the same drive to finish the check. The other camera is unchanged."
        }
        var result:LegacyChecks.Result?=null
        if(autoFinish && d.canWrite && before!=null && checks.ready(card)) {
            result=checks.finish(d,backupsDir,false)
            card=inspect(d,releases)
        }
        val remaining=checks.pending()
        val state=if(card.updating || File(transferDir,"transfer.json").exists())
            hybrid.inspectTransfer(card) else HybridUpdate.Phase.NONE
        val priorBoot=if(installRecord.exists()) installer.priorBoot() else null
        val returned=(restoreSafeToCheck(card) || priorBoot!=null) && restored.applies(card)
        val ownerVerified=OwnerReinstall.enabled && returned && !installRecord.exists() &&
            runCatching { ownerTrial.inspect(card) }.isSuccess
        if(returned) {
            // The Kodak restore leaves the last Hackmera boot log behind.
            // Only a live, correlated Hackmera startup may retire this warning.
            val link=live.link
            val superseded=priorBoot==null && link!=null && live.offered && FirstInstall.matchesStartup(card,link) &&
                runCatching { restored.retire(card) }.getOrDefault(false)
            if(!superseded) card=card.copy(afterRestore=true)
        }
        val history=runCatching { checks.lastCheck(card) }.getOrNull()
        val restore=if(restorePending || File(restoreDir,"restore.json").exists())
            restorer.inspectTransfer(card) else HybridRestore.Phase.NONE
        val program=if(history?.backedUp==true && LegacyChecks.supported(card)) runCatching {
            val bytes=checks.verifiedSnapshot(card,history)
            try { InstalledProgram.classify(bytes) } finally { bytes.fill(0) }
        }.getOrNull() else null
        val install=if(installRecord.exists()) installer.inspectTransfer(card) else FirstInstall.Phase.NONE
        observePrivacy(card)
        return Scan(card,remaining,remaining!=null && checks.isPrepared(d),history,result,state,restore,program,install,
            install==FirstInstall.Phase.INTERRUPTED && installer.neverPublished(),
            restorer.ownerReady(restore),ownerVerified,priorBoot)
    }
    private fun applyScan(update:Scan) {
        pendingCheck=update.pending
        recentCheck=update.history
        transfer=update.transfer
        installedProgram=update.program
        stagedOnly=update.stagedOnly
        ownerReady=update.ownerReady
        ownerVerified=update.ownerVerified
        priorBoot=update.priorBoot
        installPhase=update.install
        installPending=installRecord.exists()
        restorePhase=update.restore
        restorePending=File(restoreDir,"restore.json").exists()
        transferPending=File(transferDir,"transfer.json").exists()
        prepared=update.staged
        backups=archives()
        load(update.value)
        installConnection=if(foreground && !paused && hardwareSeen && !live.offered) InstallConnection.read(app,card) else null
        update.result?.let { result ->
            if(result.unfinished.isNotEmpty()) problem=remainingFiles(result.unfinished)
            else note(if(result.backup!=null) "Camera check complete. Private software backup verified." else "Camera check complete. Your original card files are back.")
        }
    }
    fun beginCheck(expected:Card,backup:Boolean,accepted:Boolean) {
        if(expected!==card || expected.afterRestore || pendingCheck!=null || installPending || transferPending || !accepted) return
        if(live.hardware==HardwareMatch.UNSUPPORTED) {
            problem="Unsupported hardware. This camera can still use the gallery and backups."
            return
        }
        cardWriteWarning?.let { problem=it; return }
        runTask("Preparing camera check",{
            checks.begin(expected,backup,accepted)
            scan(expected.drive,false)
        },::applyScan)
    }
    fun cancelCheck() {
        val c=card ?: return
        restoreGuide=false
        if(pendingCheck==null) return
        runTask("Putting your card files back",{
            val result=checks.finish(c.drive,backupsDir,true)
            scan(c.drive,false).copy(result=result)
        }) {
            applyScan(it.copy(result=null))
            if(it.result?.unfinished?.isNotEmpty()==true) problem=remainingFiles(it.result.unfinished)
            else note("Your usual camera files are back in place.")
        }
    }
    private fun remainingFiles(files:List<String>):String {
        val note=if(Snapshot.IMAGE in files)
            " The incomplete software backup may contain private photos. Save it privately and move these files off the card before retrying."
            else " Move them off the card before retrying."
        return "Original module restored. Unverified files left on the card include "+files.joinToString()+"."+note
    }
    private fun load(result:Card,submitted:Preferences?=null) {
        val merged=settingsDrafts.load(card,settings,result,submitted)
        bindFilms(card,result,submitted!=null)
        card=result
        galleryRevision++
        ejected=false
        trace.linked(result.writable,result.installed,result.freeBytes!=null,result.photos,result.raw,result.videos)
        settings=merged.value
        syncReview=receipts.review(result)
        when {
            merged.conflict -> note("The camera and phone changed the same setting. Your phone edit is still pending. Review it before syncing.")
            merged.resumed -> note("Restored unsynced settings for this card. Review them before saving.")
        }
    }
    internal val forgetTarget get()=if(card!=null) (card?.drive as? AndroidDrive)?.tree
        ?.takeIf { it.cameraRootId()!=null }?.toString() else reconnectTarget?.takeIf { Uri.parse(it).cameraRootId()!=null }
    internal val canForgetCard get()=canPreview && !phoneFolderPending && softwareIdle &&
        updates.pending==null && card?.installing!=true && card?.restoring!=true && card?.updating!=true
    internal fun forgetMyCharmera(expected:String) {
        if(!canForgetCard || expected!=forgetTarget) return
        if(!cameraGrants.forget(Uri.parse(expected))) {
            problem="No saved permission was removed. Check this camera’s connection."
            return
        }
        // This is a permission reset only. Keep drafts, films, media and backups.
        disconnect()
        clearGrant(expected)
        prefs.edit().putString("uri",saved).putBoolean("paused",false).apply()
        note("Camera access forgotten. Unplug and reconnect to grant access again.")
    }

    private fun clearGrant(uri:String) {
        if(saved==uri) saved=null
        // Don't reopen the picker underneath the user's finger. A fresh USB
        // attachment or the explicit Choose camera drive action can open it.
        presentedCard=attachedCard?.key
        attachedCard=attachedCard?.copy(grant=null)
        paused=false
    }

    fun disconnect(manual: Boolean=true, forget: Boolean=false) {
        val grant=if(forget) forgetTarget else null
        trace.disconnected(manual)
        live.stop()
        ++epoch
        opening=null
        connectionJob?.cancel()
        task?.cancel()
        // A manual disconnect must not leave a delayed RAW removal queued.
        if(manual) connectionSync.skipMove()
        if(automaticMoveJob!=null && task===automaticMoveJob && task?.isCompleted==false)
            problem="RAW move interrupted. Check Gallery for saved copies. Only verified copies can be removed from the camera."
        else if(busy!=null && busy!="Reading camera" && (automaticImportJob==null || task!==automaticImportJob))
            problem="Connection interrupted. Reconnect and verify before using the camera."
        settingsDrafts.disconnect(card,settings,forget)
        if(forget) filmPrefs.edit().clear().apply()
        if(forget) settingsArchive.forget()
        syncReview=null
        if(forget) {
            val prefixes=listOfNotNull(saved,card?.drive?.id).map { SettingsReceipts.prefix(it) }
            val edit=syncPrefs.edit()
            syncPrefs.all.keys.filter { key -> prefixes.any { key.startsWith(it) } }.forEach { edit.remove(it) }
            edit.apply()
        }
        card=null
        recentCheck=null
        installedProgram=null
        ownerReady=false
        ownerVerified=false
        priorBoot=null
        installConnection=null
        installSession++
        installPhase=FirstInstall.Phase.NONE
        restorePhase=HybridRestore.Phase.NONE
        transfer=HybridUpdate.Phase.NONE
        busy=if(task?.isCompleted==false) "Finishing interrupted task" else null
        settings=Preferences()
        paused=manual || paused
        if(grant!=null && pendingCheck==null && cameraGrants.forget(Uri.parse(grant))) clearGrant(grant)
        prefs.edit().putString("uri",saved).putBoolean("paused",paused).apply()
    }
    internal fun reviewSync(expected:Card,loadDraft:Boolean) {
        val review=syncReview ?: return
        if(card!==expected || busy!=null) return
        if(loadDraft) {
            if(canWriteCard && settings==expected.config?.settings) review.draft?.let { settings=it }
        } else {
            receipts.dismiss(expected)
            syncReview=null
        }
    }

    internal val syncingChanges get()=busy=="Syncing… Don’t unplug the camera."
    internal fun syncChanges() {
        val current=card ?: return
        if(!canChooseFilms || !canWriteCard) return
        val selection=cameraFilms()
        val submitted=settings
        if(!filmsChanged && submitted==current.config?.settings) return
        runTask("Syncing… Don’t unplug the camera.",{
            val verified=SettingsSync(releases).save(current,selection,submitted)
            val recorded=runCatching { receipts.verified(current,verified) }.isSuccess
            val linked=runCatching { gallerySources.firstLink(current,verified) }.isSuccess
            Triple(verified,recorded,linked)
        }) { (verified,recorded,linked) ->
            load(verified,submitted=submitted)
            if(!recorded) problem="The copy was verified, but this phone couldn’t save a record of the sync. Check Settings after restarting the camera."
            else if(!linked) problem="Settings verified. This phone couldn’t keep the gallery link. Check rotations and existing imports before copying again."
            else note(if(settings!=verified.config?.settings || filmsChanged)
                "Synced. Your latest changes are still on this phone."
                else "Synced. Restart the camera to use your changes.")
        }
    }
    // Android may make the card readable well before the USB permission
    // dialog is answered. Discover a possible startup in either order. The
    // polling sample is only a trigger for a fresh read of this connection.
    private val pendingUpdateLink:HybridStatus? get() {
        val c=card ?: return null
        if(transfer!=HybridUpdate.Phase.VERIFY || !transferPending || !c.drive.canWrite ||
            nonUpdateWarning!=null || live.syncing || live.transferring || pendingCheck!=null || updates.pending!=null ||
            c.afterRestore || !live.offered || live.permissionNeeded || paused) return null
        return live.link?.takeIf { HybridUpdate.matchesStartup(c,it) }
    }
    private fun verifyCardUpdate() {
        val expected=card ?: return
        val link=pendingUpdateLink ?: return
        val id=live.connectionId()
        runTask("Verifying camera startup",{
            val job=currentCoroutineContext()
            val fresh=live.confirmLink(id,link)
            fun connected()=job.isActive && live.connectionId()==id && card===expected &&
                pendingUpdateLink?.camera?.sequence==fresh.camera.sequence
            check(connected()) { "The connection changed. Reconnect the same camera." }
            val phase=hybrid.inspectTransfer(expected,tidy=true,live=fresh,stillConnected=::connected)
            val snapshot=scan(expected.drive,false)
            check(phase!=HybridUpdate.Phase.CHECK_FILES || snapshot.transfer!=HybridUpdate.Phase.VERIFY) {
                "The camera responded, but cleanup didn’t finish. Keep the same card connected, allow write access and tap Check again."
            }
            if(phase==HybridUpdate.Phase.CONFIRMED && connected() &&
                snapshot.transfer==HybridUpdate.Phase.NONE && HybridUpdate.matchesStartup(snapshot.value,fresh))
                snapshot.copy(transfer=phase)
            else snapshot
        },::applyScan)
    }
    fun refresh() {
        val current=card ?: return
        if(pendingUpdateLink!=null) return verifyCardUpdate()
        runTask("Checking card",{ scan(current.drive) },::applyScan)
    }
    fun backup(full: Boolean) {
        if(!phoneLibrary.requireReady()) return
        val current=card ?:return
        if(full && pendingCheck!=null) return
        runTask("Saving and verifying",{
            val job=currentCoroutineContext()
            Archives.save(current,releases,backupsDir,full) {
                job.ensureActive()
                progress=it
            }
        }) {
            backups=archives()
            note("Verified ${it.count} files. Export the ZIP to keep a copy outside Hackmera.")
        }
    }

    internal val matchedLink get()=live.link?.takeIf { HybridUpdate.linked(card,it) }

    internal fun updateExtension(expected:Card,accepted:Boolean) {
        if(!phoneLibrary.requireReady()) return
        val history=recentCheck
        val link=matchedLink
        if(!accepted || !hybridOffered || card!==expected || live.syncing ||
            (link==null && (history==null || !verifiedForMigration)) ||
            live.hardware!=HardwareMatch.SUPPORTED || updates.pending!=null) return
        val id=live.connectionId()
        runTask("Backing up photos and camera files",{
            val job=currentCoroutineContext()
            val advance:(Float)->Unit={p -> job.ensureActive();progress=p }
            suspend fun beforeRead() {
                job.ensureActive()
                if(progress>=.79f) withContext(Dispatchers.Main.immediate) { busy="Checking the new camera files" }
            }
            if(link!=null)hybrid.beginLinked(expected,link,accepted,{
                beforeRead()
                live.confirmLink(id,link)
            },advance) else {
                checkNotNull(history)
                hybrid.beginVerified(expected,history,checks,accepted,{
                    beforeRead()
                    live.confirmIdentity(id,history.report)
                },advance)
            }
            scan(expected.drive,false)
        }) {
            applyScan(it)
            note("Copy verified. Restart once to check the update.")
        }
    }

    internal fun prepareFirstInstall(expected:Card,accepted:Boolean,fullBattery:Boolean,delayedStartup:Boolean) {
        if(!phoneLibrary.requireReady()) return
        val owner=ownerReinstallEligible
        fun eligible()=if(owner) ownerReinstallEligible && !delayedStartup else firstInstallEligible
        if(busy!=null || task?.isActive==true || !accepted || !fullBattery || card!==expected || !eligible() ||
            !originalFiles.ready || originalFiles.operation!=null) return
        val target=installConnection ?: return
        val id=installSession
        preparedDuring=id
        runTask("Checking the media backup",{
            val job=currentCoroutineContext()
            installer.begin(expected,accepted,fullBattery,{
                withContext(Dispatchers.Main.immediate) {
                    check(id==installSession && card===expected && eligible() &&
                        target==InstallConnection.read(app,expected) && originalFiles.ready && originalFiles.operation==null) {
                        "Connection changed. Keep USB-C connected and check the card before starting the camera."
                    }
                    if(progress>=.75f) busy="Copying and verifying the installer"
                    live.hardware
                }
            },delayedStartup=delayedStartup,owner=if(owner)ownerTrial else null) { job.ensureActive();progress=it }
            scan(expected.drive,false)
        },::applyScan)
        preparingInstall=task
    }

    internal fun clearFirstInstall(expected:Card,keepModule:Boolean,preserveUnconfirmed:Boolean=false) {
        if(card!==expected || !installPending || !expected.drive.canWrite || live.syncing ||
            live.hardware==HardwareMatch.UNSUPPORTED || live.report?.cardWriteWarning!=null) {
            problem="Check the connected camera and allow changes to the same drive before cleanup."
            return
        }
        val link=installedLink
        val id=live.connectionId()
        val target=installConnection
        val session=installSession
        if(preserveUnconfirmed && (!keepModule || link!=null || !canPreserveInstall) ||
            !preserveUnconfirmed && keepModule && link==null || !keepModule && !canCancelInstall) {
            problem="Check the camera over USB before removing any files."
            return
        }
        runTask("Checking installation files",{
            val current=inspect(expected.drive,releases)
            if(preserveUnconfirmed) {
                check(session==installSession && current.drive.id==expected.drive.id &&
                    current.index==expected.index) { "The connection changed. Check the camera again." }
            } else if(keepModule) {
                val status=live.confirmLink(id,checkNotNull(link))
                check(FirstInstall.matchesStartup(current,status)) { "The live camera and this card no longer match." }
            } else check(target!=null && target==InstallConnection.read(app,current)) {
                "Reconnect the same camera before cancelling."
            }
            currentCoroutineContext().ensureActive()
            installer.clear(current,keepModule,confirmed=link,stillConnected={ session==installSession &&
                (!ownerInstallPending || !keepModule || live.connectionId()==id) }) {
                session==installSession && session==preparedDuring
            }
            scan(expected.drive,false)
        }) {
            applyScan(it)
            note(when {
                preserveUnconfirmed -> "Installer cleared. The module and settings are still on the card. Installation remains unverified."
                keepModule -> "Installation confirmed. Installer removed."
                else -> "Prepared files removed. Your photos and videos are unchanged."
            })
        }
    }

    internal fun restoreKodak(expected:Card,accepted:Boolean,fullBattery:Boolean,ownerDiagnostic:Boolean) {
        if(!phoneLibrary.requireReady()) return
        val history=recentCheck ?: return
        if(!verifiedForRestore || !accepted || !fullBattery || card!==expected || live.syncing ||
            ownerDiagnostic!=(matchedProgram==InstalledProgram.Match.LAB) ||
            !originalFiles.ready || originalFiles.operation!=null) return
        val id=live.connectionId()
        runTask("Backing up before restore",{
            val job=currentCoroutineContext()
            restorer.begin(expected,history,accepted,fullBattery,{
                job.ensureActive()
                if(progress>=.79f) withContext(Dispatchers.Main.immediate) { busy="Checking the restore files" }
                live.confirmIdentity(id,history.report)
            },ownerDiagnostic) { job.ensureActive();progress=it }
            scan(expected.drive,false)
        },::applyScan)
    }

    internal fun clearRestore(expected:Card,confirmed:Boolean,ownerConfirmed:Boolean=false) {
        if(!confirmed || card!==expected || !restorePending || live.report?.cardWriteWarning!=null ||
            ownerConfirmed && !canConfirmOwnerRestore) return
        val session=installSession
        val target=installConnection
        val beforeRestart=matchingCheck && live.hardware==HardwareMatch.SUPPORTED
        runTask("Removing verified restore files",{
            val phase=restorer.inspectTransfer(expected)
            // The owner may already have removed the installer after a restore.
            // An absent target doesn't prove that the camera is still modified.
            if(!beforeRestart && phase in setOf(HybridRestore.Phase.READY,HybridRestore.Phase.INTERRUPTED))
                restored.remember(expected)
            restorer.clear(expected,confirmed,if(ownerConfirmed) ownerTrial else null) {
                canConfirmOwnerRestore && expected===card && session==installSession && target!=null &&
                    target==InstallConnection.read(app,expected)
            }
            scan(expected.drive,false)
        }) {
            applyScan(it)
            restoreGuide=false
            note("Restore files removed. Your photos, settings and previous card module are still in place.")
        }
    }

    internal val canUndoFailedStart get()=foreground && !paused && !live.offered && !live.syncing &&
        live.hardware!=HardwareMatch.UNSUPPORTED && card?.drive?.canWrite==true && nonUpdateWarning==null

    internal fun discardUpdate() {
        val c=card ?: return
        val phase=transfer
        val failed=phase==HybridUpdate.Phase.FAILED_START
        if(phase!=HybridUpdate.Phase.INTERRUPTED && !(failed && canUndoFailedStart)) return
        val session=installSession
        runTask("Putting your previous file back",{
            hybrid.discardPartial(c,phase) {
                card===c && transfer==phase && (!failed || session==installSession && canUndoFailedStart)
            }
            scan(c.drive)
        }) {
            applyScan(it)
            note(if(failed) "Previous card file verified. Restart once with this card, then reconnect to check the version."
                else "Previous camera file verified. Your backup is still on this phone.")
        }
    }

    fun openRelease(uri:Uri) {
        runTask("Verifying signed update",{ updates.open(uri) }) {
            note("Hackmera ${it.info.version} verified. Review it before updating.")
        }
    }

    internal fun updateCamera(expected:Card,report:CameraReport,port:UpdatePort,
        info:FirmwareInfo,accepted:Boolean) {
        if(!phoneLibrary.requireReady()) return
        if(!accepted || !updates.qualified || expected!==card || expected.afterRestore || pendingCheck!=null || installPending || restorePending || softwareNotice!=null ||
            updates.pending!=null || info!=updates.offer || live.syncing || live.updatePort!=port ||
            live.report?.sameSession(report)!=true) {
            problem="Check the camera and accept responsibility before starting."
            return
        }
        preflight(expected,report,port,info)?.let { problem=it;return }
        val id=live.connectionId()
        runTask("Verifying update",{
            val job=currentCoroutineContext()
            val image=updates.obtain(port.hardware,info)
            fun match():Card {
                job.ensureActive()
                val current=inspect(expected.drive,releases)
                check(id==live.connectionId() && current.settingsFingerprint()==expected.settingsFingerprint() &&
                    current.media==expected.media && preflight(current,report,port,info)==null) {
                    "Camera or files changed. Check the drive and review the update again."
                }
                return current
            }
            val verified=match()
            withContext(Dispatchers.Main.immediate) { busy="Saving and verifying" }
            val backup=Archives.save(verified,releases,backupsDir,true) {
                job.ensureActive()
                progress=it*.8f
            }
            match()
            withContext(Dispatchers.Main.immediate) {
                backups=archives()
                check(id==live.connectionId() && card===expected)
                busy="Sending to camera"
            }
            live.transfer(id,report,port,image,accepted,backup.full && backup.file.exists(),
                { ticket->updates.remember(Review(verified.drive.id.toByteArray().sha256(),port.hardware,
                    report.sequence,report.build,info.build,info.version,ticket)) }) {
                job.ensureActive()
                progress=.8f+it*.2f
            }
        }) {
            updates.recover()
            note("Transfer verified. Follow the camera steps to install.")
        }
    }

    fun cancel() { task?.cancel() }
    private fun message(e: Exception, fallback: String) = when (e) {
        is SecurityException -> "Android needs permission to open this drive. Choose the folder again."
        is IllegalStateException, is IllegalArgumentException -> e.message ?: fallback
        else -> fallback
    }
    fun <T> runTask(label: String, work: suspend () -> T, done: (T) -> Unit) {
        if (busy!=null || task?.isCompleted==false) {
            problem="A task is still finishing. Wait for it to finish and try again."
            return
        }
        val current=epoch
        busy=label
        progress=0f
        task=viewModelScope.launch {
            var finished=false
            try {
                val out=withContext(Dispatchers.IO) { work() }
                if(current==epoch) {
                    done(out)
                    finished=true
                }
            } catch(e: CancellationException) {
                if(current==epoch) note("Cancelled.")
                throw e
            } catch(e: Exception) {
                if(current==epoch) problem=message(e,"The operation couldn't finish. Check the drive, permissions and available space.")
            } finally {
                try {
                    withContext(NonCancellable) { finishTask(current,finished) }
                } finally {
                    // A canceled task continues through its cleanup. Keep later
                    // actions out until that work can no longer update this screen.
                    if(current==epoch || task===currentCoroutineContext()[Job]) busy=null
                    if(current!=epoch && !paused && card==null && saved!=null)
                        viewModelScope.launch { delay(100);refreshUsb() }
                }
            }
        }
    }
    init {
        viewModelScope.launch {
            // One automatic attempt per verified session. A failed operation
            // leaves Check again available without polling the card in a loop.
            snapshotFlow { pendingUpdateLink?.let { live.connectionId() to it.camera.sequence } }
                .collectLatest { ticket ->
                    if(ticket==null) return@collectLatest
                    snapshotFlow { busy }.first { it==null }
                    if(live.connectionId()==ticket.first && pendingUpdateLink?.camera?.sequence==ticket.second)
                        verifyCardUpdate()
                }
        }
    }

    private suspend fun finishTask(current:Int,finished:Boolean) {
        if(current==epoch && !finished && task===automaticImportJob) connectionSync.skipMove()
        // A task can finish writing a ZIP just before a disconnect. Refresh
        // even if the original screen or USB session has gone away.
        val (pending,files)=withContext(Dispatchers.IO) { runCatching { checks.pending() } to archives() }
        backups=files
        pending.onSuccess { pendingCheck=it }
        transferPending=File(transferDir,"transfer.json").exists()
        restorePending=File(restoreDir,"restore.json").exists()
        installPending=installRecord.exists()
        if(current==epoch && !finished) {
            if(installPending) installPhase=FirstInstall.Phase.CHECK_FILES
            if(restorePending) restorePhase=HybridRestore.Phase.CHECK_FILES
        }
        if(current==epoch && (installPending && (!finished || installPhase==FirstInstall.Phase.NONE) ||
            transferPending && transfer==HybridUpdate.Phase.NONE ||
            restorePending && (!finished || restorePhase==HybridRestore.Phase.NONE))) {
            card?.let { c->
                val next=withContext(Dispatchers.IO) { runCatching { scan(c.drive,false) } }
                if(current==epoch) next.onSuccess { applyScan(it) }
            }
        }
        updates.recover()
    }
}
