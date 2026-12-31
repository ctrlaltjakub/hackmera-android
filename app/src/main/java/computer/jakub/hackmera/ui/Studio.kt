package computer.jakub.hackmera.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import kotlinx.coroutines.*
import kotlin.math.*
import kotlin.random.Random

private val groups=linkedMapOf(
    "Essentials" to listOf(16,0,1,2,3,5,6,7), "Grain" to listOf(10,11,12),
    "Tone" to listOf(17,18,19,20,21,4), "Colour" to listOf(22,13,14,15,8,9),
    "Detail" to listOf(23,24,25,31), "Split tone" to listOf(26,27,28,29,30),
    "Colour mixer" to (32..55).toList()
)

fun Simulation.cover():ByteArray=StudioExport(StudioFormat.PNG,this).encode()
fun String.filename() = replace(Regex("""[\\/:*?"<>|]"""),"-").trim().trimEnd('.').ifEmpty { "Simulation" }

private enum class Naming(val title:String) {
    NEW("New simulation"), RENAME("Edit name and icon"), DUPLICATE("Duplicate simulation")
}

// Keep undo through rotation and tab changes. The two stacks together hold
// at most 128 icons or 80 dial sets. Save their numbers as packed arrays.
@Composable internal fun rememberEditHistory(width:Int):SnapshotStateList<List<Int>> {
    val saver=remember(width) {
        Saver<SnapshotStateList<List<Int>>,IntArray>(
            save={ steps -> IntArray(steps.size*width) { i -> steps[i/width][i%width] } },
            restore={ it.asList().chunked(width).toMutableStateList() }
        )
    }
    return rememberSaveable(saver=saver) { mutableStateListOf<List<Int>>() }
}

@Composable fun Studio(hub: Hub) {
    val sim=hub.library.firstOrNull { it.id==hub.active } ?: hub.library.firstOrNull()
    val (previous,next)=key(sim?.id) { rememberEditHistory(dials.size) to rememberEditHistory(dials.size) }
    val context=LocalContext.current
    var detail by rememberSaveable { mutableStateOf("") }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    fun editIcon() { editingId=sim?.id;detail="icon" }
    var naming by rememberSaveable { mutableStateOf<Naming?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val recipeInput=rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if(uri!=null) hub.runTask("Importing simulation",{
            Recipe.read(requireNotNull(context.contentResolver.openInputStream(uri)).use { it.prefix(2_000_001) })
        }) { f ->
            hub.save(f,duplicate=hub.library.any { it.cardId==f.cardId })
            hub.note("Imported ${f.name}.")
            detail=""
        }
    }
    // Keep launchers alive across both the editor and its library. A result
    // must match the pending format even if Android recreated the screen.
    val canExport=hub.busy==null && hub.studioExport==null
    fun complete(format:StudioFormat,target:Uri?) {
        val request=hub.studioExport?.takeIf { it.format==format }
        if(request!=null) hub.studioExport=null
        if(target==null) return
        if(request==null || hub.busy!=null) {
            hub.problem="The export was interrupted. The destination may be empty. Check the original and try again."
            return
        }
        val resolver=context.contentResolver
        hub.runTask("Exporting ${format.name}",{
            val job=currentCoroutineContext()
            request.save({
                job.ensureActive()
                resolver.openOutputStream(target)
            },{ resolver.openInputStream(target) })
        }) { hub.note("Saved and verified ${request.item.name} as ${format.name}.") }
    }
    val png=rememberLauncherForActivityResult(CreateDocument(StudioFormat.PNG.mime)) { complete(StudioFormat.PNG,it) }
    val json=rememberLauncherForActivityResult(CreateDocument(StudioFormat.JSON.mime)) { complete(StudioFormat.JSON,it) }
    fun export(item:Simulation,format:StudioFormat) {
        if(!canExport) return
        val launcher=when(format) {
            StudioFormat.PNG -> png
            StudioFormat.JSON -> json
            StudioFormat.JPEG -> return // Develop goes directly to Gallery.
        }
        val request=StudioExport(format,item)
        hub.studioExport=request
        runCatching { launcher.launch(item.name.filename()+"."+format.extension) }.onFailure {
            if(hub.studioExport===request) hub.studioExport=null
            hub.problem="Android couldn’t open the file picker. Check that the Files app is enabled."
        }
    }
    // The row touched in the library can be different from the active film.
    // Never use a selection change to retarget an open dialog.
    val deleting=hub.library.singleOrNull { it.id==deletingId }
    if(deleting!=null) AlertDialog(onDismissRequest={deletingId=null},title={Title("Delete simulation?")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Tile(deleting.iconForCard())
                Text(deleting.name,fontWeight=FontWeight.SemiBold)
            }
            Copy("The film and its saved versions will be deleted from this phone. Photos stay unchanged.")
            if(hub.filmOnCamera(deleting)) Copy(
                (if(hub.canWriteCard) "Sync to remove it from the camera too." else "Export and copy your settings to remove it from the camera too.")+
                    " To keep it on this phone, cancel and turn off its camera switch instead.")
            else if(hub.filmSelected(deleting)) Copy("This film will also be removed from the next camera sync.")
        }},
        confirmButton={TextButton(enabled=canExport && (!hub.filmOnCamera(deleting) || hub.canChooseFilms),onClick={
            val films=hub.library
            if(films.singleOrNull { it.id==deleting.id }==deleting) {
                val index=films.indexOf(deleting)
                val selected=hub.active==deleting.id
                hub.remove(deleting)
                context.versionStore().edit().remove(deleting.id).apply()
                if(selected) hub.active=(hub.library.getOrNull(index) ?: hub.library.lastOrNull())?.id
            }
            deletingId=null
        }) { Text("Delete",color=MaterialTheme.colorScheme.error) }},
        dismissButton={TextButton(onClick={deletingId=null}) { Text("Cancel") }})

    fun name(action:Naming,film:Simulation?=sim) {
        editingId=if(action==Naming.NEW) null else film?.id
        naming=action
    }
    val action=naming
    if(action!=null) {
        val source=hub.library.singleOrNull { it.id==editingId }
        if(source==null && action!=Naming.NEW) LaunchedEffect(Unit) { naming=null }
        else {
            var input by rememberSaveable {
                val initial=source?.name.orEmpty()
                mutableStateOf(if(action==Naming.DUPLICATE) duplicateFilmName(initial,hub.library) else initial)
            }
            val generated=remember(source) { source?.let(FilmIcon::styleOf) }
            var style by rememberSaveable { mutableIntStateOf(generated ?: Random.nextInt(FilmIcon.count)) }
            var custom by rememberSaveable { mutableStateOf<List<Int>?>(
                if(source==null || generated!=null) null else ArrayList(source.icon)) }
            var drawing by rememberSaveable { mutableStateOf(false) }
            val label=input.trim()
            val icon=custom ?: remember(label,style) { FilmIcon.draw(label,style) }
            val error=when {
                label.any { it.code<32 } -> "Use a single line without tabs."
                label.isNotEmpty() && cameraLabel(label).isBlank() -> BLANK_CAMERA_LABEL
                else -> null
            }
            val valid=label.isNotEmpty() && error==null
            val draft=remember(label,icon) { Simulation(if(valid) label else action.title,icon=icon) }
            if(drawing) {
                // Save icon changes into this draft. Only the name dialog's
                // Save button adds or changes a simulation on the phone.
                IconEditor(hub,draft,{drawing=false}) {
                    if(it.icon!=icon) custom=ArrayList(it.icon)
                    drawing=false
                }
                return
            }
            AlertDialog(onDismissRequest={naming=null},title={Title(action.title)},text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    OutlinedTextField(input,{ if(it.codePointCount(0,it.length)<=40) input=it },
                        label={Text("Simulation name")},singleLine=true,isError=error!=null,
                        supportingText=if(error!=null) { {Text(error)} } else null)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(LocalContentColor.current.copy(.08f))
                            .clickable(role=Role.Button) { drawing=true }.padding(6.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Tile(draft.iconForCard(),60)
                            Text("Edit icon",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold)
                        }
                        if(custom==null) GlyphButton(Mark.Refresh,"Change icon colours") { style=(style+1)%FilmIcon.count }
                    }
                }
            },confirmButton={Button(enabled=valid && canExport,onClick={
                val selected=hub.active
                if(action==Naming.NEW) hub.save(draft)
                else if(source!=null && source in hub.library)
                    hub.save(source.copy(name=label,icon=icon),duplicate=action==Naming.DUPLICATE)
                // Editing another row should keep the active film and its undo history.
                if(action==Naming.RENAME && detail=="library") hub.active=selected
                else detail=""
                naming=null
            }) { Text("Save") }},dismissButton={TextButton(onClick={naming=null}) { Text("Cancel") }})
        }
    }
    if(detail=="icon") {
        // Gallery can select a different simulation while a draft is open.
        val target=hub.library.firstOrNull { it.id==editingId }
        if(target!=null) {
            key(target.id) {
                IconEditor(hub,target,{detail=""}) {
                    val selected=hub.active
                    hub.save(it)
                    hub.active=selected
                    detail=""
                }
            }
            return
        }
    }
    BackHandler(detail.isNotEmpty()) { detail="" }
    val source=hub.frame
    val protection=if(source==null) false else hub.framePrivacy(source)
    var revealed by remember(source,protection) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { revealed=false }
    val frame=source?.takeIf { protection==false || (protection==true && revealed) }
    if(sim==null || detail=="library") {
        Page {
            Row(verticalAlignment=Alignment.CenterVertically) {
                if(sim!=null) GlyphButton(Mark.Back,"Back to editor") {detail=""}
                Headline("Film simulations")
            }
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f)) { Action("New",Mark.Plus){ name(Naming.NEW) } }
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) { Action("Import",Mark.Upload,fill=Ink){ recipeInput.launch(arrayOf("image/png","application/json","text/plain","application/octet-stream")) } }
            }
            if(frame!=null && sim!=null) {
                LineAction(Mark.Photos,"Contact sheet","Try every film on this photo") { detail="sheet" }
            }
            val connected=hub.card?.takeIf { it.installed }?.config!=null
            Panel {
                FilmLibrary(hub.library,sim?.id,if(connected) hub.filmSelection else null,
                    canChoose=hub.canChooseFilms,changed=hub.filmsChanged,canExport=canExport,
                    manual=!hub.canWriteCard,
                    open={ hub.active=it.id;detail="" },
                    toggle={ film,enabled -> hub.toggleFilm(film,enabled) },
                    move={ film,delta -> hub.moveFilm(film,delta) },
                    edit={ name(Naming.RENAME,it) },
                    duplicate={ name(Naming.DUPLICATE,it) },
                    export={ film,format -> export(film,format) },
                    remove={ deletingId=it.id })
                if(hub.library.isEmpty()) TextButton(onClick=hub::restoreExample) { Text("Restore ${Simulation.example().name}") }
            }
            if(connected) Filters(hub)
        }
        return
    }
    fun set(v:List<Int>) {
        if(sim.values!=v) { if(previous.size>=80) previous.removeAt(0);previous.add(sim.values);next.clear();hub.save(sim.copy(values=v)) }
    }
    // A reference is a copy of the dials. Neither changing sources nor
    // adjusting the live film can change the left side of the comparison.
    var pinned by rememberSaveable(sim.id) { mutableStateOf<String?>(null) }
    val reference=remember(pinned) { pinned?.let { readVersions(it).single() } }
    fun pin(version:FilmVersion) { pinned=encodeVersions(listOf(version));detail="" }
    if(detail=="sheet" && frame!=null) {
        StudioSheet(hub,sim,frame,{ detail="" },::pin)
        return
    }
    if(detail=="versions") {
        StudioVersions(sim,frame,frame?.let { hub.rotation(it.rotationKey) } ?: 0,
            { detail="" },{ set(it);detail="" },::pin)
        return
    }
    if(detail=="sheet") LaunchedEffect(Unit) { detail="" }

    val frames=hub.studioSources
    val index=source?.let { frames.indexOf(it) } ?: -1
    // Keep an explicit callback identity per selected frame. A local
    // function reference can compare equal after a swipe and leave the
    // arrow buttons holding the previous frame and index.
    val step:(Int)->Unit=remember(hub,frames,source) {
        { direction ->
            if(index>=0 && source===hub.frame) frames.getOrNull(index+direction)?.let { hub.selectFrame(it) }
        }
    }
    var draft by remember(sim.id,sim.values,frame) { mutableStateOf<List<Int>?>(null) }
    val live=rememberUpdatedState(draft ?: sim.values)
    val current by key(frame,sim.id) {
        produceState<Bitmap?>(null) {
            if(frame==null) return@produceState
            snapshotFlow { live.value }.collect { settings ->
                value=withContext(Dispatchers.Default) { Engine.develop(frame,settings) }
            }
        }
    }
    val original by key(frame,reference) {
        produceState<Bitmap?>(null) {
            value=frame?.let { withContext(Dispatchers.Default){ Engine.develop(it,reference?.values ?: neutral) } }
        }
    }
    var compare by remember(frame,reference) { mutableStateOf(false) }
    val chooseSource:@Composable ()->Unit = {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            val ready=hub.busy==null
            if(protection==true && !revealed) {
                Action("Tap to reveal · NSFW",Mark.Photos,ready,Gold) { revealed=true; detail="" }
            } else if(protection==null) Copy("Can’t check this RAW file’s privacy.")
            Title("Preview source")
            Action("Choose RAW photos",Mark.Photos,ready,Gold) { detail="source" }
            TextButton(onClick={detail="help"}) { Text("How to shoot RAW",color=Paper) }
        }
    }
    if(detail=="help" || detail=="sourceHelp") {
        val dismiss={detail=if(detail=="sourceHelp") "source" else ""}
        Dialog(onDismissRequest=dismiss) {
            Panel(Modifier.verticalScroll(rememberScrollState()),background=Ink) {
                Title("Take a RAW photo")
                Copy("The original camera software saves JPEGs only. RAW capture needs a compatible camera running Hackmera.")
                Copy(if(hub.card?.software?.version?.let { HybridKit.stampMenu(it) }!=false)
                    "In Photo, hold Up. Use the arrows to find Photo Format, tap Play for RAW + JPG, then press the shutter to close."
                    else "In Photo, hold Up. Tap Play to find Photo Format, use the arrows for RAW + JPG, then press the shutter to save.")
                Copy("Take a photo and wait for it to save. Connect your camera to see the photo here. Imported RAW photos also work offline.")
                TextButton(onClick=dismiss) { Text("Got it",color=Gold) }
            }
        }
    }
    if(detail=="source" || detail=="sourceHelp") {
        RawPicker(hub,hub.phone,help={detail="sourceHelp"},close={detail=""})
        return
    }
    val image=if(compare) original ?: current else current
    val split=reference?.let { left ->
        original?.let { SplitPreview(it,left.name,sim.name) { pinned=null } }
    }
    var tab by rememberSaveable { mutableStateOf(groups.keys.first()) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>=480.dp && maxWidth>maxHeight*1.1f
        val controlsWidth=(maxWidth*.44f).coerceIn(280.dp,420.dp)
        val besidePhoto=wide && frame!=null
        val colors=MaterialTheme.colorScheme
        val header:@Composable ()->Unit = {
            Row(Modifier.fillMaxWidth().padding(10.dp,5.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick=::editIcon).semantics {contentDescription="Edit pixel icon"}) {
                    Tile(sim.iconForCard())
                }
                Row(Modifier.weight(1f).clickable(role=Role.Button,onClickLabel="Open film simulations") {detail="library"}
                    .semantics { contentDescription="Library";stateDescription=sim.name }
                    .heightIn(min=48.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if(!wide) SmallLabel("Film simulations",colors.secondary)
                        Text(sim.name,fontSize=17.sp,maxLines=if(wide)1 else 2,overflow=TextOverflow.Ellipsis)
                    }
                    Glyph(Mark.Down)
                }
                GlyphButton(Mark.Undo,"Undo adjustment",previous.isNotEmpty()) { next.add(sim.values);hub.save(sim.copy(values=previous.removeAt(previous.lastIndex))) }
                GlyphButton(Mark.Redo,"Redo adjustment",next.isNotEmpty()) { previous.add(sim.values);hub.save(sim.copy(values=next.removeAt(next.lastIndex))) }
            }
        }
        val actionWidth=if(wide) controlsWidth else maxWidth
        val photoActions:@Composable ()->Unit = {
            if(frame!=null) Row(
                Modifier.horizontalScroll(rememberScrollState()).widthIn(min=actionWidth).padding(4.dp,3.dp),
                horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically
            ) {
                QuietButton(onClick={detail="source"},contentPadding=PaddingValues(6.dp)) {
                    Text("Change RAW")
                }
                GlyphButton(Mark.Film,"Compare films") { detail="sheet" }
                GlyphButton(Mark.Rotate,"Rotate preview"){hub.rotate(frame.rotationKey,frame.partnerRotationKey)}
                // A batch normally develops together. If a member has since been marked
                // private, only the currently visible, revealed frame may be developed.
                val chosen=if(frames.size>1 && frames.all { hub.framePrivacy(it)==false }) frames else listOf(frame)
                Button(enabled=canExport && draft==null,onClick={
                    if(hub.frame===frame && hub.studioSources==frames && sim in hub.library)
                        hub.saveDeveloped(chosen,sim)
                },shape=RoundedCornerShape(14.dp),contentPadding=PaddingValues(8.dp),
                    modifier=Modifier.heightIn(min=46.dp)) {
                    Text(if(chosen.size==1) "Develop" else "Develop ${chosen.size}")
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            if(!wide) header()
            val preview:@Composable ()->Unit = {
                Column {
                    Box(Modifier.fillMaxWidth().weight(1f).background(if(frame==null) Ink else colors.surface),contentAlignment=Alignment.Center) {
                        if(frame==null) CompositionLocalProvider(LocalContentColor provides Paper) {
                            Column(Modifier.widthIn(max=320.dp).verticalScroll(rememberScrollState()).padding(14.dp)) { chooseSource() }
                        } else if(image==null) CircularProgressIndicator(color=Gold)
                        else key(frame) {
                            ZoomImage(image,frame.name,hub.rotation(frame.rotationKey),Modifier.fillMaxSize(),
                                split,if(frames.size>1) step else null) { compare=it }
                        }
                        if(index>=0) StudioPages(index,frames.size,step)
                    }
                    if(!wide) photoActions()
                }
            }
            val panel:@Composable ()->Unit = {
                Column {
                    if(wide) header()
                    val labels=groups.keys.toMutableList().apply {
                        add(1,"Modified")
                        add("Tools")
                        add("Versions")
                    }
                    LazyRow(Modifier.fillMaxWidth().padding(horizontal=10.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(labels,key={_,label->label}) { _,label->
                            FilterChip(selected=label==tab,onClick={
                                when(label) {
                                    "Versions" -> detail="versions"
                                    else -> tab=label
                                }
                            },label={Text(label)},
                                colors=FilterChipDefaults.filterChipColors(selectedContainerColor=colors.onSurface,selectedLabelColor=colors.surface))
                        }
                    }
                    key(tab) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=18.dp)) {
                            if(tab=="Tools") {
                                LineAction(Mark.Clock,"Versions") { detail="versions" }
                                if(frame!=null) LineAction(Mark.Photos,"Contact sheet") { detail="sheet" }
                                LineAction(Mark.Edit,"Edit icon",click=::editIcon)
                                LineAction(Mark.Edit,"Rename simulation"){name(Naming.RENAME)}
                                LineAction(Mark.Copy,"Duplicate simulation"){name(Naming.DUPLICATE)}
                                LineAction(Mark.Refresh,"Reset all adjustments"){set(neutral)}
                                if(image!=null) Histogram(image) { hex ->
                                    runCatching {
                                        val clipboard=checkNotNull(context.getSystemService(ClipboardManager::class.java))
                                        clipboard.setPrimaryClip(ClipData.newPlainText("Sampled colour",hex))
                                    }.onSuccess {
                                        // Android 13 and later show their own clipboard confirmation.
                                        if(Build.VERSION.SDK_INT<33) hub.note("Copied $hex")
                                    }.onFailure { hub.note("Couldn’t copy $hex to the clipboard.") }
                                }
                            } else {
                                val indices=if(tab=="Modified") modifiedDials(sim.values) else groups.getValue(tab)
                                if(indices.isEmpty()) Copy("All adjustments are at their defaults.")
                                for(i in indices) key(i) {
                                    Adjustment(i,sim.values[i],preview={ n ->
                                        draft=if(n==null) null else sim.values.toMutableList().apply { this[i]=n }
                                    }) { n-> draft=null;set(sim.values.toMutableList().apply {this[i]=n}) }
                                }
                            }
                        }
                    }
                    if(besidePhoto) photoActions()
                }
            }
            if(wide) Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()){preview()}
                Box(Modifier.width(controlsWidth).fillMaxHeight()){panel()}
            }
            else Column { Box(Modifier.weight(.445f)){preview()};Box(Modifier.weight(.555f)){panel()} }
        }
    }
}

@Composable private fun Adjustment(index:Int,value:Int,preview:(Int?)->Unit,onChange:(Int)->Unit) {
    val endPreview=rememberUpdatedState(preview)
    DisposableEffect(index) { onDispose { endPreview.value(null) } }
    val d=dials[index]
    var drag by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val display=d.display(drag.roundToInt())
    var editing by rememberSaveable(index,value) { mutableStateOf(false) }
    if(editing) ExactAdjustment(d,value) { result ->
        editing=false
        if(result!=null) onChange(result)
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(d.label,Modifier.weight(1f))
        TextButton(onClick={editing=true},modifier=Modifier.semantics {
            contentDescription="Edit ${d.label} value"
        }) { Text(display,color=MaterialTheme.colorScheme.secondary) }
        GlyphButton(Mark.Refresh,"Reset "+d.label,value!=d.initial) { onChange(d.initial) }
    }
    Slider(drag,{ v -> drag=v.roundToInt().toFloat();preview(drag.roundToInt()) },Modifier.fillMaxWidth().semantics {contentDescription=d.label;stateDescription=display},
        valueRange=d.min.toFloat()..d.max.toFloat(),onValueChangeFinished={onChange(drag.roundToInt())},
        steps=if(d.key=="size")2 else 0,
        colors=SliderDefaults.colors(inactiveTrackColor=MaterialTheme.colorScheme.onSurface.copy(.24f)))
}

@Composable internal fun Histogram(bitmap:Bitmap,copy:(String)->Unit) {
    // Drop the previous photo's touch targets immediately on source or comparison changes.
    val sample by key(bitmap) {
        produceState<PhotoSample?>(null) {
            value=withContext(Dispatchers.Default) { samplePhoto(bitmap) }
        }
    }
    SmallLabel("Dominant colours – tap to copy")
    val colors=MaterialTheme.colorScheme
    val colours=sample?.colours.orEmpty()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical=10.dp).heightIn(min=48.dp)) {
        val columns=(maxWidth/48.dp).toInt().coerceAtLeast(1)
        Column {
            for(line in colours.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    for(colour in line) {
                        val hex=colour.rgbHex()
                        val shape=RoundedCornerShape(8.dp)
                        Box(Modifier.weight(1f).height(48.dp)
                            .semantics { contentDescription="Copy $hex" }
                            .clickable(role=Role.Button) { copy(hex) }
                            .padding(2.dp).clip(shape).background(Color(colour))
                            .border(1.dp,colors.onSurface.copy(.4f),shape))
                    }
                }
            }
        }
    }
    SmallLabel("Brightness")
    Canvas(Modifier.fillMaxWidth().height(78.dp).background(colors.surface).semantics { contentDescription="Brightness histogram" }) {
        val bins=sample?.brightness ?: return@Canvas
        val width=size.width/bins.size
        val peak=bins.max().coerceAtLeast(1)
        bins.forEachIndexed { i,count ->
            val h=size.height*sqrt(count.toFloat()/peak)
            drawRect(colors.secondary,Offset(width*i,size.height-h),Size(width*.9f,h))
        }
    }
}
