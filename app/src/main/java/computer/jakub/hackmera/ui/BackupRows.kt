package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.media.SavedBackup
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class BackupRow(val token:String,val label:String,val detail:String,val software:Boolean,
                              val filename:String?=null)

@Composable internal fun SavedBackup.row():BackupRow {
    val label=when {
        software -> "Installed software"
        name.startsWith("Hackmera-card-") -> "Full card backup"
        name.startsWith("Hackmera-media-") -> "Photos and videos"
        else -> name
    }
    val date=Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm:ss"))
    return BackupRow(token,label,"$date · ${sizeLabel(bytes)}",software,name)
}

@Composable internal fun BackupRows(
    rows:List<BackupRow>, open:(String)->Unit, lock:(String)->String?, remove:(String)->Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var blocked by rememberSaveable { mutableStateOf<String?>(null) }
    val counts=remember(rows) { rows.groupingBy { it.label to it.detail }.eachCount() }
    LaunchedEffect(rows.size) { if(rows.size<=3) expanded=false }
    for(item in if(expanded) rows else rows.take(3)) key(item.token) {
        val detail=if(item.filename!=null && counts[item.label to item.detail]!=1)
            "${item.detail}\n${item.filename}" else item.detail
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                LineAction(Mark.Save,item.label,detail) { open(item.token) }
            }
            IconButton(onClick={
                // A Close button must never become a destructive action under a finger.
                // Hub checks the current lock again when confirming removal.
                blocked=lock(item.token)
                removing=item.token
            }) {
                Glyph(Mark.Trash,"Remove ${item.label} · $detail")
            }
        }
    }
    if(rows.size>3) QuietButton({expanded=!expanded},Modifier.fillMaxWidth()) {
        Text(if(expanded) "Show fewer" else "Show all ${rows.size} backups")
    }
    val selected=rows.firstOrNull { it.token==removing }
    if(selected!=null) {
        val reason=blocked
        AlertDialog(onDismissRequest={removing=null},
            title={ Title(if(reason==null) "Remove this backup?" else "Backup in use") },
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(selected.label)
                    Copy(selected.detail)
                    selected.filename?.takeUnless { it==selected.label }?.let { Copy(it) }
                    if(reason!=null) Copy(reason) else {
                        Copy("Permanently delete this ZIP from Hackmera. Your camera, imported photos and exported files stay unchanged.")
                        if(selected.software) Copy("Hackmera keeps a separate private copy for hardware checks.")
                    }
                }
            },
            confirmButton={
                if(reason==null) Action("Remove backup",Mark.Trash,fill=Berry) {
                    removing=null
                    remove(selected.token)
                } else TextButton(onClick={removing=null}) { Text("Close") }
            },
            dismissButton={ if(reason==null) TextButton(onClick={removing=null}) { Text("Cancel") } })
    }
}
