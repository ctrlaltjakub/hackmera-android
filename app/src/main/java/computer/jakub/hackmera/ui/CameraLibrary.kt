package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.iconForCard
import computer.jakub.hackmera.camera.sameOnCamera
import computer.jakub.hackmera.camera.cameraCopy
import computer.jakub.hackmera.film.Simulation

private class Versions(val camera:Simulation,val edited:Simulation,val saved:Simulation?)

@Composable internal fun CameraLibrary(
    card:Any,phone:List<Simulation>,open:(Simulation,Boolean)->Unit,
    rows:@Composable (pick:(Simulation)->Unit)->Unit
) {
    var pending by remember(card,phone) { mutableStateOf<Versions?>(null) }
    rows { camera ->
        val linked=phone.firstOrNull { it.cardId==camera.cardId }
        when {
            linked==null -> open(phone.cameraCopy(camera) ?: camera,false)
            linked.sameOnCamera(camera) -> open(linked,false)
            else -> pending=Versions(camera,linked,phone.cameraCopy(camera))
        }
    }
    val versions=pending ?: return
    fun choose(item:Simulation,duplicate:Boolean=false) {
        if(pending!==versions) return
        pending=null
        open(item,duplicate)
    }
    AlertDialog(
        onDismissRequest={pending=null},title={Title("Choose a version")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Copy(if(versions.saved==null) "The phone and camera versions differ. You can save the camera version separately and keep your edits."
                else "Both versions are already on this phone. Choose which one to open.")
            VersionButton("Open phone version",versions.edited) { choose(versions.edited) }
            val saved=versions.saved
            if(saved!=null) VersionButton("Open saved camera copy",saved) { choose(saved) }
            else VersionButton("Save camera copy",versions.camera) { choose(versions.camera,true) }
            Copy("The camera stays unchanged.")
        }},
        confirmButton={TextButton(onClick={pending=null}) { Text("Cancel") }}
    )
}

@Composable private fun VersionButton(label:String,item:Simulation,click:()->Unit) {
    OutlinedButton(onClick=click,modifier=Modifier.fillMaxWidth(),contentPadding=PaddingValues(12.dp)) {
        Tile(item.iconForCard(),40)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f),horizontalAlignment=Alignment.Start) {
            Text(label)
            Text(item.name,style=MaterialTheme.typography.bodyMedium)
        }
    }
}
