package computer.jakub.hackmera.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import computer.jakub.hackmera.R
import computer.jakub.hackmera.camera.HybridKit
import kotlinx.coroutines.launch
import kotlin.math.round

private enum class Tip { Looks, Flash, Settings, Stamp, Raw, Delete, Remote }
private data class Shortcut(val tip:Tip,val title:String,val gesture:String,val body:String)

@Composable internal fun CameraGuide(version:String?,safe:Boolean,close:()->Unit) {
    val steps=remember(version,safe) {
        val recent=version==null || HybridKit.stampMenu(version)
        val save=if(version==null || HybridKit.automaticSave(version)) "Exit to save." else "Press Shutter to save."
        buildList {
            add(Shortcut(Tip.Looks,"Film simulations","Tap Up or Down",
                "In Photo, cycle through filters and your synced film simulations."))
            add(Shortcut(Tip.Flash,"Flash","Hold Play",
                "In Photo, switch between Auto, On and Off. With a date stamp, look for the flash mode at the top."))
            add(Shortcut(Tip.Settings,"Camera settings","Hold Up in Photo",
                if(recent) "Move with Up and Down. Tap Play to change a setting. $save"
                else "Tap Play to move to the next row. Change the value with the arrows and press Shutter to save."))
            if(recent) add(Shortcut(Tip.Stamp,"Photo stamp","Settings → Photo stamp",
                "Choose Off, Date or Date + time. The calendar means the stamp is on. Only the JPEG gets a stamp."))
            add(Shortcut(Tip.Raw,"Shoot RAW","Settings → Photo format",
                "Choose RAW + JPG for two files from one shot. Import the RAW file to try different looks in Simulations."))
            add(Shortcut(Tip.Delete,"Delete a shot","Hold Play for 2 seconds",
                "Tap Play to browse. Stop any video first. Check the file before confirming. A paired RAW is deleted with its JPEG."))
            if(safe && (version==null || HybridKit.remoteMenu(version)))
                add(Shortcut(Tip.Remote,"Camera remote","Hold Up at SELECT MODE",
                    if(version in listOf("0.3.4-dev","0.3.5-dev","0.3.6-dev"))
                        "Keep holding Up as you connect to your phone. Release after 3 seconds. Tap Open remote."
                    else "At REMOTE - CONNECT USB, release Up. Connect to your phone within 20 seconds and tap Open remote."))
        }
    }
    val pager=rememberPagerState { steps.size }
    val scope=rememberCoroutineScope()
    val page=pager.currentPage.coerceIn(steps.indices)
    val wide=androidx.compose.ui.platform.LocalConfiguration.current.orientation==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.padding(12.dp).widthIn(max=if(wide)800.dp else 440.dp).fillMaxWidth(),
            shape=RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SmallLabel("Hackmera guide  /  ${page+1} of ${steps.size}") }
                    GlyphButton(Mark.Close,"Close guide",click=close)
                }
                HorizontalPager(pager,modifier=Modifier.weight(1f,fill=false).fillMaxWidth(),
                    verticalAlignment=Alignment.Top) { index ->
                    val step=steps[index]
                    val copy:@Composable ()->Unit={
                        Column(Modifier.fillMaxWidth().padding(4.dp,8.dp,4.dp,12.dp),
                            verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Title(step.title)
                            if(step.tip==Tip.Remote) MenuKeyHint("In Photo, tap Power once for the menu.")
                            Text(step.gesture,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.secondary)
                            Copy(step.body)
                        }
                    }
                    if(wide) Row(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.weight(1f).align(Alignment.CenterVertically)) { ShortcutArt(step.tip) }
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {copy()}
                    } else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        ShortcutArt(step.tip)
                        copy()
                    }
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    GlyphButton(Mark.Back,"Previous tip",page>0) { scope.launch { pager.animateScrollToPage(page-1) } }
                    Row(Modifier.weight(1f),horizontalArrangement=Arrangement.Center) {
                        for(i in steps.indices) Box(Modifier.padding(2.dp).height(7.dp).width(if(i==page)16.dp else 7.dp)
                            .background(if(i==page) MaterialTheme.colorScheme.primary else Lilac,RoundedCornerShape(4.dp)))
                    }
                    Button(onClick={ if(page==steps.lastIndex) close() else scope.launch { pager.animateScrollToPage(page+1) } }) {
                        Text(if(page==steps.lastIndex)"Done" else "Next")
                    }
                }
            }
        }
    }
}

/** Draw in the existing 66 × 28 remote's pixel grid. The highlighted key
 * matches its physical position even when the guide changes size. */
@Composable private fun ShortcutArt(tip:Tip) {
    val shell=ImageBitmap.imageResource(R.drawable.camera_back)
    Box(Modifier.fillMaxWidth().aspectRatio(2.04f).background(Lilac.copy(.2f),RoundedCornerShape(18.dp)),
        contentAlignment=Alignment.Center) {
        Box(Modifier.fillMaxWidth(.92f).aspectRatio(66f/28f)) {
            Image(BitmapPainter(shell,filterQuality=FilterQuality.None),null,
                Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
            Canvas(Modifier.fillMaxSize()) {
                val u=size.width/66
                fun block(c:Color,x:Int,y:Int,w:Int=1,h:Int=1) {
                    val l=round(x*u);val t=round(y*u)
                    drawRect(c,Offset(l,t),Size(round((x+w)*u)-l,round((y+h)*u)-t))
                }
                fun sprite(x:Int,y:Int,c:Color,vararg lines:String) {
                    lines.forEachIndexed { dy,row ->
                        row.forEachIndexed { dx,v-> if(v=='#') block(c,x+dx,y+dy) }
                    }
                }
                val mono=tip==Tip.Looks
                block(if(mono) Lilac else Blue,15,7,30,15)
                val sun=if(mono) Paper else Gold
                block(sun,34,9,5,7);block(sun,33,10,7,5)
                block(Paper,17,11,8);block(Paper,19,10,4)
                for(x in 15..44) {
                    val y=minOf(12+kotlin.math.abs(x-26),14+kotlin.math.abs(x-40),19)
                    block(if(mono) Ink else Plum,x,y,1,22-y)
                    if(y<14)block(Paper,x,y)
                    if(!mono && x<35)block(Mint,x,18+(x-15)/7,1,4-(x-15)/7)
                }
                if(tip!=Tip.Looks) {
                    block(Ink,23,8,14,13)
                    when(tip) {
                        Tip.Flash -> sprite(26,9,Gold,"....####","...####.","..####..",".####...","########","...####.","..####..","..###...",".###....",".##.....",".#......")
                        Tip.Settings -> for(i in 0..2) {
                            block(Paper,25,11+3*i,10)
                            block(Mint,listOf(26,31,28)[i],10+3*i,3,3)
                        }
                        Tip.Stamp -> {
                            block(Paper,25,11,10,8)
                            block(Berry,25,11,10,2)
                            block(Paper,27,10,1,2);block(Paper,32,10,1,2)
                            repeat(3) {block(Ink,26+it*3,14,2);block(Ink,26+it*3,16,2)}
                        }
                        Tip.Raw -> {
                            block(Mint,25,10,7,7);block(Ink,26,11,5,5)
                            block(Paper,28,13,7,6);block(Blue,29,14,5,4)
                            sprite(29,15,Gold,"..#..",".###.","#####")
                        }
                        Tip.Delete -> sprite(25,10,Paper,"...####...","##########","..........",".########.",".##.##.##.",".##.##.##.",".##.##.##.",".##.##.##.",".########.")
                        Tip.Remote -> sprite(25,9,Mint,"...#..#...","...#..#...",".########.",".########.",".##....##.",".########.","...####...","....##....","....##....","....######","....######")
                        else -> Unit
                    }
                }
                fun key(y:Int,play:Boolean=false) {
                    val x=if(play)52 else 54
                    block(Ink,x-4,y-3,9,7);block(Ink,x-3,y-4,7,9)
                    block(Mint,x-3,y-2,7,5);block(Mint,x-2,y-3,5,7)
                    if(play) sprite(x-2,y-2,Ink,"#####","#.#.#","#..##","#.#.#","#####")
                    else if(y<10) sprite(x-2,y-1,Ink,"..#..",".###.","#####")
                    else sprite(x-2,y-1,Ink,"#####",".###.","..#..")
                }
                when(tip) {
                    Tip.Looks -> { key(7);key(15) }
                    Tip.Flash,Tip.Delete -> key(21,true)
                    else -> key(7)
                }
            }
        }
    }
}
