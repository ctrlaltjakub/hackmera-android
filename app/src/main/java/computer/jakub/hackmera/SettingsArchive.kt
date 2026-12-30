package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Simulation

/** A document export has no authority to write a camera drive. Reading the
 * exported ZIP back only proves the phone copy. Check the card separately. */
internal class SettingsArchive(app:Application) {
    private val store=app.getSharedPreferences("settings-export",Context.MODE_PRIVATE)
    private val resolver=app.contentResolver
    private var request:ManualSettings?=null
    var pending by mutableStateOf(store.getString("expected",null)?.let {
        runCatching { ManualSettings.fromReceipt(it) }.getOrNull()
    })
        private set

    fun forget() {
        request=null
        pending=null
        store.edit().remove("expected").apply()
    }

    fun prepare(hub:Hub,card:Card,films:List<Simulation>,settings:Preferences) {
        check(hub.manualSettingsAllowed(card) && !card.drive.canWrite && settings==hub.settings) {
            "The drive or settings changed. Review the export again."
        }
        request=ManualSettings.prepare(card,films,settings)
    }

    fun complete(hub:Hub,target:Uri?) {
        val snapshot=request
        request=null
        if(target==null) return
        if(snapshot==null || hub.busy!=null) {
            hub.problem="Export interrupted. Check the ZIP and review your settings again."
            return
        }
        hub.runTask("Saving settings ZIP",{
            val bytes=snapshot.zip()
            requireNotNull(resolver.openOutputStream(target)).use { it.write(bytes) }
            val copy=requireNotNull(resolver.openInputStream(target)).use { it.prefix(bytes.size+1) }
            check(copy.contentEquals(bytes)) { "Couldn’t verify the ZIP. Save it again before copying." }
            check(store.edit().putString("expected",snapshot.receipt()).commit()) {
                "ZIP saved. Couldn’t keep a record to check the card later."
            }
        }) {
            pending=snapshot
            hub.note("Settings ZIP saved. The camera hasn’t changed yet.")
        }
    }
}
