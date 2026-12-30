package computer.jakub.hackmera.camera

import computer.jakub.hackmera.BuildConfig
import java.io.File
import java.util.zip.ZipFile

/** Single-use, phone-private evidence for the supervised LAB → v008 → hybrid
 * trial. Stock USB cannot prove the identity of the currently attached body.
 * Require a new attachment and owner confirmation separately in Hub. */
internal class OwnerReinstall(private val receipts:RestoreHistory,private val checks:LegacyChecks,
                              private val backups:File) {
    companion object {
        val enabled=BuildConfig.DEBUG && BuildConfig.OWNER_DIAGNOSTIC_RESTORE
        private val retained=mapOf("HACK.BIN" to 65536,"HACKMERA.DAT" to 9504,"HMLINK.ID" to 64,
            "HACKLOG.TXT" to 4096,"HMST0.DAT" to 40,"HMST1.DAT" to 40)
        private val allowed=retained.keys+setOf("HMETA","HMVOL.TXT","RAWPAIR.TXT")
        fun allowedFiles(card:Card)=card.index.keys.none {
            !it.contains('/') && (it.startsWith("HACK") || it.startsWith("HM")) && it !in allowed
        }
        // These files must survive the stock interval. Check before publishing
        // anything and again before clearing the only restore receipt.
        private fun requireLayout(card:Card) {
            check(enabled && card.link!=null && card.startup?.link!=null && card.lastReport==null &&
                card.index["SPIDCIM"]?.directory==true && allowedFiles(card)) {
                "Can’t verify this test card for reinstalling Hackmera. Keep the card and restore files intact."
            }
        }
        // Pin both settings generations and the previous boot, not only the
        // main configuration file. No identifying card data enters a filename.
        fun evidence(card:Card,history:LegacyChecks.History):String {
            requireLayout(card)
            check(history.link==checkNotNull(card.link).toByteArray().sha256())
            val hashes=retained.map { (name,size) ->
                card.index[name]?.let { card.drive.read(it,size).sha256() } ?: "-"
            }
            check(hashes.take(3)==listOf(HybridKit.MODULE,history.config,history.link))
            return (listOf(history.drive,history.checkId)+hashes).joinToString(" ").toByteArray().sha256()
        }
        fun checkBackup(card:Card,backup:File) {
            ZipFile(backup).use { zip ->
                for((name,size) in retained) {
                    val file=card.index[name] ?: continue
                    val entry=checkNotNull(zip.getEntry(file.path))
                    check(zip.getInputStream(entry).use { it.prefix(size+1) }.contentEquals(card.drive.read(file,size)))
                }
            }
        }
    }

    private fun verified(card:Card):LegacyChecks.History {
        requireLayout(card)
        check(!card.afterRestore && HybridRestore.eligible(card) && (card.freeBytes ?: Long.MAX_VALUE)>=2_097_152)
        val history=checkNotNull(checks.lastCheck(card))
        check(history.backedUp && history.original==HybridKit.MODULE &&
            history.report.hardware==HardwareMatch.SUPPORTED && history.link.isNotEmpty())
        val image=checks.verifiedSnapshot(card,history)
        try { check(InstalledProgram.classify(image)==InstalledProgram.Match.LAB) }
        finally { image.fill(0) }
        checks.requireArchivedSnapshot(history,backups)
        return history
    }

    fun confirm(card:Card,proof:String,record:File,sameAttachment:()->Boolean) {
        check(evidence(card,verified(card))==proof && sameAttachment())
        receipts.authorize(card,proof,record)
    }

    fun inspect(card:Card):LegacyChecks.History {
        val history=verified(card)
        check(receipts.authorized(card,evidence(card,history)))
        return history
    }

    fun beforeActivation(card:Card,history:LegacyChecks.History,proof:String,backup:File) {
        check(enabled && checks.pending()==null && evidence(card,history)==proof &&
            receipts.authorized(card,proof) && checks.lastCheck(card)?.checkId==history.checkId)
        checks.requireArchivedSnapshot(history,backups)
        checkBackup(card,backup)
        receipts.consume(card,proof)
    }
}
