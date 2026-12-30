package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.*
import java.nio.ByteBuffer
import kotlin.math.abs

/** Generate tiny, synthetic JPEG/RAW stand-ins and LCD frames. Never decode a user photo. */
private fun frame(mode:Int,cursor:Int,shot:Int):Bitmap {
    val bitmap=Bitmap.createBitmap(160,80,Bitmap.Config.RGB_565)
    val canvas=Canvas(bitmap)
    val paint=Paint().apply { textSize=10f;isFakeBoldText=true }
    fun rectangle(x:Int,y:Int,w:Int,h:Int,c:Int) {
        paint.color=c
        canvas.drawRect(x.toFloat(),y.toFloat(),(x+w).toFloat(),(y+h).toFloat(),paint)
    }
    fun text(str:String,x:Int,y:Int,c:Int) {
        paint.color=c
        canvas.drawText(str,x.toFloat(),y.toFloat(),paint)
    }
    val dark=0xff332042.toInt()
    val light=0xfffff2c4.toInt()
    val yellow=0xffffd63c.toInt()
    val pink=0xffc93660.toInt()
    if(mode==2) {
        canvas.drawColor(yellow)
        text("SELECT MODE",42,16,dark)
        listOf("PHOTO","VIDEO","DATE").forEachIndexed { index,name ->
            rectangle(4+index*51,28,49,22,if(index==cursor) dark else light)
            text(name,11+index*51,42,if(index==cursor) light else dark)
        }
        text("SELECT",112,71,dark)
    } else {
        val tone=cursor%3
        val sky=listOf(0xfffeae66,0xff87d8f6,0xffb5c5b8)[tone].toInt()
        val far=listOf(0xffd26a69,0xff5d7fcd,0xff7c8f89)[tone].toInt()
        canvas.drawColor(sky)
        paint.color=light
        canvas.drawCircle(48f+cursor%8*8,22f,12f,paint)
        for(x in 0..159 step 2) {
            val a=30+abs((x+cursor*13)%58-29)/2
            val b=38+abs((x+cursor*21)%94-47)/2
            rectangle(x,a,2,68-a,far)
            rectangle(x,b,2,68-b,dark)
        }
        rectangle(0,55,160,25,far)
        for(y in 56..78 step 3) rectangle(48+cursor%8*8-(y%7)-4,y,8+y%7*2,1,light)
        if(mode!=0) {
            rectangle(0,0,160,15,dark)
            text(when(mode) { 3 -> "PHOTO";4 -> "VIDEO";else -> "REC" },6,11,light)
            if(mode==5) rectangle(32,4,7,7,pink)
            text(if(mode==3)"LOOK ${cursor+1}" else "720P",65,11,yellow)
            text(shot.toString().padStart(3,'0'),135,11,light)
        }
    }
    return bitmap
}

@Composable internal fun PreviewRemote(close:()->Unit) {
    var mode by rememberSaveable { mutableIntStateOf(2) }
    var cursor by rememberSaveable { mutableIntStateOf(0) }
    var shot by rememberSaveable { mutableIntStateOf(0) }
    val screen=remember(mode,cursor,shot) {
        val image=frame(mode,cursor,shot)
        val pixels=ByteBuffer.allocate(image.byteCount)
        image.copyPixelsToBuffer(pixels)
        image.recycle()
        val keys=when(mode) { 2 -> if(cursor==2) 12 else 30; 3 -> 46; 4 -> 34; else -> 2 }
        RemoteScreen(1,1,0,mode,false,0,0,pixels.array(),128+keys,if(mode==2) 0x31534d01+cursor else 0)
    }
    RemoteFace(screen,false,null,close) { key,held ->
        if(screen.supports(key,held)) when(key) {
            RemoteKey.UP -> cursor=(cursor+2)%3
            RemoteKey.DOWN -> cursor=(cursor+1)%3
            RemoteKey.SHUTTER,RemoteKey.PLAY -> when(mode) {
                2 -> mode=3+cursor
                3 -> if(key==RemoteKey.SHUTTER) shot++ else cursor=(cursor+1)%3
                4 -> mode=5
                5 -> { mode=4;shot++ }
            }
            RemoteKey.BACK,RemoteKey.POWER -> { cursor=if(mode==4) 1 else 0;mode=2 }
        }
    }
}

@Composable internal fun PreviewGallery(demo:PreviewCamera,close:()->Unit) {
    val files=demo.card?.media.orEmpty()
    var which by rememberSaveable { mutableIntStateOf(-1) }
    BackHandler(which>=0) { which=-1 }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            GlyphButton(Mark.Back,"Back") { if(which<0) close() else which=-1 }
            Title(files.getOrNull(which)?.name ?: "Sample gallery")
        }
        if(files.isEmpty()) Copy("No photos or videos yet.")
        if(which>=0) {
            val image=remember(which) { frame(0,which,0).asImageBitmap() }
            Image(BitmapPainter(image,filterQuality=FilterQuality.None),null,
                Modifier.fillMaxWidth().weight(1f).clickable { which=-1 })
        } else LazyVerticalGrid(GridCells.Adaptive(96.dp),contentPadding=PaddingValues(vertical=12.dp),
            horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            itemsIndexed(files) { index,file ->
                val picture=remember(index) { frame(0,index,0).asImageBitmap() }
                Column(Modifier.clickable { which=index }) {
                    Image(BitmapPainter(picture,filterQuality=FilterQuality.None),file.name,
                        Modifier.fillMaxWidth().aspectRatio(4/3f),contentScale=ContentScale.Crop)
                    Text(file.base+" · "+file.type?.label,style=MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
