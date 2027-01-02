package computer.jakub.hackmera.ui

import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*

/** Every Camera screen gets one source. The preview constructor has no
 * application, USB handle, document provider, transfer service or Hub. */
internal class CameraUi private constructor(val device:Hub?,val sample:PreviewCamera?) {
    constructor(hub:Hub):this(hub,null)
    constructor(camera:PreviewCamera):this(null,camera)
    private val demo get()=checkNotNull(sample)
    val live=CameraReading(device?.live,sample)
    val card get()=device?.card ?: sample?.card
    val busy get()=device?.busy ?: sample?.work?.label
    val paused get()=device?.paused ?: demo.paused
    val saved get()=device?.reconnectTarget ?: sample?.saved
    val hardwareSeen get()=device?.hardwareSeen ?: demo.hardwareSeen
    val remotes get()=device?.remotes ?: demo.remotes
    val ejected get()=device?.ejected ?: (sample?.scene==Scene.EJECTED)
    val startupCount get()=device?.startup?.count ?: 0
    val cardWriteWarning get()=device?.cardWriteWarning ?: sample?.warning
    val canWriteCard get()=device?.canWriteCard ?: (demo.card?.writable==true && demo.warning==null)
    val softwareNotice get()=device?.softwareNotice ?: sample?.otherSoftware ?: sample?.let { InstalledProgram.historyWarning(it.program,matchingCheck) }
    val otherSoftware get()=device?.otherSoftware ?: sample?.otherSoftware
    val pendingCheck get()=device?.pendingCheck ?: sample?.pendingCheck
    val prepared get()=device?.prepared ?: (sample?.scene!=Scene.CHECK_INTERRUPTED)
    val recentCheck get()=device?.recentCheck?.let { CheckInfo(it.report.hardware,it.report.detail,it.date) }
        ?: sample?.history
    val matchingCheck get()=device?.matchingCheck ?: (demo.identity!=null && demo.identity==demo.history)
    val installedProgram get()=device?.installedProgram ?: sample?.program
    val matchedProgram get()=device?.matchedProgram ?: sample?.program?.takeIf { matchingCheck }
    val verifiedForMigration get()=device?.verifiedForMigration ?: (matchingCheck && demo.program==InstalledProgram.Match.HACKMERA)
    val verifiedForRestore get()=device?.verifiedForRestore ?: (matchingCheck && HybridRestore.sourceAllowed(matchedProgram)
        && card?.let(HybridRestore::eligible)==true && live.hardware==HardwareMatch.SUPPORTED && cardWriteWarning==null)
    val originalReady get()=device?.originalFiles?.ready ?: demo.originalReady
    val originalIdle get()=device?.originalFiles?.operation==null && sample?.downloading!=true
    val installPhase get()=device?.installPhase ?: demo.scene.install
    val installPending get()=device?.installPending ?: (installPhase!=FirstInstall.Phase.NONE)
    val installConnection get()=device?.installConnection ?: sample?.stockRoot
    val sawConnection get()=device?.sawConnection ?: (sample?.scene!=Scene.EXISTING_DRIVE)
    val firstInstallEligible get()=device?.firstInstallEligible ?: (demo.stockRoot!=null && sawConnection &&
        demo.card?.let(FirstInstall::eligible)==true && !installPending && !restorePending && !demo.paused)
    val installKey get()=device?.installKey ?: demo.scene
    val ownerReinstallEligible get()=device?.ownerReinstallEligible ?: false
    val ownerInstallPending get()=device?.ownerInstallPending ?: false
    val ownerRestorePending get()=device?.ownerRestorePending ?: false
    val canConfirmOwnerRestore get()=device?.canConfirmOwnerRestore ?: false
    val installedLink get()=device?.installedLink ?: sample?.link?.takeIf { FirstInstall.matchesStartup(card,it) }
    val canCancelInstall get()=device?.canCancelInstall ?: (demo.scene in setOf(Scene.INSTALL_READY,Scene.INSTALL_INTERRUPTED,Scene.CANCELLING))
    val canPreserveInstall get()=device?.canPreserveInstall ?: (demo.scene in setOf(Scene.INSTALL_RECHECK,Scene.INSTALL_FAILED))
    val restorePhase get()=device?.restorePhase ?: demo.scene.restore
    val restorePending get()=device?.restorePending ?: (restorePhase!=HybridRestore.Phase.NONE)
    var restoreGuide:Boolean
        get()=device?.restoreGuide ?: demo.restoreGuide
        set(value) { if(device!=null) device.restoreGuide=value else demo.restoreGuide=value }
    val transfer get()=device?.transfer ?: demo.scene.update
    val transferPending get()=device?.transferPending ?: (demo.scene==Scene.UPDATE_REMOTE || transfer!=HybridUpdate.Phase.NONE && transfer!=HybridUpdate.Phase.CONFIRMED)
    val hybridOffered get()=device?.hybridOffered ?: (softwareNotice==null && !installPending && !restorePending &&
        HybridUpdate.offered(card) && pendingCheck==null && !transferPending && live.hardware!=HardwareMatch.UNSUPPORTED)
    val matchedLink get()=device?.matchedLink ?: sample?.link?.takeIf { HybridUpdate.linked(card,it) }
    val canUndoFailedStart get()=device?.canUndoFailedStart ?: (sample?.scene==Scene.UPDATE_FAILED)
    val syncReview get()=device?.syncReview ?: sample?.syncReview
    val settings get()=device?.settings ?: demo.draft

    fun prepareFirstInstall(card:Card,accepted:Boolean,fullBattery:Boolean,delayedStartup:Boolean) {
        if(device!=null) device.prepareFirstInstall(card,accepted,fullBattery,delayedStartup)
        else if(accepted && fullBattery) demo.install(delayedStartup)
    }
    fun updateExtension(card:Card,accepted:Boolean) {
        if(device!=null) device.updateExtension(card,accepted)
        else if(accepted) demo.start(PreviewWork.UPDATE)
    }
    fun restoreKodak(card:Card,accepted:Boolean,charged:Boolean,ownerDiagnostic:Boolean) {
        if(device!=null) device.restoreKodak(card,accepted,charged,ownerDiagnostic)
        else if(accepted && charged) demo.start(PreviewWork.RESTORE)
    }
    fun refresh()=device?.refresh() ?: demo.refresh()
    fun refreshUsb()=device?.refreshUsb() ?: demo.retryUsb()
    fun reconnect()=device?.reconnect() ?: demo.chooseDrive()
    fun disconnect(forget:Boolean=false)=device?.disconnect(forget=forget) ?: demo.disconnect(forget)
    fun backup(full:Boolean)=device?.backup(full) ?: demo.backup(full)
    fun beginCheck(card:Card,backup:Boolean,accepted:Boolean)=device?.beginCheck(card,backup,accepted) ?: demo.beginCheck(backup)
    fun cancelCheck()=device?.cancelCheck() ?: demo.cancelCheck()
    fun closeSoftware() {
        if(device!=null) device.closeSoftware()
        else {
            demo.restoreGuide=false
            if(transfer==HybridUpdate.Phase.CONFIRMED) demo.show(Scene.CURRENT)
        }
    }
    fun clearFirstInstall(card:Card,keepModule:Boolean,preserveUnconfirmed:Boolean=false)=
        device?.clearFirstInstall(card,keepModule,preserveUnconfirmed) ?: demo.clearInstall(keepModule,preserveUnconfirmed)
    fun clearRestore(card:Card,confirmed:Boolean,ownerConfirmed:Boolean=false)=
        device?.clearRestore(card,confirmed,ownerConfirmed) ?: demo.clearRestore()
    fun discardUpdate()=device?.discardUpdate() ?: demo.show(Scene.UPDATE)
    fun updateSettings(value:Preferences) { if(device!=null) device.updateSettings(value) else demo.draft=value }
    fun syncClock()=device?.syncClock() ?: demo.syncClock()
    fun reviewSync(card:Card,load:Boolean)=device?.reviewSync(card,load) ?: demo.reviewSync(load)
}

internal data class CheckInfo(val hardware:HardwareMatch,val detail:String,val date:Long)

internal class CameraReading(private val live:LiveUsb?,private val sample:PreviewCamera?) {
    val report get()=live?.report ?: sample?.report
    val link get()=live?.link ?: sample?.link
    val hardware get()=live?.hardware ?: sample?.identity?.hardware ?: link?.hardware ?: HardwareMatch.UNKNOWN
    val identity get()=live?.identity?.let { CheckInfo(it.hardware,it.detail,0L) } ?: sample?.identity
    val identityMode get()=live?.identityMode ?: (identity!=null)
    val permissionNeeded get()=live?.permissionNeeded ?: (sample?.scene==Scene.USB_PERMISSION)
    val unavailable get()=live?.unavailable ?: (sample?.scene==Scene.USB_FAILED)
    val offered get()=live?.offered ?: (report!=null || identityMode || permissionNeeded || unavailable)
    val syncing get()=live?.syncing ?: (sample?.work==PreviewWork.CLOCK)
    val syncMessage get()=live?.syncMessage ?: sample?.syncMessage
    val transferring get()=live?.transferring ?: false
    val updatePort get()=live?.updatePort
    fun connectionId()=live?.connectionId() ?: sample?.scene
    fun request() { if(live!=null) live.request() else sample?.retryUsb() }
}
