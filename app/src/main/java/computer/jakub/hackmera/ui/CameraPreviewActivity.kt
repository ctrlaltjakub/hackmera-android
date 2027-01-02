package computer.jakub.hackmera.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*
import kotlinx.coroutines.delay

@Composable internal fun DeveloperSettings(hub:Hub) {
    val context=LocalContext.current
    val enabled=hub.canPreview
    var expanded by rememberSaveable { mutableStateOf(false) }
    val scroll=remember { BringIntoViewRequester() }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(scroll)) {
        Row(Modifier.fillMaxWidth().clickable(role=Role.Button) { expanded=!expanded }.heightIn(min=48.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text("Developer settings",Modifier.weight(1f),fontSize=14.sp,color=MaterialTheme.colorScheme.secondary)
            Glyph(if(expanded) Mark.Down else Mark.Right,if(expanded)"Collapse" else "Expand",size=18)
        }
        if(expanded) {
            Panel {
                Title("Camera simulator")
                Copy("Try different cameras and software in the app. All files and USB actions are simulated. Exit to discard changes.")
                if(!enabled) Copy("Wait for the current transfer to finish.")
                Action("Simulate a connection",Mark.Usb,enabled) {
                    hub.openPreview { context.startActivity(Intent(context,CameraPreviewActivity::class.java)) }
                }
            }
            val target=hub.forgetTarget
            Panel {
                Title("Camera access")
                Copy(when {
                    target==null -> "Connect a camera with a remembered card to reset its access."
                    !hub.canForgetCard -> "Finish the current task before resetting access."
                    else -> "Ask for access again next time you connect this card. Your photos, backups, settings and other cards stay unchanged."
                })
                Action("Forget my Charmera",Mark.Usb,target!=null && hub.canForgetCard) {
                    if(target!=null) hub.forgetMyCharmera(target)
                }
            }
            LaunchedEffect(Unit) { scroll.bringIntoView() }
        }
    }
}

/** Deliberately separate activity. No USB intent filters, connection lifecycle,
 * Hub, background tasks or access to the user's library. */
internal class CameraPreviewActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Theme { CameraSimulator(exit=::finish) } }
    }
}

internal class SimulatorSession:ViewModel() {
    var sample by mutableStateOf<PreviewCamera?>(null)
}

@Composable internal fun CameraSimulator(session:SimulatorSession=viewModel(),exit:()->Unit) {
    val demo=session.sample
    val scenarios:()->Unit={ session.sample=null }
    val reset:()->Unit={ if(demo!=null) session.sample=PreviewCamera(demo.initial) }
    BackHandler(demo!=null,onBack=scenarios)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Surface(color=Gold,contentColor=Ink) {
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp).heightIn(min=52.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(enabled=demo!=null,role=Role.Button,onClickLabel="Change scenario",
                        onClick=scenarios).padding(horizontal=8.dp).heightIn(min=48.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            if(demo!=null) Text("PREVIEW",fontSize=11.sp,lineHeight=14.sp,fontWeight=FontWeight.Bold)
                            Text(demo?.scene?.title ?: "Camera simulator",fontWeight=FontWeight.Bold,maxLines=2,
                                lineHeight=17.sp,overflow=TextOverflow.Ellipsis)
                        }
                        if(demo!=null) Glyph(Mark.Down,"Change scenario")
                    }
                    if(demo!=null) GlyphButton(Mark.Refresh,"Reset scenario",click=reset)
                    TextButton(onClick=exit) { Text("Exit",color=Ink,fontWeight=FontWeight.Bold) }
                }
            }
            if(demo==null) ScenarioPicker { session.sample=PreviewCamera(it) }
            else key(demo) {
                // Some shared help panels have links. Don't open a browser, a
                // mail client or a picker while the user is in the rehearsal.
                val links=remember { object:UriHandler {
                    override fun openUri(uri:String) { demo.notice="External links stay closed in preview." }
                } }
                CompositionLocalProvider(LocalUriHandler provides links) { PreviewSession(demo) }
            }
        }
    }
}

@Composable private fun ScenarioPicker(select:(Scene)->Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val groups=Scene.entries.filter { it.title.contains(query.trim(),true) ||
        it.group.title.contains(query.trim(),true) }.groupBy { it.group }
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
        Column(Modifier.widthIn(max=680.dp).fillMaxHeight().padding(horizontal=18.dp)) {
            OutlinedTextField(query,{ query=it },Modifier.fillMaxWidth().padding(vertical=10.dp),
                label={ Text("Find a scenario") },singleLine=true,
                leadingIcon={ Glyph(Mark.Search) },trailingIcon={
                    if(query.isNotEmpty()) GlyphButton(Mark.Close,"Clear search") { query="" }
                })
            key(query) {
                LazyColumn(contentPadding=PaddingValues(bottom=32.dp)) {
                    if(query.isBlank()) item {
                        Copy("No camera needed. Try any scenario with sample data. Tap the yellow title to switch or tap Reset to start over.")
                    }
                    if(groups.isEmpty()) item { Copy("No matching scenarios. Try “update” or “USB”.") }
                    groups.forEach { (group,rows) ->
                        item { Spacer(Modifier.height(18.dp));SmallLabel(group.title,MaterialTheme.colorScheme.secondary) }
                        items(rows,key={it.name}) { scene ->
                            LineAction(group.mark,scene.title) { select(scene) }
                            HorizontalDivider(color=MaterialTheme.colorScheme.outline.copy(alpha=.15f))
                        }
                    }
                }
            }
        }
    }
}

private enum class PreviewTab(val title:String,val icon:Mark) {
    CAMERA("Camera",Mark.Camera), SETTINGS("Settings",Mark.Tune)
}

@Composable private fun PreviewSession(demo:PreviewCamera) {
    val ui=remember(demo) { CameraUi(demo) }
    var tab by rememberSaveable { mutableStateOf(PreviewTab.CAMERA) }
    var gallery by rememberSaveable { mutableStateOf(false) }
    val scene=demo.scene
    val work=demo.work
    LaunchedEffect(work) {
        if(work!=null) { delay(950);demo.finish() }
    }
    LaunchedEffect(demo.notice) {
        if(demo.notice!=null) { delay(3100);demo.notice=null }
    }
    BackHandler(demo.remote || gallery || tab!=PreviewTab.CAMERA) {
        when {
            demo.remote -> demo.remote=false
            gallery -> gallery=false
            else -> tab=PreviewTab.CAMERA
        }
    }
    if(demo.remote) {
        PreviewRemote { demo.remote=false }
        return
    }
    Column(Modifier.fillMaxSize()) {
        if(work!=null) {
            Text(work.label,Modifier.fillMaxWidth().background(Ink).padding(10.dp),color=Paper)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if(demo.notice!=null) {
            Text(demo.notice.orEmpty(),Modifier.fillMaxWidth().background(Mint).padding(10.dp)
                .semantics { liveRegion=LiveRegionMode.Polite },color=Ink)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(scene) {
                when {
                    gallery -> PreviewGallery(demo) { gallery=false }
                    tab==PreviewTab.SETTINGS -> Page {
                        Headline("Settings")
                        CameraSettings(ui,demo::chooseDrive)
                    }
                    else -> CameraPage(ui,demo::chooseDrive,{_,_-> gallery=true },{})
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.SpaceEvenly) {
            PreviewTab.entries.forEach { option ->
                val selected=option==tab && !gallery
                val open:()->Unit={ tab=option;gallery=false }
                val semantic=Modifier.semantics { this.selected=selected }
                if(demo.restartTarget!=null)
                    IconButton(onClick=open,modifier=semantic) { Glyph(option.icon,option.title) }
                else TextButton(onClick=open,modifier=semantic) {
                    Glyph(option.icon,size=18)
                    Spacer(Modifier.width(6.dp))
                    Text(option.title,fontWeight=if(selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
            if(demo.restartTarget!=null) Button(onClick=demo::refresh,enabled=work==null) {
                Text("Simulate restart",fontSize=13.sp,lineHeight=15.sp)
            }
        }
    }
    if(demo.filePicker) AlertDialog(
        onDismissRequest={demo.filePicker=false},
        title={Title("Preview · Choose a file")},
        text={Copy("Try the result of selecting a valid or invalid file. No phone files are opened.")},
        confirmButton={Button(onClick={ demo.filePicker=false;demo.start(PreviewWork.DOWNLOAD) }) { Text("Kodak v008") }},
        dismissButton={TextButton(onClick={
            demo.filePicker=false
            demo.downloadError="This isn’t the verified Kodak v008 original. A modified backup cannot serve as the original."
        }) { Text("Wrong file") }}
    )
}

@Composable internal fun PreviewImport(demo:PreviewCamera,card:Card) {
    if(card.media.isEmpty() || demo.work!=null || card.pending.isNotEmpty() || card.problem!=null) return
    if(demo.imported) Copy("All readable originals are on this phone.")
    else Action("Import ${card.media.size} new files",Mark.Save,fill=Mint) { demo.start(PreviewWork.IMPORT) }
}

@Composable internal fun PreviewBackups(demo:PreviewCamera) {
    Panel {
        Title("Saved backups")
        if(demo.backups.isEmpty()) Copy("No backups yet.")
        BackupRows(demo.backups.mapIndexed { index,name ->
            BackupRow(index.toString(),name,"Sample backup ${index+1}",name=="Installed software")
        }.asReversed(),open={ demo.notice="Sample backups stay in preview." },
            lock={ if(demo.work!=null) "Wait for the current task to finish." else null },
            remove={ token-> demo.backups=demo.backups.filterIndexed { index,_-> index.toString()!=token } })
    }
}
