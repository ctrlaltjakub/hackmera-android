package computer.jakub.hackmera.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch
import kotlin.math.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val thumbWidth=44.dp

@Composable internal fun GalleryViewport(
    grid:LazyGridState, modifier:Modifier, dates:List<LocalDate?>,
    content:@Composable (GridCells,Dp)->Unit
) {
    val haptic=LocalHapticFeedback.current
    var spacing by rememberSaveable { mutableIntStateOf(100) }
    BoxWithConstraints(modifier) {
        val width=(maxWidth.value-9).roundToInt().coerceAtLeast(1)
        val most=(width/56).coerceIn(2,12)
        val columns=(width.toFloat()/spacing).toInt().coerceIn(1,most)
        val adjust by rememberUpdatedState<(Int)->Boolean> { direction ->
            val count=(columns+direction).coerceIn(1,most)
            if(count==columns) false else {
                // Keep the first visible original in view when rows regroup.
                grid.requestScrollToItem(grid.firstVisibleItemIndex,grid.firstVisibleItemScrollOffset)
                spacing=(width/count).coerceAtLeast(1)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                true
            }
        }
        val timeline=dates.size>12
        Box(Modifier.fillMaxSize().pointerInput(grid) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed=false)
                var factor=1f
                var pinching=false
                do {
                    val event=awaitPointerEvent(PointerEventPass.Initial)
                    if(event.changes.count { it.pressed }>=2) {
                        pinching=true
                        factor*=event.calculateZoom()
                        if(factor>=1.20f || factor<=.83f) {
                            adjust(if(factor>1f)-1 else 1)
                            factor=1f
                        }
                    }
                    if(pinching) event.changes.forEach { it.consume() }
                } while(event.changes.any { it.pressed })
            }
        }.semantics {
            customActions=listOf(
                CustomAccessibilityAction("Larger thumbnails") { adjust(-1) },
                CustomAccessibilityAction("Smaller thumbnails") { adjust(1) }
            )
            stateDescription="$columns columns"
        }.testTag("gallery-density")) {
            content(GridCells.Fixed(columns),if(timeline)thumbWidth else 0.dp)
        }
        if(timeline) MonthScroller(grid,dates,Modifier.align(Alignment.CenterEnd))
    }
}

private val monthFormat=DateTimeFormatter.ofPattern("LLLL yyyy")
@Composable private fun MonthScroller(grid:LazyGridState,dates:List<LocalDate?>,modifier:Modifier) {
    val scrollable by remember(grid) { derivedStateOf { grid.canScrollForward || grid.canScrollBackward } }
    if(!scrollable)return
    val haptic=LocalHapticFeedback.current
    var dragging by remember(grid) { mutableStateOf(false) }
    var thumb by remember(grid) { mutableFloatStateOf(0f) }
    BoxWithConstraints(modifier.fillMaxHeight()) {
        val travel=(constraints.maxHeight-with(LocalDensity.current){ 48.dp.toPx() }).coerceAtLeast(1f)
        val fraction=when {
            dragging -> thumb
            !grid.canScrollForward -> 1f
            else -> (grid.firstVisibleItemIndex.toFloat()/dates.lastIndex).coerceIn(0f,1f)
        }
        fun date(at:Float)=dates[(at*dates.lastIndex).roundToInt()]?.format(monthFormat) ?: "Date unknown"
        fun jump(at:Float) {
            thumb=at.coerceIn(0f,1f)
            grid.requestScrollToItem((thumb*dates.lastIndex).roundToInt())
        }
        val state=rememberDraggableState { delta ->
            val before=date(thumb)
            jump(thumb+delta/travel)
            if(before!=date(thumb)) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        Row(Modifier.offset { IntOffset(0,(fraction*travel).roundToInt()) },
            verticalAlignment=Alignment.CenterVertically) {
            if(dragging) Text(date(fraction),Modifier.background(Ink,CircleShape).padding(12.dp,6.dp),color=Paper)
            Box(Modifier.size(thumbWidth,48.dp).testTag("gallery-timeline")
                .draggable(state,Orientation.Vertical,onDragStarted={thumb=fraction;dragging=true},
                    onDragStopped={dragging=false})
                .semantics {
                    contentDescription="Scroll by month"
                    stateDescription=date(fraction)
                    setProgress { jump(it);true }
                }.progressSemantics(fraction),contentAlignment=Alignment.CenterEnd) {
                Box(Modifier.width(if(dragging)12.dp else 7.dp).height(40.dp)
                    .background(if(dragging)Gold else MaterialTheme.colorScheme.onSurface.copy(.7f),CircleShape)
                    .border(1.dp,MaterialTheme.colorScheme.surface,CircleShape))
            }
        }
    }
}

/** Enter from the tapped grid cell. Only a single downward drag at fit
 * dismisses a photo. Leave horizontal paging, pinch and zoomed pan alone. */
@Composable internal fun Modifier.photoMotion(
    origin:Rect?,key:String,canDismiss:Boolean,close:()->Unit
):Modifier {
    val entering=remember { Animatable(if(origin==null) 1f else 0f) }
    var centre by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(Unit) { if(origin!=null) entering.animateTo(1f,tween(220)) }
    val haptic=LocalHapticFeedback.current
    val currentClose by rememberUpdatedState(close)
    val scope=rememberCoroutineScope()
    var drag by remember(key) { mutableFloatStateOf(0f) }
    val threshold=with(LocalDensity.current){ 96.dp.toPx() }
    return onGloballyPositioned { if(entering.value<1f)centre=it.boundsInRoot().center }
        .pointerInput(key,canDismiss) {
            if(!canDismiss)return@pointerInput
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false)
                var tracking=false
                var dismiss=false
                while(true) {
                    val changes=awaitPointerEvent(PointerEventPass.Initial).changes
                    val p=changes.singleOrNull() ?: break
                    if(p.id!=down.id || p.isConsumed)break
                    if(!p.pressed) {
                        dismiss=tracking && drag>=min(threshold,size.height*.38f)
                        break
                    }
                    val movement=p.position-down.position
                    if(!tracking) {
                        if(movement.getDistance()<viewConfiguration.touchSlop)continue
                        if(movement.y<=abs(movement.x))break
                        tracking=true
                    }
                    p.consume()
                    drag=movement.y.coerceAtLeast(0f)
                }
                if(dismiss) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentClose()
                } else if(tracking) scope.launch { animate(drag,0f,animationSpec=tween(160)) { v,_->drag=v } }
            }
        }.graphicsLayer {
            val opening=1f-entering.value
            val start=origin
            val end=centre
            if(start!=null && end!=null && size.minDimension>0f) {
                val initial=max(start.width/size.width,start.height/size.height)
                scaleX=1f+(initial-1f)*opening
                scaleY=scaleX
                translationX=(start.center.x-end.x)*opening
                translationY=(start.center.y-end.y)*opening+drag
            } else translationY=drag
            alpha=1f-.45f*(drag/threshold).coerceIn(0f,1f)
        }.drawWithContent {
            val progress=entering.value
            if(progress>=1f)drawContent()
            else {
                val x=(size.width-size.minDimension)*(1f-progress)/2
                val y=(size.height-size.minDimension)*(1f-progress)/2
                clipRect(x,y,size.width-x,size.height-y) { this@drawWithContent.drawContent() }
            }
        }
}
