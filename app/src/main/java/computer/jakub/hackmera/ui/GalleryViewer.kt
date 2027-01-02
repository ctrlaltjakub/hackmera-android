package computer.jakub.hackmera.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val date=DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val time24=DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT)
private data class Info(val time:LocalDateTime?=null, val facts: List<String> = emptyList(),
                        val capture:Capture?=null, val fileTime:Boolean=false)

private fun Item.info(): Info {
    val fallback=Info(file.modified.takeIf { it>0 }?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime()
    },fileTime=true)
    if(type==MediaType.VIDEO) return fallback
    return runCatching {
        val tags=open().use { ExifInterface(it.prefix(65536).inputStream()) }
        val dt=tags.captureDate()
        val facts=listOf("Camera" to ExifInterface.TAG_MODEL, "ISO" to ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            "Exposure (s)" to ExifInterface.TAG_EXPOSURE_TIME,"Aperture" to ExifInterface.TAG_F_NUMBER,
            "Focal length" to ExifInterface.TAG_FOCAL_LENGTH).mapNotNull { (k,t) -> tags.getAttribute(t)?.let { "$k · $it" } }
        val recipe=tags.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)?.let(Raw::description)
        Info(dt?:fallback.time,facts,recipe,dt==null)
    }.getOrDefault(fallback)
}

// The pager keeps the selected original stable if EXIF dates arrive late.
// Only the settled page can play audio or trigger actions such as Delete.
@Composable internal fun ItemViewer(
    hub:Hub, row:List<Item>, index:Int, pairs:Map<String,Item>, checked:Boolean, thumbs:Thumbnails,
    close:()->Unit, move:(Int)->Unit, open:(Item)->Unit, studio:()->Unit,
    saveFile:(Item,Boolean)->Unit,writable:Boolean,remove:(List<Item>)->Unit,send:(CameraReturn)->Unit,
    origin:Rect?=null,reviewRaw:((List<Item>)->Unit)?=null,checks:Map<String,ImportCheck>?=null,
    phoneCopy:Item?=null
) {
    // Pairing can remove a page before the current one. A reused pager may
    // request its old last key during measurement, before an effect can scroll.
    // Gallery restores the selected file by ID, so never restore a numeric page.
    val pageKeys=remember(row) { row.map(Item::key) }
    val pager=remember(pageKeys) { PagerState(index) { pageKeys.size } }
    val scope=key(pager) { rememberCoroutineScope() }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { if(it in pageKeys.indices) move(it) }
    }
    val item=row[index]
    val pair=pairs[item.key]
    val both=listOfNotNull(item,pair)
    val metadataItem=if(item.type==MediaType.RAW) pair ?: item else item
    val details by key(item.key,pair?.key) {
        produceState(Info()) {
            value=withContext(Dispatchers.IO) { metadataItem.info() }
        }
    }
    val partner by key(item.key,pair?.key) {
        produceState<String?>(null) {
            if(pair!=null) value=withContext(Dispatchers.IO) {
                runCatching { item.partnerRotation(both) }.getOrNull()
            }
        }
    }
    var expanded by rememberSaveable {mutableStateOf(false)}
    BackHandler(expanded) { expanded=false }
    val settled=!pager.isScrollInProgress && pager.settledPage==index
    val enabled=hub.busy==null && settled
    val images=viewerImages(row,index)
    val preview=images[index]
    val turns=preview?.rotationKey?.let(hub::rotation) ?: 0
    val zoom=remember(item.key,turns,expanded) { PhotoZoom() }
    val ratio=preview?.bitmap?.let {
        if(turns%2==0) it.width.toFloat()/it.height else it.height.toFloat()/it.width
    } ?: (4f/3f)
    val orientation=LocalConfiguration.current.orientation
    val colours=MaterialTheme.colorScheme
    val canRotate=settled && checked && preview?.rotationKey!=null && (pair==null || partner!=null)
    val canDelete=checked && (writable || item.local!=null) && both.all {it.canDeleteOriginal}
    val film=preview?.capture ?: details.capture
    val movie=item.type==MediaType.VIDEO
    val privacyKey=if(movie) hub.videoPrivacyKey(item,checks?.get(item.key)) else preview?.rotationKey
    val privacy=hub.isNsfw(item,privacyKey)
    var revealed by remember(item.key,privacy) { mutableStateOf(false) }
    val canViewOriginal=privacy==false || (privacy==true && revealed)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { revealed=false }
    val raw=both.firstOrNull { it.type==MediaType.RAW }
    val haptic=LocalHapticFeedback.current
    val favorites=hub.starred
    // A verified pair has one favorite in either view. Keep the same
    // original when removing a star that predates the pairing.
    fun hashOf(original:Item)=original.digest.ifEmpty {
        val liveKey=if(original===item)privacyKey else partner
        liveKey?.removePrefix("original:") ?: checks?.get(original.key)?.hash.orEmpty()
    }
    val marked=both.firstOrNull { hashOf(it) in favorites }
    val owner=marked ?: both.firstOrNull { it.type==MediaType.PHOTO } ?: item
    fun originalKey(i:Item)=hashOf(i).takeIf { it.isNotEmpty() }?.let { "original:$it" }
    @Composable fun favorite() {
        val active=marked!=null
        IconToggleButton(checked=active,enabled=enabled && checked &&
            (movie || preview?.rotationKey!=null && (pair==null || partner!=null)),
            onCheckedChange={
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                hub.star(owner,originalKey(owner),both.firstOrNull { it!==owner }?.let(::originalKey))
            }) {
            Glyph(if(active) Mark.Starred else Mark.Star,
                if(active)"Remove from favorites" else "Add to favorites",
                if(active)MaterialTheme.colorScheme.primary else LocalContentColor.current)
        }
    }

    @Composable fun back()=GlyphButton(Mark.Back,"Back",click=close)
    @Composable fun expand()=GlyphButton(if(expanded)Mark.Collapse else Mark.Expand,
        if(expanded)"Details" else "Full screen") { expanded=!expanded }
    @Composable fun header(narrow:Boolean) {
        Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=4.dp),
            verticalAlignment=Alignment.CenterVertically) {
            back()
            BasicText(item.file.name,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
                style=LocalTextStyle.current.copy(fontWeight=FontWeight.Bold,color=colours.onSurface),
                autoSize=TextAutoSize.StepBased(10.sp,16.sp,.5.sp))
            if(!narrow) favorite()
            GalleryPrivacyButton(hub,both,enabled && checked,privacy)
            if(canDelete) GlyphButton(Mark.Trash,"Delete",enabled) {remove(listOf(item))}
            expand()
        }
    }
    @Composable fun actions(showFavorite:Boolean=false) {
        GlyphButton(Mark.Back,"Previous file",index>0 && settled){
            scope.launch { pager.animateScrollToPage(index-1) }
        }
        if(!showFavorite) Text("${index+1} / ${row.size}",fontSize=13.sp,maxLines=1)
        else favorite()
        if(!movie) GlyphButton(Mark.Rotate,"Rotate image",canRotate) {
            preview?.rotationKey?.let { hub.rotate(it,partner) }
        }
        GlyphButton(Mark.Save,"Save original",enabled && canViewOriginal){ saveFile(item,false) }
        GlyphButton(Mark.Arrow,"Next file",index<row.lastIndex && settled){
            scope.launch { pager.animateScrollToPage(index+1) }
        }
    }
    @Composable fun footer(immersive:Boolean,narrow:Boolean) {
        Row(Modifier.fillMaxWidth().galleryControls(immersive).padding(horizontal=4.dp),
            horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
            actions(showFavorite=narrow)
        }
    }
    @Composable fun information(modifier:Modifier) = key(item.key) {
        Column(modifier.fillMaxWidth().testTag("viewer-info").verticalScroll(rememberScrollState())
            .padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Column(Modifier.padding(end=8.dp).align(Alignment.CenterVertically),
                    verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    if(film!=null) {
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                Glyph(Mark.Film,size=17)
                                Text(if(film.mode>=12)"Film simulation" else "Camera filter",
                                    fontSize=14.sp,lineHeight=20.sp,color=colours.secondary)
                            }
                            Text(film.name,fontSize=15.sp,lineHeight=20.sp,fontWeight=FontWeight.SemiBold)
                        }
                    }
                    val timestamp=details.time?.let {
                        (if(details.fileTime)"File modified · " else "")+it.format(date)+" · "+it.format(time24)
                    } ?: "Date unknown"
                    Text(timestamp+" · "+sizeLabel(item.file.size),fontSize=13.sp,lineHeight=18.sp)
                }
                QuietButton(onClick={hub.share(listOf(item))},enabled=enabled && privacy==false,
                    modifier=Modifier.align(Alignment.CenterVertically).semantics {
                        if(privacy==true) stateDescription="Unmark NSFW to share"
                    }) {
                    Glyph(Mark.Share,size=18)
                    Spacer(Modifier.width(6.dp))
                    Text("Share")
                }
            }
            if(privacy==true && revealed) Copy(if(movie)"Unmark NSFW to share this video." else "Unmark NSFW to share this photo.")
            if(checked && item.type==MediaType.RAW && canViewOriginal) {
                LineAction(Mark.Film,"Open in film simulations") {
                    if(enabled) hub.preview(item,both) { studio() }
                }
            }
            if(item.card!=null) {
                ViewerImport(checked,checks,pairs,item,enabled) {hub.importMedia(it)}
            } else if(writable || checks!=null) {
                ViewerReturn(checked,checks,pairs,item,writable,enabled,send)
            }
            if(pair!=null) FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                QuietButton(onClick={open(pair)},enabled=settled) {Text(pair.type.label)}
                if(raw!=null && reviewRaw!=null && canDelete) {
                    QuietButton(onClick={reviewRaw(listOf(raw))},enabled=enabled) {Text("Delete RAW only")}
                }
            }
            val local=phoneCopy ?: item.takeIf { it.local!=null }
            if(local?.galleryMime!=null) OpenPhoneGallery(hub,local,enabled,saveFile)
            if(preview?.bitmap!=null || film!=null || details.facts.isNotEmpty() || pair!=null) {
                FileDetails(item,metadataItem,pair,film,details,preview)
            }
        }
    }
    @Composable fun pages(size:DpSize,fitted:DpSize) = key(pager) {
        HorizontalPager(pager,modifier=Modifier.size(size).testTag("viewer-pager")
            .photoMotion(origin,item.key,zoom.scale<=1f && !movie,close),
            userScrollEnabled=zoom.scale<=1f,key={pageKeys[it]},pageSpacing=6.dp) { i ->
            val entry=row[i]
            // Leave off-screen movies unopened, especially across a slow USB link.
            val active=i==index
            val full=images[i]
            // A movie poster is the only low-resolution image in the viewer.
            val fallback=if(!active && entry.type==MediaType.VIDEO) image(entry,true,thumbs) else null
            // Neither a partial swipe nor a cached poster may reveal another file.
            val hidden=if(active) privacy else hub.isNsfw(entry,full?.rotationKey ?: checks?.get(entry.key)?.hash)
            Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                when {
                    full!=null && full.bitmap==null -> Text(if(canViewOriginal && active)
                        "Preview unavailable. You can still save the original." else "Preview unavailable.",
                        Modifier.padding(24.dp))
                    hidden==null && (full!=null || active && movie && privacyKey!=null) ->
                        Text("Couldn’t check file privacy.",Modifier.padding(24.dp))
                    hidden==null -> CircularProgressIndicator(color=colours.secondary)
                    hidden && !(active && settled && revealed && privacy==true) -> {
                        if(active && settled && (movie || full?.bitmap!=null) && privacy==true) {
                            QuietButton(onClick={revealed=true}) { Text("Tap to reveal · NSFW") }
                        } else Text("NSFW")
                    }
                    active && movie -> {
                        val clip=if(entry.card!=null && !privacyKey.isNullOrEmpty()) entry.copy(digest=privacyKey) else entry
                        Clip(clip,Modifier.fillMaxSize().background(Ink))
                    }
                    active && full?.bitmap!=null -> GalleryPhoto(full.bitmap,turns,fitted,zoom) { expanded=!expanded }
                    full?.bitmap!=null || fallback?.bitmap!=null -> {
                        val prepared=full ?: requireNotNull(fallback)
                        val rotation=prepared.rotationKey?.let(hub::rotation) ?: 0
                        val bitmap=requireNotNull(prepared.bitmap)
                        Image(bitmap.asImageBitmap(),null,Modifier.fillMaxSize().graphicsLayer {
                            rotationZ=rotation*90f
                            if(rotation%2!=0) {
                                scaleX=minOf(this.size.width/bitmap.height,this.size.height/bitmap.width)/
                                    minOf(this.size.width/bitmap.width,this.size.height/bitmap.height)
                                scaleY=scaleX
                            }
                        },contentScale=ContentScale.Fit)
                    }
                    else -> CircularProgressIndicator(color=colours.secondary)
                }
            }
        }
    }

    // Keep the landscape decision independent of the height of the bottom app bar.
    // Hiding it must never cause a switch back to portrait on a nearly square screen.
    CompositionLocalProvider(LocalContentColor provides colours.onSurface) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colours.surface)) {
            val landscape=orientation==Configuration.ORIENTATION_LANDSCAPE
            if(landscape && maxWidth>=500.dp) {
                val panelLimit=(maxWidth*.48f).coerceIn(248.dp,420.dp)
                val sidebar=if(expanded) 56.dp else (maxWidth-maxHeight*ratio)
                    .coerceIn(minOf(304.dp,panelLimit),panelLimit)
                Row(Modifier.fillMaxSize()) {
                    PhotoArea(Modifier.weight(1f).fillMaxHeight(),ratio,zoom,movie,null) { size,fit -> pages(size,fit) }
                    Column(Modifier.width(sidebar).fillMaxHeight()) {
                        if(expanded) {
                            Spacer(Modifier.galleryControls(true))
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                                verticalArrangement=Arrangement.SpaceEvenly,horizontalAlignment=Alignment.CenterHorizontally) {
                                expand()
                                back()
                                actions(showFavorite=true)
                            }
                        } else {
                            header(sidebar<344.dp)
                            information(Modifier.weight(1f))
                            footer(true,sidebar<344.dp)
                        }
                    }
                }
            } else {
                val narrow=maxWidth<344.dp
                Column(Modifier.fillMaxSize()) {
                    header(narrow)
                    PhotoArea(Modifier.weight(1f).fillMaxWidth(),ratio,zoom,movie,
                        if(expanded) null else { modifier -> information(modifier) }) { size,fit -> pages(size,fit) }
                    footer(expanded || landscape,narrow)
                }
            }
        }
    }
}

@Composable internal fun ViewerReturn(paired:Boolean,checks:Map<String,ImportCheck>?,
                                      pairs:Map<String,Item>,item:Item,writable:Boolean,
                                      enabled:Boolean,send:(CameraReturn)->Unit) {
    val transfer=if(paired && checks!=null) GalleryIndex(pairs,checks).cameraReturn(listOf(item)) else null
    when {
        transfer!=null && transfer.missing.isEmpty() -> Row(
            Modifier.heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Glyph(Mark.Check)
            Text(if(item.key in pairs)"JPEG and RAW on camera" else "On camera")
        }
        !writable -> Unit
        !paired || checks==null -> {
            val waiting by produceState(false,item.key) { delay(300); value=true }
            Box(Modifier.heightIn(min=32.dp),contentAlignment=Alignment.CenterStart) {
                if(waiting) Copy("Checking camera copies…")
            }
        }
        transfer==null -> Copy("Couldn’t verify the camera copy. Reopen the gallery to retry.")
        transfer.originals.all { it.canReturnToCard } -> {
            val action=when {
                transfer.missing.size==transfer.originals.size -> "Copy to camera"
                transfer.missing.first().type==MediaType.RAW -> "Copy missing RAW to camera"
                else -> "Copy missing JPEG to camera"
            }
            Action(action,Mark.Upload,enabled,Gold) {send(transfer)}
        }
    }
}

/** A new scan has no answer yet. Never treat a missing answer as a missing file. */
@Composable internal fun ViewerImport(paired:Boolean,checks:Map<String,ImportCheck>?,
                                      pairs:Map<String,Item>,item:Item,enabled:Boolean,import:(List<Item>)->Unit) {
    val pair=pairs[item.key]
    val index=if(paired && checks!=null) GalleryIndex(pairs,checks) else null
    val batch=index?.takeIf { it.saved(item)!=null }?.importBatch(listOf(item),newOnly=false,grouped=true)
    when {
        batch!=null && batch.isEmpty() -> Row(Modifier.heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Glyph(Mark.Check)
            Text(if(pair==null)"On phone" else "JPEG and RAW on phone")
        }
        batch!=null -> {
            val action=when {
                pair==null -> "Import to phone"
                batch.size==2 -> "Import JPEG + RAW"
                batch.single().type==MediaType.RAW -> "Import missing RAW"
                else -> "Import missing JPEG"
            }
            Action(action,Mark.Save,enabled,Gold) { import(batch) }
        }
        !paired || checks==null -> {
            val waiting by produceState(false,item.key) { delay(300); value=true }
            Box(Modifier.heightIn(min=32.dp),contentAlignment=Alignment.CenterStart) {
                if(waiting) Copy("Checking phone copies…")
            }
        }
        else -> Copy("Couldn’t verify the phone copy. Reopen the gallery to retry.")
    }
}

/** At fit, the pager itself follows the original's aspect ratio. An enlarged
 * photo can use the space beneath it before it needs to pan vertically. */
@Composable private fun PhotoArea(
    modifier:Modifier,ratio:Float,zoom:PhotoZoom,movie:Boolean,
    below:(@Composable (Modifier)->Unit)?,content:@Composable (DpSize,DpSize)->Unit
) {
    BoxWithConstraints(modifier,contentAlignment=Alignment.Center) {
        val limit=if(below==null) maxHeight else maxHeight-minOf(144.dp,maxHeight*.38f)
        val width=minOf(maxWidth,limit*ratio)
        val height=width/ratio
        val w by animateDpAsState(if(movie)maxWidth else width,tween(220),label="Photo width")
        val h by animateDpAsState(if(movie && below==null)maxHeight else height,tween(220),label="Photo height")
        val frame=DpSize(minOf(w*zoom.scale,maxWidth),minOf(h*zoom.scale,maxHeight))
        Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=if(below==null) Arrangement.Center else Arrangement.Top) {
            content(frame,DpSize(w,h))
            if(below!=null) below(Modifier.weight(1f))
        }
    }
}

@Composable private fun FileDetails(
    item:Item,metadataItem:Item,pair:Item?,capture:Capture?,details:Info,preview:Developed?
) {
    var more by rememberSaveable {mutableStateOf(false)}
    QuietButton(onClick={ more=!more },
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).semantics {
            stateDescription=if(more)"Expanded" else "Collapsed"
        }) {
        Text("File details",Modifier.weight(1f))
        Glyph(if(more)Mark.Down else Mark.Right,size=18)
    }
    androidx.compose.animation.AnimatedVisibility(more) {
        Column(Modifier.fillMaxWidth().padding(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            preview?.savedJpegSize?.let { Copy("Saved JPEG · $it") }
            if(item.type==MediaType.RAW) preview?.bitmap?.let {
                Copy("RAW image · ${Raw.WIDTH} × ${Raw.HEIGHT}")
                Copy("Preview · ${it.width} × ${it.height}")
            }
            if(capture!=null) {
                Copy("JPEG source · ${capture.width} × ${capture.width*3/4}")
                val source=when {
                    item.developed -> "Developed in Hackmera"
                    preview?.capture==null -> metadataItem.type.label
                    item.type==MediaType.PHOTO -> "Camera record"
                    else -> item.type.label
                }
                Copy("Recipe source · $source")
                capture.flash?.let { Copy("Flash · "+listOf("Auto","On","Off")[it]) }
            }
            // Only the JPEG's own verified record measures shutter to JPEG completion.
            if(item.type==MediaType.PHOTO) preview?.capture?.saveMs?.takeIf { it>0 }?.let {
                Copy(String.format(Locale.ROOT,"Shutter to JPEG · %.2f s",it/1000.0))
            }
            if(pair!=null) Copy("Paired with ${pair.file.name}")
            if(item.type==MediaType.RAW) Copy(if(capture?.values!=null)
                "Preview uses the recorded adjustments." else "Neutral RAW preview. Frames appear in the JPEG.")
            capture?.target?.let { Copy("Camera profile · ${it.label}") }
            details.facts.forEach { Copy(it) }
            capture?.values?.let { RecordedAdjustments(it) }
        }
    }
}
