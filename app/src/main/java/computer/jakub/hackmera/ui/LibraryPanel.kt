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
                Copy("Choose Documents or Documents/Hackmera. Private files stay out of your gallery. Anyone with folder access can read them.")
            }
        }
        if(library.working) LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        if(!library.linked || error!=null) {
            Action(library.needed?.let { "Open $it" } ?: if(library.linked) "Reconnect folder" else "Set up or restore",Mark.Save,
                enabled=library.available,click=host::chooseLibrary)
            if(intro && !library.linked) QuietButton(onClick=library::dismiss,
                modifier=Modifier.fillMaxWidth()) { Text("Not now") }
        }
        if(library.linked && !intro) {
            Copy("This folder holds your library. Keep it on your phone. After reinstalling, open it again to recover your files.")
            QuietButton(onClick=library::requestSave,enabled=library.available && !library.waiting,
                modifier=Modifier.fillMaxWidth()) { Text("Save now") }
        }
    }
}
