package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

internal data class SplitPreview(val photo:Bitmap,val left:String,val right:String,val close:()->Unit)

/** Drag the divider to compare two looks on exactly the same pixels. Both
 * layers use the same zoom, pan and orientation. Clip in screen coordinates. */
@Composable internal fun ZoomImage(bitmap:Bitmap,name:String,turns:Int,modifier:Modifier=Modifier,
    split:SplitPreview?=null,step:((Int)->Unit)?=null,compare:((Boolean)->Unit)?=null) {
    var zoom by remember(name,turns) { mutableFloatStateOf(1f) }
    var pan by remember(name,turns) { mutableStateOf(Offset.Zero) }
    var fraction by rememberSaveable { mutableFloatStateOf(.5f) }
    val onStep by rememberUpdatedState(step)
    val hold by rememberUpdatedState(compare)
    BoxWithConstraints(modifier.clipToBounds(),contentAlignment=Alignment.Center) {
        val aspect=bitmap.width.toFloat()/bitmap.height
        val odd=turns%2!=0
        val w=if(odd) minOf(maxHeight,maxWidth*aspect) else minOf(maxWidth,maxHeight*aspect)
        val actual=with(LocalDensity.current) { (if(odd) w/aspect else w).toPx() }
        val span=minOf(actual*zoom,constraints.maxWidth.toFloat())
        val start=(constraints.maxWidth-span)*.5f
        val layer=Modifier.requiredSize(w,w/aspect).graphicsLayer {
            rotationZ=90f*turns
            scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y
        }
        Image(bitmap.asImageBitmap(),name,layer)
        if(split!=null) {
            Box(Modifier.fillMaxSize().drawWithContent {
                clipRect(right=start+span*fraction) { this@drawWithContent.drawContent() }
            },contentAlignment=Alignment.Center) {
                Image(split.photo.asImageBitmap(),null,layer)
            }
        }
        val transform=rememberTransformableState { factor,delta,_ ->
            val next=(zoom*factor).coerceIn(1f,8f)
            val x=max(0f,(actual*next-constraints.maxWidth)/2)
            val y=max(0f,(actual*(if(odd) aspect else 1f/aspect)*next-constraints.maxHeight)/2)
            pan=Offset((pan.x+delta.x).coerceIn(-x,x),(pan.y+delta.y).coerceIn(-y,y))
            zoom=next
        }
        Box(Modifier.fillMaxSize().transformable(transform,canPan={ zoom>1f })
            .pointerInput(name,turns,step!=null) {
                if(step==null) return@pointerInput
                // Only a single, deliberate swipe of a fitted photo changes
                // the source. Never turn a pinch or a zoomed pan into a swipe.
                awaitEachGesture {
                    val down=awaitFirstDown(requireUnconsumed=false)
                    var fitted=zoom==1f
                    var distance=Offset.Zero
                    do {
                        val event=awaitPointerEvent()
                        if(event.changes.size!=1 || zoom!=1f) fitted=false
                        val finger=event.changes.first()
                        distance=finger.position-down.position
                        if(fitted && abs(distance.x)>viewConfiguration.touchSlop &&
                            abs(distance.x)>abs(distance.y)) finger.consume()
                    } while(event.changes.any { it.pressed })
                    if(fitted && abs(distance.x)>max(40.dp.toPx(),size.width*.12f) &&
                        abs(distance.x)>abs(distance.y)) onStep?.invoke(if(distance.x<0) 1 else -1)
                }
            }.pointerInput(name,turns,split!=null) {
                detectTapGestures(onDoubleTap={ zoom=if(zoom>1f)1f else 2.5f;pan=Offset.Zero },
                    onPress={
                        if(split==null && hold!=null) {
                            try {
                                if(withTimeoutOrNull(175) { tryAwaitRelease() }==null) {
                                    hold?.invoke(true)
                                    tryAwaitRelease()
                                }
                            } finally { hold?.invoke(false) }
                        }
                    })
            })
        if(split!=null && span>0f) {
            val radius=with(LocalDensity.current) { 24.dp.roundToPx() }
            Box(Modifier.align(Alignment.CenterStart)
                .offset { IntOffset((start+span*fraction).roundToInt()-radius,0) }
                .width(48.dp).fillMaxHeight().semantics {
                    contentDescription="Comparison divider"
                    progressBarRangeInfo=ProgressBarRangeInfo(fraction,0f..1f)
                    setProgress { fraction=it.coerceIn(0f,1f);true }
                }.draggable(rememberDraggableState { delta ->
                    fraction=(fraction+delta/span).coerceIn(0f,1f)
                },Orientation.Horizontal),contentAlignment=Alignment.Center) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(Paper))
                Box(Modifier.size(30.dp).background(Paper,CircleShape),contentAlignment=Alignment.Center) {
                    Text("‹ ›",color=Ink)
                }
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Ink.copy(.75f))
                .padding(start=12.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(split.left,Modifier.weight(1f),color=Paper,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                Text(split.right,Modifier.weight(1f),color=Paper,maxLines=1,overflow=TextOverflow.Ellipsis,
                    textAlign=androidx.compose.ui.text.style.TextAlign.End,fontSize=13.sp)
                CompositionLocalProvider(LocalContentColor provides Paper) {
                    GlyphButton(Mark.Close,"End comparison",click=split.close)
                }
            }
        }
    }
}

@Composable internal fun BoxScope.StudioPages(index:Int,count:Int,step:(Int)->Unit) {
    if(count<=1) return
    CompositionLocalProvider(LocalContentColor provides Paper) {
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom=4.dp).background(Ink.copy(.78f),RoundedCornerShape(24.dp)),
            verticalAlignment=Alignment.CenterVertically) {
            GlyphButton(Mark.Back,"Previous RAW",index>0) { step(-1) }
            Text("${index+1} / $count",fontSize=13.sp)
            GlyphButton(Mark.Right,"Next RAW",index<count-1) { step(1) }
        }
    }
}
