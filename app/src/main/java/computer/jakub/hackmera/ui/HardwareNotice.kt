package computer.jakub.hackmera.ui

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import computer.jakub.hackmera.camera.*

private const val REPO = "https://github.com/ctrlaltjakub/hackmera-firmware"
private const val EMAIL = "jakubfleites@gmail.com"

@Composable internal fun HardwareNotice(hub:CameraUi) {
    val live = hub.live
    val current = live.hardware
    val previous = hub.recentCheck
    // A card can move between cameras. Never use a saved check for a live decision.
    when {
        current == HardwareMatch.UNSUPPORTED -> UnsupportedHardware(false)
        live.report == null && live.identity == null && hub.card != null && previous?.hardware == HardwareMatch.UNSUPPORTED ->
            UnsupportedHardware(true)
    }
}

@Composable internal fun UnsupportedHardware(historical: Boolean) {
    val handler = LocalUriHandler.current
    var manual by remember { mutableStateOf<String?>(null) }
    fun open(url:String) {
        manual = if (runCatching { handler.openUri(url) }.isSuccess) null else url.removePrefix("mailto:")
    }
    Panel(background=Gold) {
        if (historical) SmallLabel("Last hardware check on this card")
        Title("Unsupported hardware")
        Copy(if (historical) "The last camera checked with this card had a different sensor or display. If you moved the card, check your camera again."
             else "This camera has a different sensor or display. Firmware changes are unavailable.")
        Copy("Hackmera supports the ${HardwareSupport.PROFILE}. You can still browse and back up your photos and videos.")
        HorizontalDivider(color=Ink.copy(alpha=.24f))
        Title("Help add support")
        LineAction(Mark.Info, "Contribute on GitHub", "Develop support for your version and submit the code.") { open(REPO) }
        LineAction(Mark.Camera, "Offer your camera for testing", "Email Jakub to arrange sending your Charmera.") { open("mailto:$EMAIL") }
        SelectionContainer { Copy(EMAIL) }
        manual?.let { SelectionContainer { Copy("No app could open this link. Copy it instead.\n$it") } }
    }
}
