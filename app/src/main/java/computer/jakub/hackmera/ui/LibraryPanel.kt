package computer.jakub.hackmera.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.LibraryStep
import computer.jakub.hackmera.MainActivity

@Composable private fun LibrarySetup(hub:Hub) {
    val host=LocalActivity.current as? MainActivity ?: return
    val library=hub.phoneLibrary
    val step=library.step
    if(library.restoring || library.working) {
        Copy(library.status.ifBlank { "Checking saved library…" })
        LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        return
    }
    library.problem?.let { Copy(it) }
    val directory=step.directory
    val button=if(directory!=null) {
        val parent=directory.substringBefore('/')
        if(hub.galleryPublic) SmallLabel("Folder ${step.ordinal+1} of 3")
        Copy(when(step) {
            LibraryStep.DOCUMENTS -> "Before syncing, open the folder for your backups, RAW files and films. Hackmera checks for earlier files first. Anyone with folder access can read private files."
            LibraryStep.PICTURES -> "Connect your photos so Hackmera can reuse existing JPEGs and keep deletions in sync with your phone gallery."
            else -> "Connect your videos so Hackmera can find existing copies before importing from the camera."
        })
        Copy("On your phone, select $directory or $parent. Tap Use this folder, then Allow.")
        "Open $parent"
    } else {
        if(library.problem==null) Copy("Check for earlier photos, videos and backups before syncing.")
        if(step==LibraryStep.READY) "Reconnect library" else "Check library"
    }
    Action(button,Mark.Save,enabled=library.available,click=host::chooseLibrary)
}

@Composable internal fun LibrarySetupDialog(hub:Hub) {
    val library=hub.phoneLibrary
    val close={ library.showSetup=false }
    AlertDialog(
        onDismissRequest=close,
        title={ Title("Set up your phone library") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                LibrarySetup(hub)
            }
        },
        confirmButton={ TextButton(onClick=close) { Text("Close") } }
    )
}

@Composable internal fun LibraryPanel(hub:Hub,intro:Boolean=false) {
    if(LocalActivity.current !is MainActivity) return
    val library=hub.phoneLibrary
    val setup=!library.ready || library.problem!=null
    if(intro && !setup) return
    Panel {
        Title(if(!library.ready) "Set up your phone library" else "Saved library")
        if(setup) LibrarySetup(hub)
        else {
            Copy("Documents/Hackmera")
            Copy(when {
                library.working -> library.status
                library.waiting -> "Changes waiting to save…"
                else -> library.status.ifBlank { "Checking saved library…" }
            })
            if(library.working) LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            Copy("Keep this folder. After reinstalling, open it again to recover your files.")
            QuietButton(onClick=library::requestSave,enabled=library.available && !library.waiting,
                modifier=Modifier.fillMaxWidth()) { Text("Save now") }
        }
    }
}
