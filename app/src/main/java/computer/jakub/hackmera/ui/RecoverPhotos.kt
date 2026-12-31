package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.media.DeletedOriginal

private fun deletedTime(ms:Long):String {
    val date=java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    return date.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm:ss"))
}

private fun DeletedOriginal.dates():String=buildString {
    if(item.file.modified>0) appendLine("File · "+deletedTime(item.file.modified))
    append("Deleted · "+deletedTime(deletedAt))
}

@Composable internal fun RecentlyDeleted(hub:Hub) {
    val entries=hub.deleted
    var open by rememberSaveable { mutableStateOf(false) }
    var erase by remember(entries) { mutableStateOf(emptyList<DeletedOriginal>()) }
    if(entries.isEmpty()) {
        LaunchedEffect(Unit) { open=false }
        return
    }
    val ready=hub.busy==null
    LineAction(Mark.Undo,"Recently deleted · ${entries.size}") { open=true }
    if(!open)return
    if(erase.isNotEmpty()) {
        AlertDialog(onDismissRequest={erase=emptyList()},
            title={Title("Delete permanently?")},
            text={Column(Modifier.verticalScroll(rememberScrollState())) {
                Copy("Remove "+(erase.singleOrNull()?.item?.file?.name ?: "all ${erase.size} files")+
                    " from Hackmera on this phone. You can’t undo this. Camera and shared copies stay unchanged.")
                erase.singleOrNull()?.let { Copy(it.dates()) }
            }},
            confirmButton={Button(enabled=ready,onClick={hub.purge(erase);erase=emptyList()},
                colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)) {
                Text("Delete forever")
            }},
            dismissButton={TextButton(onClick={erase=emptyList()}) { Text("Cancel") }})
        return
    }
    AlertDialog(onDismissRequest={open=false},title={Title("Recently deleted")},
        text={LazyColumn(Modifier.heightIn(max=450.dp)) {
            item {
                Copy("Phone originals stay here for 30 days. Restore a file or delete it now to free space.")
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={hub.recover(entries)},enabled=ready) { Text("Restore all") }
                    TextButton(onClick={erase=entries},enabled=ready) { Text("Empty") }
                }
            }
            items(entries,key={it.id}) { entry ->
                val item=entry.item
                val days=((entry.expiresAt-System.currentTimeMillis()+86_399_999L)/86_400_000L).coerceIn(1,30)
                HorizontalDivider()
                Row(Modifier.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.file.name)
                        Text(entry.dates(),style=MaterialTheme.typography.bodySmall)
                        Text(sizeLabel(item.file.size)+" · $days "+(if(days==1L)"day" else "days")+" left",
                            style=MaterialTheme.typography.bodySmall)
                    }
                    GlyphButton(Mark.Undo,"Restore ${item.file.name}",ready) { hub.recover(listOf(entry)) }
                    GlyphButton(Mark.Trash,"Permanently delete ${item.file.name}",ready) { erase=listOf(entry) }
                }
            }
        }},
        confirmButton={TextButton(onClick={open=false}){Text("Done")}})
}

@Composable internal fun MoveRawSetting(hub:Hub) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    Choice("Move RAWs to this phone",
        if(hub.automaticRawMove) "On connection, verify RAWs here and remove them from the card. JPEGs stay."
        else "Free card space after copying each RAW. JPEGs stay on the camera.",
        hub.automaticRawMove,hub.busy==null) { enabled ->
        if(enabled) confirm=true else hub.allowAutomaticRawMove(false)
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},
        title={Title("Move RAWs automatically?")},
        text={Column(Modifier.verticalScroll(rememberScrollState())) { Copy("Open Hackmera before plugging in the camera. Allow USB access so Hackmera can verify the camera. From the next connection, Hackmera will copy RAWs into the phone’s Hackmera gallery, check each copy and permanently delete the verified RAWs from the camera card. JPEGs and videos stay on the card.\n\nYour phone may hold the only copy. Back up important RAWs before clearing app data or uninstalling Hackmera.") } },
        confirmButton={Button(onClick={confirm=false;hub.allowAutomaticRawMove(true)}) { Text("Turn on moves") }},
        dismissButton={TextButton(onClick={confirm=false}) { Text("Cancel") }})
}
