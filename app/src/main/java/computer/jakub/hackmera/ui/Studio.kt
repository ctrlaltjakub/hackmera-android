package computer.jakub.hackmera.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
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
import computer.jakub.hackmera.media.Raw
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
    NEW("New simulation"), RENAME("Rename simulation"), DUPLICATE("Duplicate simulation")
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
    val rawTypes=arrayOf("image/x-adobe-dng","image/dng","image/tiff","application/octet-stream")
    fun readPhotos(uris:List<Uri>) {
        if(uris.isEmpty()) return
        val extraDetail=hub.settings.detail
        hub.runTask("Opening RAW photos",{
            require(uris.size<=STUDIO_LIMIT) { "Choose up to $STUDIO_LIMIT RAW photos at a time." }
            // Only swap the selection once every file has been read and checked.
            uris.map { uri ->
                currentCoroutineContext().ensureActive()
                val data=requireNotNull(context.contentResolver.openInputStream(uri)).use { it.prefix(Raw.MAX+1) }
                val decoded=Raw.decode(data)
                val name=runCatching {
                    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        if(it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Charmera RAW"
                // A document can be replaced without changing its URI.
                val frame=decoded.studioFrame(name,"original:${data.sha256()}",extraDetail)
                check(uris.size==1 || hub.framePrivacy(frame)==false) { "Open private photos individually." }
                frame
            }
        }) { hub.useFrames(it);detail="" }
    }
    val rawInput=rememberLauncherForActivityResult(OpenDocument()) { readPhotos(listOfNotNull(it)) }
    val several=rememberLauncherForActivityResult(OpenMultipleDocuments()) { readPhotos(it) }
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
    val jpeg=rememberLauncherForActivityResult(CreateDocument(StudioFormat.JPEG.mime)) { complete(StudioFormat.JPEG,it) }
    fun export(item:Simulation,format:StudioFormat=StudioFormat.PNG,source:Frame?=null) {
        if(hub.busy!=null || hub.studioExport!=null) return
        val request=StudioExport(format,item,source,source?.let { hub.rotation(it.rotationKey) } ?: 0)
        val prefix=if(source==null) "" else source.name.substringBeforeLast('.').filename()+" - "
        val launcher=when(format) {
            StudioFormat.PNG -> png
            StudioFormat.JSON -> json
            StudioFormat.JPEG -> jpeg
        }
        hub.studioExport=request
        runCatching { launcher.launch(prefix+item.name.filename()+"."+format.extension) }.onFailure {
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
            Copy("This removes the simulation and its saved versions from this phone. Photos and camera copies stay unchanged.")
        }},
        confirmButton={TextButton(onClick={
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

    fun name(action:Naming) {
        editingId=if(action==Naming.NEW) null else sim?.id
        naming=action
    }
    val action=naming
    if(action!=null) {
        val source=hub.library.singleOrNull { it.id==editingId }
        if(source==null && action!=Naming.NEW) LaunchedEffect(Unit) { naming=null }
        else {
            var input by rememberSaveable {
                val initial=source?.name.orEmpty()
                mutableStateOf(if(action==Naming.DUPLICATE) initial.take(35).dropLastWhile { it.isHighSurrogate() }+" copy" else initial)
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
            },confirmButton={Button(enabled=valid,onClick={
                if(action==Naming.NEW) hub.save(draft)
                else if(source!=null && source in hub.library)
                    hub.save(source.copy(name=label,icon=icon),duplicate=action==Naming.DUPLICATE)
                detail=""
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
            val c=hub.card?.takeIf { it.installed }
            val camera=c?.config?.films
            Panel {
                Title("On this phone")
                if(hub.library.isEmpty()) TextButton(onClick=hub::restoreExample) { Text("Restore Try-X 400") }
                for(f in hub.library) key(f.id) {
                    SimulationRow(f,canExport,{hub.active=f.id;detail=""},{export(f)},
                        current=f.id==sim?.id,location=camera?.let { list ->
                            when {
                                list.cameraCopy(f)!=null -> "Also on camera"
                                list.any { it.cardId==f.cardId } -> "Different on camera"
                                else -> "Phone only"
                            }
                        },remove={deletingId=f.id})
                }
            }
            if(c!=null && camera!=null) {
                Panel {
                    val phone=hub.library
                    val missing=camera.count { phone.cameraCopy(it)==null }
                    var expanded by rememberSaveable(hub.galleryRevision) { mutableStateOf(missing>0) }
                    if(camera.isEmpty()) Title("On camera · 0 / 16")
                    else LineAction(Mark.Camera,"On camera · ${camera.size} / 16",
                        if(expanded) "Hide camera copies" else "View or remove camera copies") { expanded=!expanded }
                    if(missing>0) LineAction(Mark.Copy,"Save $missing to this phone","Keep both versions if they differ") {
                        hub.importSimulations(c,manual=true)
                    }
                    SyncButton(hub) { writable,remove ->
                        if(expanded) CameraLibrary(c,phone,open={ item,duplicate ->
                            if(hub.card===c && hub.library===phone) {
                                if(item in phone) hub.active=item.id else hub.save(item,duplicate)
                                detail=""
                            }
                        }) { pick ->
                            for(f in camera) SimulationRow(f,canExport,{pick(f)},{export(f)},
                                onCamera=true,canRemove=writable,remove={remove(f.cardId)})
                        }
                        Copy("Choose which simulations to send and the order they appear on the camera.")
                    }
                }
                Filters(hub)
            }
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
    var reviewing by remember(frames,sim,frame) { mutableStateOf(false) }
    if(reviewing && frame!=null) DevelopPhotos(hub,frames,frame,sim) { reviewing=false }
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
        val onCard=hub.card
        val latest=onCard?.media?.filter { it.type==MediaType.RAW }
            ?.maxWithOrNull(compareBy({ it.modified },{ it.key }))
        val local=hub.phone.firstOrNull { it.type==MediaType.RAW && hub.isNsfw(it)==false }
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            val ready=hub.busy==null
            if(protection==true && !revealed) {
                Action("Tap to reveal · NSFW",Mark.Photos,ready,Gold) { revealed=true; detail="" }
            } else if(protection==null) Copy("Can’t check this RAW file’s privacy.")
            Title("Preview source")
            Copy("Charmera RAW files")
            Action("Choose RAW file",Mark.Upload,ready,Gold) {
                // Providers often label R10 and RF16 as binary data. Raw.decode
                // checks the file contents even if a provider ignores the filter.
                runCatching { rawInput.launch(rawTypes) }
                    .onFailure { hub.problem="Android couldn’t open the file picker. Check that the Files app is enabled." }
            }
            TextButton(enabled=ready,onClick={
                runCatching { several.launch(rawTypes) }
                    .onFailure { hub.problem="Android couldn’t open the file picker. Check that the Files app is enabled." }
            }) { Text("Choose several · up to $STUDIO_LIMIT",color=Gold) }
            if(latest!=null) TextButton(enabled=ready,onClick={hub.openRaw(onCard,latest){detail=""}}) {
                Text("Camera RAW · ${latest.name}",color=Gold)
            }
            if(local!=null) TextButton(enabled=ready,onClick={hub.preview(local){detail=""}}) {
                Text("Phone RAW · ${local.file.name}",color=Gold)
            }
            TextButton(onClick={detail="help"}) {Text("How to shoot RAW",color=Paper)}
        }
    }
    if(detail=="source" || detail=="help") Dialog(onDismissRequest={detail=""}) {
        Panel(Modifier.verticalScroll(rememberScrollState()),background=Ink) {
            if(detail=="source") {
                if(frame!=null) {
                    Copy("${frame.name} · ${frame.width} × ${frame.width*3/4}")
                    HorizontalDivider(color=Paper.copy(.25f))
                }
                chooseSource()
            } else {
                Title("Take a RAW photo")
                Copy("The original camera software saves JPEGs only. RAW capture needs a compatible camera running Hackmera.")
                Copy(if(hub.card?.software?.version?.let { HybridKit.stampMenu(it) }!=false)
                    "In Photo, hold Up. Use the arrows to find Photo Format, tap Play for RAW + JPG, then press the shutter to close."
                    else "In Photo, hold Up. Tap Play to find Photo Format, use the arrows for RAW + JPG, then press the shutter to save.")
                Copy("Return to Photo, take a picture and wait for it to save. Connect the camera and choose a RAW file in the card’s RAW folder.")
                TextButton(onClick={detail=if(frame==null) "" else "source"}){ Text("Got it",color=Gold) }
            }
        }
    }
    val shot=frame?.capture
    if(detail=="recorded" && shot?.values!=null) AlertDialog(
        onDismissRequest={detail=""},
        title={Title("Captured with ${shot.name}")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Copy("Use the film settings saved in this RAW file. If there’s no matching simulation on your phone, a new one will be added.")
                if(shot.legacy) Copy("This older recipe will use the current grain effect.")
            }
        },
        confirmButton={TextButton(onClick={
            val recorded=shot.recordedSimulation(hub.library,hub.card?.config?.films.orEmpty())
            if(recorded!=null) {
                if(hub.library.any { it.id==recorded.id }) hub.active=recorded.id else hub.save(recorded)
            }
            detail=""
        }) { Text("Use recipe") }},
        dismissButton={TextButton(onClick={detail=""}) { Text("Cancel") }})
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
        val saveLabel=if(frames.size>1) "Save all ${frames.size}" else "Save to phone"
        val photoActions:@Composable ()->Unit = {
            if(frame!=null) Row(
                Modifier.horizontalScroll(rememberScrollState()).widthIn(min=actionWidth).padding(6.dp,3.dp),
                horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically
            ) {
                if(wide) GlyphButton(Mark.Photos,"Change source"){ detail="source" }
                else QuietButton(onClick={detail="source"},contentPadding=PaddingValues(8.dp)) {
                    Text(if(compare)"Original" else "Change source")
                }
                if(shot?.values!=null) GlyphButton(Mark.Film,"Recorded simulation") { detail="recorded" }
                GlyphButton(Mark.Rotate,"Rotate preview"){hub.rotate(frame.rotationKey,frame.partnerRotationKey)}
                QuietButton(enabled=canExport,onClick={export(sim,StudioFormat.JPEG,frame)},contentPadding=PaddingValues(8.dp)) {
                    Text("Save JPEG")
                }
                if(wide) QuietButton(enabled=canExport,onClick={reviewing=true},contentPadding=PaddingValues(8.dp)) {
                    Text(saveLabel)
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
                        if(frame!=null) add(2,"Compare")
                        add("Tools")
                        add("Versions")
                    }
                    LazyRow(Modifier.fillMaxWidth().padding(horizontal=10.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(labels,key={_,label->label}) { _,label->
                            FilterChip(selected=label==tab,onClick={
                                when(label) {
                                    "Compare" -> detail="sheet"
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
                                if(besidePhoto) LineAction(Mark.Film,"Library") { detail="library" }
                                if(besidePhoto) QuietButton(enabled=canExport,onClick={export(sim)}) {
                                    Glyph(Mark.Save)
                                    Spacer(Modifier.width(10.dp))
                                    Text("Export PNG")
                                }
                                QuietButton(enabled=canExport,onClick={export(sim,StudioFormat.JSON)}) {
                                    Glyph(Mark.Save)
                                    Spacer(Modifier.width(10.dp))
                                    Text("Back up as JSON")
                                }
                                LineAction(Mark.Refresh,"Reset all adjustments"){set(neutral)}
                                LineAction(Mark.Trash,"Delete simulation"){deletingId=sim.id}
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
                    else Row(Modifier.padding(horizontal=12.dp,vertical=5.dp)) {
                        Box(Modifier.weight(1f)){Action("Export PNG",Mark.Save,canExport,Ink){export(sim)}}
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f)) {
                            if(frame!=null) Action(saveLabel,Mark.Save,canExport,Gold) { reviewing=true }
                            else Action("Library",Mark.Film,fill=Gold) { detail="library" }
                        }
                    }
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

@Composable private fun DevelopPhotos(hub:Hub,frames:List<Frame>,current:Frame,simulation:Simulation,close:()->Unit) {
    var all by remember { mutableStateOf(true) }
    val chosen=if(all) frames else listOf(current)
    val privacy=chosen.map { hub.framePrivacy(it) }
    val hidden=chosen.size>1 && true in privacy
    val ready=hub.busy==null && hub.studioExport==null && chosen.isNotEmpty() && null !in privacy && !hidden
    AlertDialog(onDismissRequest=close,title={ Title("Save to phone") },
        text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(frames.size>1) Options(listOf("All ${frames.size}","This photo"),if(all)0 else 1) { all=it==0 }
            val label=if(chosen.size==1) "one JPEG" else "${chosen.size} JPEGs"
            Copy("Develop $label with ${simulation.name} in Gallery → Phone. The RAW originals stay unchanged.")
            if(null in privacy) Copy("Can’t check the privacy of every selected photo.")
            else if(hidden) Copy("Open marked photos individually. Choose This photo to save just the current one.")
            else if(true in privacy) Copy("The new JPEG will also be marked NSFW.")
        } },
        confirmButton={ TextButton(enabled=ready,onClick={
            if(hub.frame===current && hub.studioSources==frames && simulation in hub.library) {
                hub.saveDeveloped(chosen,simulation)
            }
            close()
        }) { Text("Save") } },
        dismissButton={ TextButton(onClick=close) { Text("Cancel") } })
}

@Composable internal fun SimulationRow(f:Simulation, canExport:Boolean, open:()->Unit, export:()->Unit,
    current:Boolean=false,onCamera:Boolean=false,canRemove:Boolean=true,location:String?=null,remove:()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick=open).semantics { selected=current },
            verticalAlignment=Alignment.CenterVertically) {
            Tile(f.iconForCard())
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name,fontWeight=if(current) FontWeight.Bold else FontWeight.Normal,
                    maxLines=3,overflow=TextOverflow.Ellipsis)
                if(location!=null) Text(location,style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurface.copy(alpha=.78f))
            }
        }
        GlyphButton(Mark.Save,"Export "+f.name,canExport,export)
        GlyphButton(Mark.Trash,if(onCamera) "Remove ${f.name} from camera" else "Delete ${f.name}",canRemove,remove)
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
    SmallLabel("Tap a colour to copy")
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
