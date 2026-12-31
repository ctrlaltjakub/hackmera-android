package computer.jakub.hackmera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.update.AppUpdateState

@Composable internal fun SettingsIcon(state:AppUpdateState,label:String?=null) {
    val update=!state.development && state.available!=null
    BadgedBox(
        modifier=Modifier.semantics { if(update) stateDescription="App update available" },
        badge={
            if(update) Box(Modifier.size(11.dp).background(Gold,CircleShape).border(1.5.dp,Ink,CircleShape))
        }
    ) { Glyph(Mark.Tune,label,size=24) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun AppUpdatePanel(
    state:AppUpdateState,blocked:String?,check:()->Unit,update:()->Unit,dismissError:()->Unit
) {
    val release=state.available?.takeUnless { state.development }
    Panel(background=if(release!=null) Gold else MaterialTheme.colorScheme.surface) {
        if(state.development) {
            Title("Development build · ${state.installed}")
            Copy("Public releases use a different signature. Update with a matching development build.")
            return@Panel
        }
        if(release==null) {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Column(Modifier.align(Alignment.CenterVertically).padding(end=8.dp)) {
                    Title("App updates")
                    Text(state.installed,style=MaterialTheme.typography.bodyMedium)
                }
                if(!state.checking) QuietButton(onClick=check) {
                    Text(if(state.error==null) "Check now" else "Try again")
                }
            }
            if(state.checking) ConnectionProgress("Checking for updates…")
            else if(state.checked && state.error==null) {
                Text("Hackmera is up to date.",Modifier.semantics { liveRegion=LiveRegionMode.Polite },
                    style=MaterialTheme.typography.bodyMedium)
            }
        } else {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Title("App update available")
                    Copy("${state.installed} → ${release.version}")
                }
                GlyphButton(Mark.Refresh,"Check for app updates",enabled=!state.busy,click=check)
            }
            if(release.notes.isNotBlank()) {
                var expanded by rememberSaveable(release.version) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable(role=Role.Button) { expanded=!expanded }
                    .semantics { stateDescription=if(expanded) "Expanded" else "Collapsed" }
                    .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("What’s new",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                    Text(sizeLabel(release.size),style=MaterialTheme.typography.bodyMedium)
                    Glyph(if(expanded) Mark.Down else Mark.Right,size=18)
                }
                if(expanded) Copy(release.notes)
            }
        }
        val error=state.error
        if(error!=null) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Copy(error,Modifier.weight(1f).semantics { liveRegion=LiveRegionMode.Polite })
            GlyphButton(Mark.Close,"Dismiss update message",click=dismissError)
        }
        if(release!=null) {
            val progress=state.progress
            when {
                state.checking -> ConnectionProgress("Checking for updates…")
                state.installing -> ConnectionProgress("Confirm the update in Android…")
                state.waitingForPermission -> ConnectionProgress("Allow installs from Hackmera, then return here.")
                progress!=null -> {
                    if(progress>=100) ConnectionProgress("Verifying update…")
                    else {
                        Copy("Downloading update · $progress%")
                        LinearProgressIndicator(progress={progress/100f},modifier=Modifier.fillMaxWidth(),
                            color=Ink,trackColor=Ink.copy(alpha=.2f))
                    }
                }
                else -> {
                    if(blocked!=null && blocked!=error) Copy(blocked)
                    else if(error==null) Text("If Android asks, allow installs from Hackmera, then return here.",
                        style=MaterialTheme.typography.bodyMedium)
                    Action("Update Hackmera",Mark.Save,enabled=blocked==null,fill=Ink,click=update)
                }
            }
        }
    }
}
