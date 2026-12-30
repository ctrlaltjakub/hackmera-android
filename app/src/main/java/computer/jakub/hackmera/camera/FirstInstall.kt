package computer.jakub.hackmera.camera

import computer.jakub.hackmera.media.Archives
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** The sole explicit unverified first-install route. This never promotes a
 * camera to SUPPORTED. The receipt only identifies files on this card. */
internal class FirstInstall(
    private val releases:ReleaseIndex, private val kit:HybridKit, private val originals:OriginalStore,
    private val records:File, private val backups:File
) {
    companion object {
        val reserved=Regex("""HI[0-9A-F]{6}\.(TAG|MOD|SET|TMP|LOG|ST0|ST1)""")
        private const val NORMAL_FILE="JH_5408202612250101_0852BD42.bin"
        private const val DELAYED_FILE="JH_5408202612250101_0852BCD7.bin"
        private const val NORMAL_SETTINGS="bdbf80a62866c084c3651fa6ef42fc36827e9eff368ed3402b85a28c2dcf0448"
        private const val DELAYED_SETTINGS="a3e9533c62b99f1791558b2cc7a2fcb1071e00da17bec98867d436b2a96961f6"
        private const val CHANGED="The camera or card changed. Keep USB-C connected and check the installation files."
        private fun stockFolders(c:Card)=c.index["DCIM"]?.directory==true && c.index["SPIDCIM"]?.directory==true
        private fun conflict(name:String)=!name.contains('/') && (
            name.startsWith("JH_") || name.startsWith("HACK") || name.startsWith("HM") ||
            name in Snapshot.files || name in setOf("RAWPAIR.TXT","SENSOR.TXT","BACKUP.JSON",SensorReport.REQUEST,SensorReport.RESULT) ||
            HybridUpdate.reserved.matches(name) || HybridRestore.reserved.matches(name) || reserved.matches(name))
        fun matchesStartup(card:Card?,live:HybridStatus)=live.hardware==HardwareMatch.SUPPORTED &&
            live.matches(card) && when(live.camera.version) {
                HybridKit.VERSION -> live.camera.build==HybridKit.BUILD
                else -> live.camera.build>=0x302L && HybridKit.previousLinks[live.camera.version]==live.camera.build
            }
        fun eligible(c:Card)=stockFolders(c) && c.writable && !c.afterRestore && !c.installed &&
            c.software==null && c.config==null && c.lastReport==null && c.modifications.warning==null &&
            c.index.keys.none(::conflict) && c.media.none { it.type==MediaType.RAW } &&
            (c.freeBytes ?: Long.MAX_VALUE)>=2_097_152
    }

    enum class Phase { NONE, OTHER_CARD, INTERRUPTED, CANCELLING, READY, RECHECK, CHECK_FILES }
    private val active=AtomicBoolean(false)
    private val record=File(records,"install.json")
    private fun key(d:Drive)=d.id.toByteArray().sha256()
    private class Reservation(val stage:String,val name:String,val bytes:ByteArray)
    private class Ticket(val data:JSONObject) {
        val drive=data.getString("drive")
        val id=UUID.fromString(data.getString("id")).toString()
        val base="HI"+id.take(6).uppercase()
        val tag="$base.TAG"
        // Receipts 1 and 2 predate the optional delayed sound. Never let a
        // filename or digest from a receipt authorize an arbitrary installer.
        val schema=data.getInt("schema")
        val owner=schema==4
        val delayedStartup=schema==3
        val target=if(delayedStartup) DELAYED_FILE else NORMAL_FILE
        val token=(if(schema>=2) "Hackmera $id" else "Hackmera install $id").toByteArray()
        val stages=listOf("$base.MOD","$base.SET","$base.TMP")
        val names=listOf("HACK.BIN","HACKMERA.DAT",target)
        val hashes=listOf(data.getString("module"),data.getString("settings"),if(delayedStartup) HybridKit.DELAYED else HybridKit.DEFAULT)
        val limits=listOf(65536,9504,OriginalProgram.LENGTH)
        // The v008 allocator can update only one copy of the FAT. Let
        // Android allocate the first report and both settings generations.
        // None of these markers can be read as a boot report or HMS record.
        val slots=if(schema in 2..3) listOf(
            Reservation("$base.LOG","HACKLOG.TXT","!HML $id".padEnd(512).toByteArray()),
            Reservation("$base.ST0","HMST0.DAT",("!S0 "+id.take(24)).toByteArray()),
            Reservation("$base.ST1","HMST1.DAT",("!S1 "+id.take(24)).toByteArray())
        ) else emptyList()
        val owned=if(owner) setOf(stages.last(),target.uppercase(),tag) else
            (stages+names+tag+slots.flatMap { listOf(it.stage,it.name) }).map { it.uppercase() }.toSet()
        val slotNames=slots.map { it.name }
        val slotStages=slots.map { it.stage }
        fun checkSlots(d:Drive, requireAll:Boolean=false) {
            for(slot in slots) {
                val file=d.lookup(null,slot.name)
                check(!requireAll || file!=null) { CHANGED }
                if(file!=null) check(d.read(file,slot.bytes.size).contentEquals(slot.bytes)) { CHANGED }
            }
        }
        fun untouched(d:Drive):Boolean {
            if(slots.isEmpty()) return d.lookup(null,"HACKLOG.TXT")==null
            return slots.all { slot ->
                val file=d.lookup(null,slot.name) ?: return@all false
                !file.directory && file.size<=slot.bytes.size && d.read(file,slot.bytes.size).contentEquals(slot.bytes)
            }
        }
        init {
            require(schema in 1..4 && data.getString("target")==hashes.last() &&
                HybridKit.recoveryModule(hashes.first()) && data.getString("file")==target)
            if(owner) {
                require(OwnerReinstall.enabled && data.getString("link").matches(Regex("[a-f0-9]{64}")) &&
                    data.getString("prior").matches(Regex("[a-f0-9]{8}")) &&
                    hashes[1].matches(Regex("[a-f0-9]{64}")) && data.getString("activation") in setOf("staging","possible"))
            } else if(schema>=2) require(hashes[1]==if(delayedStartup) DELAYED_SETTINGS else NORMAL_SETTINGS)
        }
    }

    // Persist the point of no return *before* making the installer visible.
    // Earlier app versions had no field, so treat them as potentially started.
    fun neverPublished():Boolean=runCatching {
        readTicket().data.get("activation")=="staging"
    }.getOrDefault(false)

    private fun save(t:Ticket,previous:String?=null) {
        check(records.mkdirs() || records.isDirectory)
        val bytes=t.data.toString().toByteArray()
        val tmp=File.createTempFile("install-",".part",records)
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            check(tmp.readBytes().contentEquals(bytes))
            if(previous!=null) {
                val prior=readTicket()
                check(prior.id==t.id && prior.drive==t.drive && prior.hashes==t.hashes && prior.slots.size==t.slots.size &&
                    prior.data.get("activation")==previous)
                Files.move(tmp.toPath(),record.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } else check(!record.exists() && tmp.renameTo(record))
            check(record.readBytes().contentEquals(bytes))
        } finally { tmp.delete() }
    }

    private fun readTicket()=Ticket(JSONObject(record.readText()))
    fun priorBoot():String?=if(!OwnerReinstall.enabled || !record.exists()) null else
        runCatching { readTicket().takeIf { it.owner }?.data?.getString("prior") }.getOrNull()
    private fun exact(d:Drive,name:String,limit:Int,digest:String):Entry {
        val f=checkNotNull(d.lookup(null,name)) { CHANGED }
        check(d.read(f,limit).sha256()==digest) { CHANGED }
        return f
    }

    // Re-inspect after every suspension before making the update visible to Kodak.
    suspend fun begin(expected:Card,accepted:Boolean,fullBattery:Boolean,live:suspend ()->HardwareMatch,
                      delayedStartup:Boolean=false,owner:OwnerReinstall?=null,progress:(Float)->Unit={}):Phase {
        require(accepted && fullBattery) { "Fully charge the camera and accept the installation risk first." }
        check(active.compareAndSet(false,true))
        try {
            check(!record.exists() && (if(owner==null) eligible(expected) else
                OwnerReinstall.enabled && expected.afterRestore && !delayedStartup)) { "Select a writable camera card without other modifications and with at least 2 MB free." }
            val d=expected.drive
            suspend fun confirm():HardwareMatch {
                val match=live()
                currentCoroutineContext().ensureActive()
                check(match==HardwareMatch.UNKNOWN) { CHANGED }
                return match
            }
            val match=confirm()
            val source=checkNotNull(originals.current()) { "Get a verified original v008 file before installing." }
            val parts=kit.firstInstall(match,accepted,fullBattery,source,delayedStartup)
            val history=owner?.inspect(inspect(d,releases))
            val proof=history?.let { OwnerReinstall.evidence(expected,it) }
            val schema=if(owner!=null) 4 else if(delayedStartup) 3 else 2
            val t=Ticket(JSONObject().put("schema",schema).put("id",UUID.randomUUID().toString()).put("drive",key(d))
                .put("activation","staging").put("module",parts[0].digest).put("settings",history?.config ?: parts[1].digest)
                .put("target",parts[2].digest).put("file",parts[2].name).apply {
                    if(history!=null) put("link",history.link).put("prior",expected.startup?.link)
                })
            // Keep the existing module, settings generations, boot log and card
            // ID in place. Only the normal v008 installer is new on this card.
            val writes=if(t.owner) 2..2 else parts.indices
            check(parts.first().digest==HybridKit.MODULE && parts.map { it.name }==t.names && writes.all { parts[it].digest==t.hashes[it] })
            fun review():Card {
                val now=inspect(d,releases)
                check(now.index==expected.index && key(d)==t.drive) { CHANGED }
                if(owner!=null) check(owner.inspect(now).checkId==history?.checkId && OwnerReinstall.evidence(now,checkNotNull(history))==proof) { CHANGED }
                else check(eligible(now)) { CHANGED }
                return now
            }
            val before=review()
            val backup=if(t.owner || before.media.isNotEmpty()) Archives.save(before,releases,backups,true) { progress(it*.75f) } else null
            if(t.owner) OwnerReinstall.checkBackup(before,checkNotNull(backup).file)
            progress(.75f)
            confirm()
            review()
            save(t)
            fun write(name:String,bytes:ByteArray) {
                check(d.lookup(null,name)==null) { CHANGED }
                d.writeNew(d.create(null,name)) { it.write(bytes) }
                exact(d,name,bytes.size,bytes.sha256())
            }
            write(t.tag,t.token)
            for(i in writes) {
                confirm()
                exact(d,t.tag,t.token.size,t.token.sha256())
                write(t.stages[i],parts[i].copy())
                progress(.8f+i*.05f)
            }
            for(slot in t.slots) {
                confirm()
                exact(d,t.tag,t.token.size,t.token.sha256())
                write(slot.stage,slot.bytes)
                confirm()
                exact(d,t.tag,t.token.size,t.token.sha256())
                val staged=exact(d,slot.stage,slot.bytes.size,slot.bytes.sha256())
                check(d.lookup(null,slot.name)==null) { CHANGED }
                d.rename(staged,slot.name)
                exact(d,slot.name,slot.bytes.size,slot.bytes.sha256())
            }
            for(i in writes) {
                confirm()
                val now=inspect(d,releases)
                val present=t.names.take(i)+t.stages.drop(i)+t.tag
                val added=present.drop(writes.first)
                val initial=now.index.filterKeys { it !in added && it !in t.slotNames }
                check(initial==expected.index && key(d)==t.drive && now.drive.canWrite) { CHANGED }
                exact(d,t.tag,t.token.size,t.token.sha256())
                for(j in parts.indices) exact(d,present[j],if(t.owner) t.limits[j] else parts[j].size,t.hashes[j])
                if(owner!=null) {
                    check(now.problem==null && now.modifications.warning==null && originals.current()!=null) { CHANGED }
                    owner.beforeActivation(now,checkNotNull(history),checkNotNull(proof),checkNotNull(backup).file)
                }
                t.checkSlots(d,requireAll=true)
                val file=checkNotNull(d.lookup(null,t.stages[i])) { CHANGED }
                currentCoroutineContext().ensureActive()
                check(d.lookup(null,t.names[i])==null) { CHANGED }
                if(i==parts.lastIndex) {
                    t.data.put("activation","possible")
                    save(t,previous="staging")
                    currentCoroutineContext().ensureActive()
                }
                d.rename(file,t.names[i])
                exact(d,t.names[i],parts[i].size,t.hashes[i])
            }
            check(inspectTransfer(expected)==Phase.READY) { CHANGED }
            progress(1f)
            return Phase.READY
        } finally { active.set(false) }
    }

    /** Recheck even for stale scans. A public filename is never accepted
     * as a partial write owned by the app. */
    private fun inspectFiles(d:Drive,t:Ticket):Phase {
        if(key(d)!=t.drive) return Phase.OTHER_CARD
        val now=inspect(d,releases)
        check(stockFolders(now) && now.modifications.warning==null && !now.updating && !now.restoring)
        val files=now.index
        check(files.keys.none { (it.startsWith("JH_") || reserved.matches(it)) && it !in t.owned })
        val tag=files[t.tag]?.let { d.read(it,t.token.size) }
        val activation=t.data.optString("activation")
        val staging=activation=="staging"
        if(t.owner) {
            check(now.problem==null && OwnerReinstall.allowedFiles(now) && now.lastReport==null)
            exact(d,"HMLINK.ID",64,t.data.getString("link"))
            for(i in 0..1) exact(d,t.names[i],t.limits[i],t.hashes[i])
            val published=t.target.uppercase() in files
            val temp=files[t.stages.last()]
            if(published || temp!=null) check(tag!=null && tag.contentEquals(t.token))
            else if(tag!=null) check(t.token.copyOf(tag.size).contentEquals(tag))
            if(published) {
                check(!staging && temp==null)
                exact(d,t.target,OriginalProgram.LENGTH,HybridKit.DEFAULT)
            }
            if(temp!=null) {
                val bytes=d.read(temp,OriginalProgram.LENGTH)
                check(bytes.isEmpty() || bytes.sha256()==HybridKit.DEFAULT ||
                    kit.matchesStage(2,checkNotNull(originals.current()),bytes,HybridKit.DEFAULT,false))
            }
            if(!staging && now.startup?.link!=t.data.getString("prior")) return Phase.RECHECK
            return if(published) Phase.READY else Phase.INTERRUPTED
        }
        if(t.slots.isNotEmpty() && "HMLINK.ID" in files) {
            check(activation=="finishing" && tag==null)
            exact(d,"HMLINK.ID",t.token.size,t.token.sha256())
        }
        if(staging) t.checkSlots(d)
        for(slot in t.slots) {
            val temp=files[slot.stage] ?: continue
            check(staging && slot.name !in files && tag!=null && tag.contentEquals(t.token))
            val bytes=d.read(temp,slot.bytes.size)
            check(bytes.contentEquals(slot.bytes.copyOf(bytes.size)))
        }
        if(t.data.optString("activation")=="cancelling") {
            check(t.target.uppercase() !in files && t.stages.none { it in files })
            // A lost delete reply can leave either side of the module
            // removal visible. Never infer permission to remove it again.
            if(t.names[0] !in files) {
                t.checkSlots(d)
                check(t.slots.isNotEmpty() || "HACKLOG.TXT" !in files)
                check(tag?.contentEquals(t.token) ?: t.slotNames.none { it in files })
                if(t.names[1] in files) {
                    check(tag!=null)
                    exact(d,t.names[1],t.limits[1],t.hashes[1])
                }
                return Phase.CANCELLING
            }
        }
        val hasParts=files.keys.any { it in t.owned && it!=t.tag }
        if(!hasParts) {
            check(staging || t.slots.isEmpty())
            check(tag==null || t.token.copyOf(tag.size).contentEquals(tag))
            return Phase.INTERRUPTED
        }
        val published=t.target.uppercase() in files
        check(!published || t.data.optString("activation")!="staging")
        // A provider may rename the tag but lose its reply. The permanent
        // card ID survives new startup reports and settings generations.
        // Firmware and settings by themselves can match a second card.
        if(activation=="finishing") check(!published && t.stages.none { it in files })
        if(tag==null && !published && t.stages.none { it in files }) {
            if(t.slots.isNotEmpty()) check(activation=="finishing" && "HMLINK.ID" in files)
            for(i in 0..1) exact(d,t.names[i],t.limits[i],t.hashes[i])
            return if(t.slots.isEmpty()) Phase.INTERRUPTED else Phase.RECHECK
        }
        check(tag!=null && tag.contentEquals(t.token))
        for(i in t.names.indices) {
            val main=files[t.names[i].uppercase()]
            val temp=files[t.stages[i]]
            check(main==null || temp==null)
            if(published) check(main!=null)
            if(main!=null) exact(d,main.name,t.limits[i],t.hashes[i])
            if(temp!=null) {
                val bytes=d.read(temp,t.limits[i])
                if(bytes.isNotEmpty() && bytes.sha256()!=t.hashes[i]) {
                    val source=checkNotNull(originals.current())
                    check(kit.matchesStage(i,source,bytes,t.hashes[i],t.delayedStartup))
                }
            }
        }
        // After publication a camera may legitimately replace the report or
        // settings. Never show startup steps or authorise a full cancellation
        // for changed files. Allow verification or installer-only cleanup.
        if(!staging && (activation=="finishing" || !t.untouched(d))) return Phase.RECHECK
        return if(published) Phase.READY else Phase.INTERRUPTED
    }

    fun inspectTransfer(card:Card):Phase {
        if(!record.exists()) return Phase.NONE
        return runCatching { inspectFiles(card.drive,readTicket()) }.getOrDefault(Phase.CHECK_FILES)
    }

    fun clear(card:Card,keepModule:Boolean,confirmed:HybridStatus?=null,stillConnected:()->Boolean={ true },stillBeforeStart:()->Boolean={ false }) {
        check(active.compareAndSet(false,true))
        try {
            val t=readTicket()
            val d=card.drive
            val phase=inspectFiles(d,t)
            val resuming=phase==Phase.CANCELLING
            fun cleanable(p:Phase)=p==Phase.READY || p==Phase.INTERRUPTED ||
                (p==Phase.CANCELLING && !keepModule) || (p==Phase.RECHECK && keepModule)
            check(d.canWrite && cleanable(phase)) { CHANGED }
            fun requireNewBoot() {
                if(t.owner && keepModule) {
                    val now=inspect(d,releases)
                    check(phase==Phase.RECHECK && confirmed!=null && confirmed.camera.cardWriteWarning==null &&
                        now.startup?.link!=t.data.getString("prior") && matchesStartup(now,confirmed)) { CHANGED }
                }
            }
            requireNewBoot()
            fun requireBeforeStart() {
                check(stillConnected()) { CHANGED }
                check(t.data.optString("activation")=="staging" || resuming || stillBeforeStart()) {
                    "This camera may have started. Keep the module and its settings on the card."
                }
                if(t.owner) return
                if(t.slots.isNotEmpty()) t.checkSlots(d,requireAll=!resuming &&
                    t.data.optString("activation")=="possible")
                else check(d.lookup(null,"HACKLOG.TXT")==null) { "A camera startup record appeared. Check installation again." }
            }
            if(keepModule) {
                for(i in 0..1) exact(d,t.names[i],t.limits[i],t.hashes[i])
            } else {
                requireBeforeStart()
                check(t.owner || d.lookup(null,t.tag)!=null || t.names.none { d.lookup(null,it)!=null }) { CHANGED }
            }
            // Deactivate first. Never remove the supporting files if the
            // active installer could still be present.
            val remove=if(t.owner) listOf(t.target,t.stages.last(),t.tag)
                else if(resuming) listOf(t.names[1])+t.slotNames+t.tag
                else listOf(t.target)+t.stages+t.slotStages+
                    (if(keepModule) emptyList() else t.names.take(2)+t.slotNames)+t.tag
            for(name in remove) {
                val entry=d.lookup(null,name) ?: continue
                fun verifyRemoval() {
                    val state=inspectFiles(d,t)
                    check(stillConnected() && (if(resuming) state==Phase.CANCELLING else cleanable(state))) { CHANGED }
                    if(name!=t.tag) exact(d,t.tag,t.token.size,t.token.sha256())
                    if(name!=t.target) check(d.lookup(null,t.target)==null) { CHANGED }
                    check(d.lookup(null,name)==entry) { CHANGED }
                    if(!keepModule) requireBeforeStart() else requireNewBoot()
                }
                verifyRemoval()
                if(name==t.names[0] && t.data.optString("activation")=="possible") {
                    // The installer is gone and the original session still
                    // holds. Record intent before the module delete can commit.
                    t.data.put("activation","cancelling")
                    save(t,previous="possible")
                    verifyRemoval()
                }
                if(name==t.tag && keepModule && t.slots.isNotEmpty()) {
                    val previous=t.data.getString("activation")
                    t.data.put("activation","finishing")
                    save(t,previous=previous)
                    verifyRemoval()
                    check(d.lookup(null,"HMLINK.ID")==null) { CHANGED }
                    d.rename(entry,"HMLINK.ID")
                    exact(d,"HMLINK.ID",t.token.size,t.token.sha256())
                } else d.delete(entry)
                check(d.lookup(null,name)==null) { CHANGED }
            }
            requireNewBoot()
            if(resuming) check(stillConnected() && inspectFiles(d,t)==Phase.CANCELLING) { CHANGED }
            if(keepModule && t.slots.isNotEmpty()) check(inspectFiles(d,t)==Phase.RECHECK) { CHANGED }
            check(stillConnected() && remove.none { d.lookup(null,it)!=null } && record.delete()) { CHANGED }
        } finally { active.set(false) }
    }
}
