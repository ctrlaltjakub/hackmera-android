package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.FirstInstall.Phase
import computer.jakub.hackmera.camera.HardwareSupport

@Composable private fun InstallCheck(label:String,checked:Boolean,enabled:Boolean,change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked,enabled=enabled,role=Role.Checkbox,onValueChange=change)
        .heightIn(min=48.dp).padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Checkbox(checked,null,enabled=enabled)
        Copy(label)
    }
}

/** Only for a first install with unknown hardware. Verified refers to the v008 file. */
@Composable internal fun FirstInstallPlan(key:Any,ready:Boolean,verified:Boolean,owner:Boolean=false,start:(Boolean)->Unit) {
    val eligible=ready && verified
    var delay by remember(key,eligible,owner) { mutableStateOf(false) }
    var charged by remember(key,eligible,owner) { mutableStateOf(false) }
    var accepted by remember(key,eligible,owner) { mutableStateOf(false) }
    var confirming by remember(key,eligible,owner) { mutableStateOf(false) }
    fun reset() {
        confirming=false
        charged=false
        accepted=false
    }
    val canReview=eligible && charged && accepted
    Panel {
        SmallLabel(if(owner) "Supervised owner test" else "First installation only",MaterialTheme.colorScheme.error)
        Title(if(owner) "Reinstall on this test camera" else "Hardware unverified")
        if(owner) Copy("Your previous sensor and display check, software backup and restore record match this card. Kodak USB can’t confirm the camera itself. Never move this card to another camera for this test.")
        else {
            Copy("This version uses Kodak v008 and requires the ${HardwareSupport.PROFILE}. Standard USB can’t confirm these parts. The wrong version can disable Photo and Video.")
            Copy("Hackmera’s creator tested earlier versions on three cameras with this hardware. Android reinstallation worked on one restored camera. First installation on a factory camera is still untested.")
        }
        val step=if(verified) 2 else 1
        Column {
            TimelineStep(1,step,"Check the v008 file",
                if(verified) "The file matches the reference. Your camera may have shipped with different software."
                else "Get a verified copy of Kodak v008 on this phone first.")
            TimelineStep(2,step,"Back up the card",
                if(owner) "We’ll verify a fresh backup and keep your existing settings and simulations. Only the normal v008 installer will be prepared."
                else "Hackmera backs up your camera’s photos and videos to this phone and checks the backup before copying. It can’t back up the program inside this camera before installation.")
            TimelineStep(3,step,"Install on restart",
                "Installing the small loader that starts Hackmera from the card rewrites the camera’s software and resets its settings. Removing the card won’t undo it.",true)
        }
        HorizontalDivider()
        if(verified && !ready) Copy("Preparation is unavailable. Check the connection and wait for any other task to finish.")
        if(verified && !owner) {
            Choice("Allow muting the startup sound",
                if(delay) "The chime plays after Hackmera loads. Without a working Hackmera card, startup is silent."
                else "Off keeps the original startup sound. You can only choose this during installation.",
                delay,eligible) {
                reset()
                delay=it
            }
            HorizontalDivider()
        }
        InstallCheck(if(owner) "This is the same fully charged camera and card I restored to Kodak v008. I haven’t changed its software since."
            else "This camera still runs its original Kodak software. I fully charged it and selected its own card.",charged,eligible) { charged=it }
        InstallCheck("I accept the risk that this camera could stop working permanently with no way to recover it over USB.",accepted,eligible) { accepted=it }
        Action(if(owner) "Review reinstall" else "Review first installation",Mark.Warning,canReview) { confirming=true }
    }
    if(confirming && canReview) AlertDialog(
        onDismissRequest={ reset() },
        title={ Title(if(owner) "Reinstall on this same camera?" else "Prepare Hackmera for this unverified camera?") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Copy("Keep this app open and USB-C connected while Hackmera backs up the card and copies the v008 installer.")
                if(delay) Copy("You chose a delayed startup sound. This changes how the camera starts so you can mute the chime later in Settings.")
                Copy("On the next startup, the camera erases and rewrites its software, including the part that starts it. This resets settings. The card backup can’t restore a camera that won’t start.")
            }
        },
        confirmButton={ Button(onClick={
            if(confirming && charged && accepted && eligible) {
                reset()
                start(delay)
            }
        }) { Text("Back up & prepare install") } },
        dismissButton={ TextButton(onClick={ reset() }) { Text("Cancel") } }
    )
}

private const val UPGRADE_WAIT="If Upgrade is running, keep the camera powered until it reaches 100%. Leave it powered if it stalls."
private const val POWER_CYCLE="At 100%, hold Power for two seconds to turn the camera off. Turn it back on and wait for the menu."
private const val VERIFY_INSTALL="Reconnect USB-C even if this Software screen is still open. Allow USB access so Hackmera can check the camera and card."

@Composable internal fun FirstInstallStatus(
    phase:Phase, connected:Boolean, ready:Boolean, confirmed:Boolean,
    refresh:()->Unit, pick:()->Unit, canRemove:Boolean=false, writable:Boolean=true,
    failedStartup:Boolean=false, preserve:(()->Unit)?=null, loadedVersion:String?=null, owner:Boolean=false, clear:(Boolean)->Unit
) {
    val matching=connected && writable && (phase==Phase.READY || phase==Phase.INTERRUPTED || phase==Phase.RECHECK)
    val canFinish=matching && confirmed
    val canCancel=matching && !confirmed && canRemove && phase!=Phase.RECHECK
    val canResume=connected && writable && phase==Phase.CANCELLING && !confirmed && canRemove
    val canPreserve=matching && !confirmed && !canCancel && preserve!=null
    var recovery by remember(phase,connected,ready,canPreserve,failedStartup) { mutableStateOf(false) }
    var cancel by remember(phase,connected,ready,confirmed,writable,canRemove) { mutableStateOf(false) }
    Panel(background=if(canFinish) Mint else MaterialTheme.colorScheme.surface) {
        SmallLabel(if(owner) "Supervised reinstall" else "First installation")
        when {
            !connected -> {
                Title("Waiting for your camera")
                Copy("If the copy was interrupted, reconnect before starting the camera. $UPGRADE_WAIT")
                Copy(POWER_CYCLE)
                Copy(VERIFY_INSTALL)
                Action("Choose camera drive",Mark.Usb,ready,Ink,pick)
            }
            phase==Phase.OTHER_CARD -> {
                Title("Choose the original card")
                Copy("This drive doesn’t match the card you prepared. Reconnect the same camera with its original card inside.")
                Action("Choose camera drive",Mark.Usb,ready,Ink,pick)
            }
            phase==Phase.CHECK_FILES -> {
                Title("Installation files don’t match")
                Copy("Keep the camera connected. Don’t restart with this card or copy the installer again. $UPGRADE_WAIT")
                Copy("Hackmera can’t verify this copy. The files will stay in place.")
            }
            !writable -> {
                Title("Allow changes to the card")
                Copy("This drive is open for reading only. Choose the same camera drive and allow changes to finish or cancel.")
                Action("Choose camera drive",Mark.Usb,ready,Ink,pick)
            }
            phase==Phase.CANCELLING -> {
                Title("Cancellation interrupted")
                Copy("The installer and card module are gone. Keep USB-C connected to finish clearing the preparation files.")
                if(canResume) Action("Finish cancellation",Mark.Refresh,ready,Ink) { cancel=true }
                else {
                    Copy("Reconnect the same camera and card before continuing.")
                    Action("Check installation",Mark.Refresh,ready,Ink,refresh)
                }
            }
            canFinish -> {
                Title("Hackmera is running")
                Copy("The camera reports ${runningRelease(loadedVersion)} and the card matches. Finish to clear the installer while keeping Hackmera and your settings on the card.")
                Action("Finish installation",Mark.Check,ready,Ink) { clear(true) }
            }
            matching && !canCancel -> {
                Title(if(failedStartup) "Hackmera didn’t start" else "Check the camera after startup")
                if(failedStartup) Copy("The startup record says the camera stayed in its original mode. Hackmera can’t confirm the installation.")
                else if(phase==Phase.RECHECK) Copy("We need a fresh camera check. Keep USB-C connected. Don’t start another update.")
                else Copy("We can’t confirm whether the camera started the update. A missing startup record can also mean the camera couldn’t write to the card.")
                Copy(UPGRADE_WAIT)
                Copy("Don’t repeat the update. Keep the card inside, allow USB access and check again.")
                Action("Check installation",Mark.Refresh,ready,Ink,refresh)
                if(canPreserve) {
                    Copy("In USB drive mode, you can remove the installer if Upgrade never started or has finished. Your photos, Hackmera module and settings will stay on the card.")
                    TextButton(onClick={recovery=true},enabled=ready) { Text("Remove installer only") }
                }
            }
            canCancel -> {
                Title(if(phase==Phase.READY && ready) "Installer copied and verified" else "Installation unconfirmed")
                if(!ready) {
                    Copy("Keep USB-C connected until Android finishes. $UPGRADE_WAIT")
                } else if(phase==Phase.READY) {
                    Column {
                        TimelineStep(1,1,"Before the first startup",
                            "Keep Hackmera open and wait for Android to finish writing. Unplug USB-C and turn on the camera with the card inside.")
                        TimelineStep(2,1,"Wait for Upgrade","$UPGRADE_WAIT $POWER_CYCLE")
                        TimelineStep(3,1,"Check the installation",VERIFY_INSTALL,true)
                    }
                } else {
                    Copy("The copy may have been interrupted or the camera may already have used the installer. Don’t restart or copy it again. $UPGRADE_WAIT")
                    Copy("If Upgrade finished, allow USB access and check the installation.")
                }
                Copy("If you already installed Hackmera, keep the files and check the camera. Never cancel after installation.")
                Action("Check installation",Mark.Refresh,ready,Ink,refresh)
                TextButton(onClick={cancel=true},enabled=ready) { Text("Cancel before startup") }
            }
            else -> {
                Title("Installation status unavailable")
                Copy("Keep the camera connected. $UPGRADE_WAIT")
            }
        }
    }
    if(recovery && canPreserve && ready) AlertDialog(
        onDismissRequest={recovery=false},
        title={ Title("Is the camera in USB drive mode?") },
        text={ Copy("Only continue if Upgrade never started or finished at 100%. If it may still be running, leave the camera powered and keep the files. Removing the installer can’t undo an update.") },
        confirmButton={ Button(onClick={
            if(recovery && canPreserve && ready) {
                recovery=false
                preserve?.invoke()
            }
        }) { Text("Clear installer only") } },
        dismissButton={ TextButton(onClick={recovery=false}) { Text("Keep files") } }
    )
    if(cancel && (canCancel || canResume) && ready) AlertDialog(
        onDismissRequest={cancel=false},
        title={ Title(if(canResume) "Finish cancelling?" else "Cancel the prepared installation?") },
        text={ Copy(if(canResume) "Hackmera will check and remove any remaining setup files from this attempt and clear the record on this phone. Your photos and videos will stay on the card."
            else if(owner) "Only cancel before the first startup. The installer will be removed. The existing card module, settings and media will stay in place."
            else "Only remove these files if you haven’t started the camera with this card since preparation. Never do this if Upgrade started or Hackmera is already installed. This removes the prepared Hackmera files and settings from the card. It can’t undo an installation.") },
        confirmButton={ Button(onClick={
            if(cancel && (canCancel || canResume) && ready) {
                cancel=false
                clear(false)
            }
        }) { Text(if(canResume) "Finish cleanup" else "Remove prepared files") } },
        dismissButton={ TextButton(onClick={cancel=false}) { Text("Keep files") } }
    )
}
