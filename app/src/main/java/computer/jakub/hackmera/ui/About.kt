package computer.jakub.hackmera.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.BuildConfig
import computer.jakub.hackmera.camera.HybridKit
import computer.jakub.hackmera.film.Palette

private val notices=listOf(
    "Hackmera · PolyForm Noncommercial" to "notices/Hackmera.txt",
    "Original imaging code · 0BSD" to "notices/Imaging.txt",
    "Camera extension · 0BSD" to "hybrid/BASELINE-LICENSE",
    "Charmera EX and Film Mods · 0BSD and MIT" to "hybrid/NOTICE",
    "Monocypher · BSD 2-Clause" to "notices/Monocypher.txt",
    "AndroidX and Kotlin · Apache 2.0" to "notices/Apache-2.0.txt"
)

@Composable internal fun AboutHackmera(palettes:List<Palette>,close:()->Unit) {
    val context=LocalContext.current
    val uri=LocalUriHandler.current
    var manual by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf("") }
    fun open(url:String) {
        manual=if(runCatching { uri.openUri(url) }.isFailure) url else null
    }
    BackHandler(onBack=close)
    Page {
        Row(verticalAlignment=Alignment.CenterVertically) {
            GlyphButton(Mark.Back,"Back to settings",click=close)
            Headline("About Hackmera")
        }
        Panel(background=Ink) {
            Brand()
            Title("Android ${BuildConfig.VERSION_NAME}")
            Copy("Included card software · ${HybridKit.VERSION}")
            Copy("An independent project by ctrlaltjakub and contributors. Unaffiliated with Kodak, RETO or Generalplus.")
        }
        Panel {
            Title("Keep the original software")
            Copy("Browse, back up and copy photos and videos over USB-C. Create film simulations on your phone and share them as PNG files. None of this requires changing the camera’s software.")
            HorizontalDivider()
            Title("Add Hackmera to the camera")
            Copy("Add film simulations to Photo, choose RAW + JPEG from one exposure and include the time in the date stamp. Sync settings and the clock, or mirror the screen and take photos and videos in Remote.")
            Copy("In playback, stop any video, hold Play for two seconds and confirm deletion. A verified RAW is deleted with its JPEG.")
        }
        Panel(background=Berry) {
            Title("Risk of permanent damage")
            Copy("Only the SP140A sensor and 0x9109 display are supported. Standard USB can’t confirm both before installation. Even a matching camera could stop working. A photo backup cannot repair it.")
            Copy("One previously modified camera passed a Kodak restore and Hackmera reinstall through Android. First installation on an untouched factory camera is still untested.")
        }
        Panel {
            Title("Your files and privacy")
            Copy("To keep your imports, film simulations and backups after uninstalling, set up Saved library in Settings and wait for Up to date. The extra copy in Documents/Hackmera is unencrypted. Recently deleted isn’t saved.")
            Copy("Move RAWs to this phone is optional. It permanently removes verified RAWs from the camera card. Your phone may have the only remaining copy.")
            Copy("On Android 10 and later, your phone gallery shows JPEGs and videos automatically. Other apps can read these copies and may back them up online. RAW files stay in Hackmera. Photos and videos marked as NSFW are hidden by default.")
            Copy("Hackmera checks GitHub for app updates up to once a day when you open the app. You can also check in Settings. Checks and downloads send no photos, backups or camera readings. Updates always need your approval.")
        }
        Panel {
            Title("Project and credits")
            SupportButton()
            LineAction(Mark.Info,"hackmera.jakub.computer") { open("https://hackmera.jakub.computer/") }
            LineAction(Mark.Info,"Android source on GitHub") { open("https://github.com/ctrlaltjakub/hackmera-android") }
            LineAction(Mark.Info,"Firmware source on GitHub") { open("https://github.com/ctrlaltjakub/hackmera-firmware") }
            manual?.let { SelectionContainer { Copy("Copy this link to your browser.\n$it") } }
            HorizontalDivider()
            Title("Lospec palettes")
            for(palette in palettes) Copy("${palette.title} · ${palette.author}")
            HorizontalDivider()
            Title("Licences")
            for((name,file) in notices)
                LineAction(Mark.Info,name) { selected=file }
        }
    }
    notices.firstOrNull { it.second==selected }?.let { (name,file) ->
        val text=remember(file) { context.assets.open(file).bufferedReader().use { it.readText() } }
        AlertDialog(onDismissRequest={selected=""},title={Title(name)},text={
            Column(Modifier.verticalScroll(rememberScrollState())) { SelectionContainer { Copy(text) } }
        },confirmButton={TextButton(onClick={selected=""}){ Text("Done") }})
    }
}

@Composable internal fun SupportButton() {
    val handler=LocalUriHandler.current
    var manual by remember { mutableStateOf(false) }
    val link="https://ko-fi.com/G2G4104TZU"
    Action("Support Hackmera on Ko-fi",Mark.Heart,fill=Gold) {
        manual=runCatching { handler.openUri(link) }.isFailure
    }
    if(manual) SelectionContainer { Copy("Open this link in your browser.\n$link") }
}
