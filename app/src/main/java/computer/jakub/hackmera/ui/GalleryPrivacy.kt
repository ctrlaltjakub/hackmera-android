package computer.jakub.hackmera.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.Card
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.galleryMime

// Unlike JPEG and RAW previews, movie posters do not verify the whole file.
// Reuse the comparison with the phone library, or request it only for visible
// clips that could be private. A failed check must leave playback covered.
@Composable internal fun Hub.videoPrivacyKey(item:Item,check:ImportCheck?):String? {
    if(item.digest.isNotEmpty()) return item.digest
    check?.hash?.takeIf { it.isNotEmpty() }?.let { return it }
    if(isNsfw(item)!=null) return null
    if(item.card==null || item.card!==card) return ""
    val hash=remember(item.key,item.card,phone) { mutableStateOf<String?>(null) }
    LaunchedEffect(hash) {
        checkCopies(listOf(item)) { _,verified,_ -> hash.value=verified }
    }
    return hash.value
}

/** Shrink before drawing. The full photo never appears in the masked cell,
 * including on Android versions without GPU blur or during a transition. */
@Composable internal fun MaskedThumbnail(photo:Bitmap?) {
    val haze=remember(photo) { photo?.let { Bitmap.createScaledBitmap(it,5,4,true).asImageBitmap() } }
    Box(Modifier.fillMaxSize().background(Ink),contentAlignment=Alignment.Center) {
        if(haze!=null) Image(haze,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop,
            filterQuality=FilterQuality.Low,alpha=.55f)
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            Glyph(Mark.Hidden,tint=Paper)
            Text("NSFW",color=Paper,fontWeight=FontWeight.Bold,fontSize=11.sp,letterSpacing=1.sp)
        }
    }
}

@Composable internal fun GalleryPrivacySettings(hub:Hub) {
    var confirm by remember { mutableStateOf(false) }
    Choice("Show NSFW photos and videos in phone gallery",
        if(hub.nsfwGallery) "Thumbnails stay blurred in Hackmera. Other apps can see these files."
        else "Keep marked photos and videos out of your phone gallery.",
        hub.nsfwGallery,hub.busy==null) { allow ->
        if(allow) confirm=true else hub.allowNsfwGallery(false)
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Title("Show NSFW photos and videos?")},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            Copy("Other apps may see these files and back them up to the cloud.")
            if(hub.galleryPublic) Copy("This includes existing JPEGs and videos marked as NSFW. Turning this off removes verified, unchanged copies from your phone gallery. Cloud backups may remain.")
        }},confirmButton={Button(onClick={hub.allowNsfwGallery(true);confirm=false}) { Text("Allow sharing") }},
        dismissButton={TextButton(onClick={confirm=false}) {Text("Cancel")}})
}

@Composable internal fun GalleryPrivacyButton(hub:Hub,items:List<Item>,enabled:Boolean,known:Boolean?,
                                               bulk:Boolean=false,compact:Boolean=false,finished:()->Unit={}) {
    if(items.isEmpty()) return
    val editable=enabled && items.all {
        it.file.size>0 && (it.card==null || it.card===hub.card && hub.canWriteCard && hub.pendingCheck==null)
    }
    var open by remember(items.map { it.key }) { mutableStateOf(false) }
    var choose by remember { mutableStateOf<Boolean?>(null) }
    val target=hub.card?.takeIf { hub.canWriteCard && hub.pendingCheck==null && items.all { it.card==null } }
    var reviewed by remember { mutableStateOf<Card?>(null,referentialEqualityPolicy()) }
    val label=when {
        bulk -> "NSFW"
        known==true && target!=null -> "NSFW options"
        known==true -> "Unmark NSFW"
        else -> "Mark NSFW"
    }
    val onClick:()->Unit={
        reviewed=target
        choose=if(bulk || (known==true && target!=null)) null else known!=true
        open=true
    }
    if(bulk) QuietButton(onClick,enabled=editable,contentPadding=PaddingValues(horizontal=10.dp,vertical=8.dp)) {
        Glyph(Mark.Hidden,if(compact) "NSFW" else null,size=if(compact)22 else 18)
        if(!compact) {
            Spacer(Modifier.width(6.dp))
            Text("NSFW",fontSize=13.sp)
        }
    } else FilledIconToggleButton(checked=known==true,onCheckedChange={onClick()},
        enabled=editable && known!=null,
        colors=IconButtonDefaults.filledIconToggleButtonColors(containerColor=Color.Transparent,
            contentColor=LocalContentColor.current,checkedContainerColor=Gold,checkedContentColor=Ink)) {
        Glyph(Mark.Hidden,label)
    }
    if(!open)return
    if(!editable || target!==reviewed) {
        SideEffect { open=false }
        return
    }
    val mark=choose
    val title=when(mark) {
        null -> "NSFW options"
        true -> "Mark as NSFW?"
        false -> "Remove NSFW mark?"
    }
    AlertDialog(onDismissRequest={open=false},title={Title(title)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(bulk) Copy(if(items.size==1)"1 file" else "${items.size} files")
            if(mark!=null && !bulk && items.size>1) Copy("Applies to the JPEG and RAW together.")
            if(mark==null) {
                val marked=if(target!=null) items.filter { hub.isNsfw(it)==true } else emptyList()
                if(target!=null && marked.isNotEmpty()) {
                    Copy("Save NSFW marks on matching camera files. No originals are copied.")
                    if(marked.any { it.type==MediaType.RAW }) Copy("Includes the matching JPEG left after a RAW move.")
                    Action("Sync privacy to camera",Mark.Hidden) {
                        open=false
                        hub.syncPrivacyToCamera(target,marked,finished)
                    }
                }
                if(bulk) Action("Mark NSFW",Mark.Hidden) { choose=true }
                QuietButton(onClick={choose=false},modifier=Modifier.fillMaxWidth()) {Text("Unmark NSFW")}
            } else {
                if(target!=null) Copy("This also applies to matching files on the connected camera.")
                else if(items.any { it.card!=null }) Copy("This applies to matching files on the camera and in Hackmera on your phone.")
                if(mark) {
                    Copy("Hackmera blurs thumbnails and hides each file until you tap to reveal it. Originals stay visible on the camera.")
                    if(items.any { it.type!=MediaType.VIDEO }) Copy("This includes verified pairs separated by a RAW move.")
                    if(hub.nsfwGallery) Copy("You allow NSFW photos and videos in your phone gallery. Shared copies stay visible.")
                    else if(Build.VERSION.SDK_INT>=29)
                        Copy("Remove unchanged copies Hackmera shared to the phone gallery. Other copies and cloud backups may remain.")
                    else Copy("Check previously saved copies and cloud backups separately.")
                } else Copy("Thumbnails become visible. Gallery sharing will follow your settings.")
                if(items.all { it.card==null } && target==null)
                    Copy(if(mark) "When you reconnect, tap the NSFW icon and choose Sync privacy to camera."
                        else "To remove the mark from both copies, reconnect the camera and unmark the file there.")
            }
        }
    },confirmButton={
        if(mark!=null) Button(onClick={
            open=false
            hub.setNsfw(items,mark,finished)
        }) { Text(if(mark) "Mark NSFW" else "Unmark NSFW") }
    },dismissButton={TextButton(onClick={open=false}){Text("Cancel")}})
}

internal fun galleryViewIntent(uri:Uri,type:String)=Intent(Intent.ACTION_VIEW)
    .setDataAndType(uri,type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

internal fun openGalleryCopy(context:Context,uri:Uri,item:Item,note:(String)->Unit) {
    val mime=item.galleryMime ?: return
    try {
        context.startActivity(galleryViewIntent(uri,mime))
    } catch(_:android.content.ActivityNotFoundException) {
        note("Copy saved. No gallery app on this phone can open this file type.")
    } catch(_:SecurityException) {
        note("Copy saved. Android couldn’t open it. Look for ${item.file.name} in your gallery.")
    }
}

@Composable internal fun OpenPhoneGallery(hub:Hub,item:Item,enabled:Boolean,saveFile:(Item,Boolean)->Unit) {
    val context=LocalContext.current
    val syncing=hub.galleryPublic && Build.VERSION.SDK_INT>=29
    if(item.type==MediaType.RAW) return
    if(!hub.canPublish(item)) {
        if(hub.isNsfw(item)==true) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Glyph(Mark.Hidden)
                Text("NSFW · Phone gallery sharing is off",style=MaterialTheme.typography.bodyMedium)
            }
        }
        return
    }
    val modern=Build.VERSION.SDK_INT>=29
    QuietButton(onClick={
        if(modern) hub.publishMedia(listOf(item)) { uri -> openGalleryCopy(context,uri,item,hub::note) }
        else saveFile(item,true)
    },modifier=Modifier.fillMaxWidth(),enabled=enabled) {
        Glyph(Mark.Photos)
        Spacer(Modifier.width(10.dp))
        Text(if(modern) "Open in phone gallery" else "Save gallery copy",Modifier.weight(1f))
        Glyph(Mark.Right,size=18)
    }
    if(!syncing) Text("Shares a copy. Gallery apps may back it up to the cloud.",fontSize=12.sp,lineHeight=16.sp)
}
