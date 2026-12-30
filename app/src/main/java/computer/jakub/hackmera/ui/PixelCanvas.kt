package computer.jakub.hackmera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.film.PixelTool
import computer.jakub.hackmera.film.paint
import computer.jakub.hackmera.film.rgbHex
import kotlin.math.floor
import kotlin.math.min

/** Distances are fractions of the unscaled canvas side. Moving between the
 * drawing tools and the zoom controls can change its size. */
@Stable internal class PixelView {
    var scale by mutableFloatStateOf(1f)
        private set
    var origin by mutableStateOf(Offset.Zero)
        private set
    var preview by mutableStateOf<List<Int>?>(null)

    fun transform(factor:Float, pivot:Offset=Offset.Zero, pan:Offset=Offset.Zero) {
        val next=(scale*factor).coerceIn(1f,8f)
        val offset=pivot-(pivot-origin)*(next/scale)+pan
        val limit=(next-1)*.5f
        origin=Offset(offset.x.coerceIn(-limit,limit),offset.y.coerceIn(-limit,limit))
        scale=next
    }

    fun reveal(i:Int) {
        fun shift(coordinate:Int,offset:Float):Float {
            val start=offset+(coordinate/16f-.5f)*scale
            return when {
                start < -.5f -> -.5f-start
                start+scale/16f>.5f -> .5f-start-scale/16f
                else -> 0f
            }
        }
        transform(1f,pan=Offset(shift(i%16,origin.x),shift(i/16,origin.y)))
    }
}

@Composable internal fun PixelCanvas(
    pixels:List<Int>, mode:PixelTool, color:Int, view:PixelView,
    replace:(List<Int>)->Unit, pick:(Int)->Unit
) {
    var marker by remember { mutableIntStateOf(-1) }
    var cursor by rememberSaveable { mutableIntStateOf(0) }
    var showCursor by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(pixels)
    val commit by rememberUpdatedState(replace)
    val sample by rememberUpdatedState(pick)

    fun move(dx:Int,dy:Int):Boolean {
        cursor=(cursor%16+dx).coerceIn(0,15)+16*(cursor/16+dy).coerceIn(0,15)
        view.reveal(cursor)
        showCursor=true
        return true
    }
    fun use(tool:PixelTool):Boolean {
        if(view.preview!=null || tool==PixelTool.PAN) return false
        move(0,0)
        if(tool==PixelTool.PICK) sample(latest[cursor])
        else commit(paint(latest,cursor,cursor,tool,color))
        return true
    }
    Canvas(Modifier.fillMaxSize().background(Ink)
        .onFocusChanged { showCursor=it.isFocused; if(it.isFocused) view.reveal(cursor) }
        .onKeyEvent { e ->
            if(e.type!=KeyEventType.KeyDown || view.preview!=null) false
            else when(e.key) {
                Key.DirectionLeft -> move(-1,0)
                Key.DirectionRight -> move(1,0)
                Key.DirectionUp -> move(0,-1)
                Key.DirectionDown -> move(0,1)
                Key.Spacebar,Key.Enter,Key.DirectionCenter -> use(mode)
                Key.Backspace,Key.Delete -> use(PixelTool.ERASE)
                else -> false
            }
        }
        .focusable()
        .semantics {
            contentDescription="16 by 16 pixel canvas. One finger draws. Two fingers move and zoom."
            val c=pixels[cursor]
            val fill=if(c==0) "transparent" else c.rgbHex()
            stateDescription="Column ${cursor%16+1}, row ${cursor/16+1}, $fill. ${mode.label}."
            if(mode!=PixelTool.PAN) onClick(label=mode.label) { use(mode) }
            customActions=buildList {
                if(cursor%16>0) add(CustomAccessibilityAction("Move left") { move(-1,0) })
                if(cursor%16<15) add(CustomAccessibilityAction("Move right") { move(1,0) })
                if(cursor>=16) add(CustomAccessibilityAction("Move up") { move(0,-1) })
                if(cursor<240) add(CustomAccessibilityAction("Move down") { move(0,1) })
                if(c!=0 && mode!=PixelTool.ERASE) add(CustomAccessibilityAction("Erase pixel") { use(PixelTool.ERASE) })
                if(mode!=PixelTool.PICK) add(CustomAccessibilityAction("Pick colour") { use(PixelTool.PICK) })
            }
        }
        .pointerInput(mode,color,view) {
            awaitEachGesture {
                val first=awaitFirstDown()
                val side=min(size.width,size.height)*.94f
                if(side<=0f) return@awaitEachGesture
                first.consume()
                showCursor=false
                val before=latest
                val center=Offset(size.width/2f,size.height/2f)
                val tool=if(first.type==PointerType.Eraser) PixelTool.ERASE else mode
                fun cell(point:Offset):Int {
                    val d=((point-center)/side-view.origin)/view.scale
                    val x=floor(16*(d.x+.5f)).toInt()
                    val y=floor(16*(d.y+.5f)).toInt()
                    return if(x in 0..15 && y in 0..15) x+y*16 else -1
                }
                var last=cell(first.position)
                var moving=tool==PixelTool.PAN
                var working=before
                fun stroke(to:Int) {
                    marker=to
                    if(to>=0 && tool!=PixelTool.PICK) {
                        working=paint(working,if(last<0)to else last,to,tool,color)
                        view.preview=working
                    }
                    last=to
                }
                // A stroke is provisional until the pointer lifts normally.
                // A second finger or a cancellation must not paint or spend undo.
                try {
                    if(!moving) stroke(last)
                    do {
                        val event=awaitPointerEvent()
                        if(event.changes.any { it.isConsumed }) break
                        if(!moving && event.changes.size>1) {
                            moving=true
                            marker=-1
                            view.preview=null
                        }
                        if(moving) {
                            val centroid=event.calculateCentroid(useCurrent=false)
                            if(centroid.isSpecified) {
                                view.transform(event.calculateZoom(),(centroid-center)/side,event.calculatePan()/side)
                            }
                        } else {
                            val point=event.changes.first()
                            val at=cell(point.position)
                            if(tool!=PixelTool.FILL && at!=last) stroke(at)
                            if(point.changedToUp() && before==latest) {
                                if(last>=0) cursor=last
                                if(tool==PixelTool.PICK && last>=0) sample(working[last])
                                else if(working!=before) commit(working)
                            }
                        }
                        event.changes.forEach { it.consume() }
                    } while(event.changes.any { it.pressed })
                } finally {
                    marker=-1
                    view.preview=null
                }
            }
        }) {
        val side=size.minDimension*.94f
        val width=side*view.scale
        val top=center+view.origin*side-Offset(width/2,width/2)
        val cell=width/16f
        val display=view.preview ?: pixels
        fun square(i:Int,at:Offset,unit:Float) {
            val c=display[i]
            val fill=if(c!=0) Color(c) else if((i+i/16)%2==0) Paper else Color(0xff908cc7)
            drawRect(fill,at,Size(unit+.4f,unit+.4f))
            drawRect(Ink.copy(.22f),at,Size(unit,unit),style=Stroke(1f))
        }
        clipRect {
            for(i in pixels.indices) square(i,top+Offset(i%16*cell,i/16*cell),cell)
            if(marker<0 && showCursor) {
                val xy=top+Offset(cursor%16*cell,cursor/16*cell)
                drawRect(Ink,xy,Size(cell,cell),style=Stroke(4.dp.toPx()))
                drawRect(Paper,xy,Size(cell,cell),style=Stroke(2.dp.toPx()))
            }
            if(marker>=0) {
                val xy=top+Offset(marker%16*cell,marker/16*cell)
                drawRect(Mint,xy,Size(cell,cell),style=Stroke(2.dp.toPx()))
                val u=min(18.dp.toPx(),size.minDimension*.085f)
                val left=if(xy.x<center.x)size.width-5*u-10f else 10f
                val corner=Offset(left,10f)
                drawRect(Ink,corner,Size(5*u,5*u))
                for(y in -2..2) for(x in -2..2) {
                    val a=marker%16+x
                    val b=marker/16+y
                    if(a in 0..15 && b in 0..15) square(a+16*b,corner+Offset((x+2)*u,(y+2)*u),u)
                }
                drawRect(Mint,corner,Size(5*u,5*u),style=Stroke(3f))
                drawRect(Mint,corner+Offset(2*u,2*u),Size(u,u),style=Stroke(4f))
            }
        }
    }
}
