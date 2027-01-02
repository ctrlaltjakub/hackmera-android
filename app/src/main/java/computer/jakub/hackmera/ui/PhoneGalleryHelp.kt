package computer.jakub.hackmera.ui

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.Hub

@Composable internal fun GooglePhotosHelp() {
    var open by rememberSaveable { mutableStateOf(false) }
    QuietButton(onClick={open=true},modifier=Modifier.fillMaxWidth()) {
        Glyph(Mark.Info,size=20)
        Spacer(Modifier.width(10.dp))
        Text("How to show photos in Google Photos",Modifier.weight(1f))
    }
    if(!open) return
    AlertDialog(onDismissRequest={open=false},title={Title("Find photos in Google Photos")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("Find the folder",style=MaterialTheme.typography.titleSmall)
            if(Build.VERSION.SDK_INT>=29)
                Copy("In Google Photos, go to Collections → On this device → Hackmera. JPEGs and videos appear there automatically.")
            else Copy("After saving a gallery copy, open Google Photos → Collections → On this device and choose the folder you saved it in.")
            Text("Show photos on the timeline",style=MaterialTheme.typography.titleSmall)
            Copy("1. Tap your profile picture → Photos settings → Preferences → Photos view.")
            Copy("2. Turn on Show content from other apps. To include local photos, turn off Only show backed up content.")
            Copy("3. Under Customize by app, choose Hackmera → Show all if listed.")
            Copy("Can’t find those controls? Open a photo stack and tap ⋮ next to the thumbnails → Manage settings.")
            Copy("Look under the date the photo was taken. These controls don’t turn on cloud backup.")
            Text("If a date still looks wrong",style=MaterialTheme.typography.titleSmall)
            Copy("Google Photos groups shots taken before 04:00 with the previous day. An older backup can also show the import date.")
            Copy("Check the shot time in Hackmera. For a backed-up photo, swipe up in Google Photos, tap the pencil beside the date, correct it and tap Save.")
        }},
        confirmButton={Button(onClick={open=false}) { Text("Got it") }})
}

@Composable internal fun OldRawCopies(hub:Hub) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    QuietButton(onClick={confirm=true},enabled=hub.busy==null) {
        Text("Remove old RAW copies")
    }
    if(!confirm) return
    AlertDialog(onDismissRequest={confirm=false},title={Title("Keep RAW files only in Hackmera?")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Copy("Older versions could add RAW files to your phone gallery. Hackmera will remove only its own copies that exactly match originals still in the app.")
            Copy("Back up important originals before uninstalling Hackmera. Copies already backed up online may still appear in Google Photos.")
        }},
        confirmButton={Button(enabled=hub.busy==null,onClick={confirm=false;hub.removeOldRawCopies()}) {
            Text("Remove copies")
        }},dismissButton={TextButton(onClick={confirm=false}) { Text("Cancel") }})
}
