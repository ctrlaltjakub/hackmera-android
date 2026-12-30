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
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import org.json.JSONArray
import java.io.File

class Hub(private val app: Application): AndroidViewModel(app) {
    internal val trace=ConnectionTrace(app)
    val live=LiveUsb(app,viewModelScope,trace::live,trace::probe)
    internal val startup=StartupLab(app,viewModelScope,live.permissionAction)
    private var foreground by mutableStateOf(false)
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
    internal val updates=Updates(app,prefs,live,viewModelScope)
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
    var library by mutableStateOf(runCatching {
        val array = JSONArray(prefs.getString("recipes","[]"))
        List(array.length()) { Simulation.fromJson(array.getJSONObject(it)) }
    }.getOrDefault(emptyList()).ifEmpty { if (prefs.contains("recipes")) emptyList() else listOf(Simulation.example()) })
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
    var galleryPublic by mutableStateOf(prefs.getBoolean("public",false))
        private set
    internal var nsfwGallery by mutableStateOf(prefs.getBoolean("nsfwGallery",false))
        private set
    internal fun allowNsfwGallery(enabled:Boolean) {
        nsfwGallery=enabled
        prefs.edit().putBoolean("nsfwGallery",enabled).apply()
    }
    internal var automaticImport by mutableStateOf(prefs.getBoolean("automaticImport",false))
        private set
    internal var automaticSimulations by mutableStateOf(prefs.getBoolean("automaticSimulations",true))
        private set
    internal fun allowAutomaticSimulations(enabled:Boolean) {
        automaticSimulations=enabled
        prefs.edit().putBoolean("automaticSimulations",enabled).apply()
        if(enabled) card?.let { importSimulations(it) }
    }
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
    private val sharing=Sharing(app)
    private val imports=ImportStatus()
    internal var deleted by mutableStateOf(emptyList<DeletedOriginal>())
        private set
    var phone by mutableStateOf(emptyList<Item>())
        private set
    init {
        // The view model may be created inside a Compose snapshot. Post
        // once before publishing any photo state from a background worker.
        viewModelScope.launch(Dispatchers.Main) {
            withContext(Dispatchers.IO) {
                observePrivacy()
                runCatching { sharing.expire();photos.purgeExpired() }.onFailure {
                    note("Couldn’t clear expired copies. Check your phone storage.")
                }
                photos.rescan { items ->
                    rotations.migrate(items)
                    showPhone(items)
                }
            }
        }
    }
    private suspend fun showPhone(items:List<Item>) {
        val bin=photos.recentlyDeleted()
        withContext(Dispatchers.Main.immediate) { phone=items;deleted=bin }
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
            note("Couldn’t load or save photo privacy. Check your phone storage and retry before sharing.")
        }
    }
    private fun <T> importTask(label:String,work:suspend ()->T,done:(T)->Unit) {
        runTask(label,{ photos.importing(::showPhone,work) },done)
    }
    internal fun isNsfw(item:Item,rotationKey:String?=null)=photos.privacy.marked(item,rotationKey)
    internal fun framePrivacy(source:Frame)=photos.privacy.markedFrame(source.rotationKey)
    internal fun canPublish(item:Item)=photos.privacy.canPublish(item,nsfwGallery)

    // Called after explicit review, including the warning about existing
    // exports. Reconnecting and automatic import never remove public copies.
    internal fun setNsfw(items:List<Item>,marked:Boolean,done:()->Unit={}) {
        if(items.isEmpty() || items.any { it.type==MediaType.VIDEO }) return
        val source=items.first().card
        val current=card?.takeIf { canWriteCard && pendingCheck==null }
        if(source!=null && source!==current) {
            problem="Reconnect the same writable card before changing photo privacy."
            return
        }
        val withdraw=marked && !nsfwGallery
        runTask(if(marked) "Marking NSFW" else "Removing NSFW mark",{
            val job=currentCoroutineContext()
            var remaining=0
            try {
                val count=photos.changePrivacy(items,current,marked,releases,{ hashes ->
                    if(withdraw) for(item in photos.scan(migrate=false)) {
                        job.ensureActive()
                        if(item.digest in hashes) remaining+=withdrawShared(app,item)
                    }
                }) {
                    job.ensureActive()
                    if(current!=null) requireSameCard(current)
                }
                count to remaining
            } finally {
                if(current!=null) refreshPrivacy(current)
            }
        }) { (count,remaining) ->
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

    private fun shareImports():((Item)->Unit)? {
        if(!galleryPublic || android.os.Build.VERSION.SDK_INT<29) return null
        return { item ->
            if(galleryPublic && canPublish(item)) {
                expose(app,item,rotation(item.rotationKey)) { galleryPublic && canPublish(item) }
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
            fun active()=camera===card && syncAddress==address && cameraMounted && foreground &&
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
                        },links::verified,::verifyAttachment) { progress=if(copy) .5f+it*.5f else it }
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

    internal fun recover(items:List<DeletedOriginal>) {
        importTask("Restoring to this phone",{
            photos.recoverDeleted(items) { originals ->
                val edit=deletions.edit()
                originals.forEach { edit.remove(it.digest) }
                check(edit.commit()) { "Couldn’t update your import preferences." }
            }
        }) { note("Restored to Gallery → Phone.") }
    }
    internal fun purge(items:List<DeletedOriginal>) {
        importTask("Removing permanently",{ photos.purgeDeleted(items) }) { note("Removed permanently from Hackmera.") }
    }

    internal var starred by mutableStateOf(prefs.getStringSet("stars",emptySet()).orEmpty().toSet())
        private set
    internal fun star(item:Item,key:String?) {
        fun toggle(hash:String) {
            starred=if(hash in starred) starred-hash else starred+hash
            prefs.edit().putStringSet("stars",starred).apply()
        }
        val hash=item.digest.ifEmpty { key?.removePrefix("original:").orEmpty() }
        if(hash.matches(Regex("[0-9a-f]{64}"))) toggle(hash)
        else runTask("Checking favourite",{
            check(item.card!=null && item.card===card) { "Reconnect the camera to add a favourite." }
            item.open().use { transfer(it,null,item.file.size) }
        },::toggle)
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
        if(items.isEmpty() || items.any { it.card==null || it.card!==card }) {
            problem="The camera changed. Select the originals again."
            return
        }
        val publish=shareImports()
        importTask("Importing originals",{
            val links=rotations.Transfers()
            try { photos.importCard(items,publish,links::verified) { progress=it } }
            finally { links.flush() }
        }) { report ->
            if(report.empty==0 && report.unshared==0) note(report.summary)
            else problem=report.summary
        }
    }
    fun publishMedia(items: List<Item>,open:(Uri)->Unit={}) {
        if(items.isEmpty()) return
        runTask("Sending to phone gallery", {
            items.map { item ->
                currentCoroutineContext().ensureActive()
                expose(app,item,rotation(item.rotationKey)) { canPublish(item) }
            }
        }) { uris ->
            if(uris.size==1) open(uris.single())
            else note("Copies saved to your phone gallery. Private originals are still here.")
        }
    }
    fun importBackup(file: File?=null, web: Uri?=null, document: Uri?=null) {
        importTask("Checking backup", {
            val job=currentCoroutineContext()
            val advance: (Float)->Unit = { job.ensureActive();progress=it }
            when {
                file!=null -> RestoreMedia.zipReport(file,photos,advance)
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
        }) { report ->
            if(report.emptyCount>0) problem="${report.summary} The backup is unchanged. See Gallery → Phone."
            else note("${report.summary} Open Gallery → Phone to view them or copy them to your camera.")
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
            val targets=returnDestinations(current,items) { job.ensureActive();requireSameCard(current) }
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
        val (raw,key)=readImage { Raw.decode(it.prefix(limit+1)) }
        card?.let { photos.privacy.imported(it,key.removePrefix("original:")) }
        return raw.studioFrame(file.name,key,detail,partnerRotation(candidates))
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
        if(frames.size !in 1..STUDIO_LIMIT) return
        val copies=frames.map { it to rotation(it.rotationKey) }
        importTask("Saving developed JPEGs",{
            val job=currentCoroutineContext()
            val results=copies.mapIndexed { i,(raw,angle) ->
                job.ensureActive()
                val marked=checkNotNull(framePrivacy(raw)) { "Check this photo’s privacy before developing it." }
                val bytes=StudioExport(StudioFormat.JPEG,simulation,raw,angle).encode()
                val copy=photos.develop(bytes,raw.width,simulation,raw.rotationKey,marked) { job.ensureActive() }
                progress=(i+1f)/copies.size
                copy.digest
            }
            results.distinct().size
        }) { count ->
            note(if(count==1) "JPEG saved in Gallery → Phone." else "$count JPEGs saved in Gallery → Phone.")
        }
    }

    fun openRaw(card: Card, file: Entry, done: ()->Unit = {}) {
        val detail=settings.detail
        runTask("Developing RAW",{
            val items=galleryItems(card)
            items.first { it.file==file }.rawPreview(items,detail)
        }) { useFrame(it);done() }
    }

    fun rotation(key:String)=rotations.get(key)
    fun rotate(key:String,partner:String?=null)=rotations.rotate(key,partner)


    // Preparing a deletion reads the selected originals. The confirmation can
    // expire on a rescan or disconnect and can never move to another card.
    internal fun reviewDeletion(items:List<Item>, ready:(MediaDeletion)->Unit) = reviewRemoval(items,false,ready)
    internal fun reviewRawDeletion(items:List<Item>,ready:(MediaDeletion)->Unit) = reviewRemoval(items,true,ready)
    private fun reviewRemoval(items:List<Item>,rawOnly:Boolean,ready:(MediaDeletion)->Unit) {
        val current=items.firstOrNull()?.card
        if(items.isEmpty() || items.any { it.card!==current }) return
        runTask("Checking selected files",{
            val job=currentCoroutineContext()
            photos.planDeletion(current,items,releases,::galleryItems,rawOnly=rawOnly) {
                job.ensureActive()
                if(current!=null) requireSameCard(current)
            }
        },ready)
    }

    private fun requireSameCard(current:Card) {
        check(card===current && canWriteCard && pendingCheck==null) {
            "The camera or its permissions changed. Review the files again."
        }
    }

    internal fun deleteMedia(plan:MediaDeletion,done:()->Unit) {
        val current=plan.card
        fun finish(result:DeletionResult) {
            done()
            if(result.failure!=null) problem=result.summary else note(result.summary)
        }
        if(current==null) {
            importTask("Deleting from this phone",{
                val job=currentCoroutineContext()
                plan.execute(beforePrivateDelete={ autoImports.rememberDeletion(it) }) { job.ensureActive() }
            },::finish)
        } else {
            runTask("Deleting from the camera",{
                val job=currentCoroutineContext()
                requireSameCard(current)
                try {
                    plan.execute { job.ensureActive();requireSameCard(current) }
                } finally {
                    refreshAfterDeletion(current)
                }
            },::finish)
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
    fun setVisibility(show: Boolean) {
        galleryPublic=show
        prefs.edit().putBoolean("public",show).apply()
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
    internal fun importSimulations(expected:Card,manual:Boolean=false) {
        if(card!==expected || !expected.installed || !(manual || automaticSimulations)) return
        val incoming=expected.config?.films?.takeIf { it.isNotEmpty() } ?: return
        val seen=prefs.getStringSet("cameraReceipts",emptySet()).orEmpty()
        val plan=IncomingSimulations(incoming,library,seen,manual)
        if (plan.receipts==seen && plan.additions.isEmpty()) return
        val editor=prefs.edit().putStringSet("cameraReceipts",plan.receipts)
        if(plan.additions.isEmpty()) { editor.apply(); return }
        persist(library+plan.additions,editor)
        if(active==null) active=library.first().id
        val count=plan.additions.size
        note(if(count==1) "Saved ${plan.additions.first().name} on this phone."
             else "Saved $count film simulations on this phone.")
    }
    internal var changedLooks by mutableStateOf(prefs.getStringSet("changedLooks",emptySet()).orEmpty().toSet())
        private set
    private fun lookChanges(ids:Set<String>) {
        if(changedLooks==ids) return
        changedLooks=ids
        prefs.edit().putStringSet("changedLooks",ids).apply()
    }
    internal fun keepLocal(ids:Set<String>)=lookChanges(changedLooks-ids)
    fun save(sim: Simulation, duplicate: Boolean=false) {
        val savedSim=if(duplicate) sim.copy(id=java.util.UUID.randomUUID().toString()) else sim
        val at=library.indexOfFirst { it.id==savedSim.id }
        val match=card?.config?.films?.cameraCopy(savedSim)
        val editor=prefs.edit()
        // A single "Save camera copy" counts as an import too. Remember only
        // this version, so deleting it later survives enabling auto-import.
        if(match!=null) {
            val seen=prefs.getStringSet("cameraReceipts",emptySet()).orEmpty()
            val receipt=match.receipt()
            if(receipt !in seen) editor.putStringSet("cameraReceipts",seen+receipt)
        }
        persist(if(at>=0) library.toMutableList().apply { set(at,savedSim) } else library+savedSim,editor)
        active=savedSim.id
        lookChanges(if(match!=null) changedLooks-savedSim.id else changedLooks+savedSim.id)
    }
    fun remove(sim: Simulation) {
        persist(library.filterNot { it.id==sim.id })
        lookChanges(changedLooks-sim.id)
        if (sim.id==active) active=library.firstOrNull()?.id
    }
    fun restoreExample() { if (library.none { it.id=="tryx400" }) save(Simulation.example()) }

    private data class Opportunity(val address:String?,val blocked:Boolean,val ready:Boolean,
                                   val media:Boolean,val clock:Boolean,val move:Boolean)
    private fun opportunity():Opportunity {
        val c=card
        val blocked=!softwareIdle || updates.pending!=null || live.identityMode || live.transferring ||
            live.updatePort?.stage?.let { it!=0 }==true || ConnectionSync.blocked(c)
        val ready=c!=null && cameraMounted && hardwareSeen && foreground && !previewing && !paused && !ejected &&
            busy==null && !live.syncing && problem==null && !folders.pending && live.report?.ejected!=true
        val clock=automaticClock && live.offered && !live.permissionNeeded &&
            ConnectionSync.clockReady(c,live.report,live.link,live.updatePort)
        val media=automaticImport && c!=null && c.media.isNotEmpty() &&
            ConnectionSync.importReady(c,sawConnection,live.link)
        val move=moveArmed && c!=null && c.raw>0 && canWriteCard &&
            ConnectionSync.moveReady(c,sawConnection,live.link)
        return Opportunity(syncAddress,blocked,ready,media,clock,move)
    }
    init {
        viewModelScope.launch {
            snapshotFlow { opportunity() }.collect { event ->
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
                    null -> Unit
                }
            }
        }
    }

    private val volumes=VolumeTracker()
    internal val folders=FolderRequests()
    internal fun chooseFolder():Boolean {
        if(busy!=null || task?.isCompleted==false || !folders.begin()) return false
        trace.picking()
        return true
    }
    internal fun folderResult(uri:Uri?) {
        folders.finish()
        if(uri==null) trace.cancelled() else connect(uri)
    }
    private var opening:Uri?=null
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
        cameraMounted=address!=null && (automaticImport || moveArmed || automaticClock) && card?.let { cameraRoot(app,it) }==true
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
        val tree=opening ?: (card?.drive as? AndroidDrive)?.tree ?: saved?.let(Uri::parse)
        val state=volumes.inspect(app,tree)
        ejected=!state.available
        val detached=was && !connected
        // Recheck only whether USB and the drive are both gone. Calling
        // refreshUsb here could open a drive or start another operation.
        if(!foreground || previewing || connected || !installWatch.waitingForRemoval) removalCheck?.cancel()
        else if(detached) removalCheck=viewModelScope.launch {
            installWatch.awaitRemoval { withContext(Dispatchers.IO) { InstallConnection.removal(app) } }
        }
        if ((detached || ejected || state.reopen) && (card!=null || opening!=null)) disconnect(false)
        if(previewing || detached || ejected || startup.count>0) return
        if(card==null && busy==null && connectionJob?.isActive!=true) {
            val previous=folders.automatic(saved,paused,remoteOnly=remotes>0 && !connected) ?: return
            connect(Uri.parse(previous),automatic=true)
        }
    }

    private fun remember(uri: Uri, write: Boolean) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if(write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        runCatching { resolver.takePersistableUriPermission(uri,flags) }.onSuccess {
            val old=saved
            if (old!=null && old!=uri.toString()) release(Uri.parse(old))
            saved=uri.toString()
            prefs.edit().putString("uri",saved).apply()
        }.onFailure { note("Connected for this session. Android may ask for the folder again.") }
    }
    private fun release(uri: Uri) {
        resolver.persistedUriPermissions.filter { it.uri==uri }.forEach {
            runCatching { resolver.releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or
                (if(it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)) }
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
                        if (!automatic) remember(uri,write)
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
        if (saved!=null) connect(Uri.parse(saved))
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
        card=result
        importSimulations(result)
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
    fun disconnect(manual: Boolean=true, forget: Boolean=false) {
        trace.disconnected(manual)
        live.stop()
        ++epoch
        opening=null
        connectionJob?.cancel()
        task?.cancel()
        // A manual disconnect must not leave a delayed RAW removal queued.
        if(manual) connectionSync.skipMove()
        if(automaticMoveJob!=null && task===automaticMoveJob && task?.isCompleted==false)
            problem="RAW move interrupted. Check Gallery → Phone for saved copies. Only verified copies can be removed from the camera."
        else if(busy!=null && busy!="Reading camera" && (automaticImportJob==null || task!==automaticImportJob))
            problem="Connection interrupted. Reconnect and verify before using the camera."
        settingsDrafts.disconnect(card,settings,forget)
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
        if(forget && pendingCheck==null) {
            saved?.let { release(Uri.parse(it)) }
            saved=null
        }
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

    fun sync(choices:List<Simulation>,expected:Card,reviewed:Preferences,includeSettings:Boolean=true) {
        val current=card ?: return
        cardWriteWarning?.let { problem=it; return }
        if(current!==expected || settings!=reviewed || !current.installed || choices.size>16 || !current.writable) {
            problem="The camera or your settings changed. Open the review again."
            return
        }
        val selection=choices.toList()
        val submitted=if(includeSettings) reviewed else checkNotNull(current.config).settings
        runTask("Verifying settings",{
            val verified=SettingsSync(releases).save(current,selection,submitted)
            val recorded=runCatching { receipts.verified(current,verified) }.isSuccess
            val linked=runCatching { gallerySources.firstLink(current,verified) }.isSuccess
            Triple(verified,recorded,linked)
        }) { (verified,recorded,linked) ->
            load(verified,submitted=submitted)
            val sent=library.filter { f -> selection.cameraCopy(f)!=null }.map { it.id }
            lookChanges(changedLooks-sent.toSet())
            if(!recorded) problem="The copy was verified, but this phone couldn’t save a record of the sync. Check Settings after restarting the camera."
            else if(!linked) problem="Settings verified. This phone couldn’t keep the gallery link. Check rotations and existing imports before copying again."
            else note(if(!includeSettings)
                "Film simulations verified. Your settings edits are still on this phone."
                else if(settings!=verified.config?.settings)
                "Copy verified. Later edits are still on this phone. Review and sync them before disconnecting."
                else "Copy verified. Restart the camera, then reconnect to check that it loaded your changes.")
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
