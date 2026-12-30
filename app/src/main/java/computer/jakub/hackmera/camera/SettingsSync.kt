package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.Simulation
import java.util.UUID

/** Publish settings only after checking a separate staged copy. No firmware files enter this writer. */
class SettingsSync(private val releases: ReleaseIndex) {
    fun save(original: Card, films: List<Simulation>, settings: Preferences): Card {
        require(original.installed && original.writable) { "Reconnect a verified Hackmera card before syncing." }
        val drive = original.drive
        val base = requireNotNull(original.config)
        val changed=base.revised(films,settings)
        if(original.lastReport!=null) {
            val revised=if(original.applied==true) changed else changed.copy(generation=base.generation)
            return NativeSettings.publish(original,revised.encode(),releases)
        }
        val proposed = changed.encode()
        // Check the exact file before creating even the card marker.
        val expected = CardFormat.decode(proposed)
        val next = inspect(drive,releases)
        check(next.settingsFingerprint()==original.settingsFingerprint() && next.writable) {
            "Something changed on the card. Refresh it and review your changes."
        }
        val previous = drive.read(next.index.getValue("HACKMERA.DAT"),9504)
        val marker = next.link ?: "Hackmera "+UUID.randomUUID().toString()
        fun confirmCard() {
            val file = drive.lookup(null,"HMLINK.ID") ?: error("The camera was disconnected.")
            check(drive.read(file,64).decodeToString().trim()==marker) { "A different card is connected." }
        }
        fun checkFile(name: String, expected: ByteArray): Entry {
            val fresh = drive.lookup(null,name) ?: error("$name is missing.")
            check(drive.read(fresh,expected.size).contentEquals(expected)) { "Verification of $name failed." }
            return fresh
        }
        fun prepared(name: String, data: ByteArray): Entry {
            val file = drive.create(null,name)
            drive.writeNew(file) { it.write(data) }
            return checkFile(name,data)
        }
        if (next.link==null) prepared("HMLINK.ID",marker.toByteArray())
        confirmCard()
        val replacement = prepared("HMPEND.TMP",proposed)
        confirmCard()
        val originalFile = checkFile("HACKMERA.DAT",previous)
        check(drive.children().none { it.key.startsWith("JH_") || it.key=="HMXFER.DAT" })
        val saved = drive.rename(originalFile,"HMPREV.TMP")
        try {
            confirmCard()
            checkFile("HMPREV.TMP",previous)
            drive.rename(replacement,"HACKMERA.DAT")
            checkFile("HACKMERA.DAT",proposed)
        } catch (failure: Exception) {
            runCatching {
                confirmCard()
                if (drive.lookup(null,"HACKMERA.DAT")==null) drive.rename(checkFile(saved.name,previous),"HACKMERA.DAT")
            }
            throw failure
        }
        confirmCard()
        drive.delete(checkFile(saved.name,previous))
        val current = inspect(drive,releases)
        check(current.installed && current.link==marker && current.config?.fingerprint==expected.fingerprint)
        return current
    }
}
