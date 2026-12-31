package computer.jakub.hackmera.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.film.STUDIO_LIMIT
import computer.jakub.hackmera.media.Item
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class RawChoice(val item:Item,val location:String)

/** A shared file number or date proves nothing. Show local originals right
 * away, keeping potential duplicates off the grid until the bytes match. */
internal class RawChoices(phone:List<Item>,camera:List<Item>) {
    private val local=phone.filter { it.type==MediaType.RAW }.distinctBy { it.digest.ifEmpty { it.key } }
    private val sizes=local.mapTo(hashSetOf()) { it.file.size }
    private val onCard=camera.filter { it.type==MediaType.RAW }
    val pending=onCard.filter { it.file.size in sizes }
    private val checked=mutableSetOf<String>()
    private val matched=mutableSetOf<String>()
    private val both=mutableSetOf<String>()

    fun checked(item:Item,hash:String,copy:Item?) {
        checked.add(item.key)
        if(hash.isNotBlank() && copy!=null && copy.digest==hash && copy.type==MediaType.RAW && copy.file.size==item.file.size) {
            matched.add(item.key)
            both.add(hash)
        }
    }

    fun rows(finished:Boolean):List<RawChoice> = buildList {
        for(item in local) add(RawChoice(item,if(item.digest in both) "Both" else "Phone"))
        for(item in onCard) {
            if(!finished && item.file.size in sizes && item.key !in checked) continue
            if(item.key !in matched) add(RawChoice(item,"Camera"))
        }
    }.sortedWith(compareByDescending<RawChoice> { it.item.file.modified }.thenByDescending { it.item.file.key })
}

@Composable internal fun RawPicker(hub:Hub,phone:List<Item>,help:()->Unit,close:()->Unit) {
    val card=hub.card
    val camera=remember(card,hub.galleryRevision) { card?.let(hub::galleryItems).orEmpty() }
    val cache=remember(card,hub.galleryRevision) { Thumbnails() }
    val local=viewModel<PhoneThumbnails>().previews
    val choices=remember(phone,camera,hub.galleryRevision) { RawChoices(phone,camera) }
    var rows by remember(choices) { mutableStateOf(choices.rows(false)) }
    var scanning by remember(choices) { mutableStateOf(choices.pending.isNotEmpty()) }
    LaunchedEffect(choices) {
        if(!scanning) return@LaunchedEffect
        var nextRefresh=0L
        hub.checkCopies(choices.pending) { item,hash,copy ->
            choices.checked(item,hash,copy)
            // USB reads can be slow. Show new results as they arrive, but
            // don't repeatedly rebuild the timeline for cached matches.
            val now=SystemClock.elapsedRealtime()
            if(now>=nextRefresh) {
                rows=choices.rows(false)
                nextRefresh=now+350L
            }
        }
        rows=choices.rows(true)
        scanning=false
    }

    val groups=remember(rows) {
        val zone=ZoneId.systemDefault()
        val format=DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        rows.groupBy { choice ->
            choice.item.file.modified.takeIf { it>0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        }.mapKeys { (date,_) -> date?.format(format) ?: "Undated" }
    }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var keys by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val selected=remember(keys,rows) {
        val index=rows.associateBy { it.item.key }
        keys.mapNotNull { index[it]?.item }
    }
    val ready=hub.busy==null
    fun finishSelection() { selecting=false; keys=arrayListOf() }
    fun toggle(item:Item) {
        val next=ArrayList(selected.map { it.key })
        if(!next.remove(item.key)) {
            if(next.size>=STUDIO_LIMIT) { hub.note("Choose up to $STUDIO_LIMIT RAW photos.");return }
            next.add(item.key)
        }
        keys=next
        selecting=true
    }
    fun open(items:List<Item>) {
        if(items.size==1) {
            val item=items.single()
            hub.preview(item,if(item.card==null) phone else camera,close)
        } else {
            // Keep each RAW paired with the JPEG from its own location.
            val localGroups=items.filter { it.card==null }.map { it.group }
            val cardGroups=items.filter { it.card!=null }.map { it.group }
            val companions=phone.filter { it.group in localGroups } + camera.filter { it.group in cardGroups }
            hub.previewMany(items,companions,close)
        }
    }
    BackHandler(selecting) { finishSelection() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end=10.dp),verticalAlignment=Alignment.CenterVertically) {
            GlyphButton(Mark.Back,"Back to preview",ready,close)
            Box(Modifier.weight(1f)) { Title(if(selecting) "${selected.size} of $STUDIO_LIMIT" else "RAW photos") }
            if(rows.isNotEmpty()) QuietButton(onClick={ if(selecting) finishSelection() else selecting=true },enabled=ready) {
                Text(if(selecting) "Cancel" else "Select")
            }
        }
        if(scanning) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription="Checking camera photos" })
        if(rows.isEmpty() && !scanning) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp,Alignment.CenterVertically)) {
                Glyph(Mark.Photos,size=36)
                Title("No RAW photos yet")
                Copy(if(card==null) "Connect your Charmera to browse its RAW photos." else "There are no RAW photos on this camera or phone.")
                QuietButton(onClick=help) { Text("How to shoot RAW") }
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(108.dp),Modifier.weight(1f),contentPadding=PaddingValues(8.dp),
                horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                groups.forEach { (date,photos) ->
                    item(key=date,span={GridItemSpan(maxLineSpan)}) {
                        Text(date,Modifier.padding(horizontal=4.dp,vertical=6.dp),style=MaterialTheme.typography.titleSmall)
                    }
                    items(photos,key={it.item.key}) { choice ->
                        val item=choice.item
                        RawTile(hub,choice,if(item.card==null) local else cache,selecting,keys.indexOf(item.key)+1,
                            open={open(listOf(item))},toggle={toggle(item)})
                    }
                }
            }
            if(selecting) Box(Modifier.fillMaxWidth().padding(10.dp)) {
                val label=when(selected.size) {
                    0 -> "Select photos"
                    1 -> "Open 1 photo"
                    else -> "Open ${selected.size} photos"
                }
                Action(label,Mark.Check,ready && selected.isNotEmpty()) { open(selected) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun RawTile(hub:Hub,choice:RawChoice,cache:Thumbnails,selecting:Boolean,order:Int,
                                open:()->Unit,toggle:()->Unit) {
    val item=choice.item
    val preview=image(item,true,cache)
    val privacy=hub.isNsfw(item,preview?.rotationKey)
    val turn=hub.rotation(preview?.rotationKey ?: item.rotationKey)
    val shape=RoundedCornerShape(6.dp)
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(LocalContentColor.current.copy(.08f))
        .combinedClickable(enabled=hub.busy==null,onClick=if(selecting) toggle else open,onLongClick=toggle,
            onLongClickLabel="Select photo")
        .semantics {
            contentDescription=item.file.base
            if(selecting) selected=order>0
            if(privacy==true) stateDescription="NSFW · hidden"
        },contentAlignment=Alignment.Center) {
        when {
            privacy==true -> MaskedThumbnail(preview?.bitmap)
            privacy==false && preview?.bitmap!=null -> Image(preview.bitmap.asImageBitmap(),null,
                Modifier.fillMaxSize().graphicsLayer {rotationZ=turn*90f},contentScale=ContentScale.Crop)
            preview!=null -> Glyph(Mark.Photos,tint=LocalContentColor.current.copy(.65f))
        }
        Text(choice.location,Modifier.align(Alignment.BottomStart).padding(5.dp)
            .background(Ink.copy(.84f),RoundedCornerShape(4.dp)).padding(5.dp,2.dp),
            color=Paper,fontSize=11.sp,lineHeight=14.sp,maxLines=1)
        if(selecting) {
            if(order>0) Box(Modifier.matchParentSize().border(3.dp,Gold,shape))
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
                .background(if(order>0) Gold else Ink.copy(.65f),CircleShape)
                .border(1.dp,if(order>0) Gold else Paper,CircleShape),contentAlignment=Alignment.Center) {
                if(order>0) Text("$order",color=Ink,fontSize=13.sp,lineHeight=16.sp)
            }
        }
    }
}
