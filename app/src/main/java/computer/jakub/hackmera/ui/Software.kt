package computer.jakub.hackmera.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*

internal fun runningRelease(version:String?)=version?.let { "Hackmera $it" } ?: "Hackmera"

@Composable internal fun SoftwareLink(hub:CameraUi,open:()->Unit) {
    val update=hub.device?.updates
    val current=update?.pending
    val offer=update?.offer
    val state=current?.status(hub.card,hub.live.report,hub.live.updatePort)
    Panel(background=when {
        state==ReviewState.VERIFIED || hub.transfer==HybridUpdate.Phase.CONFIRMED->Mint
        hub.installPending || hub.restorePending || hub.transferPending || hub.hybridOffered || hub.transfer!=HybridUpdate.Phase.NONE->Gold
        current!=null || offer!=null || hub.softwareNotice!=null->Gold
        else->MaterialTheme.colorScheme.surface
    }) {
        when {
            state==ReviewState.VERIFIED -> LineAction(Mark.Camera,"Update confirmed","Hackmera ${current.version} is running",open)
            current!=null -> LineAction(Mark.Camera,"Finish the update","Continue with Hackmera ${current.version}",open)
            hub.installPending -> LineAction(Mark.Camera,"Finish installing Hackmera","Check the installer and the running camera",open)
            hub.restorePending -> LineAction(Mark.Camera,"Finish the Kodak restore","Check the copy or remove restore files",open)
            hub.ownerReinstallEligible -> LineAction(Mark.Camera,"Reinstall on this test camera","Review the supervised installation",open)
            hub.softwareNotice!=null -> LineAction(Mark.Warning,
                if(hub.otherSoftware==null) "Previous software check" else "Possible camera modification",
                if(hub.live.hardware==HardwareMatch.UNSUPPORTED) "Review this card" else "Check files and find the original software",open)
            offer!=null -> LineAction(Mark.Save,"Hackmera ${offer.version} available","Review and update",open)
            hub.transfer==HybridUpdate.Phase.CONFIRMED -> LineAction(Mark.Camera,"Update confirmed","${runningRelease(hub.card?.software?.version)} loaded your settings",open)
            hub.transferPending || hub.transfer!=HybridUpdate.Phase.NONE -> LineAction(Mark.Camera,"Finish the card update","See the next step",open)
            hub.hybridOffered -> LineAction(Mark.Save,"Hackmera ${HybridKit.VERSION} available","Review the card update",open)
            else -> LineAction(Mark.Camera,"Camera software","Install, update or restore",open)
        }
    }
}

@Composable internal fun SoftwarePage(hub:CameraUi,pick:()->Unit,close:()->Unit) {
    val review=hub.device?.updates?.pending
    val card=hub.card
    val ready=hub.busy==null
    // The final confirmation clears the receipt asynchronously. Keep the
    // installer warning out of the successful transition back to Camera.
    var finishing by rememberSaveable { mutableStateOf(false) }
    if(finishing && !hub.installPending && card?.installed==true && hub.installedLink!=null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    LaunchedEffect(finishing,ready) {
        if(finishing && ready) finishing=false
    }
    var intent by rememberSaveable { mutableIntStateOf(if(hub.restoreGuide) 2 else if(hub.softwareNotice==null && (hub.live.offered || card?.installed==true || hub.transferPending)) 1 else 0) }
    BackHandler(onBack=close)
    key(review,intent,hub.installPending) {
        Page {
            Row(verticalAlignment=Alignment.CenterVertically) {
                GlyphButton(Mark.Back,"Back to camera",click=close)
                Title("Camera software")
            }
            HardwareNotice(hub)
            if(review!=null) {
                UpdateReview(checkNotNull(hub.device),review,pick,close)
                return@Page
            }
            if(hub.pendingCheck!=null) {
                CheckInProgress(hub,pick)
                return@Page
            }
            if(hub.installPending) {
                if(hub.live.offered) LiveInformation(hub)
                val installed=hub.installedLink
                FirstInstallStatus(hub.installPhase,card!=null,ready,installed!=null,
                    { hub.refreshUsb();hub.refresh() },pick,
                    loadedVersion=installed?.camera?.version,
                    canRemove=hub.canCancelInstall,owner=hub.ownerInstallPending,
                    failedStartup=card?.log?.contains("Stock mode.")==true,
                    preserve=if(card!=null && hub.canPreserveInstall)
                        ({ hub.clearFirstInstall(card,keepModule=true,preserveUnconfirmed=true) }) else null,
                    writable=card?.drive?.canWrite==true && hub.live.report?.cardWriteWarning==null
                ) { keep -> card?.let {
                    finishing=keep && installed!=null
                    hub.clearFirstInstall(it,keep)
                } }
                return@Page
            }
            if(hub.restorePending) {
                RestoreStatus(hub.restorePhase,card!=null,ready,
                    refresh={
                        if(hub.ownerRestorePending) hub.refreshUsb()
                        hub.refresh()
                    },
                    clear={ card?.let { hub.clearRestore(it,true) } },pick=pick,
                    ownerPending=hub.ownerRestorePending,sawConnection=hub.sawConnection,
                    confirmOwner=if(hub.canConfirmOwnerRestore && card!=null)
                        ({ hub.clearRestore(card,true,ownerConfirmed=true) }) else null,
                    connection=hub.installKey,
                    canStart=hub.matchingCheck && hub.live.hardware==HardwareMatch.SUPPORTED &&
                        card?.software?.version==HybridKit.VERSION && card.problem==null && card.modifications.warning==null)
                return@Page
            }
            if(hub.transferPending || hub.transfer!=HybridUpdate.Phase.NONE) {
                if(hub.transfer==HybridUpdate.Phase.VERIFY && hub.live.offered &&
                    (hub.live.permissionNeeded || hub.live.unavailable)) LiveInformation(hub)
                CardUpdateStatus(hub.transfer,card!=null,ready,{ hub.refreshUsb();hub.refresh() },hub::discardUpdate,pick,close,
                    card?.software?.version,hub.canUndoFailedStart,usbDetected=hub.hardwareSeen || hub.remotes>0)
                return@Page
            }
            Options(listOf("Install","Update","Restore"),intent) { intent=it }
            Panel(background=Berry) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Glyph(Mark.Warning)
                    Title("Risk of permanent damage")
                }
                Copy("Even if your hardware is supported, this process risks making your Charmera permanently unusable. Losing power during installation can stop your camera from starting. A backup can’t guarantee recovery.")
            }
            hub.softwareNotice?.let { OtherSoftwareNotice(it,card?.pending?.isNotEmpty()==true,previous=hub.otherSoftware==null) }
            if(hub.live.offered) LiveInformation(hub)
            if(card==null) {
                Panel {
                    Title(if(hub.hardwareSeen) "Choose the camera drive" else "Connect your Charmera")
                    Copy("Keep the card inside and connect by USB-C. Choose the drive containing DCIM to check what’s available.")
                    if(hub.saved!=null) Action("Reconnect",Mark.Usb,ready,Ink,hub::reconnect)
                    Action("Choose camera drive",Mark.Usb,ready,click=pick)
                }
            }
            if(intent==2 && card!=null && hub.softwareNotice==null && LegacyChecks.supported(card) &&
                hub.live.hardware!=HardwareMatch.UNSUPPORTED)
                RestoreSteps(hub,card) { intent=1 }
            else if(hub.softwareNotice==null && intent==1 && card!=null && hub.device?.updates?.qualified==true) UpdatePlan(hub.device,card)
            else if(intent==1 && card!=null && hub.hybridOffered) {
                val verified=hub.matchedLink!=null || hub.verifiedForMigration
                val linked=hub.live.link!=null
                CardUpdatePlan(verified,ready && !hub.live.syncing,card to hub.live.connectionId(),linked) {
                    hub.updateExtension(card,true)
                }
                if(hub.matchingCheck && !verified) Panel(background=Gold) {
                    Title("Software backup needed")
                    Copy("We couldn’t verify the program installed on this camera. Restart with the same card and run the hardware check with software backup enabled.")
                }
                if(!hub.live.identityMode && !linked && !hub.live.permissionNeeded) Panel { StartCheck(hub,card,forUpdate=true) }
            } else SafePaths(hub,card,intent,pick)
        }
    }
}

@Composable internal fun CardUpdatePlan(verified:Boolean,ready:Boolean,connection:Any,linked:Boolean=false,onUpdate:()->Unit) {
    var consent by remember(connection,verified) { mutableStateOf(false) }
    val step=if(verified) 2 else 1
    Panel {
        Title("Update to Hackmera ${HybridKit.VERSION}")
        Copy("Only the card module changes. Your settings, film simulations and internal software stay in place.")
        Column {
            TimelineStep(1,step,"Match the camera and card",
                if(verified) "The USB reading matches this card and the supported hardware."
                else if(linked) "The connected camera and the selected drive don’t match. Reopen this camera’s drive before continuing."
                else "Allow USB access above if prompted. For an older version, run a hardware check and reconnect with the same card inside.")
            TimelineStep(2,step,"Back up and copy",
                "We’ll verify a backup of your photos, videos and settings on this phone before copying. Keep USB-C connected until the copy is verified.") {
                if(verified) {
                    Row(Modifier.fillMaxWidth().toggleable(consent,enabled=ready,role=Role.Checkbox,onValueChange={consent=it})
                        .padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Checkbox(consent,null,enabled=ready)
                        Copy("I accept responsibility for this update and the risk of permanently damaging my camera.")
                    }
                    Action("Back up & update",Mark.Save,consent && ready) {
                        consent=false
                        onUpdate()
                    }
                }
            }
            TimelineStep(3,step,"Restart and verify",
                "We’ll check the version when you reconnect. Your previous file stays on the card until the new one starts successfully.",true)
        }
    }
}

@Composable internal fun CardUpdateStatus(
    phase:HybridUpdate.Phase, connected:Boolean, ready:Boolean,
    refresh:()->Unit,undo:()->Unit,pick:()->Unit,close:()->Unit,loadedVersion:String?=null,
    canUndoFailedStart:Boolean=false,usbDetected:Boolean=false
) {
    Panel(background=if(phase==HybridUpdate.Phase.CONFIRMED) Mint else MaterialTheme.colorScheme.surface) {
        when {
            !connected || phase==HybridUpdate.Phase.OTHER_CARD -> {
                Title("Reconnect the same camera and card")
                if(!connected && !usbDetected && ready && phase!=HybridUpdate.Phase.OTHER_CARD)
                    ConnectionProgress("Waiting for the camera…")
                Copy("Connect without holding any buttons to check the update. If you connect in Remote mode, you’ll see Open remote instead.")
                Action("Choose camera drive",Mark.Usb,ready,Ink,pick)
            }
            phase==HybridUpdate.Phase.RESTART -> {
                Title("Copy verified")
                Copy("Your backup is saved on this phone. We’re waiting for the camera to load the new version.")
                Column {
                    TimelineStep(1,2,"Backup and copy complete","")
                    TimelineStep(2,2,"Start the camera",
                        "Disconnect USB-C. Leave the card inside and hold Power until the logo appears. There’s no Upgrade screen for a card update.")
                    TimelineStep(3,2,"Reconnect to verify",
                        "Wait for the menu or live picture before plugging back in. We’ll remove the previous file only after the new version loads your settings.",true)
                }
                Action("Check again",Mark.Refresh,ready,Ink,refresh)
            }
            phase==HybridUpdate.Phase.VERIFY -> {
                Title("Confirm the new version")
                if(!ready) ConnectionProgress("Checking the camera…")
                else {
                    Copy("The card has the new version. Connect the same camera by USB-C and allow USB access so we can check what actually started. Keep the card in the camera.")
                    Copy("The backup stays on your phone. You don’t need to install the update again.")
                    Action("Check again",Mark.Refresh,true,Ink,refresh)
                }
            }
            phase==HybridUpdate.Phase.FAILED_START -> {
                Title("The new version couldn’t start")
                Copy("The camera reported that it stayed in Kodak mode. Keep USB-C connected. Your backup is on this phone.")
                if(canUndoFailedStart) {
                    Copy("We can put the previous Hackmera file back on this card. This keeps your photos and settings and leaves the internal software unchanged.")
                    Action("Restore previous card file",Mark.Refresh,ready,Ink,undo)
                } else Copy("Reconnect the same camera and writable drive. We can’t confirm the connection for recovery.")
                TextButton(onClick=refresh,enabled=ready) { Text("Check again") }
            }
            phase==HybridUpdate.Phase.INTERRUPTED -> {
                Title("Copy interrupted")
                Copy("The new file wasn’t activated. Keep USB-C connected so we can put the previous file back and verify it.")
                Action("Restore previous card file",Mark.Refresh,ready,Ink,undo)
            }
            phase==HybridUpdate.Phase.CONFIRMED -> {
                Title("Update confirmed")
                Copy("${runningRelease(loadedVersion)} started with your settings. Your verified backup is in Camera → Saved backups.")
                Action("Back to camera",Mark.Camera,ready,Ink,close)
            }
            else -> {
                Title("Check the card files")
                Copy("The files didn’t match the expected transfer. Keep the camera connected and check again before starting it.")
                Action("Check again",Mark.Refresh,ready,Ink,refresh)
            }
        }
    }
}

@Composable private fun SafePaths(hub:CameraUi,card:Card?,intent:Int,pick:()->Unit) {
    val legacy=card?.installed==true && card.lastReport==null
    val identified=hub.recentCheck?.hardware==HardwareMatch.SUPPORTED
    val current=hub.live.hardware
    val other=hub.softwareNotice!=null
    if(intent==0 && card!=null && hub.ownerReinstallEligible) {
        OriginalSource(hub,false)
        FirstInstallPlan(hub.installKey,hub.busy==null && hub.originalIdle,
            hub.originalReady,owner=true) { delay ->
            hub.prepareFirstInstall(card,accepted=true,fullBattery=true,delayedStartup=delay)
        }
        return
    }
    if(other && current!=HardwareMatch.UNSUPPORTED) OriginalSource(hub,intent==2)
    if(card!=null && card.pending.isNotEmpty() && !other && !hub.live.offered && hub.busy==null &&
        current!=HardwareMatch.UNSUPPORTED && hub.recentCheck?.hardware!=HardwareMatch.UNSUPPORTED)
        if(hub.device!=null) WebMigration(card) else WebMigrationGuide()
    if(current!=HardwareMatch.UNSUPPORTED) Panel {
        SmallLabel(if(card==null) "Before you connect" else "Compatibility",MaterialTheme.colorScheme.secondary)
        Title(when(intent) {
            0 -> "Installing Hackmera"
            1 -> "Updating Hackmera"
            else -> "Restoring Kodak software"
        })
        if(card!=null) {
            Copy(when {
                hub.ownerReinstallEligible -> "Select Install to review a supervised reinstall on this same test camera."
                card.afterRestore -> "This drive still contains files from a previous restore. A new live check is needed before changing software."
                other -> "The card can’t tell us which software is running inside this camera."
                card.pending.isNotEmpty() -> "This drive already has installer files. Check them before turning on the camera."
                legacy -> "This card contains Hackmera ${card.software?.version}. The card alone can’t confirm the camera model."
                card.lastReport!=null -> "The last record on this card is for Hackmera ${card.lastReport.version}. Only a live check can confirm the current camera."
                else -> "USB gives access to the card. The running camera software and hardware aren’t confirmed."
            })
        }
        when(intent) {
            0 -> if(legacy && !other) Copy("This card already has Hackmera. Use Update for a newer card version. Don’t install a second loader.")
                else Copy("Hackmera adds features to Kodak’s software and keeps its familiar menus, sounds and startup screen. A photo alone can’t identify the display.")
            1 -> Copy("Updates keep your current settings and film simulations. You decide when to start.")
            else -> Copy("A restore needs the correct original software for this camera. A photo backup can’t restore the firmware.")
        }
        if(card!=null && current==HardwareMatch.UNKNOWN) {
            HorizontalDivider()
            Text(if(identified) "Previous hardware match" else "Hardware not confirmed",color=LocalContentColor.current,fontWeight=FontWeight.Bold)
            Copy(when {
                identified -> "The last check on this card matched the supported sensor and display. Recheck the connected camera before changing firmware."
                hub.firstInstallEligible && intent==0 -> "The normal USB connection doesn’t reveal the sensor or display. Only continue if this camera still runs its original Kodak software."
                else -> "USB storage alone can’t confirm the ${HardwareSupport.PROFILE}. A matching software file doesn’t identify your camera."
            })
            if(!legacy && !other && !hub.live.offered && !hub.firstInstallEligible && intent==0)
                Copy(when {
                    card.afterRestore || hub.recentCheck!=null -> "This drive has a previous camera check or restore. First installation isn’t available."
                    card.pending.isNotEmpty() || card.problem!=null || card.installing -> "Resolve existing camera files before preparing a first installation."
                    !card.drive.canWrite -> "This folder is read-only. Choose the top folder of the camera drive and allow changes."
                    hub.installConnection==null -> "Connect one Charmera by USB-C and choose its removable drive. Disconnect other storage devices and allow writing to the top folder."
                    card.index["SPIDCIM"]?.directory!=true || card.index["DCIM"]?.directory!=true -> "Choose the camera drive containing both DCIM and SPIDCIM."
                    !hub.sawConnection && FirstInstall.eligible(card) -> "We need to see the drive appear with your camera. Before copying anything, unplug USB-C, wait for the drive to disappear, then reconnect with this app open. Keep the card inside."
                    (card.freeBytes ?: Long.MAX_VALUE)<2097152 -> "Free at least 2 MB on the card."
                    else -> "Use a writable card without previous modifications. You can still browse and back up your media."
                })
            if(intent==2) Copy("Restore requires a live hardware check and a verified copy of the running Hackmera program.")
        }
    }
    if(!other && current!=HardwareMatch.UNSUPPORTED && (intent==2 || intent==0 && !legacy)) OriginalSource(hub,intent==2)
    if(intent==0 && card!=null && !other && !legacy && current==HardwareMatch.UNKNOWN &&
        (!card.drive.canWrite || hub.installConnection==null || card.index["SPIDCIM"]?.directory!=true))
        Action("Choose camera drive",Mark.Usb,hub.busy==null,Ink,pick)
    if(intent==0 && card!=null && hub.firstInstallEligible) {
        FirstInstallPlan(hub.installKey,hub.busy==null && hub.originalIdle,hub.originalReady) { delay ->
            hub.prepareFirstInstall(card,accepted=true,fullBattery=true,delayedStartup=delay)
        }
    }
    if(card!=null) Panel {
        Title("What you can do now")
        if(legacy && !hub.live.identityMode && LegacyChecks.supported(card) && current!=HardwareMatch.UNSUPPORTED) {
            Copy("Check this camera and optionally save a private copy of its installed software. It includes earlier changes.")
            StartCheck(hub,card)
            HorizontalDivider()
        }
        Copy("Save photos, videos and camera files to this phone. You can export the verified ZIP from Camera.")
        Action("Back up card",Mark.Save,hub.busy==null && card.files.isNotEmpty(),Ink) { hub.backup(true) }
    }
}

@Composable private fun UpdatePlan(hub:Hub,card:Card) {
    val report=hub.live.report ?: return
    val port=hub.live.updatePort ?: return
    val updates=hub.updates
    val ready=hub.busy==null && !hub.live.syncing && !updates.checking
    val offer=updates.offer
    val picker=rememberLauncherForActivityResult(OpenDocument()) { it?.let(hub::openRelease) }
    Panel {
        SmallLabel("Installed · ${report.version}",MaterialTheme.colorScheme.secondary)
        Title(when {
            updates.checking -> "Checking releases…"
            offer!=null -> "Hackmera ${offer.version} available"
            else -> "Software updates"
        })
        updates.message?.let { Copy(it) }
        Choice("Check when connected","Read a small signed version file from GitHub. You decide when to download and install.",updates.automatic,ready,updates::allowChecks)
        OutlinedButton(enabled=ready,onClick=updates::checkNow,modifier=Modifier.fillMaxWidth()) { Text("Check now") }
        TextButton(enabled=ready,onClick={
            updates.selectFile()
            picker.launch(arrayOf("*/*"))
        }) { Text("Open a signed .hmx file") }
    }
    if(offer==null) return
    val blocked=preflight(card,report,port,offer)
    var consent by remember(card.drive.id,report.sequence,port.hardware,offer,blocked,hub.live.connectionId()) { mutableStateOf(false) }
    val current=if(blocked!=null) 1 else if(hub.busy=="Sending to camera") 3 else 2
    Panel {
        Title("Update to ${offer.version}")
        Column {
            TimelineStep(1,current,"Check this camera",blocked ?: "Hardware matches. The camera reports a full battery.")
            TimelineStep(2,current,"Back up automatically",
                "Hackmera will save and verify your photos, videos, settings and simulations on this phone before sending the update.")
            TimelineStep(3,current,"Transfer over USB-C",
                "Keep this screen open and the cable connected. You’ll confirm on the camera before anything is installed.")
            TimelineStep(4,current,"Confirm and restart",
                "We’ll guide you through the camera buttons and check the new version when you reconnect.",true)
        }
        if(blocked==null) {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().toggleable(consent,enabled=ready,role=Role.Checkbox,onValueChange={consent=it})
                .padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Checkbox(consent,null,enabled=ready)
                Copy("I accept responsibility for this update, including the risk of permanently damaging my camera.")
            }
            Action("Back up & update",Mark.Save,consent && ready) {
                hub.updateCamera(card,report,port,offer,consent)
                consent=false
            }
        }
    }
}

@Composable private fun UpdateReview(hub:Hub,review:Review,pick:()->Unit,close:()->Unit) {
    val state=review.status(hub.card,hub.live.report,hub.live.updatePort)
    val version="Hackmera ${review.version}"
    val success=state==ReviewState.VERIFIED
    val waiting=state==ReviewState.RECONNECT
    val transferred=state==ReviewState.REVIEW
    Panel(background=if(success) Mint else if(transferred) Gold else Ink) {
        SmallLabel(version)
        Title(when(state) {
            ReviewState.REVIEW -> "Transfer verified"
            ReviewState.VERIFIED -> "Update confirmed"
            ReviewState.RECONNECT -> "Waiting for your Charmera"
            ReviewState.OTHER_CAMERA -> "Different camera or card"
            ReviewState.CHECKING -> "Update not confirmed"
            ReviewState.PREVIOUS -> "Previous version running"
        })
        Copy(when(state) {
            ReviewState.REVIEW -> "Unplug USB-C and check the version on the camera. The update still needs your approval."
            ReviewState.VERIFIED -> "The camera started with $version and its sensor is responding."
            ReviewState.RECONNECT -> "If the update is running, leave the camera powered on until it finishes. Reconnect after it restarts."
            ReviewState.OTHER_CAMERA -> "Connect the same camera and card to check what’s running."
            ReviewState.CHECKING -> "Wait for startup to finish. If the camera is asking about an unexpected version, select Cancel."
            ReviewState.PREVIOUS -> "The upgrade was cancelled or the trial didn’t finish. No further attempt will start automatically."
        })
    }
    if(hub.live.offered && hub.live.report==null) LiveInformation(CameraUi(hub))
    if(waiting || transferred) Panel {
        Column {
            TimelineStep(1,1,"Check the camera screen","Only continue if it says Update to ${review.version}. Press Down to highlight Install, then the shutter. Cancel is selected by default.")
            TimelineStep(2,1,"Keep power on","Wait for Update ready. Press the shutter to turn off, then turn the camera back on.")
            TimelineStep(3,1,"Check the result","Wait for startup to finish. Plug USB-C back in and we’ll check the running version.",true)
        }
        if(waiting && hub.card==null) {
            if(hub.saved!=null) Action("Reconnect",Mark.Usb,hub.busy==null,Ink,hub::reconnect)
            TextButton(onClick=pick) { Text("Choose camera drive") }
        }
    }
    if(!success && !transferred && hub.card!=null) {
        Action("Check again",Mark.Refresh,hub.busy==null,Ink) { hub.refreshUsb();hub.refresh() }
    }
    if(!transferred) {
        if(!success) Copy("Closing this guide only clears the reminder on your phone. It can’t cancel a running installation.")
        OutlinedButton(onClick={hub.updates.dismiss();close()},enabled=hub.busy==null,
            modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) { Text(if(success) "Done" else "Close guide") }
    }
}
