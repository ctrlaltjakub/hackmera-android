package computer.jakub.hackmera.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import computer.jakub.hackmera.camera.OriginalProgram
import computer.jakub.hackmera.camera.OriginalStore
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.Hub

@Composable internal fun OriginalSource(hub:CameraUi,restoring:Boolean) {
    if(hub.device!=null) OriginalSource(hub.device,restoring)
    else {
        val demo=checkNotNull(hub.sample)
        OriginalPanel(restoring,demo.originalReady,if(demo.downloading) demo.work?.label else null,
            demo.downloadError,hub.busy==null,
            { demo.start(PreviewWork.DOWNLOAD) },{ demo.filePicker=true },{ demo.originalReady=false })
    }
}

@Composable internal fun OriginalSource(hub: Hub, restoring: Boolean) {
    val files=hub.originalFiles
    val chooser=rememberLauncherForActivityResult(OpenDocument()) { it?.let(files::choose) }
    OriginalPanel(restoring,files.ready,files.operation,files.error,hub.busy==null,
        files::download, {
            runCatching { chooser.launch(arrayOf("*/*")) }
                .onFailure { hub.problem="Android couldn’t open the file picker. Check that the Files app is enabled." }
        },files::remove)
}

@Composable internal fun OriginalPanel(
    restoring:Boolean, verified:Boolean, operation:String?, error:String?, enabled:Boolean,
    download:()->Unit, choose:()->Unit, remove:()->Unit
) {
    Panel(background=if(verified) Mint else MaterialTheme.colorScheme.surface) {
        SmallLabel("On this phone")
        Title(if(verified) "Verified Kodak v008" else "Get the original software")
        if(operation!=null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Copy(operation,Modifier.semantics { liveRegion=LiveRegionMode.Polite })
            return@Panel
        }
        if(error!=null) Text(error,color=MaterialTheme.colorScheme.error,modifier=Modifier.semantics { liveRegion=LiveRegionMode.Polite })
        if(verified) {
            Copy("This copy matches the v008 reference. Your camera is unchanged. We’ll check the file again before use.")
            QuietButton(onClick=remove,enabled=enabled) { Text("Remove copy from phone" ) }
        } else {
            Copy(if(restoring) "Restore uses a clean copy of Kodak v008. It can differ from the version your camera shipped with."
                else "Hackmera needs a clean copy of Kodak v008. It adds features to a separate copy on this phone.")
            Copy("Download 1.5 MB from a community archive on GitHub or choose your original .bin file or full chip backup. Verification stays on this phone. No camera data is sent.")
            Action("Download from GitHub",Mark.Save,enabled,Ink,download)
            OutlinedButton(onClick=choose,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) {
                Text("Use my original file")
            }
        }
        ReferenceDetails()
    }
}

@Composable private fun ReferenceDetails() {
    var expanded by remember { mutableStateOf(false) }
    QuietButton(onClick={ expanded=!expanded }) {
        Text(if(expanded) "Hide file details" else "Source and file details" )
    }
    if(expanded) {
        Copy("The GitHub archive is independent of Kodak. It preserves a copy read from one Charmera. Your camera may have shipped with different software.")
        Copy("We compare the program’s SHA-256 fingerprint with the reference below. From a 2 MiB chip backup we keep only the program, leaving out personal settings and photos.")
        SmallLabel("Expected SHA-256")
        SelectionContainer { Copy(OriginalProgram.DIGEST) }
        val handler=LocalUriHandler.current
        var sourceText by remember { mutableStateOf(false) }
        QuietButton(onClick={
            sourceText=runCatching { handler.openUri(OriginalStore.SOURCE) }.isFailure
        }) { Text("View the GitHub source" ) }
        if(sourceText) SelectionContainer { Copy(OriginalStore.SOURCE) }
    }
}

@Composable internal fun OtherSoftwareNotice(warning:String,hasInstaller:Boolean,previous:Boolean=false) {
    Panel(background=Gold) {
        Title(if(previous) "Previous software check" else "Possible camera modification")
        Copy(warning)
        if(hasInstaller) Copy("An update file is already on this card. Keep the camera connected while you check it. Starting the camera could run that update.")
        if(!previous) {
            Copy("Back up the card first. The ZIP keeps recognized settings files with your media. If you know the modification, check its recovery instructions. Deleting files can leave modified software in the camera.")
            Copy("Verifying v008 only checks the file on this phone. Don’t copy it to the card by hand or install over an unknown program.")
        }
    }
}
