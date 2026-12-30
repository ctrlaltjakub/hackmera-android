package computer.jakub.hackmera.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import computer.jakub.hackmera.film.Palette
import computer.jakub.hackmera.film.paletteInUse
import computer.jakub.hackmera.film.rgbHex
import kotlinx.coroutines.launch

/** The draft belongs to this editor. Only Save and a confirmed deletion
 * can change a stored palette. Negative indices identify unsaved copies. */
@Composable internal fun PaletteEditor(
    original:Palette, all:List<Palette>, index:Int,
    back:()->Unit, save:(Palette)->Unit, delete:()->Unit
) {
    var name by rememberSaveable { mutableStateOf(original.title) }
    var colors by rememberSaveable { mutableStateOf<List<Int>>(ArrayList(original.colors)) }
    var active by rememberSaveable { mutableIntStateOf(0) }
    var moving by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    val grid=rememberLazyGridState()
    val scope=rememberCoroutineScope()
    val conflict=paletteInUse(name,all,index)
    fun leave() {
        when {
            moving -> moving=false
            name!=original.title || colors!=original.colors -> discard=true
            else -> back()
        }
    }

    Dialog(onDismissRequest=::leave,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.padding(12.dp).sizeIn(maxWidth=620.dp,maxHeight=690.dp)
            .fillMaxSize().imePadding(),shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surface) {
            Column {
                EditorBar("Palette",::leave,"Save",!moving && name.isNotBlank() && !conflict) {
                    save(Palette(name.trim(),colors.toList()))
                }
                HorizontalDivider()
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(12.dp)) {
                    val controls: @Composable ()->Unit = {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                OutlinedTextField(name,{ if(it.length<=80) name=it },
                                    modifier=Modifier.weight(1f),label={Text("Name")},singleLine=true,
                                    isError=conflict,supportingText=if(conflict) {
                                        {Text("This palette name is already in use.")}
                                    } else null)
                                if(index>=0) GlyphButton(Mark.Trash,"Delete palette",!moving) { remove=true }
                            }
                            if(moving) {
                                Copy("Tap the new position for colour ${active+1}. Other colours will shift to make room.",
                                    Modifier.padding(top=10.dp).semantics { liveRegion=LiveRegionMode.Polite })
                                TextButton(onClick={moving=false}) { Text("Cancel move") }
                            } else {
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Copy("Colour ${active+1} of ${colors.size}",Modifier.weight(1f))
                                    TextButton(onClick={adding=true},enabled=colors.size<256) {
                                        Glyph(Mark.Plus,size=18)
                                        Text("Add colour")
                                    }
                                }
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    OutlinedButton(onClick={picking=true},modifier=Modifier.weight(1f),
                                        contentPadding=PaddingValues(horizontal=4.dp)) {
                                        Glyph(Mark.Edit,"Edit colour",size=18)
                                        Spacer(Modifier.width(6.dp))
                                        Text(colors[active].rgbHex().uppercase())
                                    }
                                    TextButton(onClick={moving=true},enabled=colors.size>1) { Text("Move") }
                                    GlyphButton(Mark.Trash,"Remove colour",colors.size>1) {
                                        val next=ArrayList(colors).apply { removeAt(active) }
                                        active=active.coerceAtMost(next.lastIndex)
                                        colors=next
                                    }
                                }
                            }
                        }
                    }
                    val swatches: @Composable ()->Unit = {
                        LazyVerticalGrid(GridCells.Adaptive(48.dp),state=grid,
                            modifier=Modifier.fillMaxSize().testTag("Palette colours")) {
                            items(colors.size) { i ->
                                val c=colors[i]
                                val label=if(moving) "Move to position ${i+1}" else "Colour ${i+1}, ${c.rgbHex()}"
                                Box(Modifier.fillMaxWidth().height(48.dp)
                                    .semantics { contentDescription=label;selected=active==i }
                                    .clickable(role=Role.Button) {
                                        if(moving) {
                                            colors=ArrayList(colors).apply { add(i,removeAt(active)) }
                                            moving=false
                                        }
                                        active=i
                                    },contentAlignment=Alignment.Center) {
                                    Swatch(c,38,active==i)
                                }
                            }
                        }
                    }
                    if(maxWidth>=500.dp && maxHeight<400.dp) {
                        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.weight(1f)) { controls() }
                            Box(Modifier.weight(1f)) { swatches() }
                        }
                    } else {
                        val limit=maxHeight*.7f
                        Column {
                            Box(Modifier.heightIn(max=limit)) { controls() }
                            Box(Modifier.weight(1f)) { swatches() }
                        }
                    }
                }
            }
        }
    }
    if(picking || adding) ColorPicker(colors[active],{picking=false;adding=false}) { color ->
        if(adding) {
            colors=ArrayList(colors).apply { add(color) }
            active=colors.lastIndex
            scope.launch { grid.scrollToItem(active) }
        } else colors=ArrayList(colors).apply { set(active,color) }
        picking=false
        adding=false
    }
    if(discard) AlertDialog(onDismissRequest={discard=false},
        title={Title("Discard palette changes?")},
        text={Copy("You’ll lose the changes you made since opening this palette.")},
        confirmButton={TextButton(onClick=back) {Text("Discard changes")}},
        dismissButton={TextButton(onClick={discard=false}) {Text("Keep editing")}})
    if(remove) AlertDialog(onDismissRequest={remove=false},
        title={Title("Delete palette?")},
        text={Copy("Remove “${original.title}” from this phone? Existing icons will keep their colours.")},
        confirmButton={Button(onClick={if(remove) { remove=false;delete() }}) {Text("Delete")}},
        dismissButton={TextButton(onClick={remove=false}) {Text("Keep palette")}})
}
