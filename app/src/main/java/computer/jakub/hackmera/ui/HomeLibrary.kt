package computer.jakub.hackmera.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.verifiedPairs
import kotlinx.coroutines.*

@Composable internal fun NewOriginals(hub:Hub,camera:Card) {
    if(camera.media.isEmpty() || hub.busy!=null || camera.pending.isNotEmpty() || camera.problem!=null)return
    val scan=remember(hub.galleryRevision,hub.phone,camera) { Any() }
    val status by key(scan) {
        produceState<Pair<List<Item>,Boolean>?>(null) {
            val files=hub.galleryItems(camera).filter { it.file.size>0 }
            val fresh=mutableListOf<Item>()
            var read=0
            hub.checkImports(files) { file,_,saved ->
                read++
                if(!saved) fresh.add(file)
            }
            value=fresh.toList() to (read==files.size)
        }
    }
    val result=status
    when {
        result==null -> ConnectionProgress("Checking new files…")
        !result.second -> Copy("Open Gallery to check files that couldn’t be read.")
        result.first.isEmpty() -> Copy("All readable originals are on this phone.")
        else -> {
            val n=result.first.size
            Action("Import $n new "+(if(n==1)"file" else "files"),Mark.Save,fill=Mint) {
                hub.importMedia(result.first)
            }
        }
    }
}

@Composable internal fun PhoneShelf(hub:Hub,gallery:(String?)->Unit,studio:(String?)->Unit) {
    val library=hub.phone
    val previews=viewModel<PhoneThumbnails>().previews
    val latest by key(library) { produceState<List<Item>>(emptyList()) {
        value=withContext(Dispatchers.IO) {
            previews.retain(library)
            val group=library.take(24)
            val pairs=verifiedPairs(group) { ensureActive() }
            group.filter { it.type!=MediaType.RAW || it.key !in pairs }.take(4)
        }
    } }
    Panel {
        LineAction(Mark.Photos,"Hackmera gallery",
            if(library.isEmpty())"Browse photos and videos." else null) { gallery(null) }
        if(latest.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                latest.forEach { item ->
                    val hidden=hub.isNsfw(item)!=false
                    Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { gallery(item.key) },contentAlignment=Alignment.Center) {
                        if(hidden) Glyph(Mark.Hidden,if(item.type==MediaType.VIDEO)"Private video" else "Private photo")
                        else {
                            val picture=image(item,true,previews)
                            val bitmap=picture?.bitmap
                            if(bitmap!=null) Image(bitmap.asImageBitmap(),"Open "+item.file.name,
                                Modifier.fillMaxSize().rotate(90f*hub.rotation(item.rotationKey)),contentScale=ContentScale.Crop)
                            else if(picture!=null) Glyph(if(item.type==MediaType.VIDEO) Mark.Play else Mark.Photos,"Open "+item.file.name)
                            if(item.type==MediaType.VIDEO && bitmap!=null)
                                Glyph(Mark.Play,tint=Paper)
                        }
                    }
                }
                repeat(4-latest.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        HorizontalDivider(color=LocalContentColor.current.copy(alpha=.15f))
        LineAction(Mark.Film,"Film simulations",if(hub.library.isEmpty()) "Design a look for a RAW photo." else null) {
            studio(null)
        }
        if(hub.library.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            hub.library.sortedByDescending { it.id==hub.active }.take(5).forEach { look ->
                Surface(onClick={studio(look.id)},shape=RoundedCornerShape(13.dp),
                    color=MaterialTheme.colorScheme.surfaceVariant) {
                    Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Tile(look.iconForCard(),32)
                        Text(look.name,Modifier.widthIn(max=140.dp),maxLines=1,overflow=TextOverflow.Ellipsis,
                            style=MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
