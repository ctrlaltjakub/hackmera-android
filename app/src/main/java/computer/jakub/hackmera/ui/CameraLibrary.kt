package computer.jakub.hackmera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.iconForCard
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.StudioFormat

private const val cameraSlots=16

/** Rows stay in phone order while switches change. The number under each
 * selected film identifies its position in the camera's filter list. */
@Composable internal fun FilmLibrary(
    phone:List<Simulation>,currentId:String?,camera:List<Simulation>?,
    canChoose:Boolean,changed:Boolean,canExport:Boolean,manual:Boolean=false,
    open:(Simulation)->Unit,toggle:(Simulation,Boolean)->Unit,move:(Simulation,Int)->Unit,
    edit:(Simulation)->Unit,duplicate:(Simulation)->Unit,
    export:(Simulation,StudioFormat)->Unit,remove:(Simulation)->Unit
) {
    val full=camera!=null && camera.size>=cameraSlots
    if(camera==null) {
        Copy("Connect your camera to choose which films to use on it.")
    } else {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Glyph(Mark.Camera)
            val label=if(changed) "selected for camera" else "on camera"
            Text("${camera.size} / $cameraSlots $label",fontWeight=FontWeight.Bold,
                modifier=Modifier.semantics { liveRegion=LiveRegionMode.Polite })
        }
        when {
            !canChoose && canExport -> Copy("Camera selection is unavailable right now.")
            manual && canChoose -> Copy("This drive is read-only. Export your selection in Settings.")
            full -> Copy("Turn off one film to make room for another.")
        }
    }
    Column {
        for(film in phone) key(film.id) {
            val position=camera?.indexOfFirst { it.id==film.id } ?: -1
            val included=position>=0
            val current=film.id==currentId
            val ink=LocalContentColor.current
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(ink.copy(alpha=if(current) .075f else 0f)),
                verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(role=Role.Button) { open(film) }
                    .semantics { selected=current }.heightIn(min=64.dp).padding(6.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Tile(film.iconForCard(),40)
                    Column(Modifier.weight(1f)) {
                        Text(film.name,fontWeight=if(current) FontWeight.Bold else FontWeight.Medium,
                            maxLines=3,overflow=TextOverflow.Ellipsis)
                        if(included) Text("Slot ${position+1}",style=MaterialTheme.typography.bodySmall,
                            color=ink.copy(alpha=.78f))
                    }
                }
                if(camera!=null) Switch(
                    checked=included,onCheckedChange={ toggle(film,it) },enabled=canChoose && (included || !full),
                    modifier=Modifier.semantics { contentDescription="Use ${film.name} on camera" }
                )
                Box {
                    var expanded by remember { mutableStateOf(false) }
                    IconButton(onClick={ expanded=true },modifier=Modifier.semantics {
                        contentDescription="More options for ${film.name}"
                    }) {
                        Canvas(Modifier.size(24.dp)) {
                            for(i in 1..3) drawCircle(ink,size.width/12f,Offset(center.x,size.height*i/4f))
                        }
                    }
                    DropdownMenu(expanded=expanded,onDismissRequest={ expanded=false }) {
                        DropdownMenuItem(text={ Text("Edit name and icon") },leadingIcon={ Glyph(Mark.Edit) },
                            enabled=canExport,onClick={ expanded=false;edit(film) })
                        DropdownMenuItem(text={ Text("Duplicate") },leadingIcon={ Glyph(Mark.Copy) },
                            enabled=canExport,onClick={ expanded=false;duplicate(film) })
                        HorizontalDivider()
                        DropdownMenuItem(text={ Text("Export PNG") },leadingIcon={ Glyph(Mark.Save) },
                            enabled=canExport,onClick={ expanded=false;export(film,StudioFormat.PNG) })
                        DropdownMenuItem(text={ Text("Back up as JSON") },leadingIcon={ Glyph(Mark.Save) },
                            enabled=canExport,onClick={ expanded=false;export(film,StudioFormat.JSON) })
                        if(included && canChoose && camera!=null && camera.size>1) {
                            HorizontalDivider()
                            if(position>0) DropdownMenuItem(text={ Text("Move up on camera") },
                                leadingIcon={ Glyph(Mark.SortUp) },onClick={ expanded=false;move(film,-1) })
                            if(position<camera.lastIndex) DropdownMenuItem(text={ Text("Move down on camera") },
                                leadingIcon={ Glyph(Mark.SortDown) },onClick={ expanded=false;move(film,1) })
                        }
                        HorizontalDivider()
                        DropdownMenuItem(text={ Text("Delete simulation") },leadingIcon={ Glyph(Mark.Trash) },
                            enabled=canExport && (!included || canChoose),onClick={ expanded=false;remove(film) },
                            colors=MenuDefaults.itemColors(textColor=MaterialTheme.colorScheme.error,
                                leadingIconColor=MaterialTheme.colorScheme.error))
                    }
                }
            }
        }
    }
}
