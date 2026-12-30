package computer.jakub.hackmera.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.film.*

internal fun Context.versionStore()=getSharedPreferences("studio-versions",Context.MODE_PRIVATE)

@Composable internal fun StudioVersions(sim:Simulation,frame:Frame?,turns:Int,
        close:()->Unit,restore:(List<Int>)->Unit,compare:(FilmVersion)->Unit) {
    val store=LocalContext.current.versionStore()
    val key=sim.id
    var entries by remember(key) { mutableStateOf(runCatching {
        readVersions(store.getString(key,null) ?: "[]")
    }.getOrNull()) }
    val versions=entries
    fun save(items:List<FilmVersion>) {
        store.edit().putString(key,encodeVersions(items)).apply()
        entries=items
    }
    var name by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var deleting by remember(key) { mutableStateOf<FilmVersion?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            GlyphButton(Mark.Back,"Back to editor",click=close)
            Title("Versions")
        }
        if(versions==null) {
            Copy("The saved versions couldn’t be read. They’ve been left in place.")
            return@Column
        }
        LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=20.dp)) {
            item {
                Copy("Save the current adjustments for ${sim.name} on this phone. Restoring a version keeps the name and icon.")
                Spacer(Modifier.height(12.dp))
                Action("Save version",Mark.Save) {
                    val index=generateSequence(versions.size+1){it+1}.first { i ->
                        versions.none { it.name=="Version $i" }
                    }
                    name="Version $index"
                }
            }
            items(versions) { version ->
                Panel {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if(frame!=null) {
                            StudioProof(frame,turns,version.values,Modifier.size(76.dp))
                            Spacer(Modifier.width(10.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(version.name,maxLines=2,overflow=TextOverflow.Ellipsis)
                            SmallLabel("${modifiedDials(version.values).size} modified")
                        }
                        GlyphButton(Mark.Trash,"Delete version ${version.name}") { deleting=version }
                    }
                    Row {
                        val same=version.values==sim.values
                        QuietButton(enabled=!same,onClick={ restore(version.values) }) {
                            Text(if(same) "Current" else "Restore")
                        }
                        if(frame!=null) TextButton(onClick={ compare(version) }) { Text("Compare") }
                    }
                }
            }
        }
        name?.let { input ->
            val label=input.trim()
            val conflict=versions.any { it.name.equals(label,ignoreCase=true) }
            val valid=label.isNotBlank() && label.codePointCount(0,label.length)<=40 &&
                label.none { it.code<32 } && !conflict
            AlertDialog(onDismissRequest={ name=null },title={Title("Save version")},
                text={ OutlinedTextField(input,{ name=it },singleLine=true,label={Text("Version name")},
                    isError=!valid,supportingText={
                        if(!valid) Text(if(conflict)"Choose a different name." else "Use 1–40 characters.")
                    }) },
                confirmButton={ TextButton(enabled=valid,onClick={
                    save(listOf(FilmVersion(label,sim.values.toList()))+versions)
                    name=null
                }) { Text("Save") } },
                dismissButton={ TextButton(onClick={ name=null }) { Text("Cancel") } })
        }
        deleting?.let { target ->
            AlertDialog(onDismissRequest={ deleting=null },title={Title("Delete version?")},
                text={ Copy("Remove ${target.name} from this phone? Your current adjustments stay unchanged.") },
                confirmButton={ TextButton(onClick={ save(versions-target);deleting=null }) {
                    Text("Delete",color=MaterialTheme.colorScheme.error)
                } },
                dismissButton={ TextButton(onClick={ deleting=null }) { Text("Cancel") } })
        }
    }
}
