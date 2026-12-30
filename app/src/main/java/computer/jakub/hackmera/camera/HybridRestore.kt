package computer.jakub.hackmera.camera

import computer.jakub.hackmera.BuildConfig
import computer.jakub.hackmera.media.Archives
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Restore on an existing, board-checking hybrid only. A matching two-read
 * chip backup identifies the current program. Never send that backup to the
 * updater. Publish the exact original from OriginalStore only at the end. */
internal class HybridRestore(
    private val releases:ReleaseIndex, private val kit:HybridKit, private val checks:LegacyChecks,
    private val originals:OriginalStore, private val records:File, private val backups:File
) {
    companion object {
        val reserved=Regex("""HR[0-9A-F]{6}\.(TMP|TAG)""")
        private const val CHANGED="The camera or files changed. Leave USB-C connected and check the restore."
        private const val ORIGINAL="Get a verified original v008 file before restoring."
        private const val TARGET=OriginalProgram.NAME
        fun eligible(card:Card)=LegacyChecks.supported(card) &&
            card.software?.version==HybridKit.VERSION && card.modifications.warning==null
        // LAB is one exact program digest and erased gap in a complete chip
        // snapshot. It remains ineligible for migration and ordinary restore.
        fun sourceAllowed(source:InstalledProgram.Match?)=source==InstalledProgram.Match.HACKMERA ||
            (BuildConfig.DEBUG && BuildConfig.OWNER_DIAGNOSTIC_RESTORE && source==InstalledProgram.Match.LAB)

        // Only a completed cleanup can be moved into the private owner history.
        // Old interrupted transfers never wrote this field.
        internal fun cleanedReceipt(file:File,proof:String):Boolean {
            val t=Ticket(JSONObject(file.readText()))
            return t.cleaned && t.module==HybridKit.MODULE && t.data.getString("owner")==proof
        }
    }

    enum class Phase { NONE, OTHER_CARD, INTERRUPTED, READY, CHECK_FILES }
    private val active=AtomicBoolean(false)
    private val record=File(records,"restore.json")
    val pending get()=record.exists()

    private class Ticket(val data:JSONObject) {
        val id=UUID.fromString(data.getString("id")).toString()
        private val base="HR"+id.take(6).uppercase()
        val tag="$base.TAG"
        val stage="$base.TMP"
        val token="Hackmera restore $id".toByteArray()
        val drive=data.getString("drive")
        val config=data.getString("config")
        val link=data.getString("link")
        val module=data.getString("module")
        val cleaned get()=data.opt("cleaned")==true
        init {
            require(data.getInt("schema")==1 && HybridKit.recoveryModule(module) &&
                data.getString("target")==OriginalProgram.DIGEST)
        }
    }

    private fun save(t:Ticket,completed:Boolean=false) {
        check(records.mkdirs() || records.isDirectory)
        val data=t.data.toString().toByteArray()
        val tmp=File.createTempFile("preparing-",".part",records)
        try {
            FileOutputStream(tmp).use { it.write(data);it.fd.sync() }
            check(tmp.readBytes().contentEquals(data))
            if(completed) {
                val prior=readTicket()
                check(prior.id==t.id && prior.drive==t.drive && prior.config==t.config &&
                    prior.link==t.link && prior.module==t.module && !prior.cleaned &&
                    if(t.cleaned) prior.data.getString("owner")==t.data.getString("owner")
                    else !prior.data.has("owner"))
                Files.move(tmp.toPath(),record.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } else check(!pending && tmp.renameTo(record))
            check(record.readBytes().contentEquals(data))
        } finally { tmp.delete() }
    }

    private fun readTicket()=Ticket(JSONObject(record.readText()))
    private fun key(d:Drive)=d.id.toByteArray().sha256()
    private fun fingerprint(d:Drive,name:String,limit:Int)=d.lookup(null,name)?.let { d.read(it,limit).sha256() }.orEmpty()
    private fun matches(d:Drive,t:Ticket)=key(d)==t.drive &&
        fingerprint(d,"HMLINK.ID",64)==t.link &&
        fingerprint(d,"HACKMERA.DAT",9504)==t.config && fingerprint(d,"HACK.BIN",65536)==t.module

    private fun guard(d:Drive,t:Ticket) {
        check(matches(d,t)) { CHANGED }
        val names=d.children().map { it.key }
        check(names.size==names.distinct().size && d.lookup(null,"DCIM")?.directory==true &&
            names.none { it.startsWith("JH_") && it!=TARGET.uppercase() ||
                it in Snapshot.files || it in setOf("HMXFER.DAT","HMPEND.TMP","HMPREV.TMP","BACKUP.JSON",
                    SensorReport.REQUEST,SensorReport.RESULT) || HybridUpdate.reserved.matches(it) ||
                FirstInstall.reserved.matches(it) || reserved.matches(it) && it!=t.tag && it!=t.stage }) { CHANGED }
    }

    private fun exact(d:Drive,name:String,size:Int,digest:String):Entry {
        val entry=checkNotNull(d.lookup(null,name)) { CHANGED }
        check(entry.size==size.toLong() && d.read(entry,size).sha256()==digest) { CHANGED }
        return entry
    }

    private fun ownerArchive(history:LegacyChecks.History) {
        try { checks.requireArchivedSnapshot(history,backups) }
        catch(e:Exception) {
            throw IllegalStateException("The private software backup couldn’t be verified. Keep USB-C connected and check the restore.",e)
        }
    }

    private fun verifiedImage(card:Card,history:LegacyChecks.History,ownerDiagnostic:Boolean) {
        val bytes=checks.verifiedSnapshot(card,history)
        try {
            val source=InstalledProgram.classify(bytes)
            check(sourceAllowed(source) && ownerDiagnostic==(source==InstalledProgram.Match.LAB)) {
                "This camera’s installed program differs from the verified Hackmera build. No restore was prepared."
            }
        } finally { bytes.fill(0) }
        if(ownerDiagnostic) ownerArchive(history)
    }

    suspend fun begin(expected:Card,history:LegacyChecks.History,accepted:Boolean,fullBattery:Boolean,
                      live:suspend ()->SensorReport,ownerDiagnostic:Boolean=false,progress:(Float)->Unit={}):Phase {
        require(accepted && fullBattery) { "Fully charge the camera and accept the risks before restoring." }
        check(active.compareAndSet(false,true))
        try {
            check(!pending && eligible(expected) && history.backedUp && history.original==HybridKit.MODULE &&
                history.report.hardware==HardwareMatch.SUPPORTED) { "Run a fresh hardware check with software backup first." }
            val d=expected.drive
            suspend fun confirm() {
                val now=live()
                check(now.hardware==HardwareMatch.SUPPORTED && now.sameCheck(history.report)) { CHANGED }
            }
            val t=Ticket(JSONObject().put("schema",1).put("id",UUID.randomUUID().toString())
                .put("drive",history.drive).put("link",history.link).put("config",history.config)
                .put("module",history.original).put("target",OriginalProgram.DIGEST))
            fun review():Card {
                val c=inspect(d,releases)
                check(eligible(c) && c.settingsFingerprint()==expected.settingsFingerprint() && c.media==expected.media &&
                    (c.freeBytes ?: Long.MAX_VALUE)>=2_097_152) { "Check the card and make sure it has at least 2 MB free." }
                guard(d,t)
                verifiedImage(c,history,ownerDiagnostic)
                return c
            }
            confirm()
            val source=checkNotNull(originals.current()) { ORIGINAL }
            val parts=kit.restore(history.report.hardware,source)
            val file=parts.last()
            check(parts.first().digest==t.module && file.name==TARGET && file.digest==OriginalProgram.DIGEST)
            val before=review()
            val proof=if(ownerDiagnostic) OwnerReinstall.evidence(before,history) else null
            val backup=Archives.save(before,releases,backups,true) { progress(it*.8f) }
            ZipFile(backup.file).use { zip ->
                for((name,digest) in listOf("HACK.BIN" to t.module,"HACKMERA.DAT" to t.config)) {
                    val entry=checkNotNull(zip.getEntry(expected.index.getValue(name).path))
                    check(zip.getInputStream(entry).use { it.prefix(65537).sha256()==digest }) { CHANGED }
                }
            }
            confirm()
            val reviewed=review()
            if(proof!=null) {
                check(OwnerReinstall.evidence(reviewed,history)==proof) { CHANGED }
                OwnerReinstall.checkBackup(reviewed,backup.file)
            }
            check(d.lookup(null,t.tag)==null && d.lookup(null,t.stage)==null && d.lookup(null,TARGET)==null)
            save(t)
            d.writeNew(d.create(null,t.tag)) { it.write(t.token) }
            exact(d,t.tag,t.token.size,t.token.sha256())
            guard(d,t)
            check(d.lookup(null,TARGET)==null) { CHANGED }
            d.writeNew(d.create(null,t.stage)) { it.write(file.copy()) }
            progress(.94f)
            // The USB read can suspend. Nothing verified before that suspension
            // suffices to publish a restore afterwards. Reopen the drive and
            // check both files and the module again after the reply.
            confirm()
            if(ownerDiagnostic) ownerArchive(history)
            val fresh=inspect(d,releases)
            check(fresh.settingsFingerprint()==expected.settingsFingerprint() && fresh.media==expected.media &&
                fresh.pending.isEmpty() && fresh.modifications.warning==null) { CHANGED }
            if(proof!=null) check(OwnerReinstall.evidence(fresh,history)==proof) { CHANGED }
            guard(d,t)
            check(originals.current()!=null) { ORIGINAL }
            exact(d,t.tag,t.token.size,t.token.sha256())
            val staged=exact(d,t.stage,file.size,file.digest)
            currentCoroutineContext().ensureActive()
            // The camera ignores both temporary names. This is the only activation.
            d.rename(staged,TARGET)
            check(state(d,t)==Phase.READY) { CHANGED }
            if(proof!=null) {
                check(OwnerReinstall.evidence(inspect(d,releases),history)==proof) { CHANGED }
                currentCoroutineContext().ensureActive()
                t.data.put("owner",proof)
                save(t,completed=true)
            }
            progress(1f)
            return Phase.READY
        } finally { active.set(false) }
    }

    private fun stage(d:Drive,t:Ticket):Entry? {
        val f=d.lookup(null,t.stage) ?: return null
        val data=d.read(f,OriginalProgram.LENGTH)
        if(data.size==OriginalProgram.LENGTH) check(data.sha256()==OriginalProgram.DIGEST) { CHANGED }
        else if(data.isNotEmpty()) {
            val original=checkNotNull(originals.current()) { ORIGINAL }.copy()
            check(data.indices.all { data[it]==original[it] }) { CHANGED }
        }
        return f
    }

    private fun state(d:Drive,t:Ticket):Phase {
        if(!matches(d,t))return Phase.OTHER_CARD
        guard(d,t)
        val target=d.lookup(null,TARGET)
        val token=d.lookup(null,t.tag)
        if(t.cleaned) {
            check(target==null && token==null && d.lookup(null,t.stage)==null) { CHANGED }
            return Phase.INTERRUPTED
        }
        if(token==null) {
            // Interrupted before marker creation or after cleanup. No deletion without it.
            if(target!=null || d.lookup(null,t.stage)!=null)return Phase.OTHER_CARD
            return Phase.INTERRUPTED
        }
        val marker=d.read(token,t.token.size)
        if(!marker.contentEquals(t.token)) {
            if(target==null && d.lookup(null,t.stage)==null && marker.size<t.token.size &&
                marker.indices.all { marker[it]==t.token[it] })return Phase.INTERRUPTED
            return Phase.OTHER_CARD
        }
        val temp=stage(d,t)
        if(target==null)return Phase.INTERRUPTED
        check(temp==null)
        exact(d,TARGET,OriginalProgram.LENGTH,OriginalProgram.DIGEST)
        return Phase.READY
    }

    fun inspectTransfer(card:Card):Phase {
        if(!pending) return Phase.NONE
        return runCatching { state(card.drive,readTicket()) }.getOrDefault(Phase.CHECK_FILES)
    }

    fun ownerReady(phase:Phase=Phase.READY)=OwnerReinstall.enabled && pending && runCatching {
        val t=readTicket()
        phase==(if(t.cleaned) Phase.INTERRUPTED else Phase.READY) &&
            t.module==HybridKit.MODULE && t.link.isNotEmpty() && t.data.getString("owner").matches(Regex("[a-f0-9]{64}"))
    }.getOrDefault(false)

    /** Explicit cancellation or cleanup after the owner has seen the result.
     * The old HACK.BIN existed before this operation and is never deleted. */
    fun clear(card:Card,confirmed:Boolean,owner:OwnerReinstall?=null,sameAttachment:()->Boolean={false}) {
        require(confirmed)
        check(active.compareAndSet(false,true))
        try {
            val d=card.drive
            val t=readTicket()
            check(d.canWrite)
            val phase=state(d,t)
            check(phase==Phase.READY || phase==Phase.INTERRUPTED) { CHANGED }
            if(owner!=null) {
                check(ownerReady(phase) && sameAttachment()) { CHANGED }
                val current=inspect(d,releases)
                val history=checkNotNull(checks.lastCheck(current)) { CHANGED }
                ownerArchive(history)
                check(OwnerReinstall.evidence(current,history)==t.data.getString("owner") && sameAttachment()) { CHANGED }
            }
            if(!t.cleaned) {
                if(phase==Phase.READY) d.delete(exact(d,TARGET,OriginalProgram.LENGTH,OriginalProgram.DIGEST))
                else stage(d,t)?.let { d.delete(it) }
                guard(d,t)
                check(d.lookup(null,TARGET)==null && d.lookup(null,t.stage)==null)
                val marker=d.lookup(null,t.tag)
                if(owner!=null) check(marker!=null) { CHANGED }
                marker?.let {
                    val token=d.read(it,t.token.size)
                    if(owner!=null) check(token.contentEquals(t.token)) { CHANGED }
                    else check(token.indices.all { i->token[i]==t.token[i] })
                    d.delete(it)
                }
                check(d.lookup(null,t.tag)==null)
                if(owner!=null) {
                    // Persist only after acknowledged deletes and verified absence.
                    // A later disconnect requires a new, explicit owner confirmation.
                    check(d.lookup(null,TARGET)==null && d.lookup(null,t.stage)==null) { CHANGED }
                    t.data.put("cleaned",true)
                    save(t,completed=true)
                }
            }
            if(owner==null) {
                check(record.delete())
                return
            }
            val fresh=inspect(d,releases)
            check(sameAttachment() && matches(d,t)) { CHANGED }
            owner.confirm(fresh,t.data.getString("owner"),record,sameAttachment)
        } finally { active.set(false) }
    }
}
