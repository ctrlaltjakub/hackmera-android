package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.Simulation
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A reviewed settings export and a read-only check of the later manual copy.
 * Neither the export nor its receipt authorizes a write to the camera. */
internal class ManualSettings private constructor(private val key:String,private val data:ByteArray) {
    enum class Verification { COPIED, APPLIED }

    private val fingerprint=CardFormat.decode(data).let {
        require(it.target==BuildFamily.EARLY && it.settings.stamps==null)
        requireNotNull(it.fingerprint)
    }

    fun bytes()=data.copyOf()

    fun zip():ByteArray {
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry(NAME))
            it.write(data)
            it.closeEntry()
        }
        return out.toByteArray()
    }

    fun matches(card:Card)=supported(card) && identity(card)==key

    /** Call on the transfer worker with a freshly inspected card. The file
     * can match before the camera has restarted and reported using it. */
    fun verify(card:Card):Verification {
        check(matches(card)) { "Reconnect the same Hackmera card and check its software." }
        check(card.config?.fingerprint==fingerprint &&
            card.drive.read(card.index.getValue(NAME),data.size).contentEquals(data)) {
            "The settings on the card don’t match the exported $NAME."
        }
        return if(card.applied==true) Verification.APPLIED else Verification.COPIED
    }

    /** App-private only. Keep the exact bytes for comparison after process death. */
    fun receipt():String {
        val body="1 $key "+Base64.getEncoder().encodeToString(data)
        return body+" "+body.toByteArray().sha256()
    }

    companion object {
        const val NAME="HACKMERA.DAT"

        // inspect() checks the module, startup, settings, marker and conflicts.
        // A provider with read access alone can still support a manual export.
        private fun supported(card:Card):Boolean {
            val software=card.software ?: return false
            val config=card.config ?: return false
            return card.installed && card.lastReport==null && card.slot==null &&
                card.drive.id.isNotBlank() && card.index["DCIM"]?.directory==true &&
                card.index[NAME]?.directory==false && card.pending.isEmpty() &&
                !card.installing && !card.updating && !card.restoring &&
                card.modifications.hackmera==software && card.modifications.warning==null &&
                software.family==BuildFamily.EARLY && config.target==software.family &&
                (software.version==HybridKit.VERSION || software.version in HybridUpdate.priorVersions) &&
                config.settings.stamps==null && config.fingerprint!=null && card.startup?.identifies(software)==true
        }

        // Older cards may lack HMLINK.ID. This scopes a check to the chosen
        // folder and build, never to physical hardware. The boot link changes.
        private fun identity(card:Card)=listOf(card.drive.id,card.link.orEmpty(),
            checkNotNull(card.software).version).joinToString("\n").toByteArray().sha256()

        fun eligible(card:Card)=supported(card) && card.applied==true

        fun prepare(card:Card,films:List<Simulation>,settings:Preferences):ManualSettings {
            require(eligible(card)) { "Reconnect a supported v008 card after the camera loads its current settings." }
            val version=checkNotNull(card.software).version
            require(settings.stamps==null && (settings.photoStamp==PhotoStamp.CAMERA ||
                HybridKit.stampMenu(version) || version=="0.3.0-dev" && settings.photoStamp==PhotoStamp.LEGACY_TIME)) {
                "This camera version doesn’t support the selected date settings."
            }
            val bytes=checkNotNull(card.config).revised(films,settings).encode()
            return ManualSettings(identity(card),bytes)
        }

        fun fromReceipt(text:String):ManualSettings {
            // At most 9,504 bytes of settings plus the version and two hashes.
            require(text.length<=13_000)
            val fields=text.split(' ',limit=4)
            require(fields.size==4 && fields[0]=="1" && fields[1].matches(Regex("[a-f0-9]{64}")) &&
                fields[3]==text.substringBeforeLast(' ').toByteArray().sha256())
            return ManualSettings(fields[1],Base64.getDecoder().decode(fields[2]))
        }
    }
}
