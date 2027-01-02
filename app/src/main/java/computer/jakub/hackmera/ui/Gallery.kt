package computer.jakub.hackmera.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.animation.core.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.max


private val day=DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
internal data class Developed(val bitmap:Bitmap?,val capture:Capture?=null,val rotationKey:String?=null,
                             val savedJpegSize:String?=null)
/** Keep three full Charmera frames at their original resolution. Other cameras
 * can put much larger JPEGs on a card, so bound the size before decoding. */
internal fun viewerSample(width:Int,height:Int):Int {
    require(width>0 && height>0 && width.toLong()*height<=40_000_000L)
    var sample=1
    while(true) {
        val w=(width+sample-1)/sample
        val h=(height+sample-1)/sample
        if(max(w,h)<=2600 && w.toLong()*h<=2_100_000L) return sample
        sample*=2
    }
}
internal fun Item.develop(small:Boolean): Developed {
    if(type==MediaType.VIDEO) {
        if(!small || file.ext!="AVI") return Developed(null)
        val head=open().use { it.prefix(512*1024) }
        val start=(0 until head.size-4).firstOrNull {
            head[it].toInt()==-1 && head[it+1].toInt()==-40 && head[it+2].toInt()==-1
        } ?: return Developed(null)
        val opts=BitmapFactory.Options().apply {inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(head,start,head.size-start,opts)
        if(opts.outWidth !in 1..4096 || opts.outHeight !in 1..4096) return Developed(null)
        opts.inJustDecodeBounds=false
        opts.inSampleSize=(max(opts.outWidth,opts.outHeight)/320).coerceAtLeast(1)
        return Developed(BitmapFactory.decodeByteArray(head,start,head.size-start,opts))
    }
    if(type==MediaType.PHOTO) {
        val opts=BitmapFactory.Options().apply {inJustDecodeBounds=true}
        open().use { BitmapFactory.decodeStream(it,null,opts) }
        require(opts.outWidth>0 && opts.outHeight>0 && opts.outWidth.toLong()*opts.outHeight<=40_000_000L)
        // A sampled preview can replace outWidth and outHeight on the second decode.
        val savedSize=if(small) null else "${opts.outWidth} × ${opts.outHeight}"
        opts.inSampleSize=if(small) (max(opts.outWidth,opts.outHeight)/340).coerceAtLeast(1)
            else viewerSample(opts.outWidth,opts.outHeight)
        opts.inJustDecodeBounds=false
        val (photo,key)=readImage { requireNotNull(BitmapFactory.decodeStream(it,null,opts)) }
        return Developed(photo,if(small) null else runCatching { shot() }.getOrNull(),key,savedSize)
    }
    val limit=file.size.takeIf { it in 1..Raw.MAX.toLong() }?.toInt() ?: Raw.MAX
    val (raw,key)=readImage { Raw.decode(it.prefix(limit+1)) }
    val shot=raw.capture
    val b=Engine.develop(Frame(raw=raw.packed,width=shot?.width ?:960),shot?.values ?: neutral,shot?.legacy==true)
    return Developed(if(small)Bitmap.createScaledBitmap(b,300,225,true) else b,shot,key)
}

@Composable fun Gallery(hub:Hub,pick:()->Unit,studio:()->Unit) =
    Gallery(hub,pick,studio,null,null)

@Composable fun Gallery(hub:Hub,pick:()->Unit,studio:()->Unit,initialSource:Int?=null,initialKey:String?=null) =
    GalleryLibrary(hub,hub.card,hub.phone,pick,studio,initialSource,initialKey)

private fun Item.fileDate()=file.modified.takeIf { it>0 }?.let {
    Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime()
}

private data class TimelineEntry(val item:Item,val date:LocalDateTime?)
private class PendingSave(val item:Item,val gallery:Boolean,val rotation:Int)

/** A file picker can outlive the viewer or the attachment that opened it.
 * Retain the reviewed source until the picker returns, even if the viewer
 * leaves composition. Never substitute whichever file is visible then. */
@Composable private fun rememberSaveFile(hub:Hub,selected:Item?):(Item,Boolean)->Unit {
    val context=LocalContext.current
    var pending by remember { mutableStateOf<PendingSave?>(null) }
    fun complete(uri:Uri?) {
        val save=pending
        pending=null
        if(uri==null) return
        if(save==null || save.item.card!=null && save.item.card!==hub.card || hub.busy!=null) {
            hub.problem="The save was interrupted. The destination may be empty. Check the original and choose Save again."
            return
        }
        val item=save.item
        val resolver=context.contentResolver
        hub.runTask(if(save.gallery) "Saving gallery copy" else "Saving original", {
            if(save.gallery) {
                check(hub.canPublish(item)) { "This file is marked NSFW. Sharing is off in Settings." }
                item.withGalleryCopy(context.cacheDir,save.rotation) { it.save(resolver,uri) }
            }
            else {
                val hash=item.open().use { input ->
                    checkNotNull(resolver.openOutputStream(uri)).use { transfer(input,it,item.file.size) }
                }
                check((item.digest.isEmpty() || hash==item.digest) &&
                    checkNotNull(resolver.openInputStream(uri)).use { transfer(it,null,item.file.size) }==hash) {
                    "Couldn’t verify the exported copy. The original is unchanged."
                }
            }
        }) {
            if(save.gallery) openGalleryCopy(context,uri,item,hub::note)
            else hub.note("Original saved and verified.")
        }
    }
    val export=rememberLauncherForActivityResult(CreateDocument("application/octet-stream"),::complete)
    val share=rememberLauncherForActivityResult(CreateDocument(selected?.galleryMime ?: "application/octet-stream"),::complete)
    return save@{ item,gallery ->
        if(pending!=null || hub.busy!=null || item.card!=null && item.card!==hub.card)
            hub.problem="Wait for the current task to finish and check the original before saving."
        else {
            if(gallery && !hub.canPublish(item)) {
                hub.problem="This file is marked NSFW. Sharing is off in Settings."
                return@save
            }
            pending=PendingSave(item,gallery,hub.rotation(item.rotationKey))
            runCatching { (if(gallery) share else export).launch(item.file.name) }.onFailure {
                pending=null
                hub.problem="Android couldn’t open the file picker. Check that the Files app is enabled."
            }
        }
    }
}

private suspend fun Hub.galleryMerge(card:Card?,camera:List<Item>,phone:List<Item>):GalleryMerge {
    val links=mutableMapOf<String,Item>()
    val checks=mutableMapOf<String,ImportCheck>()
    if(card!=null && camera.isNotEmpty()) try {
        checkGallery(card,camera,phone) { item,hash,local,saved ->
            checks[item.key]=ImportCheck(hash,saved)
            if(local!=null) links[item.key]=local
        }
    } catch(e:CancellationException) { throw e }
    catch(_:Exception) { /* No answer means unknown, never missing. */ }
    return withContext(Dispatchers.IO) {
        // Never pair against a mixture of local copies and card files.
        val verified=verifiedPairs(phone) { ensureActive() }+verifiedPairs(camera) { ensureActive() }
        GalleryMerge(phone,camera,verified,links,checks)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun GalleryLibrary(
    hub:Hub,card:Card?,phone:List<Item>,pick:()->Unit,studio:()->Unit,
    initialSource:Int?=null,initialKey:String?=null,
    beforePairCheck:suspend ()->Unit={}
) {
    var favorites by rememberSaveable { mutableStateOf(false) }
    var newOnly by rememberSaveable { mutableStateOf(false) }
    var look by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var origin by remember { mutableStateOf<Rect?>(null) }
    var kind by rememberSaveable { mutableStateOf<MediaType?>(null) }
    var ascending by rememberSaveable {mutableStateOf(false)}
    var dateFilter by rememberSaveable(kind) { mutableStateOf("") }
    var query by rememberSaveable {mutableStateOf("")}
    var search by rememberSaveable { mutableStateOf(false) }
    var viewerSession by remember { mutableIntStateOf(0) }
    var visible by rememberSaveable(initialSource,initialKey) { mutableStateOf(initialKey.orEmpty()) }
    var confirm by remember(card,phone,hub.galleryRevision) { mutableStateOf<CameraReturn?>(null) }
    val writable=card?.writable==true && hub.cardWriteWarning==null && hub.pendingCheck==null
    val camera=remember(card,hub.galleryRevision){ card?.let(hub::galleryItems).orEmpty() }
    val grid=key(kind) { rememberLazyGridState() }
    // Never use the full card list as a Compose group key. Hashing each item
    // also hashes its entire card index.
    val scan=remember(card,phone,hub.galleryRevision) { Any() }
    LaunchedEffect(card==null) { if(card==null) newOnly=false }
    // Phone imports have stable, verified content IDs. Never reuse previews by
    // file number alone or share a live camera cache between scans.
    val cache=androidx.lifecycle.viewmodel.compose.viewModel<PhoneThumbnails>().previews
    val phoneCache=remember(scan) { if(phone.all {it.digest.isNotEmpty()}) cache else Thumbnails() }
    val cameraCache=remember(scan) { Thumbnails() }
    LaunchedEffect(phone) { withContext(Dispatchers.Default) { phoneCache.retain(phone) } }
    val visit=rememberSaveable { java.util.UUID.randomUUID().toString() }
    val selections=androidx.lifecycle.viewmodel.compose.viewModel<GallerySelection>()
    val selection=remember(scan,kind,visit) {
        selections.current(visit,card,kind,hub.galleryRevision,phone)
    }
    var selecting by selection.active
    var marked by selection.keys
    val starred=hub.starred
    val display=androidx.lifecycle.viewmodel.compose.viewModel<GalleryDisplay>()
    val pending=remember(scan) { display.pending(card,phone,camera) }
    val merged by key(scan) {
        produceState<GalleryMerge?>(null,card!=null && starred.isNotEmpty()) {
            beforePairCheck()
            val result=hub.galleryMerge(card,camera,phone)
            ensureActive()
            display.verified(card,phone,camera,result.pairedKeys,pending)
            value=result
        }
    }
    val checked=merged?.pairs
    val pairs=checked.orEmpty()
    val checks=if(card==null) null else merged?.checks
    // Keep the private timeline available while USB comparisons run. Never
    // briefly show an unverified second copy of every matched original.
    val all=merged?.items ?: if(phone.isEmpty() || visible.isNotEmpty() && camera.any { it.key==visible })
        camera else phone
    val index=remember(pairs,checks,starred) { GalleryIndex(pairs,checks.orEmpty(),starred) }
    val chrome=LocalGalleryChrome.current
    fun startSelection() {
        // Raising an old notice above the tray would cover the next photo.
        chrome?.dismissNotice()
        selecting=true
    }
    fun mark(item: Item) {
        startSelection()
        marked=if(item.key in marked) marked-item.key else marked+item.key
    }
    fun clearSelection() { selecting=false; marked=emptySet() }
    BackHandler(selecting) { clearSelection() }
    // Read each set of shot labels once, off the UI thread. Only verified
    // pairs share dates, simulation and camera information.
    val tags by key(scan) {
        produceState<Map<String,GalleryTags>?>(null,checked!=null,all) {
            if(checked==null)return@produceState
            value=withContext(Dispatchers.IO) {
                val result=mutableMapOf<String,GalleryTags>()
                for(shot in all.sortedBy { it.type==MediaType.RAW }) {
                    ensureActive()
                    if(shot.key in result)continue
                    val pair=pairs[shot.key]
                    val info=shot.galleryTags()
                    val data=if(pair!=null && (info.date==null || info.look==null)) {
                        val extra=pair.galleryTags()
                        GalleryTags(info.date ?: extra.date,info.look ?: extra.look,info.model ?: extra.model)
                    } else info
                    result[shot.key]=data
                    if(pair!=null)result[pair.key]=data
                }
                result
            }
            ensureActive()
            display.labeled(checkNotNull(value))
        }
    }
    val labels=tags ?: pending.labels
    val timeline=remember(scan,all,labels,ascending) {
        val direction=if(ascending) naturalOrder<LocalDateTime>() else reverseOrder()
        all.map { TimelineEntry(it,labels[it.key]?.date ?: it.fileDate()) }
            .sortedWith(compareBy<TimelineEntry,LocalDateTime?>(nullsLast(direction)) { it.date }
                .thenBy { it.item.file.name }.thenBy { it.item.key })
    }
    // Keep visual grouping stable while the current scan is pending. A
    // pending hint affects only the All grid, never a RAW filter or action.
    val byType=remember(timeline,kind,pairs,checked!=null,pending) {
        timeline.filter { row ->
            index.inCategory(row.item,kind) &&
                (kind!=null || checked!=null || row.item.key !in pending.deferredRaw)
        }
    }
    val days=remember(byType) { byType.groupingBy { it.date?.toLocalDate() }.eachCount() }
    val window=remember(dateFilter) { DateWindow.read(dateFilter) }
    LaunchedEffect(days,tags!=null,dateFilter) {
        if(tags!=null && dateFilter.isNotEmpty() && days.keys.none { window.includes(it) }) dateFilter=""
    }
    LaunchedEffect(tags) {
        val data=tags?.values ?: return@LaunchedEffect
        if(look.isNotBlank() && data.none {it.look==look}) look=""
        if(model.isNotBlank() && data.none {it.model==model}) model=""
    }
    val candidates=remember(byType,query,dateFilter,look,model,favorites,index,kind,labels) {
        val term=query.trim()
        byType.filter {
            val item=it.item
            val info=labels[item.key]
            window.includes(it.date?.toLocalDate()) && index.matchesName(item,term,kind==null) &&
                (look.isEmpty() || info?.look==look) && (model.isEmpty() || info?.model==model) &&
                (!favorites || index.favorite(item))
        }
    }
    val newItems=remember(candidates,index,kind) {
        candidates.filter { it.item.card!=null && index.saved(it.item,kind==null)==false }
    }
    val matches=if(newOnly)newItems else candidates
    val shown=remember(matches) { matches.map { it.item } }
    val sections=remember(matches) { matches.groupBy({it.date?.toLocalDate()},{it.item}) }
    val monthLabels=remember(sections) {
        buildList {
            add(sections.keys.firstOrNull())
            for((day,items) in sections) repeat(1+items.size) { add(day) }
        }
    }
    // A RAW can be selected before the pairing pass completes. Keep just
    // the visible representative and discard any selections outside filters.
    LaunchedEffect(shown,checked!=null) {
        if(marked.isEmpty() || checked==null || newOnly && checks==null)return@LaunchedEffect
        val keys=marked.mapTo(hashSetOf()) { merged?.resolve(it) ?: it }
        marked=shown.filter { it.key in keys || pairs[it.key]?.key in keys }.mapTo(mutableSetOf()) { it.key }
    }
    val resolved=merged?.resolve(visible) ?: visible
    val selected=all.firstOrNull { it.key==resolved }
    LaunchedEffect(resolved,merged!=null) {
        if(merged!=null && resolved!=visible && selected!=null) visible=resolved
        if(merged!=null && selected==null) visible=""
    }
    val saveFile=rememberSaveFile(hub,selected)
    var reviewPlan by remember(scan,card,phone,hub.galleryRevision) { mutableStateOf<RemovalOptions?>(null) }
    fun reviewOptions(items:List<Item>,choices:DeletionChoices) {
        reviewPlan=choices.options(items,pairs,checks.orEmpty().mapValues { it.value.hash })
        if(reviewPlan==null) hub.problem="The files changed. Reopen Gallery and review the selection."
    }
    fun review(items:List<Item>) {
        hub.reviewDeletion(items) { reviewOptions(items,it) }
    }
    fun reviewRaw(items:List<Item>) {
        if(items.isNotEmpty() && items.all { it.type==MediaType.RAW })
            hub.reviewRawDeletion(items) { reviewOptions(items,it) }
    }
    reviewPlan?.let { options ->
        var include by remember(options) { mutableStateOf(false) }
        val choices=options.together?.takeIf { include } ?: options.selected
        val phonePlan=choices.phone
        val cameraPlan=choices.camera
        GalleryRemovalDialog(
            phone=remember(phonePlan) { phonePlan?.summary() },
            camera=remember(cameraPlan) { cameraPlan?.summary() },
            rawOnly=(phonePlan ?: checkNotNull(cameraPlan)).rawOnly,
            enabled=hub.busy==null,
            canRemoveOnCard=writable && card===cameraPlan?.card,
            syncGallery=hub.galleryPublic,
            companionLabel=options.companion,include=include,changeInclude={include=it},
            dismiss={reviewPlan=null}
        ) { removePhone,removeCamera ->
            reviewPlan=null
            val removeCurrent=if(selected?.card==null) removePhone else removeCamera
            hub.deleteMedia(phonePlan.takeIf { removePhone },cameraPlan.takeIf { removeCamera },
                keeping=phonePlan.takeIf { !removePhone && removeCamera }) {
                if(removeCurrent) visible=""
                clearSelection()
            }
        }
    }
    if(card!=null) confirm?.let { transfer ->
        val items=transfer.missing
        AlertDialog(onDismissRequest={confirm=null},title={Title("Copy to camera?")},text={
            val quantity=if(items.size==1)"one file" else "${items.size} files"
            Copy("Copy $quantity to the camera. "+if(items.any { it.developed })
                "Developed JPEGs get their own photo numbers. Originals stay unchanged."
            else "Hackmera skips identical files and stops if a different shot already uses the same number.")
        },confirmButton={TextButton(enabled=writable && hub.busy==null,onClick={hub.returnMedia(card,transfer.originals);confirm=null}){Text(if(items.any { it.developed })"Copy to camera" else "Copy originals")}},
            dismissButton={TextButton(onClick={confirm=null}){Text("Cancel")}})
    }
    if(selected!=null) {
        BackHandler {visible=""}
        // Opening a verified companion outside a search or type filter
        // should never expose unrelated originals through Previous and Next.
        val row=if(shown.any { it.key==selected.key }) shown else
            shown.mapNotNull { pairs[it.key] }.filter { it.type==selected.type }
                .takeIf { list -> list.any { it.key==selected.key } } ?: listOf(selected)
        val position=row.indexOfFirst { it.key==selected.key }
        // A privacy rescan replaces the viewer. Only the original tap should
        // animate out of the grid, even after paging to another picture.
        val openingScan=remember { scan }
        key(scan,viewerSession) {
            ItemViewer(hub,row,position,pairs,checked!=null,cameraCache,{visible=""},{visible=row[it].key},
                {origin=null;visible=it.key;viewerSession++},studio,saveFile,writable,::review,{confirm=it},
                origin=origin.takeIf { openingScan===scan },reviewRaw=::reviewRaw,checks=checks,
                phoneCopy=merged?.phoneCopy(selected))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        WarmThumbnails(grid,remember(shown) { shown.filter { it.card==null } },phoneCache)
        val shortSelection=selecting && LocalConfiguration.current.orientation==Configuration.ORIENTATION_LANDSCAPE
        GalleryViewport(grid,Modifier.fillMaxWidth().weight(1f),monthLabels) { cells,thumbWidth ->
        LazyVerticalGrid(cells,state=grid,
            modifier=Modifier.fillMaxSize().testTag("gallery-grid"),
            contentPadding=PaddingValues(6.dp),horizontalArrangement=Arrangement.spacedBy(3.dp),
            verticalArrangement=Arrangement.spacedBy(3.dp)) {
            item(key="gallery-controls",span={GridItemSpan(maxLineSpan)}) {
                // Keep the grid anchor while returning space to the photos.
                // The selection tray below already offers Cancel and Select all.
                if(shortSelection) return@item Spacer(Modifier.height(1.dp))
                // Keep the month handle outside the Select and filter targets.
                Column(Modifier.widthIn(max=760.dp).padding(start=10.dp,end=maxOf(10.dp,thumbWidth-4.dp)),
                    verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()) {
                        BasicText("Gallery",Modifier.weight(1f),maxLines=1,
                            style=LocalTextStyle.current.copy(color=LocalContentColor.current,
                                fontWeight=FontWeight.ExtraBold,letterSpacing=(-.7).sp),
                            autoSize=TextAutoSize.StepBased(13.sp,26.sp,.5.sp))
                        if(all.isNotEmpty()) {
                            GlyphButton(if(search)Mark.Close else Mark.Search,if(search)"Close search" else "Search files") {
                                search=!search
                                if(!search) query=""
                                clearSelection()
                            }
                            if(tags!=null && days.size>1) GalleryDates(days,dateFilter) {
                                if(it!=dateFilter) { clearSelection(); dateFilter=it }
                            }
                            IconButton(onClick={ascending=!ascending},modifier=Modifier.semantics {
                                stateDescription=if(ascending)"Oldest first" else "Newest first"
                            }) {
                                Glyph(if(ascending)Mark.SortUp else Mark.SortDown,
                                    if(ascending)"Sort newest first" else "Sort oldest first")
                            }
                            if(!selecting) QuietButton(onClick=::startSelection,contentPadding=PaddingValues(10.dp,4.dp)) { Text("Select") }
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(search && all.isNotEmpty()) {
                        val focus=remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        OutlinedTextField(query,{query=it;clearSelection()},Modifier.fillMaxWidth().focusRequester(focus),
                            placeholder={Text("Find a file")},singleLine=true,shape=RoundedCornerShape(14.dp),
                            trailingIcon=if(query.isEmpty())null else {{ GlyphButton(Mark.Close,"Clear search") {query=""} }})
                    }
                    RecentlyDeleted(hub)
                    if(card==null && all.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Panel(background=Ink) {
                            Brand()
                            Title("Your gallery")
                            Copy("Connect the camera to see photos, RAW files and videos. Imported originals stay available offline.")
                            Action("Choose camera drive",Mark.Usb,fill=Gold,click=pick)
                        }
                    } else if(all.isEmpty()) Copy("There are no photos or videos on this card.")
                    else {
                        FlowRow(Modifier.fillMaxWidth().selectableGroup(),
                            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            for(type in listOf(null)+MediaType.entries) {
                                val active=kind==type
                                Box(Modifier.clip(CircleShape).selectable(active,role=Role.RadioButton) {kind=type}
                                    .heightIn(min=48.dp),contentAlignment=Alignment.Center) {
                                    Box(Modifier.defaultMinSize(minWidth=50.dp,minHeight=32.dp)
                                        .background(if(active)Gold else MaterialTheme.colorScheme.surface,CircleShape)
                                        .then(if(active)Modifier else Modifier.border(1.dp,Lilac,CircleShape))
                                        .padding(horizontal=10.dp,vertical=3.dp),contentAlignment=Alignment.Center) {
                                        Text(type?.label ?: "All",color=if(active) Ink else MaterialTheme.colorScheme.onSurface,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                                    }
                                }
                            }
                        }
                        GalleryFilters(favorites,{clearSelection();favorites=!favorites},
                            card!=null && checks==null,if(checks!=null)newItems.size else null,
                            newOnly,{clearSelection();newOnly=!newOnly},tags,
                            look,{clearSelection();look=it},model,{clearSelection();model=it})
                        if(tags==null || card!=null && checks==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if(tags!=null) SelectedDay(dateFilter) { clearSelection(); dateFilter="" }
                        val batch=if(!selecting && checked!=null && checks!=null) {
                            remember(scan,shown,index,newOnly,kind) {
                                index.importBatch(shown.filter { it.card!=null },newOnly,kind==null)
                            }
                        } else emptyList()
                        if(batch.isNotEmpty()) {
                            val filtered=kind!=null || dateFilter.isNotEmpty() || query.isNotBlank() ||
                                favorites || look.isNotBlank() || model.isNotBlank()
                            val label=when {
                                newOnly -> "Import ${shown.size} new "+when {
                                    shown.any {it.type==MediaType.VIDEO} -> if(shown.size==1)"file" else "files"
                                    shown.size==1 -> "photo"
                                    else -> "photos"
                                }
                                !filtered && index.imports.values.none { it.saved } -> "Import all to phone"
                                else -> "Import ${batch.size} to phone"
                            }
                            QuietButton(onClick={hub.importMedia(batch)},enabled=hub.busy==null &&
                                (dateFilter.isEmpty() || tags!=null),contentPadding=PaddingValues(horizontal=12.dp)) {
                                Glyph(Mark.Save,size=19)
                                Spacer(Modifier.width(6.dp))
                                Text(label+" · "+sizeLabel(batch.sumOf { it.file.size.coerceAtLeast(0) }))
                            }
                            if(batch.size>shown.size) Copy("Includes matching JPEG and RAW originals.")
                        }
                        if(checks!=null && camera.any { it.key !in checks.orEmpty() })
                            Copy("Some files couldn’t be checked. They stay out of the New filter.")
                        if(shown.isEmpty() && tags!=null) Copy(when {
                            newOnly && checks==null -> "Checking phone copies…"
                            newOnly -> "No new files in this view."
                            favorites -> "No favorites in this view. Star a photo in the viewer."
                            query.isBlank() -> "No files in this category"
                            else -> "No matching files"
                        })
                    }
                }
            }
            sections.forEach { (date,items) ->
                item(key="day-$date",span={GridItemSpan(maxLineSpan)}) {
                    Row(Modifier.padding(horizontal=6.dp,vertical=10.dp).fillMaxWidth()
                        .semantics(mergeDescendants=true) { heading() },
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Text(date?.format(day) ?: "Date unknown",fontSize=17.sp,fontWeight=FontWeight.Bold)
                        HorizontalDivider(Modifier.weight(1f),color=LocalContentColor.current.copy(alpha=.2f))
                        SmallLabel(items.size.toString(),MaterialTheme.colorScheme.secondary)
                    }
                }
                items(items,key={it.key},contentType={"media"}) { shot ->
                    val img=image(shot,true,if(shot.card==null) phoneCache else cameraCache)
                    val chosen=shot.key in marked
                    val grouped=kind==null && (shot.key in pairs ||
                        checked==null && shot.key in pending.pairedPhotos)
                    val favorite=index.favorite(shot)
                    val saved=merged?.present(shot)
                    val imported=saved==true
                    val cameraOnly=shot.card!=null && saved==false
                    val location=remember { mutableStateOf<LayoutCoordinates?>(null) }
                    val scale by animateFloatAsState(if(chosen).87f else 1f,tween(160),label="Selection")
                    val privacyKey=if(shot.type==MediaType.VIDEO) hub.videoPrivacyKey(shot,checks?.get(shot.key))
                        else img?.rotationKey
                    val privacy=hub.isNsfw(shot,privacyKey)
                    val rotationKey=img?.rotationKey
                    val turn=remember(rotationKey) { derivedStateOf { rotationKey?.let(hub::rotation) ?: 0 } }
                    Box(Modifier.animateItem(fadeInSpec=null,fadeOutSpec=tween(90),
                            placementSpec=tween(180)).aspectRatio(1f)
                        .background(if(chosen) Gold else MaterialTheme.colorScheme.surface)
                        .onGloballyPositioned { location.value=it }
                        .combinedClickable(onClick={
                            if(selecting)mark(shot) else {
                                origin=location.value?.takeIf { it.isAttached }?.boundsInRoot()
                                visible=shot.key
                            }
                        },
                            onLongClick={mark(shot)},onLongClickLabel="Select file")
                        .semantics {
                            contentDescription=shot.file.name
                            if(privacy==true) stateDescription="NSFW · hidden"
                            else if(grouped || imported || cameraOnly || favorite || shot.developed) stateDescription=listOfNotNull(
                                "Developed JPEG".takeIf {shot.developed},
                                "JPEG + RAW".takeIf {grouped},"On phone and camera".takeIf {imported},
                                "Camera only".takeIf {cameraOnly},
                                "Favorite".takeIf {favorite}).joinToString(", ")
                            if(selecting) this.selected=chosen
                        },
                        contentAlignment=Alignment.Center) {
                        Box(Modifier.fillMaxSize().graphicsLayer { scaleX=scale;scaleY=scale }
                            .clip(RoundedCornerShape(5.dp)).background(LocalContentColor.current.copy(.08f)),contentAlignment=Alignment.Center) {
                            if(privacy==true) MaskedThumbnail(img?.bitmap)
                            else if(privacy==false && img?.bitmap!=null) Image(img.bitmap.asImageBitmap(),null,
                                Modifier.fillMaxSize().graphicsLayer {rotationZ=turn.value*90f},contentScale=ContentScale.Crop)
                            else if(img!=null && shot.type!=MediaType.VIDEO) Glyph(Mark.Photos,tint=LocalContentColor.current.copy(.6f))
                            if(shot.type==MediaType.VIDEO) {
                                Box(Modifier.align(Alignment.BottomStart).padding(5.dp)
                                    .background(Ink.copy(.84f),CircleShape).padding(4.dp)) { Glyph(Mark.Play,tint=Paper,size=16) }
                            } else if(shot.developed) {
                                Box(Modifier.align(Alignment.BottomStart).padding(5.dp)
                                    .background(Ink.copy(.84f),CircleShape).padding(4.dp)) { Glyph(Mark.Film,tint=Paper,size=15) }
                            } else if(grouped || shot.type==MediaType.RAW || pairs[shot.key]!=null) {
                                Text(if(grouped)"JPEG + RAW" else shot.type.label,Modifier.clearAndSetSemantics { }.align(Alignment.BottomStart).padding(5.dp)
                                    .background(Ink.copy(.84f),RoundedCornerShape(4.dp)).padding(5.dp,2.dp),
                                    color=Paper,fontWeight=FontWeight.Bold,fontSize=10.sp,lineHeight=13.sp,maxLines=1)
                            }
                        }
                        if(favorite || imported || cameraOnly) {
                            Row(Modifier.align(Alignment.TopStart).padding(5.dp)
                                .background(Ink.copy(.84f),CircleShape).padding(4.dp),
                                horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                                if(favorite) Glyph(Mark.Starred,tint=Gold,size=16)
                                if(imported) Glyph(Mark.Check,tint=Mint,size=16)
                                else if(cameraOnly) Glyph(Mark.Camera,tint=Paper,size=16)
                            }
                        }
                        if(selecting) {
                            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(27.dp)
                                .background(if(chosen) Mint else Ink.copy(.65f),CircleShape)
                                .border(2.dp,if(chosen) Ink else Paper,CircleShape),contentAlignment=Alignment.Center) {
                                if(chosen) Glyph(Mark.Check,tint=Ink,size=19)
                            }
                        }
                    }
                }
            }
        }
        }
        androidx.compose.animation.AnimatedVisibility(selecting) {
            val selectedItems=remember(shown,marked) { shown.filter { it.key in marked } }
            val picked=remember(selectedItems,pairs) { index.originals(selectedItems) }
            val raws=remember(picked) { picked.filter { it.type==MediaType.RAW } }
            val local=remember(selectedItems) { selectedItems.filter { it.card==null } }
            val returning=remember(index,local,checks!=null,writable) {
                if(writable && local.isNotEmpty() && checks!=null) index.cameraReturn(local) else null
            }
            val importing=remember(selectedItems,newOnly,index,kind,checks!=null) {
                if(checks==null) emptyList()
                else index.importBatch(selectedItems.filter { it.card!=null },newOnly,kind==null)
            }
            val copying=returning?.missing.orEmpty()
            val transferFiles=importing.ifEmpty { copying }
            val editable=writable || picked.all { it.card==null }
            Surface(modifier=Modifier.galleryControls(),color=Ink,contentColor=Paper) {
                Column(Modifier.fillMaxWidth().padding(12.dp,4.dp,12.dp,12.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()) {
                        TextButton(onClick=::clearSelection){Text("Cancel",color=Paper)}
                        Text("${marked.size} selected",Modifier.weight(1f),fontSize=14.sp)
                        val full=shown.isNotEmpty() && shown.all { it.key in marked }
                        TextButton(enabled=shown.isNotEmpty(),onClick={
                            marked=if(full) marked-shown.map { it.key }.toSet() else marked+shown.map {it.key}
                        }) { Text(if(full) "Clear" else "Select all",color=Gold) }
                    }
                    val action=if(importing.isNotEmpty()) "Import" else "Copy to camera"
                    val unsupported=writable && returning?.originals?.any { !it.canReturnToCard }==true
                    val note=when {
                        unsupported -> "Deselect internal photos and files outside the camera’s numbered folders to copy the rest."
                        card==null -> null
                        checked==null -> "Checking JPEG and RAW pairs…"
                        selectedItems.isEmpty() -> null
                        writable && local.isNotEmpty() && returning==null -> "Couldn’t verify camera copies. Reopen the gallery to retry."
                        importing.isNotEmpty() && copying.isNotEmpty() -> "${importing.size} to import · ${copying.size} to copy to camera"
                        importing.isEmpty() && returning!=null && copying.isEmpty() -> "Already on camera"
                        copying.isNotEmpty() && copying.size<picked.size -> "Only missing files will be copied · ${copying.size}"
                        newOnly -> "Import only new files · ${transferFiles.size}"
                        transferFiles.isEmpty() -> null
                        transferFiles.size<picked.size -> "Skipping files already on phone · ${transferFiles.size} to import"
                        picked.size>marked.size -> "Includes paired originals · ${picked.size} files"
                        else -> null
                    }
                    if(note!=null) Text(note,fontSize=13.sp,modifier=Modifier.padding(bottom=6.dp))
                    val enabled=checked!=null && picked.isNotEmpty() && hub.busy==null
                    val shareable=enabled && selectedItems.none { hub.isNsfw(it,index.imports[it.key]?.hash)==true }
                    if(raws.isNotEmpty() || card!=null) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            QuietButton(onClick={hub.share(selectedItems)},enabled=shareable) {
                                Glyph(Mark.Share)
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }
                            if(importing.isNotEmpty() && copying.isNotEmpty()) {
                                QuietButton(enabled=enabled && !unsupported,onClick={confirm=returning;clearSelection()}) {
                                    Glyph(Mark.Upload)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy to camera")
                                }
                            }
                            if(raws.isNotEmpty()) {
                                QuietButton(enabled=enabled && raws.size<=STUDIO_LIMIT && raws.none {
                                    hub.isNsfw(it,index.imports[it.key]?.hash)==true
                                },onClick={hub.previewMany(raws,picked) { clearSelection();studio() }}) {
                                    Text("Develop ${raws.size} RAW")
                                }
                                if(writable || raws.all {it.card==null}) QuietButton(onClick={reviewRaw(raws)},
                                    enabled=enabled && raws.all {it.canDeleteOriginal}) {Text("Delete RAW only")}
                            }
                        }
                        if(raws.size>STUDIO_LIMIT) Text("Select up to $STUDIO_LIMIT RAW photos to develop.",fontSize=13.sp)
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val transfer=transferFiles.isNotEmpty()
                        val compact=transfer && maxWidth<490.dp
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp,Alignment.CenterHorizontally)) {
                            GalleryPrivacyButton(hub,picked,enabled,null,bulk=true,compact=compact,finished=::clearSelection)
                            if(card==null && raws.isEmpty()) {
                                GlyphButton(Mark.Share,"Share",shareable) {hub.share(selectedItems)}
                            }
                            if(transfer) Box(Modifier.weight(1f)) {
                                val size=sizeLabel(transferFiles.sumOf { it.file.size.coerceAtLeast(0) })
                                Action(if(compact) action else "$action · $size",if(importing.isNotEmpty())Mark.Save else Mark.Upload,
                                    enabled && (!unsupported || importing.isNotEmpty()),Gold) {
                                    if(importing.isNotEmpty()) hub.importMedia(importing) else confirm=returning
                                    clearSelection()
                                }
                            }
                            if(editable) {
                                QuietButton(enabled=enabled && picked.all { it.canDeleteOriginal },
                                    onClick={review(selectedItems)}) {
                                    Glyph(Mark.Trash,if(compact)"Delete" else null)
                                    if(!compact) {
                                        Spacer(Modifier.width(6.dp))
                                        Text("Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
