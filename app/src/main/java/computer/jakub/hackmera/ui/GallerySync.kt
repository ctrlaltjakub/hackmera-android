package computer.jakub.hackmera.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.media.GalleryFailure
import computer.jakub.hackmera.media.Item
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable internal fun GallerySyncDialog(hub:Hub) {
    if(!hub.showGalleryFailures || hub.galleryFailures.isEmpty()) return
    val failures=hub.galleryFailures
    val ready=hub.galleryPublic && hub.busy==null
    val list=rememberLazyListState()
    var separate by remember(failures) { mutableStateOf<GalleryFailure?>(null) }
    val selected=separate
    val close={ hub.showGalleryFailures=false }
    if(selected!=null) {
        AlertDialog(onDismissRequest={separate=null},title={Title("Save a separate copy?")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                SyncFile(hub,selected.item)
                Copy(if(selected.inTrash) "The old copy will stay in Trash. Future changes will sync to the new copy."
                    else "Hackmera will leave the existing gallery copy untouched. Future changes will sync to the new copy.")
                if(hub.isNsfw(selected.item)==true)
                    Copy(if(selected.item.type==MediaType.VIDEO)"This video is marked NSFW." else "This photo is marked NSFW.")
                Copy("Other apps may see the new copy and back it up online.")
            }},
            confirmButton={Button(enabled=ready && hub.canPublish(selected.item),onClick={
                separate=null
                close()
                hub.saveSeparateGalleryCopy(selected)
            }) { Text("Save copy") }},
            dismissButton={TextButton(onClick={separate=null}) { Text("Cancel") }})
        return
    }

    AlertDialog(onDismissRequest=close,title={Title("Phone gallery sync")},
        text={LazyColumn(Modifier.fillMaxWidth().heightIn(max=450.dp),state=list) {
            if(failures.size>1) item { Copy("${failures.size} files need attention.",Modifier.padding(bottom=12.dp)) }
            itemsIndexed(failures,key={_,failure->failure.item.key}) { index,failure ->
                if(index>0) HorizontalDivider(Modifier.padding(vertical=16.dp))
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    SyncFile(hub,failure.item)
                    Text(failure.reason,fontWeight=FontWeight.SemiBold)
                    Copy(failure.remedy)
                    if(failure.inTrash) QuietButton(onClick={
                        close()
                        hub.keepGalleryCopyInTrash(failure)
                    },enabled=ready) { Text("Keep in Trash") }
                    if(failure.canSaveSeparate) QuietButton(onClick={separate=failure},
                        enabled=ready && hub.canPublish(failure.item)) { Text("Save separate copy") }
                }
            }
        }},
        confirmButton={Button(enabled=ready,onClick={
            close()
            hub.retryGalleryFailures()
        }) { Text(if(failures.size==1) "Retry" else "Retry ${failures.size} files") }},
        dismissButton={TextButton(onClick=close) { Text("Close") }})
}

@Composable private fun SyncFile(hub:Hub,item:Item) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment=Alignment.Center) {
            // Permission to share marked files never grants permission to show a preview here.
            if(hub.isNsfw(item)!=false) Glyph(Mark.Hidden,"Preview hidden")
            else {
                val bitmap=image(item,true,viewModel<PhoneThumbnails>().previews)?.bitmap
                if(bitmap!=null) Image(bitmap.asImageBitmap(),"Preview of "+item.file.name,
                    Modifier.fillMaxSize().rotate(90f*hub.rotation(item.rotationKey)),contentScale=ContentScale.Crop)
                else Glyph(if(item.type==MediaType.VIDEO) Mark.Play else Mark.Photos)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(item.file.name,fontWeight=FontWeight.Bold)
            if(item.file.modified>0) {
                val time=Instant.ofEpochMilli(item.file.modified).atZone(ZoneId.systemDefault())
                Text(time.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))+" · "+
                    time.format(DateTimeFormatter.ofPattern("HH:mm")),
                    style=MaterialTheme.typography.bodySmall)
            }
            Text(sizeLabel(item.file.size),style=MaterialTheme.typography.bodySmall)
        }
    }
}
