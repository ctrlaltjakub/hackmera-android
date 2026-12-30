package computer.jakub.hackmera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.*
import java.text.DateFormat
import java.util.Date

@Composable fun TimelineStep(index:Int,current:Int,title:String,hint:String,final:Boolean=false,actions:@Composable ColumnScope.()->Unit={}) {
    val past=index<current
    val active=index==current
    val color=when { past->Mint; active->Gold; else->Lilac }
    val state=when { past->"Done";active->"Current step";else->"Later" }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.size(32.dp).background(color,CircleShape),contentAlignment=Alignment.Center) {
                Text(if(past) "✓" else index.toString(),color=Ink,fontWeight=FontWeight.Bold,
                    modifier=Modifier.semantics { contentDescription="Step $index, $state" })
            }
            if(!final) Box(Modifier.width(2.dp).weight(1f).background(Lilac))
        }
        Column(Modifier.weight(1f).padding(top=3.dp,bottom=if(final) 0.dp else 18.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(title,fontWeight=FontWeight.Bold)
            if(hint.isNotBlank()) Copy(hint)
            actions()
        }
    }
}

@Composable internal fun StartCheck(hub:CameraUi,card:Card,forRestore:Boolean=false,forUpdate:Boolean=false) {
    var open by remember(card) { mutableStateOf(false) }
    var consent by remember(card,open) { mutableStateOf(false) }
    var backup by remember(card,open) { mutableStateOf(true) }
    val recent=hub.recentCheck
    if(recent!=null && !hub.matchingCheck) {
        SmallLabel("Last check on this card · "+DateFormat.getDateInstance().format(Date(recent.date)),MaterialTheme.colorScheme.secondary)
        Copy(recent.detail)
        if(hub.installedProgram!=null) Copy("Two reads of the installed software matched.")
    }
    if(hub.live.identityMode || hub.installPending || hub.transferPending || hub.restorePending || hub.otherSoftware!=null || !LegacyChecks.supported(card) ||
        hub.live.hardware==HardwareMatch.UNSUPPORTED) return
    Action(if(recent==null) "Check camera hardware" else "Run another check", Mark.Camera,
        hub.busy==null && hub.pendingCheck==null && hub.cardWriteWarning==null, Ink) { open=true }
    if(!open) return
    AlertDialog(
        onDismissRequest={ open=false },
        title={Title("One camera startup")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Copy("Hackmera will check the sensor and display on the next startup. One temporary file replaces your usual card module. We keep a copy on the phone and on the card.")
                if(forRestore || forUpdate) Copy("We’ll save two matching reads of the installed software in a private ZIP. The file may include internal photos.")
                else Choice("Back up installed software",
                    "Save a verified private ZIP of the chip as it is today. It may contain internal photos and earlier modifications.",
                    backup) { backup=it }
                Copy("After you reconnect, we’ll verify the results and put your usual file back. No firmware update is installed.")
                HorizontalDivider()
                Text("Before you start",fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.error)
                Copy("Use the card you normally use with this working camera. Keep a separate copy of your photos. Interrupting a transfer can damage files. Tested on one camera.")
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(checked=consent,onCheckedChange={consent=it},modifier=Modifier.semantics {
                        contentDescription="Confirm Photo works and accept the card check"
                    })
                    Copy("Photo mode works on this camera. I accept the risk and agree to the temporary card changes.")
                }
            }
        },
        confirmButton={Button(enabled=consent && hub.busy==null && hub.cardWriteWarning==null,onClick={
            hub.restoreGuide=forRestore
            hub.beginCheck(card,forRestore || forUpdate || backup,consent)
            open=false
        }) { Text("Prepare check") }},
        dismissButton={TextButton(onClick={open=false}){Text("Cancel")}}
    )
}

@Composable internal fun CheckInProgress(hub:CameraUi,pick:()->Unit) {
    val session=hub.pendingCheck ?: return
    var exit by remember { mutableStateOf(false) }
    val connected=hub.card!=null
    val staged=hub.prepared
    val available=hub.busy==null
    Panel {
        SmallLabel(if(session.withBackup) "Hardware check & backup" else "Hardware check",MaterialTheme.colorScheme.secondary)
        Title(when { !connected->"Waiting for your Charmera";staged->"Ready for one startup";else->"Finish the interrupted check" })
        val step=if(!connected) 3 else if(staged) 2 else 1
        Column {
            TimelineStep(1,step,"Prepare the card",
                if(staged) "Your usual Hackmera file is safe on the phone and card." else "Reconnect the same drive to check the files before continuing.")
            TimelineStep(2,step,"Turn on the camera",
                "Disconnect USB-C once the copy finishes. Leave the card in. Hold Power until the logo appears, then release. Wait for the main menu before plugging back in. The logo can stay on screen during backup.")
            TimelineStep(3,step,"Plug it back in",
                "Hackmera checks the results and automatically puts your usual files back.",true)
        }
        if(!connected) {
            if(hub.saved!=null) Action("Reconnect",Mark.Usb,available,Ink,hub::reconnect)
            TextButton(onClick=pick,enabled=available) { Text("Choose camera drive") }
        } else {
            Action("Check for results",Mark.Refresh,available,Ink,hub::refresh)
            TextButton(onClick={exit=true},enabled=available){Text("Cancel and put my files back")}
        }
    }
    if(exit) AlertDialog(onDismissRequest={exit=false},title={Title("End the check?")},
        text={Copy("We’ll restore your usual Hackmera file and keep any results that can be verified. Leave USB-C connected until this finishes.")},
        confirmButton={Button(onClick={exit=false;hub.cancelCheck()}){ Text("Restore my files") }},
        dismissButton={TextButton(onClick={exit=false}){Text("Continue check")}})
}
