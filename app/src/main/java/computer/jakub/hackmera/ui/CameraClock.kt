package computer.jakub.hackmera.ui

import androidx.compose.runtime.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.camera.HardwareMatch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

private fun LocalDateTime.display()=format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))+" · "+format(DateTimeFormatter.ofPattern("HH:mm"))

@Composable internal fun BatteryIndicator(bars:Int?) {
    if(bars==null || bars !in 0..3)return
    Canvas(Modifier.size(38.dp,20.dp).semantics {
        contentDescription="Camera battery, $bars of 3 bars"
    }) {
        val u=kotlin.math.floor(minOf(size.width/19,size.height/10)).coerceAtLeast(1f)
        fun block(x:Int,y:Int,w:Int,h:Int,colour:Color) =
            drawRect(colour,Offset(x*u,y*u),Size(w*u,h*u))
        val shell=if(bars==0) Gold else Paper
        block(1,0,15,10,shell)
        block(0,1,17,8,shell)
        block(17,3,2,4,shell)
        block(1,1,15,8,Ink)
        repeat(bars) { i -> block(2+i*5,2,3,6,if(bars==1) Gold else Mint) }
    }
}

/** Only an actionable exception belongs on the camera overview. */
@Composable internal fun ConnectionNotice(hub:CameraUi) {
    val live=hub.live
    val report=live.report
    val card=hub.card
    when {
        hub.paused -> return
        live.identity!=null -> when {
            card==null -> Copy("Choose the drive from the camera you just checked.")
            !hub.matchingCheck -> Copy("Choose the same card and camera you checked.")
        }
        live.offered && report==null -> UsbAccess(hub,Gold)
        report!=null && !report.responding -> Copy("The sensor isn’t responding. Check Photo mode before updating.")
        report!=null && !report.confirmed -> Copy("Finish the first startup before changing settings.")
        card?.afterRestore==true -> Copy("Settings sync is paused after the Kodak restore.")
        hub.transferPending || hub.installPending || hub.restorePending -> return
        card?.applied==false -> Copy("Restart the camera to apply your settings.")
        card!=null && live.link?.matches(card)==false && card.problem==null ->
            Copy("The card and camera don’t match. Check the drive you selected.")
        hub.syncReview!=null -> Copy("This phone couldn’t confirm your last sync. Open Settings to check it.")
    }
}

@Composable internal fun LiveInformation(hub:CameraUi) {
    val live=hub.live
    val reading=live.identity
    val report=live.report
    Panel {
        when {
            reading!=null -> {
                Title(when {
                    reading.hardware==HardwareMatch.UNSUPPORTED -> "Hardware check complete"
                    reading.hardware!=HardwareMatch.SUPPORTED -> "Check incomplete"
                    else -> "Camera identified"
                })
                Copy(reading.detail)
                if(hub.card==null) Copy("Choose the drive from the camera you just checked.")
                else if(!hub.matchingCheck) Copy("Choose the same card and camera you checked.")
            }
            report!=null -> {
                Title("Hackmera ${report.version}")
                Copy(listOfNotNull(report.sensorName,live.link?.let { "Display 0x"+it.panel.toString(16) }).joinToString(" · "))
                if(report.protected) Copy("The card is write-protected.")
            }
            else -> UsbAccess(hub)
        }
    }
}

@Composable private fun UsbAccess(hub:CameraUi,fill:Color=Ink) {
    when {
        hub.live.permissionNeeded -> {
            Copy(if(hub.live.identityMode) "Allow USB access to match the connected camera to your hardware check. This only reads the result."
                 else "Allow USB access to read camera status.")
            Action("Allow USB access",Mark.Usb,hub.busy==null,fill,click=hub.live::request)
        }
        hub.live.unavailable -> {
            Copy("Couldn’t read camera status.")
            Action("Check USB again",Mark.Refresh,hub.busy==null,fill,click=hub::refreshUsb)
        }
        else -> Copy("Checking the camera over USB…")
    }
}

@Composable internal fun CameraClock(hub:CameraUi) {
    val live=hub.live
    val report=live.report
    Panel {
        Title("Date and time")
        if(live.offered && !live.identityMode && report==null) UsbAccess(hub)
        else {
            val phone by produceState(LocalDateTime.now()) {
                while(true) { value=LocalDateTime.now();delay(1000L*(60-value.second)) }
            }
            Copy("Phone · ${phone.display()}")
            if(report!=null) {
                Copy("Camera · "+(report.time?.display() ?: "Clock not set"))
                if(report.firstYear==null || report.ejected) {
                    Copy(if(live.link?.phase==3) "The camera is setting its clock. Wait for confirmation."
                         else if(live.link!=null) "USB clock sync is unavailable. On the camera, open Date & Time and choose Set Date."
                         else "Clock sync is unavailable. Check the drive and wait for any transfers to finish.")
                } else {
                    Action(if(live.syncing) "Checking the camera clock…" else "Sync date and time",
                        Mark.Clock,hub.busy==null && !live.syncing,click=hub::syncClock)
                    live.syncMessage?.let { Copy(it) }
                }
            } else if(hub.card!=null) {
                Copy("This connection only gives access to files. On the camera, open Settings → Date & Time, set the clock and select Set Date.")
            } else {
                Copy("Connect a compatible Hackmera camera to set its clock.")
            }
        }
    }
}
