package computer.jakub.hackmera.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import java.lang.ref.WeakReference
import java.util.UUID
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val soundNames = listOf("Startup","Shutdown","Shutter","Button clicks","System beep")
private val dateNames = listOf("Off","Date","Date + time")
private val dateOrder = listOf("Y–M–D","D–M–Y","M–D–Y")
private val startNames = listOf("Menu","Photo","Video")
private val flashNames = listOf("Auto","On","Off")

@Composable fun Settings(hub: Hub,pick:()->Unit) {
    val archive=hub.settingsArchive
    val save=rememberLauncherForActivityResult(CreateDocument("application/zip")) { archive.complete(hub,it) }
    val export:(Card,List<Simulation>,Preferences)->Unit={ card,films,settings ->
        try {
            archive.prepare(hub,card,films,settings)
            save.launch("Hackmera-settings.zip")
        } catch(e:Exception) {
            archive.complete(hub,null)
            hub.problem=if(e is IllegalArgumentException || e is IllegalStateException) e.message
                else "Couldn’t open the file picker. Your camera is unchanged."
        }
    }
    var about by rememberSaveable { mutableStateOf(false) }
    if(about) {
        AboutHackmera(hub.builtins) { about=false }
        return
    }
    Page {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            Headline("Settings")
            GlyphButton(Mark.Info,"About Hackmera") { about=true }
        }
        SmallLabel("This phone",MaterialTheme.colorScheme.secondary)
        Panel { AppearancePicker() }
        Panel {
            Title("When connected")
            Choice("Auto-sync gallery",
                if(hub.automaticRawMove) "Also copy new JPEGs and videos. Keep them on the camera."
                else "Copy new originals here. Keep them on the camera.",
                hub.automaticImport) { hub.allowAutomaticImport(it) }
            MoveRawSetting(hub)
            Choice("Auto-import film simulations",
                "Save new camera versions on this phone. Only send simulations you choose.",
                hub.automaticSimulations) { hub.allowAutomaticSimulations(it) }
            Choice("Auto-sync date and time","Use this phone’s local time on supported cameras.",
                hub.automaticClock) { hub.allowAutomaticClock(it) }
        }
        Panel {
            Title("Phone gallery")
            if(android.os.Build.VERSION.SDK_INT<29) Copy("Imports stay private. In Gallery → Phone, open a JPEG, RAW file or video and choose Save gallery copy to make it available to Google Photos.")
            else Choice("Show imports in Google Photos",
                "Share new imports with your phone gallery. Google Photos may back them up.",
                hub.galleryPublic) { hub.setVisibility(it) }
            GalleryPrivacySettings(hub)
        }
        archive.pending?.let { receipt ->
            val c=hub.card
            val same=c!=null && receipt.matches(c)
            if(c==null || same) Panel {
                Title("Apply your settings ZIP")
                Copy("1. Extract the ZIP on a computer. Keep a copy of the old HACKMERA.DAT before replacing it beside DCIM on this card.")
                Copy("2. Wait for copying to finish. Restart the camera, reconnect it here and check the copy.")
                if(same) Action("Check copy",Mark.Check,hub.manualSettingsAllowed(c)) {
                    hub.verifyManualSettings(c,receipt)
                }
                QuietButton(onClick=archive::forget,enabled=hub.busy==null) { Text("Dismiss instructions") }
            }
        }
        CameraSettings(remember(hub) { CameraUi(hub) },pick,export)
        SupportButton()
        DeveloperSettings(hub)
    }
}

@Composable internal fun CameraSettings(hub:CameraUi,pick:()->Unit,
    export:((Card,List<Simulation>,Preferences)->Unit)?=null) {
    val p=hub.settings
    val c=hub.card
    val installed=c?.takeIf { it.installed }
    val early=installed?.config?.target!=BuildFamily.LATE
    val link=hub.live.link?.takeIf { it.hardware==HardwareMatch.SUPPORTED && it.matches(installed) }
    SmallLabel("Charmera",MaterialTheme.colorScheme.secondary)
    if(installed==null) {
        Panel {
            when {
                hub.remotes>0 -> {
                    Title("Remote is connected")
                    Copy("Switch back to the camera drive to change its settings.")
                }
                c!=null -> {
                    Title(if(c.problem!=null) "Camera files need attention" else if(c.afterRestore) "Kodak camera" else "Camera drive connected")
                    Copy(if(c.problem!=null) "Check the camera files in Camera. Settings are unavailable for this card."
                        else "You can browse and back up your photos. Camera preferences need a working Hackmera installation.")
                }
                hub.hardwareSeen -> {
                    Title("USB connected")
                    Copy("Choose the drive containing DCIM to load your settings.")
                    Action("Choose camera drive",Mark.Usb,hub.busy==null,click=pick)
                }
                else -> {
                    Title("Camera preferences")
                    Copy("Connect a Charmera with Hackmera to change how it shoots.")
                }
            }
        }
        return
    }
    Panel(background=Ink) {
        Title("Camera preferences")
        run {
            val cfg=checkNotNull(installed.config)
            val ready=hub.busy==null
            val review=hub.syncReview
            if(review!=null) SyncWarning(review,p==cfg.settings && hub.canWriteCard,ready) {
                hub.reviewSync(installed,it)
            } else Copy(when {
                installed.applied==false -> "The camera hasn’t confirmed these settings. Restart it and reconnect to check."
                cfg.hasSavedState -> "Saved on the camera."
                else -> "Saved on the card."
            })
            PendingSettings(installed,cfg.settings,p,ready,hub::updateSettings)
            SyncButton(hub,export)
            QuietButton(onClick=hub::refresh,enabled=ready) { Text("Refresh camera",color=Paper) }
        }
    }
    CameraClock(hub)
    PhotoStampSettings(installed?.software,p,link?.stamp,link?.camera?.time,installed?.stampAtStartup,hub::updateSettings)
    Panel {
        Title("Start in")
        Options(startNames,p.start) { hub.updateSettings(p.copy(start=it)) }
        Title("Photo flash")
        Options(flashNames,p.flash) { hub.updateSettings(p.copy(flash=it)) }
        Choice("Remember last filter or simulation","Use the last filter or film simulation when you turn the camera on.",p.remember) {
            hub.updateSettings(p.copy(remember=it))
        }
    }
    Panel {
        Title("Capture")
        if(!early) Copy("This installed build doesn't support RAW or extra detail.")
        Choice("RAW + JPEG","Save a RAW file alongside the JPEG from one exposure.",p.raw,early) {
            hub.updateSettings(p.copy(raw=it))
        }
        Choice("Extra detail","Use a 960 × 720 source for Normal and film simulations when memory allows. Original effects use 800 × 600.",p.detail,early) {
            hub.updateSettings(p.copy(detail=it))
        }
    }
    OriginalFilters(p,installed.config?.active,hub::updateSettings)
    Panel {
        Title("Camera sounds")
        soundNames.forEachIndexed { index,name ->
            val fixed=index==0 && !p.delayedStartup
            Choice(name,if(fixed) "Plays before the camera reads the card. Only installations with delayed startup can mute this sound." else null,
                fixed || p.sounds and (1 shl index) != 0,!fixed) {
                hub.updateSettings(p.copy(sounds=p.sounds xor (1 shl index)))
            }
        }
    }
    SyncButton(hub,export)
}

@Composable private fun SyncButton(hub:CameraUi,export:((Card,List<Simulation>,Preferences)->Unit)?) {
    if(hub.device!=null) SyncButton(hub.device,export)
    else {
        val demo=checkNotNull(hub.sample)
        val cfg=demo.card?.config ?: return
        SyncPanel(demo.scene.name,cfg,demo.library,demo.draft,hub.canWriteCard && hub.busy==null,
            demo.warning,demo.syncReview?.issue?.message,{_,_->},sync=demo::sync)
    }
}

/** PhotoStamp belongs to the v008 card file. Independent camera builds use
 * separate photo, video and date-order fields, which v008 cannot apply. */
@Composable internal fun PhotoStampSettings(
    software:Software?,p:Preferences,atConnection:Int?,clock:LocalDateTime?,atStartup:Int?,update:(Preferences)->Unit
) {
    val preview=software==null
    val early=software?.family==BuildFamily.EARLY
    Panel {
        Title("Photo stamp")
        if(preview || early && HybridKit.stampMenu(software?.version)) {
            val live=atConnection?.takeIf { !preview && it in dateNames.indices }
            val startup=atStartup?.takeIf { !preview && it in dateNames.indices }
            val selected=when {
                p.photoStamp.code>=2 -> p.photoStamp.code-2
                live!=null -> live
                startup!=null -> startup
                preview -> 0
                else -> -1
            }
            Copy("Print the date with or without the time on JPEGs. The camera controls the clock and date order. RAW files stay clean.")
            if(preview) Copy("Preview only. Connect a camera running Hackmera to save a choice.")
            else if(live!=null) Copy("At USB connection · ${dateNames[live]}")
            else if(startup!=null) Copy("At startup · ${dateNames[startup]}")
            else if(selected<0) Copy("The camera’s Photo Date switch is in control. Choose a mode to override it.")
            val example=clock ?: remember { LocalDateTime.now() }
            val date=example.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val time=example.format(DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT))
            val examples=listOf("Leave the photo unmarked","Example · $date","Example · $date $time")
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                dateNames.forEachIndexed { i,name ->
                    Row(Modifier.fillMaxWidth().heightIn(min=56.dp)
                        .selectable(selected==i,role=Role.RadioButton) {
                            update(p.copy(photoStamp=PhotoStamp.read(i+2)))
                        }.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(selected==i,onClick=null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name)
                            Text(examples[i],style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if(!preview) Copy("On the camera, open Date & Time and scroll down to Photo Stamp.")
        } else if(early && software?.version=="0.3.0-dev") {
            Choice("Add time to date","Turn Photo Date on in Date & Time on the camera.",p.photoStamp==PhotoStamp.LEGACY_TIME) {
                update(p.copy(photoStamp=if(it) PhotoStamp.LEGACY_TIME else PhotoStamp.CAMERA))
            }
        } else if(software?.family==BuildFamily.UNSPECIFIED && p.stamps!=null) {
            val current=p.stamps
            fun change(s:StampSettings)=update(p.copy(stamps=s))
            Copy("Print the date or date and time on JPEGs. RAW files stay clean.")
            Options(dateNames,current.photo) { change(current.copy(photo=it)) }
            Choice("Video timestamp","Show the date and time during recording.",current.video) {
                change(current.copy(video=it))
            }
            if(current.photo>0 || current.video) {
                Title("Date order")
                Options(dateOrder,current.order) { change(current.copy(order=it)) }
                Copy(listOf("2026-03-28","28-03-2026","03-28-2026")[current.order]+
                    if(current.photo==2 || current.video) " 15:42:08" else "")
            }
        } else Copy("On this version, use Photo Date in the camera’s Date & Time menu to turn the date on or off.")
    }
}

@Composable fun Filters(hub: Hub) {
    OriginalFilters(hub.settings,hub.card?.takeIf { it.installed }?.config?.active,hub::updateSettings)
}

private fun hiddenFilter(p:Preferences,active:Int?)=active?.takeIf {
    p.remember && it in 1..originals.lastIndex && p.filters and (1 shl it)==0
}?.let { "Normal will replace ${originals[it]} as your remembered filter." }

@Composable internal fun OriginalFilters(p:Preferences,active:Int?,update:(Preferences)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val all=(1 shl originals.size)-1
    Panel {
        LineAction(Mark.Tune,"Original filters","${p.filters.countOneBits()} of ${originals.size} enabled") { open=!open }
        hiddenFilter(p,active)?.let { Copy(it) }
        if(open) {
            Copy("In Photo, use Up and Down to browse enabled filters alongside your film simulations.")
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                QuietButton(onClick={update(p.copy(filters=all))},enabled=p.filters!=all) { Text("Show all") }
                QuietButton(onClick={update(p.copy(filters=1))},enabled=p.filters!=1) { Text("Normal only") }
            }
            originals.forEachIndexed { index,name ->
                val bit=1 shl index
                val hint=when {
                    index==0 -> "Always available"
                    p.remember && active==index && p.filters and bit!=0 -> "Remembered by the camera"
                    else -> null
                }
                Choice(name,hint,p.filters and bit!=0,index!=0) { show ->
                    update(p.copy(filters=if(show) p.filters or bit else p.filters and bit.inv()))
                }
            }
        }
    }
}

@Composable internal fun SyncWarning(review:SyncReview,canLoad:Boolean,ready:Boolean,respond:(Boolean)->Unit) {
    Copy(review.issue.message+" Review your settings and film simulations before syncing again.")
    if(review.draft!=null && canLoad) {
        Copy("You can load the last preferences as a draft. Choose film simulations separately in Review & sync.")
        TextButton(onClick={respond(true)},enabled=ready) { Text("Load preferences for review",color=Gold) }
    }
    TextButton(onClick={respond(false)},enabled=ready) { Text("Dismiss sync warning",color=Paper) }
}

@Composable internal fun PendingSettings(
    card:Any,saved:Preferences,current:Preferences,ready:Boolean,reset:(Preferences)->Unit
) {
    val count=diff(saved,current).size
    if(count==0) return
    var discard by remember(card,saved,current) { mutableStateOf(false) }
    Copy((if(count==1) "One unsynced setting." else "$count unsynced settings.")+" Review and sync before disconnecting.")
    TextButton(onClick={discard=true},enabled=ready) { Text("Discard settings edits",color=Gold) }
    if(discard) AlertDialog(
        onDismissRequest={discard=false},
        title={Title("Discard settings edits?")},
        text={Copy("Return to the camera settings last read from this card. Your film simulations and photos will stay as they are.")},
        confirmButton={TextButton(enabled=ready,onClick={discard=false;reset(saved)}) { Text("Discard edits") }},
        dismissButton={TextButton(onClick={discard=false}) { Text("Keep editing") }}
    )
}

private fun diff(a:Preferences,b:Preferences): List<String> = buildList {
    fun check(label:String,x:Any,y:Any) {
        if(x==y) return
        fun value(t: Any)=when(t) { true->"On";false->"Off";else->t.toString() }
        add("$label · ${value(x)} → ${value(y)}")
    }
    check("Start in",startNames[a.start],startNames[b.start])
    check("Flash",flashNames[a.flash],flashNames[b.flash])
    check("Remember selection",a.remember,b.remember)
    check("RAW + JPEG",a.raw,b.raw)
    check("Extra detail",a.detail,b.detail)
    fun stamp(s:PhotoStamp)=when(s) {
        PhotoStamp.CAMERA->"Camera setting"
        PhotoStamp.LEGACY_TIME->"Add time when date is on"
        else->dateNames[s.code-2]
    }
    check("Photo stamp",stamp(a.photoStamp),stamp(b.photoStamp))
    if(a.stamps!=null && b.stamps!=null) {
        check("Photo timestamp",dateNames[a.stamps.photo],dateNames[b.stamps.photo])
        check("Video timestamp",a.stamps.video,b.stamps.video)
        check("Date order",dateOrder[a.stamps.order],dateOrder[b.stamps.order])
    }
    soundNames.forEachIndexed { i,name -> check(name,a.sounds and (1 shl i)!=0,b.sounds and (1 shl i)!=0) }
    originals.forEachIndexed { i,name -> check("$name filter",a.filters and (1 shl i)!=0,b.filters and (1 shl i)!=0) }
}

internal class SyncReviewSession:ViewModel() {
    private var card=WeakReference<Card>(null)
    private var library=WeakReference<List<Simulation>>(null)
    private var revision=-1L
    private var token=""
    fun current(source:Card,items:List<Simulation>,scan:Long):String {
        if(source!==card.get() || items!==library.get() || revision!=scan) {
            token=UUID.randomUUID().toString()
            card=WeakReference(source)
            library=WeakReference(items)
            revision=scan
        }
        return token
    }
}

@Composable internal fun SyncButton(hub:Hub,export:((Card,List<Simulation>,Preferences)->Unit)?=null,
    rows:@Composable (Boolean,(Int)->Unit)->Unit={_,_->}) {
    val c = hub.card ?: return
    val cfg = c.config ?: return
    // Keep an open draft through rotation on this attachment. A different
    // process, reconnected camera or changed library requires a new review.
    val session=viewModel<SyncReviewSession>().current(c,hub.library,hub.galleryRevision)
    val reviewed=hub.settings
    val manual=!c.drive.canWrite && export!=null && ManualSettings.eligible(c)
    val enabled=if(manual) hub.manualSettingsAllowed(c) else c.installed && hub.canWriteCard && hub.busy==null
    SyncPanel(session,cfg,hub.library,reviewed,enabled,
        hub.cardWriteWarning,hub.syncReview?.issue?.message,rows,exportOnly=manual,
        simulationsOnly=if(manual) null else ({ hub.sync(it,c,reviewed,includeSettings=false) })) {
        if(manual) checkNotNull(export)(c,it,reviewed) else hub.sync(it,c,reviewed)
    }
}

/** A camera row can propose removing just that copy. All writes still go
 * through the same review, with existing settings edits shown alongside. */
@Composable internal fun SyncPanel(session:String,cfg:CardFormat,phone:List<Simulation>,reviewed:Preferences,
    enabled:Boolean,warning:String?,issue:String?,library:@Composable (Boolean,(Int)->Unit)->Unit,
    keepOnPhone:(()->Unit)?=null,
    prompt:(@Composable (Boolean,()->Unit)->Unit)?=null,
    exportOnly:Boolean=false, simulationsOnly:((List<Simulation>)->Unit)?=null,
    sync:(List<Simulation>)->Unit) {
    var reviewing by rememberSaveable { mutableStateOf<String?>(null) }
    var omission by rememberSaveable { mutableStateOf<Int?>(null) }
    library(enabled) { id ->
        if(enabled && cfg.films.count { it.cardId==id }==1) {
            omission=id
            reviewing=session
        }
    }
    if(prompt==null) {
        if(exportOnly) Copy("Android can only read this drive. Save a ZIP to copy your settings and chosen simulations with a computer.")
        Action(if(exportOnly)"Review & export" else "Review & sync",if(exportOnly) Mark.Save else Mark.Refresh,enabled,Gold) { omission=null;reviewing=session }
        warning?.let { Copy(it) }
    } else prompt(enabled) { omission=null;reviewing=session }
    if(reviewing!=session) return
    val plan=remember(cfg.films,phone) { SimulationSync(cfg.films,phone) }
    var order by rememberSaveable(plan) { mutableStateOf(plan.initial.filterNot { it==omission }) }
    var replacements by rememberSaveable(plan) { mutableStateOf<List<Int>>(arrayListOf()) }
    val list = plan.proposed(order,replacements.toSet())
    val blankLabel = list.any { it.cameraName.isBlank() }
    val changes = diff(cfg.settings,reviewed)
    var includeSettings by rememberSaveable(omission,reviewed) { mutableStateOf(omission==null) }
    val canSeparate=simulationsOnly!=null && list!=cfg.films && changes.isNotEmpty()
    val sendSettings=!canSeparate || includeSettings
    val changed = list != cfg.films || changes.isNotEmpty()
    val rows = plan.selections.sortedBy { order.indexOf(it.id).takeIf { i -> i>=0 } ?: Int.MAX_VALUE }
    AlertDialog(onDismissRequest={reviewing=null},title={Title(if(exportOnly)"Export camera settings" else "Sync to this camera")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            issue?.let { Copy(it+" Check the selections below.") }
            cfg.films.singleOrNull { it.cardId==omission && it.cardId !in order }?.let {
                Copy("Remove ${it.name} from this camera. Photos and phone copies stay unchanged.")
            }
            if(canSeparate) Choice("Include settings edits","Leave off to keep your edits on this phone.",includeSettings) { includeSettings=it }
            if(sendSettings && changes.isNotEmpty()) { SmallLabel("Changed settings"); changes.forEach { Copy(it) } }
            hiddenFilter(if(sendSettings)reviewed else cfg.settings,cfg.active)?.let { Copy(it) }
            SmallLabel("Film simulations · ${list.size} / 16",if(list.size>16) MaterialTheme.colorScheme.error else LocalContentColor.current)
            if(rows.isEmpty()) Copy("No simulations selected.")
            else if(rows.any { it.original==null && it.id !in order })
                Copy("Switch on the phone simulations you want to add to this camera.")
            if(keepOnPhone!=null && changes.isEmpty()) {
                TextButton(onClick={ reviewing=null;keepOnPhone() }) { Text("Keep edits on this phone") }
            }
            if(plan.ambiguous) Copy("Two phone copies share an ID. Duplicate one and remove the extra copy before syncing.")
            if(rows.any { it.conflict }) Copy("The phone and camera have different versions. Keep the camera copy or choose the phone copy for each one.")
            rows.forEach { row ->
                key(row.id) {
                    val position=order.indexOf(row.id)
                    val included=position>=0
                    val usePhone=row.id in replacements
                    val chosen=row.choose(usePhone)
                    val name=if(chosen.cameraName.isBlank()) "Unnamed simulation" else chosen.name
                    val hint=when {
                        row.original==null -> if(included) "Add to camera" else "Phone only"
                        !included -> "Remove from camera"
                        row.conflict && usePhone -> "Replace ${row.original.name} with phone copy"
                        else -> "Keep on camera"
                    }
                    HorizontalDivider(color=LocalContentColor.current.copy(alpha=.15f))
                    Choice(name,hint,included) {
                        order=if(it) order+row.id else order-row.id
                    }
                    if(included && row.conflict) {
                        Options(listOf("Keep camera","Use phone"),if(usePhone) 1 else 0) { side ->
                            replacements=ArrayList(if(side==1) replacements+row.id else replacements-row.id)
                        }
                    }
                    if(included && order.size>1) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        QuietButton(onClick={order=order.toMutableList().apply { add(position-1,removeAt(position)) }},enabled=position>0) { Text("Move up") }
                        QuietButton(onClick={order=order.toMutableList().apply { add(position+1,removeAt(position)) }},enabled=position<order.lastIndex) { Text("Move down") }
                    }
                }
            }
            Copy(if(blankLabel) "A selected name would be blank on the camera. Rename the simulation in Tools or switch it off here."
                else if(list.size>16) "Select at most 16 simulations."
                else if(exportOnly) "The ZIP contains only HACKMERA.DAT. Replacing it changes the settings and film simulations on this card. Save the ZIP to your phone."
                else if(!changed) "No changes yet."
                else "Keep the camera connected until the copy is verified. Restart it to apply the changes.")
        }},confirmButton={TextButton(onClick={
            reviewing=null
            if(sendSettings) sync(list) else checkNotNull(simulationsOnly)(list)
        },enabled=enabled && list.size<=16 && (changed || exportOnly) && !plan.ambiguous && !blankLabel) {
            Text(if(exportOnly)"Save ZIP" else "Save to camera")
        }},dismissButton={TextButton(onClick={reviewing=null}) { Text("Back") }})
}

/** One shared review, available outside Settings. Only count actual edits.
 * A phone-only library is not a request to replace the user's camera looks. */
@Composable internal fun SyncStrip(hub:Hub) {
    val card=hub.card?.takeIf { it.installed } ?: return
    if(hub.installPending || hub.restorePending || hub.transferPending || hub.pendingCheck!=null)return
    val cfg=card.config ?: return
    val current=hub.settings
    val changes=remember(current,cfg.settings) { diff(cfg.settings,current).size }
    val edits=remember(hub.changedLooks,cfg.films,hub.library) {
        hub.library.filter { it.id in hub.changedLooks && cfg.films.cameraCopy(it)==null }.map { it.id }.toSet()
    }
    if(edits.isEmpty() && changes==0)return
    val session=viewModel<SyncReviewSession>().current(card,hub.library,hub.galleryRevision)
    val label=listOfNotNull(
        if(changes>0) "$changes "+(if(changes==1)"setting" else "settings") else null,
        if(edits.isNotEmpty()) "${edits.size} "+(if(edits.size==1)"simulation" else "simulations") else null
    ).joinToString(" · ")
    SyncPanel(session,cfg,hub.library,current,hub.canWriteCard && hub.busy==null,
        hub.cardWriteWarning,hub.syncReview?.issue?.message,{_,_->},
        simulationsOnly={ hub.sync(it,card,current,includeSettings=false) },
        keepOnPhone={hub.keepLocal(edits)},prompt={ enabled,review ->
            Row(Modifier.fillMaxWidth().background(Gold).clickable(enabled=enabled,onClick=review)
                .heightIn(min=44.dp).padding(horizontal=16.dp,vertical=5.dp),
                horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                Glyph(Mark.Refresh,tint=Ink,size=18)
                Text(label,Modifier.weight(1f),style=MaterialTheme.typography.labelLarge,color=Ink)
                Text(if(enabled)"Review & sync" else if(hub.canWriteCard)"Unsynced" else "Read only",
                    style=MaterialTheme.typography.labelLarge,color=Ink)
                if(enabled) Glyph(Mark.Right,tint=Ink,size=15)
            }
        }) { hub.sync(it,card,current) }
}
