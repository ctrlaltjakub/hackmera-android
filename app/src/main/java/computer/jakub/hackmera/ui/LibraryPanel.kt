package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.MainActivity

@Composable internal fun LibraryPanel(hub:Hub,intro:Boolean=false) {
    val host=LocalActivity.current as? MainActivity ?: return
    val library=hub.phoneLibrary
    if(intro && (library.dismissed || library.linked) && library.problem==null) return
    var disconnect by remember { mutableStateOf(false) }
    Panel {
        Title(if(intro) "Keep your library" else "Saved library")
        val error=library.problem
        when {
            error!=null -> Copy(error)
            library.linked -> {
                Copy("Documents/Hackmera")
                Copy(when {
                    library.working -> library.status
                    library.waiting -> "Changes waiting to save…"
                    else -> library.status.ifBlank { "Checking saved library…" }
                })
            }
            else -> {
                Copy("Keep photos, videos, RAW files, film simulations and backups after uninstalling. If you’re reinstalling, open the same folder to restore them.")
                Copy("Choose Documents or Documents/Hackmera on this phone. The extra copy is hidden from photo galleries but anyone with file access can read it.")
            }
        }
        if(library.working) LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        if(!library.linked || error!=null) {
            Action(if(library.linked) "Reconnect folder" else "Set up or restore",Mark.Save,
                enabled=library.available,click=host::chooseLibrary)
            if(intro && !library.linked) QuietButton(onClick=library::dismiss,
                modifier=Modifier.fillMaxWidth()) { Text("Not now") }
        }
        if(library.linked && !intro) {
            Copy("Let saving finish before uninstalling. After reinstalling, open the same folder to recover your library.")
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                QuietButton(onClick=library::requestSave,enabled=library.available && !library.waiting,
                    modifier=Modifier.weight(1f)) { Text("Save now") }
                QuietButton(onClick={disconnect=true},enabled=library.available && !library.waiting,
                    modifier=Modifier.weight(1f)) { Text("Stop saving") }
            }
        }
    }
    if(disconnect) AlertDialog(onDismissRequest={disconnect=false},
        title={Title("Stop saving your library?")},
        text={Copy("Your last save stays in Documents/Hackmera. If you resume saving on this installation, any changes you made, including deletions, will sync to the folder.")},
        confirmButton={Button(onClick={disconnect=false;library.stopSaving()},enabled=library.available && !library.waiting) { Text("Stop saving") }},
        dismissButton={TextButton(onClick={disconnect=false}) { Text("Cancel") }})
}
