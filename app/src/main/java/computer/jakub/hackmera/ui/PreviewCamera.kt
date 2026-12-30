package computer.jakub.hackmera.ui

import androidx.compose.runtime.*
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.FirstInstall.Phase as Install
import computer.jakub.hackmera.camera.HybridRestore.Phase as Restore
import computer.jakub.hackmera.camera.HybridUpdate.Phase as Upgrade
import computer.jakub.hackmera.film.Simulation
import java.io.OutputStream
import java.time.LocalDateTime

internal enum class ScenarioGroup(val title:String,val mark:Mark) {
    COMMON("Start here",Mark.Camera), USB("USB and storage",Mark.Usb),
    SOFTWARE("Software on the card",Mark.Save), HARDWARE("Hardware checks",Mark.Info),
    INSTALL("Installation",Mark.Save), UPDATE("Update",Mark.Refresh), RESTORE("Restore",Mark.Refresh),
    SETTINGS("Settings and clock",Mark.Tune), REMOTE("Remote",Mark.Camera)
}

internal enum class Scene(
    val title:String,val group:ScenarioGroup=ScenarioGroup.COMMON,
    val install:Install=Install.NONE,val update:Upgrade=Upgrade.NONE,val restore:Restore=Restore.NONE
) {
    STOCK("Original Kodak software"),
    CURRENT("Hackmera · up to date"),
    UPDATE("Update available"),
    WEB("Older web installation"),
    UNSUPPORTED_SENSOR("Unsupported sensor"),
    OTHER_MOD("Other modification detected"),
    OFFLINE("No camera connected",ScenarioGroup.USB),
    CHOOSE_DRIVE("Choose camera drive",ScenarioGroup.USB),
    EXISTING_DRIVE("Drive already connected at launch",ScenarioGroup.USB),
    USB_PERMISSION("USB permission needed",ScenarioGroup.USB),
    USB_FAILED("USB status unavailable",ScenarioGroup.USB),
    EJECTED("Drive ejected",ScenarioGroup.USB),
    MISMATCH("Camera and card mismatch",ScenarioGroup.USB),
    READ_ONLY("No write permission",ScenarioGroup.USB),
    PROTECTED("Write-protected card",ScenarioGroup.USB),
    CORRUPT("Unreadable settings file",ScenarioGroup.USB),
    FOLDER("Folder without a camera",ScenarioGroup.USB),
    EMPTY("No photos yet",ScenarioGroup.USB),
    LOW_SPACE("Insufficient space for installation",ScenarioGroup.USB),
    WEB_VERIFIED("Older web software verified",ScenarioGroup.SOFTWARE),
    UNKNOWN_MODULE("Unrecognized HACK.BIN",ScenarioGroup.SOFTWARE),
    UNKNOWN_PROGRAM("Unrecognized camera backup",ScenarioGroup.SOFTWARE),
    ORIGINAL_PROGRAM("Kodak backup with Hackmera files",ScenarioGroup.SOFTWARE),
    FILM_MOD("Charmera Film Mods",ScenarioGroup.SOFTWARE),
    RAW_MOD("Charmera RAW",ScenarioGroup.SOFTWARE),
    WEB_INSTALLER("Old installer still on card",ScenarioGroup.SOFTWARE),
    FOREIGN_PROGRAM("Different software in backup",ScenarioGroup.SOFTWARE),
    PREVIOUS_MOD("Previous backup showed a modification",ScenarioGroup.SOFTWARE),
    EARLY_WEB("Customized web software",ScenarioGroup.SOFTWARE),
    LATE_WEB("Older OV9732 card · v012",ScenarioGroup.SOFTWARE),
    EARLY_REMOTE("Earlier Remote instructions",ScenarioGroup.SOFTWARE),
    LAB("Experimental camera build",ScenarioGroup.SOFTWARE),
    UNSUPPORTED_DISPLAY("Unsupported display",ScenarioGroup.HARDWARE),
    PREVIOUS_UNSUPPORTED("Last check found unsupported hardware",ScenarioGroup.HARDWARE),
    CHECK_INCOMPLETE("Incomplete identification",ScenarioGroup.HARDWARE),
    CHECK_MISMATCH("Check belongs to another card",ScenarioGroup.HARDWARE),
    SENSOR_FAILED("Sensor unresponsive",ScenarioGroup.HARDWARE),
    CHECK_READY("Hardware check prepared",ScenarioGroup.HARDWARE),
    CHECK_WAITING("Waiting for camera after check",ScenarioGroup.HARDWARE),
    CHECK_INTERRUPTED("Hardware check interrupted",ScenarioGroup.HARDWARE),
    CHECK_DONE("Hardware and backup verified",ScenarioGroup.HARDWARE),
    INSTALL_READY("Installer copied",ScenarioGroup.INSTALL,Install.READY),
    INSTALL_WAITING("Installer · waiting for camera",ScenarioGroup.INSTALL,Install.READY),
    INSTALL_READ_ONLY("Installer · read-only drive",ScenarioGroup.INSTALL,Install.READY),
    INSTALL_RECHECK("Verify first startup",ScenarioGroup.INSTALL,Install.RECHECK),
    INSTALL_FAILED("Camera entered stock mode",ScenarioGroup.INSTALL,Install.RECHECK),
    INSTALL_INTERRUPTED("Interrupted installation",ScenarioGroup.INSTALL,Install.INTERRUPTED),
    CANCELLING("Interrupted cancellation",ScenarioGroup.INSTALL,Install.CANCELLING),
    INSTALL_OTHER("Different installation card",ScenarioGroup.INSTALL,Install.OTHER_CARD),
    INSTALL_FILES("Check installer files",ScenarioGroup.INSTALL,Install.CHECK_FILES),
    INSTALL_DONE("Installation verified",ScenarioGroup.INSTALL,Install.RECHECK),
    UPDATE_RESTART("Card update copied",ScenarioGroup.UPDATE,update=Upgrade.RESTART),
    UPDATE_WAITING("Update · waiting for camera",ScenarioGroup.UPDATE,update=Upgrade.VERIFY),
    UPDATE_VERIFY("Confirm updated version",ScenarioGroup.UPDATE,update=Upgrade.VERIFY),
    UPDATE_REMOTE("Remote during update",ScenarioGroup.UPDATE),
    UPDATE_INTERRUPTED("Interrupted update",ScenarioGroup.UPDATE,update=Upgrade.INTERRUPTED),
    UPDATE_FAILED("New version failed to start",ScenarioGroup.UPDATE,update=Upgrade.FAILED_START),
    UPDATE_OTHER("Different update card",ScenarioGroup.UPDATE,update=Upgrade.OTHER_CARD),
    UPDATE_FILES("Check update files",ScenarioGroup.UPDATE,update=Upgrade.CHECK_FILES),
    UPDATE_CONFIRMED("Update verified",ScenarioGroup.UPDATE,update=Upgrade.CONFIRMED),
    RESTORE_CHECKED("Ready for Kodak restore",ScenarioGroup.RESTORE),
    RESTORE_READY("Restore files copied",ScenarioGroup.RESTORE,restore=Restore.READY),
    RESTORE_WAITING("Restore · waiting for camera",ScenarioGroup.RESTORE,restore=Restore.READY),
    RESTORE_FINISHED("Remove restore files",ScenarioGroup.RESTORE,restore=Restore.READY),
    RESTORE_INTERRUPTED("Interrupted restore",ScenarioGroup.RESTORE,restore=Restore.INTERRUPTED),
    RESTORE_OTHER("Different restore card",ScenarioGroup.RESTORE,restore=Restore.OTHER_CARD),
    RESTORE_FILES("Check restore files",ScenarioGroup.RESTORE,restore=Restore.CHECK_FILES),
    AFTER_RESTORE("Back on Kodak software",ScenarioGroup.RESTORE),
    SETTINGS_PENDING("Settings awaiting restart",ScenarioGroup.SETTINGS),
    SYNC_CONFLICT("Settings changed on camera",ScenarioGroup.SETTINGS),
    LOW_BATTERY("Low battery",ScenarioGroup.SETTINGS),
    CLOCK_UNSET("Clock not set",ScenarioGroup.SETTINGS),
    REMOTE("One Remote camera",ScenarioGroup.REMOTE),
    MULTIPLE("Two Remote cameras",ScenarioGroup.REMOTE)
}

internal enum class PreviewWork(val label:String) {
    DOWNLOAD("Verifying original software"), CONNECT("Opening camera drive"), IMPORT("Importing originals"),
    FULL("Saving and verifying"), MEDIA("Saving photos and videos"), CHECK("Preparing hardware check"),
    INSTALL("Copying installation files"), UPDATE("Copying card update"), RESTORE("Copying restore files"),
    CLEAN("Checking files"), CLOCK("Syncing clock"), SYNC("Saving settings"), REFRESH("Checking camera")
}

/** The sample drive is metadata only. An accidental attempt to use real storage
 * fails here, before a file, USB command or Android document URI can exist. */
private class SampleDrive(override val canWrite:Boolean):Drive {
    override val id="preview"
    private fun noStorage():Nothing=error("No storage in camera preview")
    override fun children(folder:Entry?)=noStorage()
    override fun open(file:Entry)=noStorage()
    override fun create(folder:Entry?,name:String,directory:Boolean)=noStorage()
    override fun rename(file:Entry,name:String)=noStorage()
    override fun delete(file:Entry)=noStorage()
    override fun writeNew(file:Entry,write:(OutputStream)->Unit)=noStorage()
}

private val stock=setOf(Scene.STOCK,Scene.EXISTING_DRIVE,Scene.LOW_SPACE,Scene.AFTER_RESTORE,
    Scene.UNKNOWN_MODULE,Scene.OTHER_MOD,Scene.RAW_MOD,Scene.FILM_MOD,Scene.RESTORE_FINISHED)
private val noCard=setOf(Scene.OFFLINE,Scene.CHOOSE_DRIVE,Scene.EJECTED,Scene.CHECK_WAITING,Scene.REMOTE,
    Scene.MULTIPLE,Scene.UPDATE_REMOTE,Scene.UPDATE_WAITING,Scene.RESTORE_WAITING,Scene.INSTALL_WAITING)
private val checked=setOf(Scene.CHECK_DONE,Scene.RESTORE_CHECKED,Scene.RESTORE_READY,Scene.LAB,Scene.EARLY_WEB,
    Scene.FOREIGN_PROGRAM,Scene.WEB_VERIFIED,Scene.UNKNOWN_PROGRAM,Scene.ORIGINAL_PROGRAM,Scene.CHECK_MISMATCH,Scene.CHECK_INCOMPLETE)
private val waiting=setOf(Scene.CHECK_READY,Scene.CHECK_INTERRUPTED,Scene.CHECK_WAITING)

private fun sampleCard(scene:Scene,settings:Preferences,films:List<Simulation>):Card? {
    if(scene in noCard) return null
    val version=when(scene) {
        in stock -> null
        Scene.WEB,Scene.WEB_VERIFIED,Scene.WEB_INSTALLER,Scene.LATE_WEB -> "0.2.7-dev"
        Scene.EARLY_REMOTE -> "0.3.5-dev"
        Scene.MISMATCH,Scene.UPDATE,Scene.UPDATE_FAILED -> HybridKit.previousLinks.keys.last()
        else -> HybridKit.VERSION
    }
    val family=if(scene==Scene.LATE_WEB) BuildFamily.LATE else BuildFamily.EARLY
    val software=version?.let { Software(family,it,it==HybridKit.VERSION) }
    val config=software?.let { CardFormat(films,settings,it.family,fingerprint=183) }
    val files=buildList {
        fun file(path:String,bytes:Long=0) { add(Entry(path,path,bytes,1_720_000_000_000L+size*60000,bytes==0L)) }
        file("DCIM")
        file("SPIDCIM")
        if(scene!=Scene.EMPTY) {
            for(n in 1..12) {
                val name="DCIM/100MEDIA/PICT"+n.toString().padStart(4,'0')
                file("$name.JPG",236_000L+n*137L)
                if(software!=null && n%3==0) file("$name.RAW",1_843_940L)
            }
            file("DCIM/100MEDIA/MOVI0013.AVI",7_316_026L)
        }
        if(software!=null || scene==Scene.UNKNOWN_MODULE) file("HACK.BIN",65536L)
        if(software!=null) file("HACKMERA.DAT",8864L)
        if(scene==Scene.OTHER_MOD) file("JH_5408202611082300_0F065C4D.BIN",1_478_656L)
        if(scene==Scene.RAW_MOD) file("SUPPORT/MONOTAB.BIN",256L)
        if(scene==Scene.FILM_MOD) file("JH_5408202511041200_0852BD83.BIN",1_478_656L)
        if(scene==Scene.WEB_INSTALLER) file("JH_5408202612250101_0852BD42.bin",OriginalProgram.LENGTH.toLong())
        if(scene==Scene.RESTORE_FINISHED) file(OriginalProgram.NAME,OriginalProgram.LENGTH.toLong())
    }
    val log=when {
        software==null -> ""
        scene==Scene.INSTALL_FAILED -> "Stock mode.\r\n"
        else -> "Hackmera $version v"+family.number.toString().padStart(3,'0')+" at 00100100\r\nLink 0000000f.\r\n"+
            "Applied config "+(if(scene==Scene.SETTINGS_PENDING) "000000b6" else "000000b7")+
            ".\r\nReady. Films ${films.size}. RAW support 1. Startup 0.\r\n"
    }
    return Card(SampleDrive(scene!=Scene.READ_ONLY && scene!=Scene.INSTALL_READ_ONLY),files.associateBy { it.key },config,log,software,null,
        if(scene==Scene.CORRUPT) "The settings file is incomplete." else null,
        if(scene==Scene.LOW_SPACE) 102_400L else 2_087_218_176L,
        if(software==null) "A photo header suggests SP140A. It can’t identify the display." else null,
        module=software,afterRestore=scene==Scene.AFTER_RESTORE)
}

/** Rehearsal of visible transitions. Nothing in this class can construct a
 * Hub, a service or an install ticket. All changes vanish on exit. */
internal class PreviewCamera(val initial:Scene) {
    var scene by mutableStateOf(initial)
        private set
    var notice by mutableStateOf<String?>(null)
    var work by mutableStateOf<PreviewWork?>(null)
        private set
    var filePicker by mutableStateOf(false)
    var remote by mutableStateOf(false)
    var originalReady by mutableStateOf(initial==Scene.RESTORE_CHECKED)
    var downloadError by mutableStateOf<String?>(null)
    var syncMessage by mutableStateOf<String?>(null)
    var imported by mutableStateOf(false)
    var backups by mutableStateOf(emptyList<String>())
    var paused by mutableStateOf(false)
    var restoreGuide by mutableStateOf(initial in setOf(Scene.RESTORE_CHECKED,Scene.LAB,Scene.EARLY_WEB))
    var library by mutableStateOf(listOf(Simulation.example()))
    private var films by mutableStateOf(library)
    private var savedSettings by mutableStateOf(Preferences(start=1))
    var draft by mutableStateOf(savedSettings)
    private var clock by mutableStateOf(if(initial==Scene.CLOCK_UNSET) null else LocalDateTime.now().minusHours(2))
    private var lastScene=Scene.CURRENT
    private var withBackup=true
    private var cleanup=Scene.CURRENT
    private var checkTarget=Scene.CHECK_DONE
    private var forgotten by mutableStateOf(false)
    val card by derivedStateOf { sampleCard(scene,savedSettings,films) }
    val saved get()=if(forgotten || scene in setOf(Scene.OFFLINE,Scene.CHOOSE_DRIVE) && !paused) null else "sample"
    val hardwareSeen get()=scene in setOf(Scene.CHOOSE_DRIVE,Scene.EJECTED) || scene !in noCard && scene!=Scene.FOLDER
    val openSoftware get()=scene.update!=Upgrade.NONE || scene==Scene.WEB_VERIFIED
    val remotes get()=when(scene) { Scene.REMOTE,Scene.UPDATE_REMOTE -> 1; Scene.MULTIPLE -> 2; else -> 0 }
    val stockRoot get()=if(scene in stock) "preview" else null
    val pendingCheck get()=if(scene in waiting) LegacyChecks.Pending(withBackup,"sample",0L) else null
    val downloading get()=work==PreviewWork.DOWNLOAD
    val syncReview get()=if(scene==Scene.SYNC_CONFLICT)
        SyncReview(SyncReview.Issue.DIFFERENT,draft.copy(raw=true)) else null
    val program get()=when(scene) {
        Scene.LAB -> InstalledProgram.Match.LAB
        Scene.EARLY_WEB -> InstalledProgram.Match.WEB_SOUNDS
        Scene.FOREIGN_PROGRAM,Scene.PREVIOUS_MOD -> InstalledProgram.Match.OTHER_MOD
        Scene.UNKNOWN_PROGRAM -> InstalledProgram.Match.UNKNOWN
        Scene.ORIGINAL_PROGRAM -> InstalledProgram.Match.ORIGINAL
        Scene.WEB_VERIFIED,Scene.RESTORE_CHECKED,Scene.RESTORE_READY -> InstalledProgram.Match.HACKMERA
        Scene.CHECK_DONE -> if(withBackup) InstalledProgram.Match.HACKMERA else null
        else -> null
    }
    val otherSoftware get()=when(scene) {
        Scene.FOREIGN_PROGRAM -> "The camera backup matches another modification. We won’t change that program."
        Scene.UNKNOWN_PROGRAM -> "The camera backup contains an unrecognized program. We can’t confirm it’s Hackmera."
        Scene.ORIGINAL_PROGRAM -> "The backup contains original Kodak v008 even though this card has Hackmera files."
        else -> card?.modifications?.warning
    }
    val identity get()=when(scene) {
        Scene.CHECK_INCOMPLETE -> CheckInfo(HardwareMatch.UNKNOWN,"The display didn’t respond.",checkedAt)
        in checked -> CheckInfo(HardwareMatch.SUPPORTED,"SP140A sensor · Display 0x9109",checkedAt)
        else -> null
    }
    val history get()=when(scene) {
        Scene.PREVIOUS_UNSUPPORTED -> CheckInfo(HardwareMatch.UNSUPPORTED,"OV9732 sensor · Display 0x9109",checkedAt)
        Scene.CHECK_MISMATCH -> null
        else -> identity
    }
    private val checkedAt=System.currentTimeMillis()
    val link:HybridStatus? get() {
        val version=card?.software?.version ?: return null
        if(scene.install!=Install.NONE && scene!=Scene.INSTALL_DONE) return null
        if(scene in checked || scene in waiting || scene in setOf(Scene.USB_PERMISSION,Scene.USB_FAILED,
                Scene.PREVIOUS_UNSUPPORTED,Scene.FOLDER,Scene.WEB,Scene.LATE_WEB,Scene.WEB_INSTALLER,Scene.UPDATE_FAILED,
                Scene.UPDATE_RESTART,Scene.UPDATE_VERIFY,Scene.PREVIOUS_MOD)) return null
        val sensor=when(scene) { Scene.UNSUPPORTED_SENSOR -> 0x9732; Scene.SENSOR_FAILED -> 0; else -> 0x140a }
        val panel=if(scene==Scene.UNSUPPORTED_DISPLAY) 0x9111 else 0x9109
        val status=CameraReport(0,sensor,version,HybridKit.previousLinks[version] ?: HybridKit.BUILD,10000,
            if(scene==Scene.MISMATCH) 16 else 15,0,if(scene==Scene.LOW_BATTERY) 0 else 3,
            when(scene) { Scene.PROTECTED -> 76; Scene.SENSOR_FAILED -> 4; else -> 12 },clock,0,183,0,2025,0)
        return HybridStatus(status,panel,0,1,0L,0)
    }
    val report get()=link?.camera
    val warning get()=report?.cardWriteWarning ?: when {
        scene.install!=Install.NONE -> "Finish or cancel the first installation before changing the card."
        scene.restore!=Restore.NONE -> "Finish or cancel the Kodak restore before making other changes."
        scene in setOf(Scene.FOREIGN_PROGRAM,Scene.UNKNOWN_PROGRAM,Scene.ORIGINAL_PROGRAM) ->
            "The installed software couldn’t be confirmed as Hackmera. Camera changes are disabled."
        scene.update !in setOf(Upgrade.NONE,Upgrade.CONFIRMED,Upgrade.OTHER_CARD) ->
            "Finish the card update before changing settings or adding files."
        else -> null
    }
    val restartTarget get()=when(scene) {
        Scene.INSTALL_READY,Scene.INSTALL_RECHECK,Scene.INSTALL_WAITING -> Scene.INSTALL_DONE
        Scene.UPDATE_RESTART,Scene.UPDATE_VERIFY,Scene.UPDATE_REMOTE,Scene.UPDATE_WAITING -> Scene.UPDATE_CONFIRMED
        Scene.RESTORE_READY,Scene.RESTORE_WAITING -> Scene.RESTORE_FINISHED
        Scene.CHECK_WAITING,Scene.CHECK_READY -> checkTarget
        Scene.SETTINGS_PENDING,Scene.REMOTE,Scene.EARLY_WEB,Scene.LAB,Scene.CHECK_DONE -> Scene.CURRENT
        Scene.EXISTING_DRIVE -> Scene.STOCK
        else -> null
    }

    private fun reconnectTarget()=when {
        paused -> lastScene
        scene==Scene.INSTALL_OTHER || scene==Scene.INSTALL_READ_ONLY -> Scene.INSTALL_READY
        scene==Scene.RESTORE_OTHER -> Scene.RESTORE_READY
        scene==Scene.UPDATE_OTHER -> Scene.UPDATE_RESTART
        scene==Scene.OFFLINE || scene==Scene.CHOOSE_DRIVE -> Scene.STOCK
        else -> restartTarget ?: Scene.CURRENT
    }

    fun show(next:Scene) {
        work=null
        paused=false
        forgotten=false
        scene=next
        remote=false
        notice=null
    }
    fun start(task:PreviewWork) { if(work==null) work=task }
    fun finish() {
        val task=work ?: return
        work=null
        if(task in setOf(PreviewWork.INSTALL,PreviewWork.UPDATE,PreviewWork.RESTORE)) backups=backups+"Full card backup"
        if(task in setOf(PreviewWork.CONNECT,PreviewWork.REFRESH) && scene in waiting && withBackup)
            backups=backups+"Installed software"
        when(task) {
            PreviewWork.CONNECT -> show(reconnectTarget())
            PreviewWork.REFRESH -> restartTarget?.let(::show) ?: run { notice="Camera refreshed." }
            PreviewWork.DOWNLOAD -> { downloadError=null;originalReady=true }
            PreviewWork.IMPORT -> { imported=true;notice="Originals imported." }
            PreviewWork.CLOCK -> { clock=LocalDateTime.now();syncMessage="Camera clock verified." }
            PreviewWork.SYNC -> show(Scene.SETTINGS_PENDING)
            PreviewWork.FULL,PreviewWork.MEDIA -> {
                backups=backups+if(task==PreviewWork.FULL) "Full card backup" else "Photos and videos"
                notice="Backup verified."
            }
            PreviewWork.CHECK -> show(Scene.CHECK_READY)
            PreviewWork.INSTALL -> show(Scene.INSTALL_READY)
            PreviewWork.UPDATE -> show(Scene.UPDATE_RESTART)
            PreviewWork.RESTORE -> show(Scene.RESTORE_READY)
            PreviewWork.CLEAN -> { restoreGuide=false;show(cleanup) }
        }
    }
    fun refresh()=start(PreviewWork.REFRESH)
    fun retryUsb()=start(PreviewWork.CONNECT)
    fun chooseDrive()=start(PreviewWork.CONNECT)
    fun disconnect(forget:Boolean) {
        lastScene=scene
        show(Scene.OFFLINE)
        paused=true
        forgotten=forget
    }
    fun beginCheck(backup:Boolean) {
        withBackup=backup
        checkTarget=when {
            restoreGuide -> Scene.RESTORE_CHECKED
            scene==Scene.WEB && backup -> Scene.WEB_VERIFIED
            else -> Scene.CHECK_DONE
        }
        start(PreviewWork.CHECK)
    }
    fun cancelCheck() { restoreGuide=false;show(Scene.CURRENT) }
    fun backup(full:Boolean)=start(if(full) PreviewWork.FULL else PreviewWork.MEDIA)
    fun install(delay:Boolean) {
        savedSettings=Preferences(delayedStartup=delay)
        draft=savedSettings
        start(PreviewWork.INSTALL)
    }
    fun clearInstall(keep:Boolean,preserve:Boolean) {
        cleanup=if(keep || preserve) Scene.CURRENT else Scene.STOCK
        start(PreviewWork.CLEAN)
    }
    fun clearRestore() { cleanup=Scene.AFTER_RESTORE;start(PreviewWork.CLEAN) }
    fun checkPhoto() { notice=card?.photoHint ?: "No matching header. Use a JPEG saved directly by the original camera." }
    fun openRemote() { remote=true }
    fun syncClock()=start(PreviewWork.CLOCK)
    fun sync(values:List<Simulation>) {
        films=values
        savedSettings=draft
        start(PreviewWork.SYNC)
    }
    fun reviewSync(load:Boolean) {
        if(load) draft=syncReview?.draft ?: draft
        show(Scene.CURRENT)
    }
}
