package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.camera.type
import computer.jakub.hackmera.media.MediaDeletion

internal data class RemovalSummary(val files:List<Entry>,val contents:List<String> = emptyList()) {
    val names=files.map { it.name }
    private val counts=files.groupingBy { checkNotNull(it.type) }.eachCount()
    val includesGalleryMedia=MediaType.PHOTO in counts || MediaType.VIDEO in counts
    val description=MediaType.entries.mapNotNull { type ->
        val n=counts[type] ?: return@mapNotNull null
        when(type) {
            MediaType.PHOTO -> if(n==1) "1 JPEG" else "$n JPEGs"
            MediaType.RAW -> "$n RAW"
            MediaType.VIDEO -> if(n==1) "1 video" else "$n videos"
        }
    }.joinToString(" · ")
}

internal fun MediaDeletion.summary():RemovalSummary {
    val hashes=digests
    return RemovalSummary(items.map { it.file },items.map { hashes.getValue(it.key) })
}

private enum class Location(val label:String) {
    PHONE("Phone only"), CAMERA("Camera only"), BOTH("Both")
}

@Composable private fun Files(summary:RemovalSummary) {
    Text(summary.description,style=MaterialTheme.typography.bodyMedium)
    if(summary.names.size<=3) Text(summary.names.joinToString(" · "),
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

/** When more than one device holds a verified copy, never preselect a
 * location. RAW-only plans and partially matched selections stay independent. */
@Composable internal fun GalleryRemovalDialog(
    phone:RemovalSummary?,camera:RemovalSummary?,rawOnly:Boolean,enabled:Boolean,
    canRemoveOnCard:Boolean,dismiss:()->Unit,syncGallery:Boolean=false,
    companionLabel:String?=null,include:Boolean=false,changeInclude:(Boolean)->Unit={},
    remove:(Boolean,Boolean)->Unit
) {
    val choice=phone!=null && camera!=null
    var location by remember(phone!=null,camera!=null,rawOnly) {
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
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(phone!=null && camera!=null) {
                val sameNames=phone.names==camera.names
                val same=phone===camera || sameNames && phone.contents.isNotEmpty() && phone.contents==camera.contents
                if(same) Files(phone)
                else if(sameNames) Copy("Same names, different files.")
                Column(Modifier.selectableGroup()) {
                    for(option in Location.entries) {
                        val allowed=option==Location.PHONE || canRemoveOnCard
                        Row(Modifier.fillMaxWidth().selectable(
                            selected=location==option,enabled=allowed,role=Role.RadioButton,
                            onClick={ location=option }
                        ).heightIn(min=48.dp).padding(vertical=6.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected=location==option,enabled=allowed,onClick=null)
                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                Text(option.label,fontWeight=FontWeight.SemiBold)
                                if(!same && option==Location.PHONE) Files(phone)
                                if(!same && option==Location.CAMERA) Files(camera)
                            }
                        }
                    }
                }
            } else Files(phone ?: checkNotNull(camera))
            if(companionLabel!=null) {
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                    .toggleable(value=include,enabled=enabled,role=Role.Checkbox,onValueChange=changeInclude),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Checkbox(checked=include,onCheckedChange=null,enabled=enabled)
                    Text(companionLabel)
                }
            }
            if(rawOnly) Copy("Your JPEG photos stay in place.")
            if(removeCamera) Text("Camera deletion is permanent.",fontWeight=FontWeight.SemiBold,
                color=MaterialTheme.colorScheme.error)
            if(removePhone) Copy(if(syncGallery && phone?.includesGalleryMedia==true)
                "Also removes linked phone gallery files. Restore in Hackmera for 30 days."
                else "Phone files go to Recently deleted for 30 days.")
        }
    },confirmButton={
        Button(enabled=enabled && location!=null && (!removeCamera || canRemoveOnCard),
            colors=ButtonDefaults.buttonColors(containerColor=Berry,contentColor=Paper),
            onClick={remove(removePhone,removeCamera)}) {
            Text(if(rawOnly)"Delete RAW only" else "Delete",fontWeight=FontWeight.Bold)
        }
    },dismissButton={TextButton(onClick=dismiss) { Text("Cancel") }})
}
