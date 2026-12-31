package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.LEGACY_RAW_LENGTH
import computer.jakub.hackmera.media.MediaDeletion

internal data class RemovalSummary(
    val names:List<String>,val bytes:Long,val inferred:Boolean,val paired:Boolean,
    val contents:List<String> = emptyList()
) {
    val count get()=if(names.size==1) "1 file" else "${names.size} files"
}

internal fun MediaDeletion.summary(pairs:Map<String,Item>):RemovalSummary {
    val hashes=digests
    return RemovalSummary(items.map { it.file.name },bytes,
        hasInferredPairs || items.any { it.file.size==LEGACY_RAW_LENGTH && it.key in pairs },
        items.any { it.key in pairs },items.map { hashes.getValue(it.key) })
}

private enum class Location(val label:String) {
    PHONE("Phone only"), CAMERA("Camera only"), BOTH("Both")
}

@Composable private fun Files(summary:RemovalSummary,place:String="") {
    Text("$place${summary.count} · ${sizeLabel(summary.bytes)}",fontWeight=FontWeight.Bold)
    Copy(summary.names.take(4).joinToString("\n")+
        if(summary.names.size>4)"\n+ ${summary.names.size-4} more" else "")
}

/** When more than one device holds a verified copy, never preselect a
 * location. RAW-only plans and partially matched selections stay independent. */
@Composable internal fun GalleryRemovalDialog(
    phone:RemovalSummary?,camera:RemovalSummary?,rawOnly:Boolean,enabled:Boolean,
    canRemoveOnCard:Boolean,dismiss:()->Unit,syncGallery:Boolean=false,remove:(Boolean,Boolean)->Unit
) {
    val choice=phone!=null && camera!=null
    var location by remember(phone,camera) {
        mutableStateOf(when {
            choice -> null
            camera!=null -> Location.CAMERA
            else -> Location.PHONE
        })
    }
    val removePhone=location==Location.PHONE || location==Location.BOTH
    val removeCamera=location==Location.CAMERA || location==Location.BOTH
    val title=when {
        rawOnly -> "Delete RAW only?"
        choice -> "Delete from where?"
        camera!=null -> "Delete from camera?"
        else -> "Delete from Hackmera?"
    }
    AlertDialog(onDismissRequest=dismiss,title={Title(title)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(phone!=null && camera!=null) {
                if(phone.names==camera.names && phone.bytes==camera.bytes && phone.contents==camera.contents) {
                    Files(phone,"On each device · ")
                } else {
                    Files(phone,"Phone · ")
                    Files(camera,"Camera · ")
                    Copy("These lists differ. Check which originals will be removed on each device.")
                }
            } else Files(phone ?: checkNotNull(camera))
            if(rawOnly) Copy("Your JPEG photos stay in place.")
            else if(phone?.inferred==true || camera?.inferred==true)
                Copy("Older shots have no shared photo ID. Hackmera paired JPEG and RAW by file number and camera settings. A reused number can link different shots. Check both files before deleting.")
            else if(phone?.paired==true || camera?.paired==true) Copy("Includes the JPEG and RAW where both are listed.")
            if(choice) {
                Column(Modifier.selectableGroup()) {
                    for(option in Location.entries) {
                        val allowed=option==Location.PHONE || canRemoveOnCard
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).selectable(
                            selected=location==option,enabled=allowed,role=Role.RadioButton,
                            onClick={ location=option }
                        ),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected=location==option,enabled=allowed,onClick=null)
                            Text(option.label)
                        }
                    }
                }
            }
            if(removeCamera) Copy(if(removePhone) "Camera files are permanently deleted."
                else "Camera files are permanently deleted. Phone copies stay intact.")
            if(removePhone) Copy("Private copies move to Recently deleted for 30 days. "+
                if(syncGallery && !rawOnly) "Hackmera also removes its unchanged synced copies from the phone gallery."
                else "Shared copies stay intact.")
        }
    },confirmButton={
        Button(enabled=enabled && location!=null && (!removeCamera || canRemoveOnCard),
            colors=ButtonDefaults.buttonColors(containerColor=Berry,contentColor=Paper),
            onClick={remove(removePhone,removeCamera)}) {
            Text(if(rawOnly)"Delete RAW only" else "Delete",fontWeight=FontWeight.Bold)
        }
    },dismissButton={TextButton(onClick=dismiss) { Text("Cancel") }})
}
