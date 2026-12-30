package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.cameraCopy
import computer.jakub.hackmera.film.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Native development produces a full photo. Allow only one temporary
// full-size bitmap for the grid and keep only small visible thumbnails.
private val proofLock=Mutex()
@Composable internal fun StudioProof(frame:Frame,turns:Int,values:List<Int>,modifier:Modifier) {
    key(frame,turns,values) {
        var failed by remember { mutableStateOf(false) }
        val bitmap by produceState<Bitmap?>(null) {
            try {
                value=withContext(Dispatchers.Default) {
                    proofLock.withLock {
                        ensureActive()
                        val image=Engine.develop(frame,values)
                        try {
                            ensureActive()
                            val scale=288f/image.width
                            val matrix=Matrix().apply { setScale(scale,scale);postRotate(turns*90f) }
                            Bitmap.createBitmap(image,0,0,image.width,image.height,matrix,true)
                        } finally { image.recycle() }
                    }
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { failed=true }
        }
        Box(modifier.background(Ink),contentAlignment=Alignment.Center) {
            val proof=bitmap
            if(proof!=null) Image(proof.asImageBitmap(),null,Modifier.fillMaxSize())
            else if(failed) Glyph(Mark.Warning,"Preview unavailable",Paper)
            else CircularProgressIndicator(Modifier.size(22.dp),color=Gold,strokeWidth=2.dp)
        }
    }
}

@Composable internal fun StudioSheet(hub:Hub,active:Simulation,frame:Frame,close:()->Unit,
                                     compare:(FilmVersion)->Unit) {
    val card=hub.card?.takeIf { it.installed }
    val local=hub.library
    val camera=card?.config?.films.orEmpty()
    val turns=hub.rotation(frame.rotationKey)
    fun open(film:Simulation,duplicate:Boolean=false) {
        if(hub.library!==local || (film !in local && hub.card!==card)) return
        if(film in local) hub.active=film.id else hub.save(film,duplicate)
        close()
    }
    Column(Modifier.fillMaxSize().padding(horizontal=14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            GlyphButton(Mark.Back,"Back to editor",click=close)
            Title("Contact sheet")
        }
        Text("Tap a photo to open its film or compare it with ${active.name}.",
            fontSize=14.sp,modifier=Modifier.padding(bottom=8.dp))
        CameraLibrary(card ?: Unit,local,open=::open) { pick ->
            LazyVerticalGrid(GridCells.Adaptive(142.dp),contentPadding=PaddingValues(bottom=20.dp),
                horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                fun LazyGridScope.section(title:String,films:List<Simulation>,tap:(Simulation)->Unit) {
                    if(films.isEmpty()) return
                    item(span={GridItemSpan(maxLineSpan)}) {
                        SmallLabel(title,MaterialTheme.colorScheme.secondary)
                    }
                    items(films) { film ->
                        val current=film===active
                        Surface(shape=RoundedCornerShape(14.dp),
                            border=BorderStroke(if(current)2.dp else 1.dp,
                                if(current)MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface.copy(.18f))) {
                            Column {
                                Column(Modifier.clickable { tap(film) }.semantics { selected=current }) {
                                    StudioProof(frame,turns,film.values,
                                        Modifier.fillMaxWidth().aspectRatio(if(turns%2==0)4f/3 else 3f/4))
                                    Text(film.name,fontWeight=FontWeight.SemiBold,maxLines=2,
                                        overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(horizontal=10.dp,vertical=6.dp))
                                }
                                TextButton(onClick={
                                    compare(FilmVersion(film.name,film.values.toList()))
                                },modifier=Modifier.fillMaxWidth().semantics {
                                    contentDescription="Compare with ${film.name}"
                                }) { Text(if(current)"Pin current look" else "Compare") }
                            }
                        }
                    }
                }
                section("On this phone",local) { open(it) }
                section("On camera",camera.filter { local.cameraCopy(it)==null },pick)
            }
        }
    }
}
