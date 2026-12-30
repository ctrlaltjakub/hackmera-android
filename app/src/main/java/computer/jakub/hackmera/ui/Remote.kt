package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import computer.jakub.hackmera.R
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.RemoteKey.*
import java.nio.ByteBuffer
import kotlin.math.round

private class Grid(private val canvas:DrawScope, units:Int, rows:Int) {
    private val x=canvas.size.width/units
    private val y=canvas.size.height/rows
    fun rect(c:Color,left:Int,top:Int,w:Int,h:Int) {
        val l=round(left*x)
        val t=round(top*y)
        canvas.drawRect(c,Offset(l,t),Size(round((left+w)*x)-l,round((top+h)*y)-t))
    }
    fun case(c:Color,l:Int,t:Int,w:Int,h:Int,r:Int=2) {
        rect(c,l+r,t,w-2*r,h)
        rect(c,l,t+r,w,h-2*r)
        if(r>=2) rect(c,l+1,t+1,w-2,h-2)
    }
    fun symbol(c:Color,key:RemoteKey,x:Int,y:Int) {
        when(key) {
            // Power and the limited Remote's Back are the same physical
            // button. The power symbol is printed on the case below it.
            POWER,BACK -> for(row in -1..1) {
                rect(c,x-6,y+4*row-1,2,2)
                rect(c,x-2,y+4*row-1,8,2)
            }
            SHUTTER -> {
                case(Ink,x-7,y-7,14,14,3)
                case(Paper,x-6,y-6,12,12,3)
                case(Berry,x-4,y-4,8,8,2)
            }
            UP,DOWN -> for(i in 0..4) rect(c,x-2-i,y+(if(key==UP) i-3 else 1-i),4+2*i,3)
            PLAY -> {
                rect(c,x-7,y-7,14,14)
                rect(if(c==Ink) Mint else Paper,x-5,y-5,10,10)
                for(i in 0..2) rect(c,x-2+2*i,y-3+i,2,6-2*i)
            }
        }
    }

    fun menuKey(enabled:Boolean,down:Boolean) {
        fun disc(c:Color,at:Int,radius:Int) {
            for(row in -radius until radius) {
                val d=row+.5f
                val half=round(kotlin.math.sqrt(radius*radius-d*d)).toInt()
                rect(c,12-half,at+row,half*2,1)
            }
        }
        val face=if(down) 13 else 11
        val edge=if(down) Gold else if(enabled) Paper else Lilac
        disc(Ink,13,11)
        disc(edge,face,10)
        disc(Ink,face,9)
        symbol(edge,BACK,12,face)
    }
}

@Composable internal fun MenuKeyHint(text:String) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Canvas(Modifier.size(32.dp)) { Grid(this,24,24).menuKey(enabled=true,down=false) }
        Text(text,Modifier.weight(1f),fontSize=14.sp,lineHeight=19.sp)
    }
}

private fun RemoteScreen.buttonLabel(key:RemoteKey)=when {
    key==BACK && (mode==6 || mode==11) -> "Back"
    else -> key.label
}

/** Used for both the spoken action and Help. Only describe advertised taps. */
private fun RemoteScreen.tapAction(key:RemoteKey)=when {
    key==BACK -> when {
        mode==11 -> "return to Photo"
        gallery==RemoteGallery.PLAYING || gallery==RemoteGallery.PAUSED -> "stop playback and return to Gallery"
        else -> "leave $name"
    }
    key==UP || key==DOWN -> when(mode) {
        2 -> "move through the menu"
        6 -> "browse the gallery"
        11 -> "choose a setting"
        else -> "change the look"
    }
    mode==2 -> if(menuCursor==3) "open Quick settings" else "select"
    mode==3 -> if(key==PLAY) "open Gallery" else "take a photo"
    mode==4 -> if(key==PLAY) "open Gallery" else "start recording"
    mode==5 -> "stop recording"
    gallery==RemoteGallery.VIDEO -> "play the selected video"
    gallery==RemoteGallery.PLAYING -> "pause the video"
    gallery==RemoteGallery.PAUSED -> "resume the video"
    mode==11 -> if(key==SHUTTER) "return to Photo" else "change the selected setting"
    else -> key.label
}

private fun RemoteScreen.holdAction(key:RemoteKey)=
    if(mode==3 && key==PLAY) "change the flash mode" else "open Quick settings"

@Composable
private fun PixelKey(key:RemoteKey,screen:RemoteScreen?,enabled:Boolean,modifier:Modifier,
                     fire:(RemoteKey,Boolean)->Unit,embedded:Boolean=false) {
    val latest by rememberUpdatedState(fire)
    val target=screen?.gestureTarget
    val limited=screen?.limited==true
    val hold=if(screen?.supports(key,true)==true) key.holdMs(screen.mode) else null
    // Back and playback controls have one action on release. Stopping a
    // recording must also work if the finger stays down a little longer.
    // Keep the hold guard for taking a photo or starting a recording.
    val slowTap=key==BACK || (key==SHUTTER && (screen?.mode==5 || screen?.mode==6))
    val longPress=LocalViewConfiguration.current.longPressTimeoutMillis
    val haptic=LocalHapticFeedback.current
    var down by remember { mutableStateOf(false) }
    fun send(long:Boolean,action:(RemoteKey,Boolean)->Unit=fire) {
        if(enabled) {
            haptic.performHapticFeedback(if(long) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
            action(key,long)
        }
    }
    val label=if(embedded) Modifier.testTag("body/"+key.name) else Modifier.semantics {
        contentDescription=screen?.buttonLabel(key) ?: key.label
        role=Role.Button
        if(!enabled) disabled() else {
            onClick(label=if(limited) screen?.tapAction(key) else null) { send(false);true }
            if(hold!=null) onLongClick(label=if(limited) screen?.holdAction(key) else null) { send(true);true }
        }
    }
    Canvas(modifier.alpha(if(enabled || embedded) 1f else .38f).then(label).pointerInput(key,target,enabled) {
        if(!enabled) return@pointerInput
        awaitEachGesture {
            val first=awaitFirstDown()
            // Read the current callback once. Recomposition during a hold must
            // never move the press onto another frame or camera.
            val atDown=latest
            first.consume()
            down=true
            try {
                val up=if(hold==null) waitForUpOrCancellation() else try {
                    withTimeout(hold) { waitForUpOrCancellation() }
                } catch(_:androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException) {
                    send(true,atDown)
                    null
                }
                if(up!=null) {
                    up.consume()
                    val duration=up.uptimeMillis-first.uptimeMillis
                    // A delayed timeout can arrive after release. Resolve a
                    // completed hold first and never dispatch a second tap.
                    if(hold!=null && duration>=hold) send(true,atDown)
                    else if(!limited || slowTap || duration<longPress) send(false,atDown)
                }
            } finally { down=false }
        }
    }) {
        if(embedded) {
            // Top-edge shortcuts extend into the background above the body.
            // Show their state on the exterior key, never over the empty space.
            if(key==POWER || key==BACK || key==SHUTTER) return@Canvas
            if(!enabled && limited) drawRect(Gold.copy(alpha=.6f))
            else if(down) drawRect(Mint.copy(alpha=.45f))
            return@Canvas
        }
        with(Grid(this,24,24)) {
            if(key==POWER || key==BACK) {
                menuKey(enabled,down)
                return@Canvas
            }
            val shift=if(down) 2 else 0
            case(Ink,1,1+shift,22,22-shift,3)
            case(if(down) Gold else when(key) {
                SHUTTER -> Orange
                PLAY -> Mint
                else -> Paper
            },2,2+shift,20,18,2)
            symbol(if(enabled) Ink else Lilac,key,12,11+shift)
        }
    }
}

/** A single 2:1, unfiltered LCD surface. Never rearrange the controls or crop the camera. */
@Composable
internal fun RemoteFace(screen:RemoteScreen?,busy:Boolean,note:String?,close:()->Unit,
                        switchFiles:(()->Unit)?=null,press:(RemoteKey,Boolean)->Unit) {
    var help by remember { mutableStateOf(false) }
    // A pending shutter can still stop the recording. Only suggest the
    // physical shutter once the command is no longer in flight.
    val recordingNotice=when {
        screen?.mode!=5 -> null
        busy || screen.result==1 -> "Waiting for camera… Don’t press Shutter again yet."
        !screen.supports(SHUTTER) -> "View only · Check the camera. If it’s still recording, press its shutter once."
        else -> null
    }
    val pixels=screen?.pixels
    val image=remember(pixels) {
        pixels?.let {
            val bmp=Bitmap.createBitmap(160,80,Bitmap.Config.RGB_565)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(it))
            BitmapPainter(bmp.asImageBitmap(),filterQuality=FilterQuality.None)
        }
    }
    val shell=ImageBitmap.imageResource(R.drawable.camera_back)
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),contentAlignment=Alignment.Center) {
        // Use the entire window as origin. Reserve the larger cutout on both
        // sides, so landscape left and right have identical LCD coordinates.
        val density=LocalDensity.current
        val insets=WindowInsets.displayCutout
        val edgeX=with(density){ maxOf(insets.getLeft(this,LayoutDirection.Ltr),
            insets.getRight(this,LayoutDirection.Ltr)).toDp() } + 8.dp
        val edgeY=with(density){ maxOf(insets.getTop(this),insets.getBottom(this)).toDp() } + 6.dp
        val width=maxWidth-edgeX*2
        val height=maxHeight-edgeY*2
        val button=minOf(68.dp,maxHeight*.145f,maxWidth*.079f).coerceAtLeast(48.dp)
        val gap=(button*.13f).coerceAtLeast(7.dp)
        val cap=minOf((width/2-button-gap)/36,(height/2-button-gap)/15,width/84)
        val u=with(density) { (cap.toPx().toInt().coerceAtLeast(2)).toDp() }
        val top=-u*15-gap-button/2
        val right=u*36+gap+button/2
        // Leave a clear thumb-sized break between neighbouring actions,
        // keeping Down anchored and the outer keys near the camera edge.
        val spacing=maxOf(u*6.5f+8.dp,button+15.dp)
            .coerceAtMost(((height-button)/2-u).coerceAtLeast(button+4.dp))
        val keys=listOf(if(screen?.limited==true) BACK else POWER,SHUTTER,UP,DOWN,PLAY)
        val status=recordingNotice ?: note ?: when {
            screen==null -> "Loading camera screen…"
            busy || screen.result==1 -> "Waiting for camera…"
            screen.locked && !(screen.limited && (screen.mode==6 || screen.mode==11)) -> "Camera busy"
            screen.mode==5 -> "Recording · Tap Shutter to stop. Closing the remote won’t stop it."
            screen.limited && !screen.ready -> "View only · Use the camera buttons"
            screen.limited && screen.mode==2 && screen.supports(PLAY,true) -> "Hold Play for Quick settings"
            screen.limited && screen.mode==3 && screen.supports(PLAY,true) ->
                "Tap Play for Gallery · Hold Play for flash" + if(screen.supports(UP,true)) " · Hold Up for Quick settings" else ""
            screen.limited && screen.supports(UP,true) -> "Tap Play for Gallery · Hold Up for Quick settings"
            screen.limited && (screen.mode==3 || screen.mode==4) && screen.supports(PLAY) -> "Tap Play for Gallery"
            screen.limited && screen.mode==6 && screen.supports(SHUTTER) -> "Tap Shutter to ${screen.tapAction(SHUTTER)}"
            screen.limited && screen.mode==11 && screen.supports(PLAY) -> "Tap Play to change the selected setting"
            height>width && width>=600.dp -> "Turn your tablet sideways for a larger view"
            else -> null
        }
        // The loop extends six extra units to the right of the physical body.
        // The 36 × 18 bezel surrounds a centred 30 × 15 view. The extra
        // picture area halves the real camera's border on every edge.
        Image(BitmapPainter(shell,filterQuality=FilterQuality.None),null,
            Modifier.testTag("camera shell").absoluteOffset(x=u*3,y=-u).size(u*66,u*28),
            contentScale=ContentScale.FillBounds)
        Box(Modifier.size(u*30,u*15),contentAlignment=Alignment.Center) {
            if(image!=null && screen!=null) Image(image,"Camera screen · "+screen.name,Modifier.fillMaxSize(),
                contentScale=ContentScale.FillBounds)
            else CircularProgressIndicator(
                Modifier.size(minOf(36.dp,u*8)).semantics { contentDescription="Connecting to camera" },
                color=Gold,strokeWidth=3.dp
            )
        }
        // Keep all labels outside the body. Switch to a compact header in a narrow split window.
        val headWidth=(u*32-button/2).coerceAtLeast(96.dp)
        Row(Modifier.absoluteOffset(x=minOf(-headWidth/2-5.dp,-u*30+headWidth/2),y=top).width(headWidth).height(button),
            verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=close) { Glyph(Mark.Close,"Close remote",MaterialTheme.colorScheme.onSurface,26) }
            if(headWidth>156.dp) {
                Text(screen?.name ?: "Remote",Modifier.weight(1f),fontWeight=FontWeight.Bold,
                    fontSize=17.sp,color=MaterialTheme.colorScheme.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            IconButton(onClick={ help=true }) { Glyph(Mark.Info,"Remote help",MaterialTheme.colorScheme.onSurface) }
        }
        for(key in keys) {
            val upper=key==POWER || key==BACK || key==SHUTTER
            val x=when(key) {
                POWER,BACK -> maxOf(u*5,button/2)
                SHUTTER -> maxOf(u*18.5f,button*1.5f+6.dp)
                else -> right
            }
            val y=if(upper) top else -u+spacing*(key.ordinal-3)
            val enabled=screen?.supports(key)==true && !busy && !help
            PixelKey(key,screen,enabled,
                Modifier.absoluteOffset(x,y).size(button),press)
            // Treat the drawn keys as shortcuts to the same controls. Only
            // the larger, exterior buttons appear in the accessibility tree.
            val faceX=when(key) {
                POWER,BACK -> 5f
                SHUTTER -> 18.5f
                PLAY -> 22f
                else -> 24.5f
            }
            val faceY=when(key) {
                POWER,BACK,SHUTTER -> -13f
                UP -> -7.5f
                DOWN -> -1.5f
                PLAY -> 6f
            }
            PixelKey(key,screen,enabled,
                Modifier.absoluteOffset(u*faceX,u*faceY).size(u*9,u*(if(upper) 4 else 6)),
                press,embedded=true)
        }
        val bottom=Modifier.offset(y=u*13+gap+button/2).widthIn(max=width)
        if(switchFiles!=null && screen?.canSwitchToFiles==true && note==null && !busy) {
            Row(bottom,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                if(status!=null && width>480.dp && density.fontScale<=1.2f)
                    Text(status,fontSize=14.sp,maxLines=1,fontWeight=FontWeight.Bold,
                        color=MaterialTheme.colorScheme.onSurface)
                FilledTonalButton(onClick=switchFiles,enabled=!help,
                    contentPadding=PaddingValues(horizontal=15.dp,vertical=5.dp)) {
                    Glyph(Mark.Usb,size=18)
                    Spacer(Modifier.width(6.dp))
                    Text("Switch to files",maxLines=1)
                }
            }
        } else if(status!=null) Text(status,bottom,
            color=if(recordingNotice==null && note!=null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,fontWeight=FontWeight.Bold,fontSize=14.sp,maxLines=2)
    }
    if(help) AlertDialog(onDismissRequest={ help=false },title={ Text("Use the remote") },text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(screen==null) Text("Waiting for the camera screen…")
            else if(recordingNotice!=null) Text(recordingNotice)
            else if(!screen.ready) Text("View only. Use the camera buttons.")
            else if(screen.limited) {
                val actions=listOf(UP,DOWN,PLAY,SHUTTER,BACK).filter { screen.supports(it) }
                    .groupBy { screen.tapAction(it) }
                for((action,keys) in actions) {
                    val labels=keys.joinToString(" or ") { screen.buttonLabel(it) }
                    val instruction="Tap $labels to $action."
                    if(BACK in keys) MenuKeyHint(instruction) else Text(instruction)
                }
                for(key in listOf(UP,PLAY)) if(screen.supports(key,true))
                    Text("Hold ${key.label} to ${screen.holdAction(key)}.")
                if(switchFiles!=null && screen.canSwitchToFiles)
                    Text("Switch to files closes Remote and connects the camera drive. Leave USB plugged in.")
            } else when(screen.mode) {
                2 -> Text("Use the arrows to choose a mode. Tap Shutter to open it.")
                3 -> {
                    Text("Tap Shutter to take a photo. Use the arrows to change the look.")
                    Text("Hold Up for settings or hold Play for flash.")
                }
                4 -> Text("Tap Shutter to start recording.")
                5 -> Text("Tap Shutter to stop recording.")
                6 -> Text("Hold Play for 2 seconds to delete. Confirm on the camera.")
                else -> Text("Tap Power to go back.")
            }
            if(screen?.mode==5 && recordingNotice==null) Text("Closing Remote won’t stop recording.")
        }
    },confirmButton={TextButton(onClick={ help=false }){Text("Got it")}})
}
