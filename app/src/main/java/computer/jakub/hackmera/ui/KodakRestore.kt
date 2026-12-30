package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.HybridRestore.Phase

@Composable internal fun RestoreSteps(hub:CameraUi, card:Card, update:()->Unit) {
    val verified=hub.verifiedForRestore
    val current=card.software?.version==HybridKit.VERSION
    val software=hub.matchedProgram
    val ready=hub.busy==null && hub.originalIdle && !hub.live.syncing
    Panel {
        Title("Restoring Kodak software")
        Copy("Restoring resets the camera settings and removes Hackmera from the camera. Kodak’s USB mode can’t report both hardware IDs, so you might not be able to reinstall Hackmera afterward.")
        if(!current) {
            Copy("Your card needs the current restore checks. Update the card first so it can check both parts again before starting the restore.")
            if(hub.hybridOffered) Action("Review card update",Mark.Save,ready,Ink,update)
        } else if(!verified) {
            when {
                software==InstalledProgram.Match.LAB -> Copy("This camera runs an experimental startup build. The standard restore hasn’t been tested with it.")
                software==InstalledProgram.Match.EARLY_WEB || software==InstalledProgram.Match.WEB_SOUNDS ->
                    Copy("We recognized an earlier or customized Hackmera build. Only an exact match to the tested program can use this restore.")
                hub.live.identityMode && !hub.matchingCheck -> Copy("Allow USB access and choose the drive from the camera you just checked.")
                hub.live.identityMode -> Copy("A fresh copy of the installed software is needed. Restart the camera with the same card and run the check again with backup enabled.")
                else -> {
                    Copy("Charge fully. Check the sensor and display and save a copy of the installed software in one startup. Keep both backups private.")
                    StartCheck(hub,card,forRestore=true)
                }
            }
        }
    }
    OriginalSource(hub,true)
    if(verified && hub.originalReady) RestoreReview(card to hub.live.connectionId(),ready,
        software==InstalledProgram.Match.LAB) { accepted,charged,ownerDiagnostic->
        hub.restoreKodak(card,accepted,charged,ownerDiagnostic)
    }
}

@Composable private fun RestoreCheck(label:String,value:Boolean,ready:Boolean,change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value,enabled=ready,role=Role.Checkbox,onValueChange=change)
        .padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Checkbox(value,null,enabled=ready)
        Copy(label)
    }
}

@Composable internal fun RestoreReview(connection:Any,ready:Boolean,diagnostic:Boolean=false,
                                      restore:(Boolean,Boolean,Boolean)->Unit) {
    var charged by remember(connection,diagnostic) { mutableStateOf(false) }
    var consent by remember(connection,diagnostic) { mutableStateOf(false) }
    var ownerConsent by remember(connection,diagnostic) { mutableStateOf(false) }
    Panel {
        Title(if(diagnostic) "Experimental restore test" else "Prepare this camera")
        if(diagnostic) Copy("This camera runs the experimental startup program. Replacing it with Kodak v008 could prevent startup and USB recovery. We’ll check your private chip backup again, but it can’t guarantee recovery.")
        Column {
            TimelineStep(1,2,"Hardware and software checked",
                "The connected camera matches its backup and has the supported sensor and display.")
            TimelineStep(2,2,"Back up and copy",
                "We’ll verify a separate backup of your photos, videos and settings on this phone. Keep USB-C connected until the restore file is ready.") {
                RestoreCheck("I fully charged the camera before this check.",charged,ready) { charged=it }
                RestoreCheck("I accept responsibility for this restore and the risk of permanently damaging my camera.",consent,ready) { consent=it }
                if(diagnostic) RestoreCheck("I understand the extra risk of replacing the experimental startup program.",ownerConsent,ready) { ownerConsent=it }
            }
            TimelineStep(3,2,"Restart and check","The camera will install Kodak v008 on its next startup.",true)
        }
        Action("Back up & prepare restore",Mark.Save,ready && charged && consent && (!diagnostic || ownerConsent)) {
            restore(consent,charged,ownerConsent)
            charged=false
            consent=false
            ownerConsent=false
        }
    }
}

@Composable internal fun RestoreStatus(phase:Phase, connected:Boolean, ready:Boolean,
        refresh:()->Unit,clear:()->Unit,pick:()->Unit,canStart:Boolean=false,
        confirmOwner:(()->Unit)?=null,connection:Any?=null,
        ownerPending:Boolean=false,sawConnection:Boolean=false) {
    val canReview=!canStart && connected && phase in setOf(Phase.READY,Phase.INTERRUPTED)
    val owner=canReview && confirmOwner!=null
    // A saved owner receipt can outlive a USB attachment. Ordinary cleanup
    // would discard the chance to confirm the restore after reconnecting.
    val waiting=ownerPending && connected && !owner &&
        (phase==Phase.INTERRUPTED || phase==Phase.READY && !canStart)
    var completed by remember(connection,owner,ready,phase) { mutableStateOf(false) }
    var confirm by remember(phase,connected,canStart,connection,owner,waiting) { mutableStateOf(false) }
    Panel(background=if(phase==Phase.READY && connected) MaterialTheme.colorScheme.surface else Gold) {
        when {
            !connected || phase==Phase.OTHER_CARD -> {
                Title("Reconnect the same drive")
                Copy("If Upgrade is running, leave the camera powered to 100%. Then hold Power for two seconds to turn it off. Restart, check Photo and Video, and reconnect with the same card inside.")
                Action("Choose camera drive",Mark.Usb,ready,Ink,pick)
            }
            waiting -> {
                Title("Waiting to confirm restore")
                Copy("Reinstalling Hackmera requires this restore record.")
                if(!sawConnection) {
                    Copy("Once Upgrade has reached 100% and you’ve tested Photo and Video, unplug USB-C. Wait for the drive to disappear, then reconnect with this app open.")
                } else {
                    Copy("Connect only this camera. Choose its drive and allow changes.")
                    Action("Choose camera drive",Mark.Usb,ready,Ink,pick)
                }
                Action("Check again",Mark.Refresh,ready,Ink,refresh)
            }
            phase==Phase.READY || owner -> {
                val cleaned=phase==Phase.INTERRUPTED
                Title(if(cleaned) "Restore files removed" else "Kodak restore file verified")
                if(owner) {
                    Copy("This phone can’t read the running Kodak software. Only confirm a successful restore after testing this same camera.")
                    RestoreCheck("Upgrade reached 100%. I restarted this camera and checked that Photo and Video work in Kodak’s menu.",completed,ready) { completed=it }
                    Action(if(cleaned) "Confirm restore" else "Confirm restore & remove files",Mark.Check,ready && completed,Ink) {
                        if(completed && ready) { completed=false;confirmOwner?.invoke() }
                    }
                    Copy("Clearing without confirming the restore keeps reinstallation locked.")
                } else if(!canStart) {
                    Copy("Keep USB-C connected. If you finished the restore, remove the files below. Otherwise, cancel this copy before restarting. The app can’t confirm the original live check on this connection.")
                } else Column {
                    TimelineStep(1,2,"Backup and copy complete","")
                    TimelineStep(2,2,"Start the restore","Once the phone finishes writing, unplug USB-C and power on with the card inside. Leave Upgrade untouched until 100%. If it stalls, keep the camera powered.")
                    TimelineStep(3,2,"Check the camera","At 100%, hold Power for two seconds to turn off. Turn it on and check that Photo and Video work in the Kodak menu.")
                    TimelineStep(4,2,"Remove the restore files","Reconnect USB-C after the check. You can also remove the files before starting to cancel the restore.",true)
                }
                Action(if(owner) "Clear without confirming" else if(canStart) "Cancel prepared restore" else "Remove restore files",Mark.Refresh,ready,Ink) { confirm=true }
            }
            phase==Phase.INTERRUPTED -> {
                Title("Finish clearing the restore")
                Copy("There’s no active restore file. Clear the remaining transfer record before trying again.")
                Action("Clear interrupted copy",Mark.Refresh,ready,Ink) { confirm=true }
            }
            else -> {
                Title("Check the restore files")
                Copy("The copy doesn’t match this phone’s record. Keep the camera connected. Nothing will be removed automatically.")
                Action("Check again",Mark.Refresh,ready,Ink,refresh)
            }
        }
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Title("Clear this restore?")},
        text={Copy("Only the files prepared by this phone will be removed. This cancels a restore that hasn’t started. It can’t reverse an installation.")},
        confirmButton={Button(enabled=ready,onClick={confirm=false;clear()}) { Text("Clear restore") }},
        dismissButton={TextButton(onClick={confirm=false}) { Text("Keep files") }})
}
