package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.DpSize
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min

/** The viewer grows its window with the photo. Keep zoom relative to the
 * original fit, so changing the window cannot itself magnify the image. */
@Stable internal class PhotoZoom {
    var scale by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)
}

@Composable internal fun GalleryPhoto(
    bitmap:Bitmap, turns:Int, fitted:DpSize, zoom:PhotoZoom, tap:()->Unit
) {
    var step by remember { mutableIntStateOf(turns) }
    LaunchedEffect(turns) { step+=(turns-(step%4)+4)%4 }
    val angle by animateFloatAsState(step*90f,tween(220),label="Turn photo")
    val scope=rememberCoroutineScope()
    var transition by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(zoom) { onDispose { transition?.cancel() } }
    val toggle by rememberUpdatedState(tap)
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(),contentAlignment=Alignment.Center) {
        val width=constraints.maxWidth.toFloat()
        val height=constraints.maxHeight.toFloat()
        if(width<=0 || height<=0) return@BoxWithConstraints
        val w=with(LocalDensity.current) { fitted.width.toPx() }
        val h=with(LocalDensity.current) { fitted.height.toPx() }
        val inside=min(width/bitmap.width,height/bitmap.height)
        fun clamp(at:Offset,factor:Float):Offset {
            val x=max(0f,(w*factor-width)/2)
            val y=max(0f,(h*factor-height)/2)
            return Offset(at.x.coerceIn(-x,x),at.y.coerceIn(-y,y))
        }
        val state=rememberTransformableState { factor,delta,_ ->
            transition?.cancel()
            val next=(zoom.scale*factor).coerceIn(1f,8f)
            zoom.pan=clamp(zoom.pan*(next/zoom.scale)+delta,next)
            zoom.scale=next
        }
        Image(bitmap.asImageBitmap(),null,Modifier.fillMaxSize().testTag("viewer-photo").graphicsLayer {
            val offset=clamp(zoom.pan,zoom.scale)
            // The bounding box is widest partway through a rotation.
            val radians=Math.toRadians(angle.toDouble())
            val c=abs(cos(radians)).toFloat()
            val s=abs(sin(radians)).toFloat()
            val base=min(w/(bitmap.width*c+bitmap.height*s),h/(bitmap.height*c+bitmap.width*s))
            scaleX=base*zoom.scale/inside
            scaleY=scaleX
            rotationZ=angle
            translationX=offset.x
            translationY=offset.y
        },contentScale=ContentScale.Fit)
        // The viewport can grow during a pinch or a double tap. Never restart
        // a running pointer gesture just because the viewport changed.
        val doubleTap by rememberUpdatedState<(Offset)->Unit> { point ->
            val start=zoom.scale
            val target=if(start>1f)1f else 2.5f
            val origin=zoom.pan
            val end=clamp((Offset(width/2,height/2)-point)*(target-1),target)
            transition?.cancel()
            transition=scope.launch {
                animate(0f,1f,animationSpec=tween(200)) { progress,_ ->
                    zoom.scale=start+(target-start)*progress
                    zoom.pan=origin+(end-origin)*progress
                }
            }
        }
        Box(Modifier.fillMaxSize()
            .transformable(state,canPan={zoom.scale>1f})
            .pointerInput(zoom) { detectTapGestures(onTap={toggle()},onDoubleTap={doubleTap(it)}) }
            .semantics {
                customActions=listOf(CustomAccessibilityAction(if(zoom.scale>1f)"Fit photo" else "Zoom in") {
                    doubleTap(Offset(width/2,height/2))
                    true
                })
            })
    }
}
