package computer.jakub.hackmera.ui

import android.app.Activity
import android.content.Intent
import computer.jakub.hackmera.RemoteActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.startupPanel
import computer.jakub.hackmera.R
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.transfer
import computer.jakub.hackmera.media.openPayload
import kotlinx.coroutines.flow.collectLatest
import java.io.File

private enum class Tab(val title:String, val mark: Mark) {
    CAMERA("Camera",Mark.Camera), GALLERY("Gallery",Mark.Photos),
    STUDIO("Films",Mark.Film), SETTINGS("Settings",Mark.Tune)
}

// Place transient status above the active controls. An earlier success
// message must never cover the next action, even with large system fonts.
@Stable internal class GalleryChrome(private val notices:SnackbarHostState) {
    fun dismissNotice() { notices.currentSnackbarData?.dismiss() }
    var bottom by mutableIntStateOf(0)
    var immersive by mutableStateOf(false)
}
internal val LocalGalleryChrome=staticCompositionLocalOf<GalleryChrome?> {null}
@Composable internal fun Modifier.galleryControls(expanded:Boolean=false):Modifier {
    val chrome=LocalGalleryChrome.current ?: return this
    DisposableEffect(chrome) {
        onDispose { chrome.bottom=0;chrome.immersive=false }
    }
    SideEffect { chrome.immersive=expanded }
    return onSizeChanged { chrome.bottom=it.height }
}

@Composable fun Hackmera(hub: Hub) = Theme {
    var tab by rememberSaveable { mutableStateOf(Tab.CAMERA) }
    var gallerySource by rememberSaveable { mutableStateOf<Int?>(null) }
    var galleryKey by rememberSaveable { mutableStateOf<String?>(null) }
    // A previous tab's notice can cover the first control on a short screen.
    val snackbar=remember(tab) { SnackbarHostState() }
    val chrome=remember(snackbar) { GalleryChrome(snackbar) }
    val holder=rememberSaveableStateHolder()
    var wasPending by rememberSaveable { mutableStateOf(false) }
    val pending=hub.pendingCheck!=null || hub.updates.pending!=null
    LaunchedEffect(pending) {
        if(pending && !wasPending) tab=Tab.CAMERA
        wasPending=pending
    }
    LaunchedEffect(hub,snackbar) { hub.notices.collectLatest { snackbar.showSnackbar(it) } }
    val context=LocalContext.current
    val picker=rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        hub.folderResult(if(result.resultCode==Activity.RESULT_OK) result.data?.data else null)
    }
    fun openPicker(automatic:CameraCard?) {
        if(!hub.chooseFolder(automatic)) return
        runCatching {
            picker.launch(cameraPicker(context,hub.hardwareSeen,hub.reconnectTarget,automatic?.volume))
        }.onFailure {
            hub.folderResult(null)
            hub.problem="Android couldn’t open the camera drive. Check the connection and tap Choose camera drive."
        }
    }
    val pick:()->Unit={ openPicker(null) }
    val prompt=hub.automaticPicker
    LaunchedEffect(prompt) {
        if(prompt!=null) openPicker(prompt)
    }
    BackHandler(tab!=Tab.CAMERA){ tab=Tab.CAMERA }
    val colors=MaterialTheme.colorScheme
    val landscape=androidx.compose.ui.platform.LocalConfiguration.current.orientation==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val immersive=chrome.immersive && tab==Tab.GALLERY
    Scaffold(
        contentWindowInsets=WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal+WindowInsetsSides.Top),
        snackbarHost = {
            val bottom=with(LocalDensity.current) { chrome.bottom.toDp() }
            key(snackbar) { SnackbarHost(snackbar,Modifier.padding(bottom=bottom).testTag("status-notice")) }
        },
        bottomBar = {
            if(immersive || landscape) Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            else Column {
                HorizontalDivider(color=colors.onSurface.copy(alpha=.20f))
                NavigationBar(containerColor=colors.surface,tonalElevation=0.dp) {
                    Tab.entries.forEach { page ->
                        // Reserve space for the longer tab names on smaller screens.
                        val width=when(page) { Tab.STUDIO->1.36f;Tab.SETTINGS->1.08f;else->1f }
                        NavigationBarItem(modifier=Modifier.weight(width),selected=tab==page,onClick={tab=page},
                            icon={
                                if(page==Tab.SETTINGS) SettingsIcon(hub.appUpdates.state)
                                else Glyph(page.mark,size=24)
                            },
                            label={BasicText(page.title,maxLines=1,
                                style=LocalTextStyle.current.copy(color=colors.onSurface,letterSpacing=0.sp,
                                    fontWeight=if(page==tab)FontWeight.Bold else FontWeight.Medium),
                                autoSize=TextAutoSize.StepBased(9.sp,12.sp,.5.sp))},
                            colors=NavigationBarItemDefaults.colors(selectedIconColor=colors.surface,selectedTextColor=colors.onSurface,
                                indicatorColor=colors.onSurface,unselectedIconColor=colors.onSurface,unselectedTextColor=colors.onSurface))
                    }
                }
            }
        }
    ) { margins ->
        Row(Modifier.fillMaxSize().padding(margins).consumeWindowInsets(margins)) {
            if(landscape && !immersive) {
                Column(Modifier.width(68.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                    Tab.entries.forEach { page ->
                        IconToggleButton(checked=page==tab,onCheckedChange={tab=page},
                            modifier=Modifier.padding(vertical=3.dp).size(52.dp),
                            colors=IconButtonDefaults.iconToggleButtonColors(contentColor=colors.onSurface,
                                checkedContainerColor=colors.onSurface,checkedContentColor=colors.surface)) {
                            if(page==Tab.SETTINGS) SettingsIcon(hub.appUpdates.state,page.title)
                            else Glyph(page.mark,page.title,size=24)
                        }
                    }
                }
                VerticalDivider(color=colors.onSurface.copy(.18f))
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                val inlineProgress=hub.syncingChanges || tab==Tab.GALLERY && hub.busy!=null &&
                    hub.busy !in listOf("Saving and verifying","Checking backup","Importing originals","Moving RAWs to this phone","Saving developed JPEGs","Preparing to share")
                Column(Modifier.fillMaxSize()) {
                    if (hub.busy!=null && !inlineProgress) {
                        Row(Modifier.fillMaxWidth().background(Ink).padding(horizontal=16.dp).heightIn(min=48.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Text(hub.busy.orEmpty(),Modifier.weight(1f),color=Paper)
                            if(hub.busy in listOf("Saving and verifying","Checking backup","Importing originals","Moving RAWs to this phone","Saving developed JPEGs","Preparing to share")) TextButton(onClick=hub::cancel) { Text("Cancel",color=Gold) }
                        }
                        if(hub.progress>0f) LinearProgressIndicator(progress={hub.progress},modifier=Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if(!immersive || hub.syncingChanges) SyncStrip(hub)
                    holder.SaveableStateProvider(tab.name) {
                        when(tab) {
                            Tab.CAMERA -> key(hub.pendingCheck!=null) {
                                CameraPage(remember(hub) { CameraUi(hub) },pick,{ source,photo ->
                                    holder.removeState(Tab.GALLERY.name)
                                    gallerySource=source
                                    galleryKey=photo
                                    tab=Tab.GALLERY
                                },{ look ->
                                    if(look!=null) {
                                        hub.active=look
                                        holder.removeState(Tab.STUDIO.name)
                                    }
                                    tab=Tab.STUDIO
                                })
                            }
                            Tab.GALLERY -> CompositionLocalProvider(LocalGalleryChrome provides chrome) {
                                Gallery(hub,pick,{ tab=Tab.STUDIO },gallerySource,galleryKey)
                            }
                            Tab.STUDIO -> Studio(hub)
                            Tab.SETTINGS -> Settings(hub,pick)
                        }
                    }
                }
                // Gallery operations should never move the image or the next tap target.
                if(inlineProgress && !hub.syncingChanges) {
                    val label=hub.busy.orEmpty()
                    LinearProgressIndicator(modifier=Modifier.fillMaxWidth().align(Alignment.TopCenter)
                        .semantics { this.contentDescription=label })
                }
            }
        }
    }
    hub.problem?.let {
        AlertDialog(onDismissRequest={ hub.problem=null },title={Title("Check before continuing")},
            text={Copy(it)},confirmButton={TextButton(onClick={hub.problem=null}) { Text("Close") }})
    } ?: if(hub.phoneLibrary.showSetup) LibrarySetupDialog(hub) else GallerySyncDialog(hub)
}

@Composable fun Brand() {
    val bitmap=ImageBitmap.imageResource(R.drawable.hackmera)
    val ratio=bitmap.width.toFloat()/bitmap.height
    Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
        Image(BitmapPainter(bitmap,filterQuality=FilterQuality.None),contentDescription="hackmera 1995",
            modifier=Modifier.widthIn(max=129.dp*ratio).fillMaxWidth().aspectRatio(ratio))
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun CameraOverview(
    title:String, bars:Int?, counts:List<Pair<String,Int>>,
    space:String, ready:Boolean, disconnect:()->Unit, gallery:()->Unit,
    notice:@Composable ColumnScope.()->Unit={}
) {
    Panel(background=Ink) {
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
            verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Title("Charmera")
                    BatteryIndicator(bars)
                }
                SmallLabel(title,Mint)
            }
            QuietButton(onClick=disconnect,enabled=ready) { Text("Disconnect",color=Gold) }
        }
        HorizontalDivider(color=Paper.copy(alpha=.22f))
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            for((name,count) in counts) {
                Column(Modifier.semantics(mergeDescendants=true) {}) {
                    Headline(count.toString())
                    SmallLabel(name,Mint)
                }
            }
        }
        Copy(space)
        notice()
        Action("Open gallery",Mark.Photos,ready,Gold,gallery)
    }
}

@Composable private fun CameraDetails(hub:CameraUi,card:Card,photo:()->Unit) {
    var expanded by rememberSaveable(card.drive.id) { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth().clickable { expanded=!expanded }.heightIn(min=48.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Glyph(Mark.Info)
            Text("Camera details",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
            Glyph(if(expanded) Mark.Down else Mark.Right,if(expanded) "Collapse" else "Expand")
        }
        if(expanded) {
            val report=hub.live.report
            if(report!=null) {
                Copy("Sensor · "+report.sensorName)
                hub.live.link?.let { Copy("Display · 0x"+it.panel.toString(16)) }
                if(report.board!=0) Copy("Board · "+report.board)
            } else if(card.lastReport!=null) Copy("Last recorded on this card · Hackmera ${card.lastReport.version}")
            else if(card.installed) Copy("On this card · Hackmera ${card.software?.version}")
            if(report==null && hub.live.identity==null) card.photoHint?.let { Copy(it) }
            StartCheck(hub,card)
            LineAction(Mark.Refresh,"Refresh camera",click=hub::refresh)
            if(report==null && !hub.live.identityMode) LineAction(Mark.Photos,"Check an original JPEG","Read the photo header on this phone.",photo)
            QuietButton(onClick={hub.disconnect(forget=true)},modifier=Modifier.fillMaxWidth(),enabled=hub.busy==null) { Text("Disconnect and forget drive") }
        }
    }
}

internal enum class CameraRoute { CAMERA, SOFTWARE, REMOTE_UPDATE }

// Keep the selected sheet while the camera is in Remote. The same selection
// must resume verification as soon as the drive is available again.
internal fun cameraRoute(softwareOpen:Boolean,checking:Boolean,required:Boolean,
                         remotes:Int,storage:Boolean,pending:Boolean,phase:HybridUpdate.Phase)=when {
    checking -> CameraRoute.CAMERA
    !required && remotes==1 && !storage && pending && phase==HybridUpdate.Phase.NONE -> CameraRoute.REMOTE_UPDATE
    softwareOpen -> CameraRoute.SOFTWARE
    else -> CameraRoute.CAMERA
}

// Never suggest a restart into Remote while a card may still need recovery.
// An actual Remote USB device is handled separately, even before an update is confirmed.
internal fun remoteGuideAvailable(phase:HybridUpdate.Phase,pending:Boolean,card:Card?):Boolean {
    if(pending || phase!=HybridUpdate.Phase.NONE && phase!=HybridUpdate.Phase.CONFIRMED) return false
    if(card==null) return true
    return card.installed && card.pending.isEmpty() && !card.updating && !card.installing && !card.restoring &&
        HybridKit.remoteMenu(card.software?.version)
}

internal const val RemoteToFiles="Stop recording and wait for saving to finish. In Remote, go back to SELECT MODE and tap Switch to files. If the button is missing or the drive doesn’t appear, unplug and reconnect from that menu."

@Composable internal fun RemotePanel(count:Int,ready:Boolean,opening:Boolean,open:()->Unit) {
    Panel(background=Ink) {
        Title(if(count==1) "Remote detected" else "Multiple cameras detected")
        when {
            count!=1 -> Copy("Connect just one camera.")
            opening -> ConnectionProgress("Opening remote…")
            !ready -> ConnectionProgress("Finishing the current task…")
            else -> {
                Action("Open remote",Mark.Camera,fill=Gold,click=open)
                Copy("Allow USB access if asked. Turn your phone sideways.")
            }
        }
    }
}

@Composable private fun ConnectStep(number:String,instruction:String,hint:String?=null,screen:Boolean=false,
                                    showMenuKey:Boolean=false) {
    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        val badgeSize=with(LocalDensity.current) { maxOf(26.dp,20.sp.toDp()) }
        Box(Modifier.size(badgeSize).background(Gold,CircleShape),contentAlignment=Alignment.Center) {
            Text(number,color=Ink,fontWeight=FontWeight.Bold,fontSize=14.sp,lineHeight=16.sp)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(instruction,fontSize=16.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold)
            if(hint!=null) {
                if(showMenuKey) MenuKeyHint(hint) else Text(hint,fontSize=14.sp,lineHeight=19.sp)
            }
            if(screen) Text("REMOTE - CONNECT USB",Modifier.background(Ink,RoundedCornerShape(6.dp)).padding(8.dp,5.dp),
                color=Gold,fontWeight=FontWeight.Bold,fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,
                fontSize=13.sp,lineHeight=17.sp)
        }
    }
}

@Composable internal fun RemoteGuide(version:String?,waiting:Boolean=false,ready:Boolean=true,dismiss:()->Unit) {
    val older=version in listOf("0.3.4-dev","0.3.5-dev","0.3.6-dev")
    var help by rememberSaveable(version,ready) { mutableStateOf(false) }
    val stepsScroll=rememberScrollState()
    AlertDialog(onDismissRequest={ if(help)help=false else dismiss() },title={
        when {
            help -> Title("Remote help")
            waiting && ready -> ConnectionProgress("Waiting for Remote…")
            else -> Title("Camera remote")
        }
    },text={
        if(!ready) {
            ConnectionProgress("Keep the camera connected until the transfer finishes.")
        } else if(help) {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Copy("If the USB screen appears, unplug and start again at SELECT MODE.")
                Copy(when {
                    older -> "Keep Up held down as you plug in the cable. Release after 3 seconds."
                    version==null -> "On Hackmera 0.3.4 to 0.3.6, hold Up while connecting. Release after 3 seconds. Original Kodak software has no Remote mode."
                    else -> "Wait for REMOTE - CONNECT USB before plugging in. Tap Down to cancel."
                })
                Copy("Use a USB-C cable that supports data transfer.")
            }
        } else Column(Modifier.verticalScroll(stepsScroll),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            if(version==null) Copy("Requires Hackmera 0.3.4 or later.")
            ConnectStep("1",if(waiting)"Turn on the unplugged camera." else "Unplug and turn on the camera.",
                "In Photo, tap Power once for the menu.",showMenuKey=true)
            if(older) {
                ConnectStep("2","At SELECT MODE, hold Up and plug into your phone.")
                ConnectStep("3","Release Up after 3 seconds.","Then tap Open remote.")
            } else {
                ConnectStep("2","At SELECT MODE, hold Up until you see",screen=true)
                ConnectStep("3","Release Up. Plug into your phone within 20 seconds.","Then tap Open remote.")
            }
        }
    },dismissButton=if(!ready)null else {{
        TextButton(onClick={help=!help}) { Text(if(help)"Back to steps" else "Need help?") }
    }},confirmButton={TextButton(onClick=dismiss) { Text("Close") }})
}

@Composable internal fun CameraPage(hub:CameraUi, pick:()->Unit, gallery:(Int,String?)->Unit, studio:(String?)->Unit) {
    var sheet by rememberSaveable { mutableStateOf(if(hub.sample?.openSoftware==true) "firmware" else "") }
    val review=hub.device?.updates?.pending
    val required=review!=null || hub.installPending || hub.restorePending || hub.restoreGuide
    LaunchedEffect(review,hub.installPending,hub.restorePending,hub.restoreGuide) {
        if(required) sheet="firmware"
    }
    val card=hub.card
    val ready=hub.busy==null
    val route=cameraRoute(softwareOpen=sheet=="firmware",checking=hub.pendingCheck!=null || hub.startupCount>0,
        required=required || !ready,remotes=hub.remotes,storage=card!=null || hub.hardwareSeen,
        pending=hub.transferPending,phase=hub.transfer)
    val guidanceSafe=!required && hub.pendingCheck==null && hub.startupCount==0 &&
        remoteGuideAvailable(hub.transfer,hub.transferPending,card)
    val guide=hub.remotes==0 && guidanceSafe
    if(route==CameraRoute.SOFTWARE) {
        SoftwarePage(hub,pick) { sheet="";hub.closeSoftware() }
        return
    }
    val context=LocalContext.current
    val device=hub.device
    val photo=if(device==null) null else rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if(uri!=null) device.runTask("Reading JPEG header", {
            context.contentResolver.openInputStream(uri)?.use { jpegHint(it.prefix(1424)) }
        }) { device.problem=it ?: "No matching header. Use a JPEG saved directly by the original camera." }
    }
    // A hot-plug can replace a long page while the user is scrolled to its bottom.
    Page(scrollKey=hub.remotes>0) {
        Row(Modifier.fillMaxWidth().heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("hackmera",fontWeight=FontWeight.Black,fontSize=27.sp,letterSpacing=(-1.5).sp,modifier=Modifier.weight(1f))
            GlyphButton(Mark.Book,"Camera guide") { sheet="shortcuts" }
            Row(Modifier.clip(CircleShape).background(if(card!=null) Mint else Gold).padding(10.dp,6.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).background(Ink,CircleShape))
                SmallLabel(if(hub.startupCount>0) "Startup test" else if(hub.remotes>0) "Remote" else if(card!=null && !hub.canWriteCard) "Read only" else if(card!=null && !hub.hardwareSeen) "Folder" else if(card!=null) "Connected" else if(hub.hardwareSeen) "USB found" else "Offline",Ink)
            }
        }
        if(hub.device!=null && startupPanel(hub.device) && card==null) return@Page
        if(device!=null && hub.remotes==0 && !required &&
            hub.pendingCheck==null && !hub.transferPending) LibraryPanel(device,intro=true)
        if(hub.remotes>0 && hub.pendingCheck==null) {
            var opening by rememberSaveable { mutableStateOf(false) }
            val remote=if(device==null) null else rememberLauncherForActivityResult(StartActivityForResult()) { opening=false }
            RemotePanel(hub.remotes,ready,opening) {
                if(remote==null) hub.sample?.openRemote()
                else if(!opening) {
                    opening=true
                    remote.launch(Intent(context,RemoteActivity::class.java))
                }
            }
            val verifyUpdate=route==CameraRoute.REMOTE_UPDATE
            if(!guidanceSafe && !verifyUpdate) {
                if(card==null) SoftwareLink(hub) { sheet="firmware" }
            } else if(verifyUpdate) Panel(background=Gold) {
                Title("Switch to files to check the update")
                Copy(RemoteToFiles)
            } else {
                var files by rememberSaveable { mutableStateOf(false) }
                Panel {
                    Row(Modifier.fillMaxWidth().clickable { files=!files }.heightIn(min=48.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Text("Back to files",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                        Glyph(if(files)Mark.Down else Mark.Right,if(files)"Collapse" else "Expand")
                    }
                    androidx.compose.animation.AnimatedVisibility(files) { Copy(RemoteToFiles) }
                }
            }
            if(card==null) return@Page
        }
        if(hub.live.offered && hub.pendingCheck!=null) LiveInformation(hub)
        if(hub.pendingCheck==null) HardwareNotice(hub)
        val priority=review!=null || hub.installPending || hub.restorePending || hub.softwareNotice!=null || hub.device?.updates?.offer!=null || hub.hybridOffered || hub.transferPending ||
            hub.transfer!=HybridUpdate.Phase.NONE
        if(priority && card==null) SoftwareLink(hub) { sheet="firmware" }
        if(hub.pendingCheck!=null) {
            CheckInProgress(hub,pick)
            return@Page
        }
        if(card==null) {
            val showRecentFirst=!device?.phone.isNullOrEmpty() && !hub.hardwareSeen
            if(device!=null && showRecentFirst) PhoneShelf(device,{ gallery(1,it) },studio)
            Panel(background=Ink) {
                if(device?.phone.isNullOrEmpty()) Brand()
                if(hub.hardwareSeen && hub.ejected) {
                    Title("Card disconnected")
                    Copy("Android released the card. Unplug the camera and plug it back in to reopen the drive.")
                } else if(hub.paused && hub.saved!=null) {
                    Title("Camera disconnected")
                    Copy("Reconnect to open your saved drive or choose a different camera.")
                } else if(hub.hardwareSeen) {
                    Title("Allow access to the camera")
                    Copy("When you see DCIM, tap Use this folder, then Allow. Leave DCIM closed. Hackmera will remember this card.")
                } else {
                    Title("Connect your Charmera")
                    Copy("Leave the card inside and plug in a USB-C data cable. The first time Android opens the card, tap Use this folder, then Allow.")
                }
                if(hub.live.offered) ConnectionNotice(hub)
                if(hub.saved!=null) {
                    Action("Reconnect",Mark.Usb,ready,Gold,hub::reconnect)
                    QuietButton(onClick=pick,enabled=ready) { Text("Choose a different drive",color=Paper) }
                } else Action("Choose camera drive",Mark.Usb,ready,Gold,pick)
            }
            if(device!=null && !showRecentFirst) PhoneShelf(device,{ gallery(1,it) },studio)
            if(!priority) SoftwareLink(hub) { sheet="firmware" }
            if(guide) Panel {
                LineAction(Mark.Camera,"Camera remote","Control the camera from your phone.") { sheet="remote" }
            }
            if(hub.saved!=null) QuietButton(onClick={hub.disconnect(forget=true)},modifier=Modifier.fillMaxWidth(),enabled=ready) { Text("Forget saved drive") }
        } else {
            val live=hub.live.report
            val space=if(card.freeBytes!=null) sizeLabel(card.freeBytes)+" free"+
                (card.shotEstimate(device?.automaticRawMove==true)?.let { " · $it" } ?: "")
                else sizeLabel(card.mediaBytes)+" of photos and videos"
            CameraOverview(live?.let { "Hackmera ${it.version}" } ?: "Camera card",live?.battery,
                listOf("Photos" to card.photos,"RAW" to card.raw,"Videos" to card.videos),
                space,ready,{ hub.disconnect() },{gallery(0,null)}) {
                ConnectionNotice(hub)
                if(!required && hub.pendingCheck==null && !hub.transferPending) {
                    if(device!=null) NewOriginals(device,card) else PreviewImport(checkNotNull(hub.sample),card)
                }
            }
            if(guide) Panel {
                LineAction(Mark.Camera,"Camera remote","Control the camera from your phone.") { sheet="remote" }
            }
            if(priority) SoftwareLink(hub) { sheet="firmware" }
            hub.cardWriteWarning?.let { Panel(background=Gold) { Title("Card access"); Copy(it) } }
            if (card.pending.isNotEmpty() && !hub.installPending && !hub.restorePending) Panel(background=Gold) {
                Title("Update files found")
                Copy("Keep the camera connected until you know what was copied. The next startup could install an update.")
                card.pending.forEach { Copy(it.name+" · "+sizeLabel(it.size)) }
            }
            if(!hub.installPending && hub.transfer==HybridUpdate.Phase.NONE) card.problem?.let { Panel(background=Gold){ Title("Read-only check"); Copy(it) } }
            if(!card.drive.canWrite && hub.cardWriteWarning==null)
                Panel { LineAction(Mark.Usb,"Choose drive with write access",click=pick) }
            Panel {
                Title("Back up to this phone")
                Copy("A full backup includes your media, settings, film simulations and software files on the card.")
                Action("Full card backup",Mark.Save,ready && card.files.isNotEmpty()) { hub.backup(true) }
                OutlinedButton(onClick={hub.backup(false)},enabled=ready && card.media.isNotEmpty(),
                    modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) { Text("Photos and videos only") }
                Copy("Card backups can’t restore the camera’s internal software.")
            }
            if(!priority) SoftwareLink(hub) { sheet="firmware" }
            if(card.installed) Panel {
                Title("On your camera")
                LineAction(Mark.Info,"Controls & shortcuts","Film simulations, settings, flash and delete") { sheet="shortcuts" }
            }
            CameraDetails(hub,card) { if(photo!=null) photo.launch(arrayOf("image/jpeg")) else hub.sample?.checkPhoto() }
        }
        if(device!=null) BackupList(device) else PreviewBackups(checkNotNull(hub.sample))
    }
    if(sheet=="remote") {
        // Keep the correct steps visible while USB is unplugged. Never open
        // a stream on attachment. The user still chooses Open remote.
        var lastVersion by rememberSaveable { mutableStateOf(card?.software?.version) }
        val version=if(card==null)lastVersion else card.software?.version
        if(card!=null) SideEffect { lastVersion=version }
        if(!guide) LaunchedEffect(Unit) { sheet="" }
        else RemoteGuide(version,waiting=card==null && !hub.hardwareSeen,
            ready=ready && !hub.live.syncing && !hub.live.transferring) { sheet="" }
    }
    if(sheet=="shortcuts") CameraGuide(card?.software?.version,guide && ready) { sheet="" }
}

@Composable private fun BackupList(hub: Hub) {
    val context=LocalContext.current
    var which by rememberSaveable { mutableStateOf("") }
    val save=rememberLauncherForActivityResult(CreateDocument("application/zip")) { target ->
        val backup=hub.backups.firstOrNull { it.token==which }
        val file=backup?.file
        if (target!=null && file!=null) hub.runTask("Exporting backup",{
            val resolver=context.contentResolver
            val bytes=checkNotNull(backup).bytes
            val hash=file.openPayload(bytes).use { src ->
                requireNotNull(resolver.openOutputStream(target)).use { transfer(src,it,bytes) }
            }
            requireNotNull(resolver.openInputStream(target)).use { check(hash==transfer(it,null,bytes)) { "The exported copy failed verification." } }
        }) { hub.note("Export verified.") }
    }
    val importZip=rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if(uri!=null) hub.importBackup(document=uri)
    }
    val importWeb=rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if(uri!=null) hub.importBackup(web=uri)
    }
    var selected by rememberSaveable { mutableStateOf("") }
    hub.backups.firstOrNull { it.token==selected }?.let { archive ->
        val file=archive.file
        val row=archive.row()
        AlertDialog(onDismissRequest={selected=""},title={Title(row.label)},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Copy(row.detail)
                if(file.name!=row.label) Copy(file.name)
                if(archive.software) {
                    Copy("This private chip copy can include personal photos. Store it securely. Never put it on the card as a firmware update.")
                } else {
                    Copy("Import the originals to your private phone gallery. Choose which ones to copy back later.")
                    Action("Import media",Mark.Photos,hub.busy==null) {selected="";hub.importBackup(file=file)}
                }
                OutlinedButton(onClick={selected="";which=archive.token;save.launch(file.name)},
                    enabled=hub.busy==null,modifier=Modifier.fillMaxWidth()) { Text("Export ZIP") }
            }
        },confirmButton={TextButton(onClick={selected=""}){Text("Close")}})
    }
    Panel {
        Title(if(hub.backups.isEmpty()) "Open a backup" else "Saved backups")
        if(hub.backups.isNotEmpty()) Copy("Tap a backup to export it or recover media. Before uninstalling, export important backups or check Settings → Saved library.")
        BackupRows(hub.backups.map { it.row() },open={ selected=it },
            lock={ token-> hub.backups.firstOrNull { it.token==token }?.let(hub::backupLock) },
            remove={ token-> hub.backups.firstOrNull { it.token==token }?.let(hub::removeBackup) })
        LineAction(Mark.Photos,"Import from a ZIP","Copy verified photos and videos to this phone.") {
            if(hub.busy==null) importZip.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))
        }
        LineAction(Mark.Upload,"Open a web app backup","Choose a dated folder containing backup.json.") {
            if(hub.busy==null) importWeb.launch(null)
        }
    }
}
