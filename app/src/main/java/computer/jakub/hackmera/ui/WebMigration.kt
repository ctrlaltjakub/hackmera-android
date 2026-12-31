package computer.jakub.hackmera.ui

import androidx.compose.runtime.*
import computer.jakub.hackmera.camera.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read-only help for a web 0.2.7 card that still has its installer.
 * Files can move between cameras. This never establishes a successful boot. */
internal fun hasWebInstaller(card:Card):Boolean {
    val file=card.pending.singleOrNull() ?: return false
    if(!card.installed || card.applied!=true || card.lastReport!=null ||
        card.software!=Software(BuildFamily.EARLY,"0.2.7-dev",false) ||
        card.modifications.hackmera!=card.software || card.modifications.warning!=null ||
        card.installing || card.restoring || card.updating ||
        file.size!=OriginalProgram.LENGTH.toLong() ||
        !Regex("""JH_5408202612250101_[A-F0-9]{8}\.bin""").matches(file.name)) return false
    return try {
        val bytes=card.drive.read(file,OriginalProgram.LENGTH)
        val sum=bytes.sumOf { it.toInt() and 255 }.toString(16).uppercase().padStart(8,'0')
        if(file.name!="JH_5408202612250101_$sum.bin") return false
        // The installed-program matcher also checks the loader, code, version
        // and any custom sound slots. The web installer ends before settings.
        val chip=ByteArray(OriginalProgram.CHIP) { -1 }
        bytes.copyInto(chip)
        InstalledProgram.identify(chip)==ProgramIdentity.HACKMERA
    } catch(_:Exception) { false }
}

@Composable internal fun WebMigration(card:Card) {
    key(card) {
        val matched by produceState(false) {
            value=withContext(Dispatchers.IO) { hasWebInstaller(card) }
        }
        if(matched) WebMigrationGuide()
    }
}

@Composable internal fun WebMigrationGuide() {
    Panel(background=Gold) {
        Title("Finish the web installation")
        Copy("This card still has a Hackmera installer. Only continue if you already saw Startup Mode under Date & Time on this camera after installing Hackmera 0.2.7. If you’re unsure, don’t restart or remove files.")
        Copy("Back up the card below. On a computer, visit hackmera.jakub.computer/browser. Follow “Run locally” to open the browser tools in Chrome. In Overview, choose Link camera and select the drive containing DCIM. The tools save a small link file and check the installer before removing it.")
        Copy("If the installer stays on the card, stop. After cleanup, reconnect to this phone and choose Update to check the hardware and back up the installed software.")
    }
}
