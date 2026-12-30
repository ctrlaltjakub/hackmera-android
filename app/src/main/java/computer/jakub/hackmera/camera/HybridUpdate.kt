package computer.jakub.hackmera.camera

import computer.jakub.hackmera.media.Archives
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Upgrade the card extension on a known web installation. No chip writes
 * or JH_ update files. Keep the prior module until the camera reports a
 * successful boot of the exact new version with the user's configuration. */
internal class HybridUpdate(
    private val releases:ReleaseIndex, private val kit:HybridKit, private val records:File,
    private val backups:File
) {
    companion object {
        val priorVersions=setOf("0.2.7-dev","0.3.0-dev")+HybridKit.previousLinks.keys
        private const val ACTIVE="HACK.BIN"
        private const val SETTINGS="HACKMERA.DAT"
        private const val CHANGED="The camera or files changed. Reconnect the same drive and check again."
        val reserved=Regex("""HM[NP][0-9A-F]{5}\.MOD""")
        fun offered(c:Card?)=c!=null && LegacyChecks.supported(c) && c.software?.version in priorVersions
        fun linked(c:Card?,live:HybridStatus)=offered(c) && live.hardware==HardwareMatch.SUPPORTED &&
            live.camera.cardWriteWarning==null && live.matches(c) &&
            HybridKit.previousLinks[live.camera.version]==live.camera.build

        fun matchesStartup(c:Card,live:HybridStatus):Boolean {
            if(c.software?.family!=BuildFamily.EARLY || live.camera.cardWriteWarning!=null) return false
            // A 0.3.1 card update from a web build predates the first installer.
            // Permit this earlier target only for a matching live card update.
            if(live.camera.build==0x301L) return !c.software.current &&
                HybridKit.previousLinks[live.camera.version]==0x301L &&
                live.hardware==HardwareMatch.SUPPORTED && live.matches(c)
            return FirstInstall.matchesStartup(c,live)
        }
    }

    enum class Phase {
        NONE, OTHER_CARD, INTERRUPTED, RESTART, VERIFY, FAILED_START, CONFIRMED, CHECK_FILES;

        fun blocksWrites(pending:Boolean)=pending && this!=OTHER_CARD
        fun onClose(pending:Boolean)=if(this==CONFIRMED && !pending) NONE else this
    }
    private val mutex=Mutex()
    private val record get()=File(records,"transfer.json")
    val pending get()=record.exists()

    private inner class Ticket(val source:JSONObject) {
        val id=source.getString("id").also { require(it.matches(Regex("[A-F0-9]{5}"))) }
        val next="HMN$id.MOD"
        val park="HMP$id.MOD"
        val drive=source.getString("drive")
        val link=source.getString("link")
        val config=source.getString("config")
        val original=source.getString("old")
        val target=source.getString("new")
        init {
            val before=requireNotNull(releases[original])
            val after=requireNotNull(releases[target])
            require(before.family==BuildFamily.EARLY && !before.current && before.version in priorVersions)
            // A phone app upgrade can happen between the copy and the next
            // startup. Only accept a known forward transfer in the v008 index.
            if(target==HybridKit.MODULE) require(after==Software(BuildFamily.EARLY,HybridKit.VERSION,true))
            else {
                val build=requireNotNull(HybridKit.previousLinks[after.version])
                require(after.family==BuildFamily.EARLY && !after.current &&
                    build>(HybridKit.previousLinks[before.version] ?: 0L))
            }
        }
        fun matchesStage(bytes:ByteArray)=when {
            target==HybridKit.MODULE -> kit.matchesPrefix(bytes)
            // The previous binary is no longer packaged. Its full digest is
            // known, but a nonempty prefix cannot be safely authenticated.
            bytes.isEmpty() -> true
            else -> bytes.size==65536 && bytes.sha256()==target
        }
    }
    private fun save(ticket:Ticket) {
        check(records.mkdirs() || records.isDirectory)
        val data=ticket.source.toString().toByteArray()
        val tmp=File.createTempFile("transfer-",".part",records)
        try {
            FileOutputStream(tmp).use { it.write(data);it.fd.sync() }
            check(tmp.readBytes().contentEquals(data) && !record.exists() && tmp.renameTo(record))
            check(record.readBytes().contentEquals(data))
        } finally { tmp.delete() }
    }

    private fun key(d:Drive)=d.id.toByteArray().sha256()
    private fun content(d:Drive,name:String,limit:Int)=d.lookup(null,name)?.let { d.read(it,limit) }
    private fun link(d:Drive)=content(d,"HMLINK.ID",64)?.sha256().orEmpty()
    private fun exact(d:Drive,name:String,digest:String):Entry {
        val e=checkNotNull(d.lookup(null,name)) { CHANGED }
        check(e.size==65536L && d.read(e,65536).sha256()==digest) { CHANGED }
        return e
    }
    private fun guard(d:Drive,t:Ticket) {
        check(d.canWrite && key(d)==t.drive && link(d)==t.link &&
            content(d,SETTINGS,9504)?.sha256()==t.config) { CHANGED }
        val names=d.children().map { it.key }
        check(names.size==names.distinct().size && d.lookup(null,"DCIM")?.directory==true &&
            names.none { it.startsWith("JH_") || it in Snapshot.files || it in setOf("HMXFER.DAT",
                "HMPEND.TMP","HMPREV.TMP","BACKUP.JSON",SensorReport.REQUEST,SensorReport.RESULT) ||
                HybridRestore.reserved.matches(it) || FirstInstall.reserved.matches(it) ||
                reserved.matches(it) && it!=t.next && it!=t.park }) { CHANGED }
    }

    /** A disk-mode v008 extension already checked both parts when it
     * started. Match live reads of that running build to this startup
     * record throughout the copy. A saved log alone is never sufficient. */
    suspend fun beginLinked(expected:Card,start:HybridStatus,accepted:Boolean,
                            live:suspend ()->HybridStatus,progress:(Float)->Unit={}):Phase=mutex.withLock {
        require(accepted) { "Read and accept the risks before updating." }
        check(!pending && offered(expected)) { "Finish the previous operation before updating." }
        val d=expected.drive
        check(linked(expected,start)) { CHANGED }
        val original=checkNotNull(content(d,ACTIVE,65536)).sha256()
        check(releases[original]==expected.software)
        val config=checkNotNull(content(d,SETTINGS,9504)).sha256()
        var last=start.camera
        transfer(expected,start.hardware,original,config,link(d),progress) {
            val current=live()
            check(linked(expected,current) &&
                current.camera.sameSession(last) && current.camera.generation==last.generation &&
                current.camera.active==last.active && current.stamp==start.stamp &&
                content(d,"HACKLOG.TXT",4096)?.decodeToString()==expected.log) { CHANGED }
            last=current.camera
        }
    }

    suspend fun beginVerified(expected:Card,history:LegacyChecks.History,checks:LegacyChecks,accepted:Boolean,
                      live:suspend ()->SensorReport, progress:(Float)->Unit={}):Phase=mutex.withLock {
        require(accepted) { "Read and accept the risks before updating." }
        check(!pending && offered(expected)) { "Finish the previous operation before updating." }
        val d=expected.drive
        val proof=history.report
        require(history.backedUp && history.helper==LegacyChecks.HASH && proof.hardware==HardwareMatch.SUPPORTED &&
            proof.family==BuildFamily.EARLY && history.drive==key(d) && history.link==link(d) &&
            history.config==content(d,SETTINGS,9504)?.sha256() &&
            releases[history.original]==expected.software) { "Run a new hardware check for this camera and card." }
        transfer(expected,proof.hardware,history.original,history.config,history.link,progress,verify={ card->
            val bytes=checks.verifiedSnapshot(card,history)
            try {
                check(InstalledProgram.identify(bytes)==ProgramIdentity.HACKMERA) {
                    "This program couldn’t be verified as Hackmera. No update was copied."
                }
            } finally { bytes.fill(0) }
        }) {
            check(live().sameCheck(proof)) { "The live USB result no longer matches the card check." }
        }
    }

    private suspend fun transfer(expected:Card,hardware:HardwareMatch,original:String,config:String,cardLink:String,
                                 progress:(Float)->Unit,verify:(Card)->Unit={},checkLive:suspend ()->Unit):Phase {
        val d=expected.drive
        val part=kit.module(hardware)
        check(releases[part.digest]==Software(BuildFamily.EARLY,HybridKit.VERSION,true))
        val t=Ticket(JSONObject().put("id",UUID.randomUUID().toString().take(5).uppercase())
            .put("drive",key(d)).put("link",cardLink).put("config",config)
            .put("old",original).put("new",part.digest))
        suspend fun confirm() {
            checkLive()
            guard(d,t)
        }
        fun review():Card {
            val current=inspect(d,releases)
            check(offered(current) && current.settingsFingerprint()==expected.settingsFingerprint() &&
                current.media==expected.media && (current.freeBytes ?: Long.MAX_VALUE)>=262144) {
                "Check available space and review the current card files."
            }
            exact(d,ACTIVE,t.original)
            verify(current)
            return current
        }
        confirm()
        val backup=Archives.save(review(),releases,backups,true) { progress(it*.8f) }
        check(backup.full && backup.file.isFile)
        ZipFile(backup.file).use { zip ->
            val entry=checkNotNull(zip.getEntry(expected.index.getValue(ACTIVE).path))
            check(zip.getInputStream(entry).use { it.prefix(65537).sha256()==t.original })
        }
        confirm()
        review()
        save(t)
        val temp=d.create(null,t.next)
        d.writeNew(temp) { it.write(part.copy()) }
        exact(d,t.next,t.target)
        progress(.9f)
        confirm()
        check(d.lookup(null,t.park)==null)
        d.rename(exact(d,ACTIVE,t.original),t.park)
        confirm()
        exact(d,t.park,t.original)
        check(d.lookup(null,ACTIVE)==null)
        d.rename(exact(d,t.next,t.target),ACTIVE)
        guard(d,t)
        exact(d,ACTIVE,t.target)
        exact(d,t.park,t.original)
        check(d.lookup(null,t.next)==null)
        progress(1f)
        return Phase.RESTART
    }

    /** Reopening a drive can tidy up a confirmed update, never start one.
     * With only an inert partial file, explicit cancellation is reversible. */
    @Synchronized fun inspectTransfer(c:Card,tidy:Boolean=false,live:HybridStatus?=null,
                                      stillConnected:()->Boolean={true}):Phase {
        if(!pending) return if(c.updating) Phase.CHECK_FILES else Phase.NONE
        return runCatching {
            val data=record.readText()
            val t=Ticket(JSONObject(data))
            val d=c.drive
            if(key(d)!=t.drive || link(d)!=t.link) return Phase.OTHER_CARD
            guard(d,t)
            val active=content(d,ACTIVE,65536)?.sha256()
            val parked=content(d,t.park,65536)?.sha256()
            val next=content(d,t.next,65536)
            check(parked==null || parked==t.original)
            check(content(d,"HACKLOG.TXT",4096)?.decodeToString()==c.log)
            val boot=UpdateBoot.read(c,checkNotNull(releases[t.original]),checkNotNull(releases[t.target]))
            when {
                boot==UpdateBoot.FAILED -> when {
                    // A refusal is actionable only with this attempt's saved
                    // original and the complete failed module. The two
                    // intermediate layouts let a lost connection resume.
                    active==t.target && parked==t.original && next==null -> Phase.FAILED_START
                    active==null && parked==t.original && next?.sha256()==t.target -> Phase.FAILED_START
                    active==t.original && parked==null && next?.sha256()==t.target -> Phase.FAILED_START
                    // Only the private record remains after the last delete.
                    active==t.original && parked==null && next==null -> Phase.INTERRUPTED
                    else -> Phase.CHECK_FILES
                }
                active==t.target && next==null -> {
                    if(boot==UpdateBoot.PREVIOUS) {
                        check(parked==t.original)
                        Phase.RESTART
                    } else {
                        check(c.installed && c.software==releases[t.target] && c.applied==true)
                        // A short write can leave a new header above an old
                        // session and settings. The card alone cannot confirm it.
                        if(live==null || !matchesStartup(c,live) || !stillConnected()) return Phase.VERIFY
                        if(tidy) {
                            fun review() {
                                guard(d,t)
                                exact(d,ACTIVE,t.target)
                                check(d.lookup(null,t.next)==null && record.readText()==data &&
                                    content(d,"HACKLOG.TXT",4096)?.decodeToString()==c.log) { CHANGED }
                            }
                            if(parked!=null) {
                                review()
                                val previous=exact(d,t.park,t.original)
                                if(!stillConnected()) return Phase.VERIFY
                                d.delete(previous)
                            }
                            review()
                            check(d.lookup(null,t.park)==null)
                            if(!stillConnected()) return Phase.VERIFY
                            check(record.delete())
                        }
                        Phase.CONFIRMED
                    }
                }
                (active==t.original && parked==null) || (active==null && parked==t.original) -> {
                    check(boot==UpdateBoot.PREVIOUS)
                    if(next!=null) check(t.matchesStage(next))
                    Phase.INTERRUPTED
                }
                else -> Phase.CHECK_FILES
            }
        }.getOrDefault(Phase.CHECK_FILES)
    }

    suspend fun discardPartial(c:Card,expected:Phase=Phase.INTERRUPTED,
                               stillConnected:()->Boolean={true})=mutex.withLock {
        require(expected==Phase.INTERRUPTED || expected==Phase.FAILED_START)
        val data=record.readText()
        val t=Ticket(JSONObject(data))
        val d=c.drive
        val job=currentCoroutineContext()
        val owned=setOf(ACTIVE,t.next,t.park)
        val untouched=c.index.filterKeys { it !in owned }
        fun connected() {
            job.ensureActive()
            check(stillConnected()) { CHANGED }
        }
        fun review(first:Boolean=false) {
            connected()
            check(record.readText()==data) { CHANGED }
            val fresh=inspect(d,releases)
            check(fresh.log==c.log && (if(first) fresh.index==c.index else
                fresh.index.filterKeys { it !in owned }==untouched) && inspectTransfer(fresh)==expected) { CHANGED }
            connected()
        }
        review(first=true)
        if(expected==Phase.FAILED_START && d.lookup(null,t.park)!=null && d.lookup(null,ACTIVE)!=null) {
            // Deactivate only the exact attempted update, without deleting
            // either copy. A second review precedes each subsequent change.
            exact(d,t.park,t.original)
            check(d.lookup(null,t.next)==null)
            val failed=exact(d,ACTIVE,t.target)
            connected()
            d.rename(failed,t.next)
            review()
        }
        if(d.lookup(null,ACTIVE)==null) {
            val previous=exact(d,t.park,t.original)
            connected()
            d.rename(previous,ACTIVE)
            review()
        }
        exact(d,ACTIVE,t.original)
        d.lookup(null,t.next)?.let { file->
            val actual=d.read(file,65536)
            check(if(expected==Phase.FAILED_START) actual.sha256()==t.target else t.matchesStage(actual))
            connected()
            d.delete(file)
        }
        guard(d,t)
        exact(d,ACTIVE,t.original)
        check(d.lookup(null,t.next)==null && d.lookup(null,t.park)==null && record.readText()==data && record.delete())
    }
}
