package computer.jakub.hackmera.camera

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** Reversible, single-start checks for a working legacy installation.
 * No update filename, erase command, user-supplied code or arbitrary addresses.
 * The user's original module is backed up locally before either rename.
 * Only an explicit start after consent may create a transaction. */
class LegacyChecks(private val releases: ReleaseIndex, private val storage: File, private val program: ByteArray) {
    companion object {
        const val HASH="6c15453d236d3377be17d19d1461593a5b6dd78c600706d17a95fc4e99990d98"
        // Only to finish earlier transactions. Never stage an older helper.
        private val PREVIOUS=setOf(
            "1fce7b875fe0f4a5fc9228e9932156b068bfe468253da63d345bdd623821547d",
            "ba30f3845a03196aecd0b038cb8baa8e0fbc1c65c331cbd0cbcb0a2f20cdab43",
            "a2892bc06466d608ee84540fda76725ec1f1f632b02bdd55484f1cd675d9bc89",
            "18a8dc8e674f0e5a04b731aefedc04d22fb38a41a4bd5b1f3b18ac257751a55c"
        )
        const val ORIGINAL="HACK.BIN"
        private const val CONFIG="HACKMERA.DAT"
        private const val INFO="check.json"
        private const val IMAGE_HASH="image.sha256"
        private const val INTERRUPTED="interrupted-chip.part"
        // v008 and the supported loader share this first 8192-byte transfer.
        private const val BLOCK=8192
        private const val FIRST_BLOCK="d0dc71436137780330f7a95f8fb450027d72f8cda549d01d974b34c6d2843e3a"
        private const val CHANGED="The camera or its files have changed. Leave the card connected and check the original files."
        private const val STAGE=Snapshot.STAGING
        private const val PARK=Snapshot.PARKED
        private val outputs=listOf(SensorReport.RESULT,Snapshot.RECEIPT,Snapshot.IMAGE)
        private val reserved=Snapshot.files+setOf(SensorReport.REQUEST,SensorReport.RESULT)
        fun supported(card: Card)=card.installed && card.writable && card.applied==true &&
            card.software?.family==BuildFamily.EARLY && card.software.version in HybridUpdate.priorVersions+HybridKit.VERSION &&
            card.index.keys.none { it in reserved }
    }
    data class Pending(val withBackup:Boolean,val driveKey:String,val created:Long)
    data class Result(val report:SensorReport?,val backup:File?,val directory:File,val unfinished:List<String>)
    private val current=File(storage,"active")
    private fun metadata()=JSONObject(File(current,INFO).readText())
    fun pending():Pending? {
        if(!current.exists()) return null
        val j=metadata()
        return Pending(j.getBoolean("backup"),j.getString("drive"),j.getLong("created"))
    }
    fun isPrepared(d:Drive):Boolean = runCatching {
        val info=metadata()
        guard(d,info)
        val helper=read(STAGE)
        check(info.getString("helper")==HASH && helper.sha256()==HASH && File(current,"reserved").isFile)
        exact(d,ORIGINAL,helper)
        exact(d,PARK,read(ORIGINAL))
        checkReservations(d,info,reservations(info))
        true
    }.getOrDefault(false)

    data class History(val date:Long,val report:SensorReport,val backedUp:Boolean,
        val drive:String="",val link:String="",val config:String="",val original:String="",val helper:String="",
        internal val checkId:String="")
    fun lastCheck(card:Card):History? {
        val latest=latestCheck(card) ?: return null
        // A canceled cleanup can retain a receipt without a finished backup.
        // Check the newest record only. Do not silently use an older image.
        if(latest.backedUp && runCatching { retainedSnapshot(latest).fill(0) }.isFailure)
            return latest.copy(backedUp=false)
        return latest
    }

    private fun latestCheck(card:Card):History? {
        val key=card.drive.id.toByteArray().sha256()
        val link=card.index["HMLINK.ID"]?.let { card.drive.read(it,64).sha256() }.orEmpty()
        return storage.listFiles().orEmpty().filter { it.name.startsWith("check-") }.mapNotNull { dir ->
            runCatching {
                val meta=JSONObject(File(dir,INFO).readText())
                if(meta.getString("drive")!=key || meta.getString("link")!=link) return@runCatching null
                val id=UUID.fromString(meta.getString("id")).toString()
                if(dir.name!="check-$id") return@runCatching null
                val report=SensorReport.parse(File(dir,SensorReport.REQUEST).readBytes(),File(dir,SensorReport.RESULT).readBytes())
                val complete=File(dir,"verified/$IMAGE_HASH").isFile && !File(dir,INTERRUPTED).exists()
                History(meta.getLong("created"),report,complete,
                    key,link,meta.getString("config"),meta.getString("original"),meta.getString("helper"),id)
            }.getOrNull()
        }.maxByOrNull { it.date }
    }

    /** Recheck a completed backup before staging a restore. The caller must
     * separately match the live USB response to history.report in this session.
     * The returned bytes are private installed software, including any changes. */
    @Synchronized internal fun verifiedSnapshot(card:Card,history:History):ByteArray {
        val retry="Run a new hardware check with the software backup enabled."
        check(!current.exists() && supported(card) && history.backedUp && history.helper==HASH &&
            history.report.family==BuildFamily.EARLY && history.report.hardware==HardwareMatch.SUPPORTED) { retry }
        val d=card.drive
        val fresh=inspect(d,releases)
        check(supported(fresh) && fresh.settingsFingerprint()==card.settingsFingerprint()) { CHANGED }
        val latest=checkNotNull(latestCheck(fresh)) { retry }
        check(latest.report.sameCheck(history.report) && latest.copy(report=history.report)==history) { retry }
        return retainedSnapshot(latest,fresh)
    }

    private fun retainedSnapshot(history:History,fresh:Card?=null):ByteArray {
        val retry="Run a new hardware check with the software backup enabled."
        val dir=File(storage,"check-"+history.checkId)
        val local=File(dir,"verified")
        val info=JSONObject(File(dir,INFO).readText())
        check(info.getInt("schema")==1 && info.getBoolean("backup") && info.getString("id")==history.checkId &&
            info.has("requests") && !File(dir,INTERRUPTED).exists()) { retry }
        fun stored(folder:File,name:String,size:Int=64):ByteArray {
            val file=File(folder,name)
            check(file.isFile && file.length()==size.toLong()) { retry }
            return file.readBytes().also { check(it.size==size) { retry } }
        }
        check(stored(local,"done",1).single().toInt()==1) { retry }
        val original=stored(dir,ORIGINAL,65536)
        check(original.sha256()==history.original && (history.helper==HASH || history.helper in PREVIOUS) &&
            stored(dir,STAGE,65536).sha256()==history.helper && stored(local,STAGE,65536).sha256()==history.helper) { CHANGED }
        if(fresh!=null) {
            check(history.helper==HASH && releases[history.original]==fresh.software) { CHANGED }
            guard(fresh.drive,info)
            exact(fresh.drive,ORIGINAL,original)
        }
        fun paired(name:String)=stored(dir,name).also { check(it.contentEquals(stored(local,name))) { retry } }
        val sensor=paired(SensorReport.REQUEST)
        val request=paired(Snapshot.REQUEST)
        check((sensor+request).sha256()==info.getString("requests") &&
            SensorReport.parse(sensor,paired(SensorReport.RESULT)).sameCheck(history.report)) { retry }
        val receipt=stored(local,Snapshot.RECEIPT)
        val expected=stored(local,IMAGE_HASH).decodeToString()
        val image=stored(local,Snapshot.IMAGE,Snapshot.SIZE)
        try {
            check(Snapshot.validate(BuildFamily.EARLY,request,receipt,image)==expected) { retry }
            return image
        } catch(e:Exception) {
            image.fill(0)
            throw e
        }
    }

    private fun read(name:String)=File(current,name).readBytes()
    private fun keep(folder:File,name:String,data:ByteArray) {
        val dest=File(folder,name.checkedName())
        if(!dest.exists()) {
            val tmp=File.createTempFile("writing-", ".part",folder)
            try {
                FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
                check(tmp.readBytes().contentEquals(data) && !dest.exists() && tmp.renameTo(dest))
            } finally { tmp.delete() }
        }
        check(dest.readBytes().contentEquals(data)) { "The phone copy of $name could not be verified." }
    }

    private fun guard(d:Drive,info:JSONObject) {
        check(d.canWrite && d.id.toByteArray().sha256()==info.getString("drive")) { CHANGED }
        val root=d.children()
        check(root.none { it.key.startsWith("JH_") || it.key in setOf("HMXFER.DAT","HMPEND.TMP","HMPREV.TMP","BACKUP.JSON") })
        check(root.any { it.key=="DCIM" && it.directory })
        check(d.read(requireNotNull(d.lookup(null,CONFIG)),9504).sha256()==info.getString("config")) { CHANGED }
        val link=d.lookup(null,"HMLINK.ID")?.let { d.read(it,64).sha256() }.orEmpty()
        check(link==info.getString("link")) { CHANGED }
    }

    private fun exact(d:Drive,name:String,bytes:ByteArray):Entry {
        val entry=checkNotNull(d.lookup(null,name)) { "$name disappeared. Reconnect this card." }
        check(d.read(entry,bytes.size).contentEquals(bytes)) { "$name differs from the verified copy. No replacement was attempted." }
        return entry
    }
    private fun put(d:Drive,name:String,bytes:ByteArray,info:JSONObject) {
        guard(d,info)
        check(d.lookup(null,name)==null) { CHANGED }
        // A provider can lose the connection after creating an empty file.
        // Old transactions have no claims, so their outputs are never treated
        // as staged reservations, even if a prefix happens to match.
        if(name in outputs) keep(current,"claim-$name",bytes.sha256().toByteArray())
        val f=d.create(null,name)
        check(f.key==name && !f.directory && f.size==0L) { CHANGED }
        d.writeNew(f) { it.write(bytes) }
        exact(d,name,bytes)
    }

    /** Allocate every output on Android. The v008 helper can then replace
     * only an exact request-bound reservation, without allocating on the SD. */
    private fun reservations(info:JSONObject):Map<String,ByteArray> = buildMap {
        val sensor=read(SensorReport.REQUEST)
        check(sensor.size==64 && sensor[5].toInt()==BuildFamily.EARLY.number) { CHANGED }
        put(SensorReport.RESULT,sensor)
        if(info.getBoolean("backup")) {
            val request=read(Snapshot.REQUEST)
            check(request.size==64 && request[5]==sensor[5] &&
                (sensor+request).sha256()==info.getString("requests")) { CHANGED }
            put(Snapshot.RECEIPT,request)
            put(Snapshot.IMAGE,ByteArray(Snapshot.SIZE) { request[it%64] })
        }
    }

    private fun checkReservations(d:Drive,info:JSONObject,expected:Map<String,ByteArray>) {
        guard(d,info)
        exact(d,SensorReport.REQUEST,expected.getValue(SensorReport.RESULT))
        if(info.getBoolean("backup")) exact(d,Snapshot.REQUEST,expected.getValue(Snapshot.RECEIPT))
        else check(d.lookup(null,Snapshot.REQUEST)==null) { CHANGED }
        for(name in outputs) {
            val bytes=expected[name]
            if(bytes!=null) exact(d,name,bytes)
            else check(d.lookup(null,name)==null) { CHANGED }
        }
    }

    @Synchronized fun begin(expected:Card,withBackup:Boolean,accepted:Boolean):Pending {
        require(accepted) { "Read the safety information before temporarily changing card files." }
        check(!current.exists()) { "Finish the previous camera check first." }
        require(program.size==65536 && program.sha256()==HASH) { "This check is damaged. Nothing was copied." }
        val d=expected.drive
        val card=inspect(d,releases)
        require(supported(card) && card.settingsFingerprint()==expected.settingsFingerprint()) { CHANGED }
        val free=if(withBackup) 4_194_304L else 1_048_576L
        require(card.freeBytes==null || card.freeBytes>=free) { "Make space on the card first." }
        check(storage.mkdirs() || storage.isDirectory)
        require(storage.usableSpace>16L*1024*1024) { "Free at least 16 MB on the phone first." }
        val original=d.read(card.index.getValue(ORIGINAL),65536)
        require(original.size==65536 && releases[original.sha256()]==card.software)
        val id=UUID.randomUUID().toString()
        val info=JSONObject().put("schema",1).put("id",id).put("created",System.currentTimeMillis())
            .put("drive",d.id.toByteArray().sha256()).put("backup",withBackup)
            .put("config",d.read(card.index.getValue(CONFIG),9504).sha256())
            .put("link",card.index["HMLINK.ID"]?.let { d.read(it,64).sha256() }.orEmpty())
            .put("original",original.sha256()).put("helper",HASH)
        val temp=File(storage,"prepare-$id")
        check(temp.mkdir())
        try {
            keep(temp,ORIGINAL,original)
            keep(temp,STAGE,program)
            val sensor=SensorReport.request(BuildFamily.EARLY)
            keep(temp,SensorReport.REQUEST,sensor)
            if(withBackup) {
                val request=Snapshot.request(BuildFamily.EARLY)
                keep(temp,Snapshot.REQUEST,request)
                // The two independent replies must come from this same pair of requests.
                info.put("requests",(sensor+request).sha256())
            }
            keep(temp,INFO,info.toString().toByteArray())
            check(!current.exists() && temp.renameTo(current))
        } finally { if(temp.isDirectory) temp.deleteRecursively() }

        guard(d,info)
        check(d.children().none { it.key in reserved }) { CHANGED }
        val expectedOutputs=reservations(info)
        put(d,SensorReport.REQUEST,expectedOutputs.getValue(SensorReport.RESULT),info)
        if(withBackup) put(d,Snapshot.REQUEST,expectedOutputs.getValue(Snapshot.RECEIPT),info)
        for((name,bytes) in expectedOutputs) put(d,name,bytes,info)
        // From here on a shorter output might be a partial camera result.
        keep(current,"reserved",byteArrayOf(1))
        put(d,STAGE,program,info)
        checkReservations(d,info,expectedOutputs)
        d.rename(exact(d,ORIGINAL,original),PARK)
        checkReservations(d,info,expectedOutputs)
        exact(d,PARK,original)
        d.rename(exact(d,STAGE,program),ORIGINAL)
        exact(d,ORIGINAL,program)
        exact(d,PARK,original)
        return checkNotNull(pending())
    }

    /** A completed cleanup record also lets us resume after deleting one
     * of the receipts. Any copy still on the card must match it exactly. */
    private fun recoverable(d:Drive,name:String,limit:Int):ByteArray? {
        val remote=d.lookup(null,name)
        val local=File(current,"verified")
        val prior=File(local,name).takeIf { it.isFile } ?: File(local,"reserved-$name")
        if(name in reserved && prior.isFile && File(local,"done").let { it.isFile && it.readBytes().contentEquals(byteArrayOf(1)) }) {
            check(prior.length()<=limit)
            val verified=prior.readBytes()
            if(remote!=null) exact(d,name,verified)
            return verified
        }
        if(remote==null || remote.directory || remote.size>limit) return null
        return d.read(remote,limit)
    }

    /** Verification is not based on a timeout or a plug event. Require the exact new
     * request plus a corresponding result before completing automatically. */
    fun ready(card:Card):Boolean {
        val p=pending() ?: return false
        if(card.drive.id.toByteArray().sha256()!=p.driveKey || File(current,INTERRUPTED).exists()) return false
        return runCatching {
            val d=card.drive
            val info=metadata()
            guard(d,info)
            fun result(name:String,size:Int=64)=checkNotNull(recoverable(d,name,size))
            val sensor=read(SensorReport.REQUEST)
            check(result(SensorReport.REQUEST).contentEquals(sensor))
            SensorReport.parse(sensor,result(SensorReport.RESULT))
            if(p.withBackup) {
                val request=read(Snapshot.REQUEST)
                check(result(Snapshot.REQUEST).contentEquals(request))
                if(info.has("requests") || info.getString("helper")==HASH)
                    check((sensor+request).sha256()==info.getString("requests"))
                val receipt=result(Snapshot.RECEIPT)
                check(!receipt.contentEquals(request))
                Snapshot.validate(BuildFamily.EARLY,request,receipt,result(Snapshot.IMAGE,Snapshot.SIZE))
            }
            true
        }.getOrDefault(false)
    }

    private fun packageChip(folder:File,proof:Map<String,ByteArray>,id:String):File {
        check(folder.mkdirs() || folder.isDirectory)
        val dest=File(folder,"Installed-software-$id.zip")
        if(!dest.exists()) {
            val part=File.createTempFile("creating-",".part",folder)
            try {
                FileOutputStream(part).use { f ->
                    ZipOutputStream(f.buffered()).use { z ->
                        for((key,value) in proof) {
                            z.putNextEntry(ZipEntry(key))
                            z.write(value)
                            z.closeEntry()
                        }
                        z.finish(); z.flush(); f.fd.sync()
                    }
                }
                check(!dest.exists() && part.renameTo(dest))
            } finally { part.delete() }
        }
        verifyPackage(dest,proof)
        return dest
    }

    private fun verifyPackage(dest:File,proof:Map<String,ByteArray>) {
        computer.jakub.hackmera.media.PhonePayload.zip(dest) { source ->
            ZipFile(source).use { z ->
                check(z.size()==proof.size)
                for((name,expected) in proof) {
                    val entry=requireNotNull(z.getEntry(name))
                    check(entry.size==expected.size.toLong() &&
                        z.getInputStream(entry).use { it.prefix(expected.size+1) }.contentEquals(expected))
                }
            }
        }
    }

    // Before replacing a lab installation, verify the independently saved
    // ZIP against the two-read private copy and this check's original replies.
    // Re-read both even after the transfer's last live identity check.
    @Synchronized internal fun requireArchivedSnapshot(history:History,folder:File) {
        val id=UUID.fromString(history.checkId).toString()
        val local=File(storage,"check-$id/verified")
        val image=retainedSnapshot(history)
        try {
            fun proof(name:String)=File(local,name).readBytes().also { check(it.size==64) }
            val expected=chipProof(image,image.sha256(),proof(Snapshot.REQUEST),proof(Snapshot.RECEIPT),
                proof(SensorReport.REQUEST),proof(SensorReport.RESULT))
            verifyPackage(File(folder,"Installed-software-$id.zip"),expected)
        } finally { image.fill(0) }
    }

    private fun chipProof(image:ByteArray,hash:String,request:ByteArray,receipt:ByteArray,
                          sensor:ByteArray,report:ByteArray)=linkedMapOf(
        Snapshot.IMAGE to image,Snapshot.REQUEST to request,Snapshot.RECEIPT to receipt,
        "sha256.txt" to ("$hash  "+Snapshot.IMAGE+"\n").toByteArray(),
        "README.txt" to "Private copy of installed software. May contain personal photos. Never install this as a card update. It includes legacy Hackmera changes.".toByteArray(),
        SensorReport.REQUEST to sensor,SensorReport.RESULT to report)

    /** A failed camera write can leave whole blocks of this request's random
     * reservation after a v008 prefix. Without that suffix, even a plausible
     * chip image cannot be tied to this check. Never treat it as a backup. */
    private fun interruptedCopy(image:ByteArray,request:ByteArray):Boolean {
        if(image.size!=Snapshot.SIZE || request.size!=64 || image.copyOf(BLOCK).sha256()!=FIRST_BLOCK) return false
        var at=0
        while(at<image.size && request.indices.any { image[at+it]!=request[it] }) at+=64
        if(at==image.size || at%BLOCK!=0) return false
        for(i in at until image.size) if(image[i]!=request[i%64]) return false
        return true
    }

    /** Restore the original first. Keep unfamiliar or unproven results on the card. */
    @Synchronized fun finish(d:Drive,folder:File,cancel:Boolean):Result {
        val info=metadata()
        val p=checkNotNull(pending())
        guard(d,info)
        val id=UUID.fromString(info.getString("id")).toString()
        val original=read(ORIGINAL)
        val helper=read(STAGE)
        require(original.size==65536 && original.sha256()==info.getString("original") && releases[original.sha256()]!=null)
        val stagedHash=helper.sha256()
        require(stagedHash==info.getString("helper") && (stagedHash==HASH || stagedHash in PREVIOUS))
        val sensorRequest=read(SensorReport.REQUEST)
        val removals=linkedMapOf<String,ByteArray>()
        val local=File(current,"verified")
        fun optional(name:String,limit:Int)=recoverable(d,name,limit)
        val requestPresent=optional(SensorReport.REQUEST,64)?.contentEquals(sensorRequest)==true
        val parked=optional(PARK,65536)
        val active=optional(ORIGINAL,65536)
        check(parked==null || parked.contentEquals(original)) { CHANGED }
        if(!active.contentEquals(original)) {
            check(requestPresent && parked.contentEquals(original)) { CHANGED }
            if(active!=null) {
                check(active.contentEquals(helper) && d.lookup(null,STAGE)==null) { CHANGED }
                guard(d,info)
                d.rename(exact(d,ORIGINAL,helper),STAGE)
            }
            guard(d,info)
            d.rename(exact(d,PARK,original),ORIGINAL)
        }
        exact(d,ORIGINAL,original)
        check(d.lookup(null,PARK)==null) { CHANGED }
        val reportBytes=if(requestPresent) optional(SensorReport.RESULT,64) else null
        val report=reportBytes?.let { runCatching { SensorReport.parse(sensorRequest,it) }.getOrNull() }
        if(report!=null) {
            keep(current,SensorReport.RESULT,reportBytes)
            removals[SensorReport.RESULT]=reportBytes
        }
        var backup:File?=null
        var imageHash:String?=null
        var interrupted:ByteArray?=null
        if(p.withBackup) {
            val q=read(Snapshot.REQUEST)
            if(optional(Snapshot.REQUEST,64)?.contentEquals(q)==true) {
                val image=optional(Snapshot.IMAGE,Snapshot.SIZE)
                val ack=optional(Snapshot.RECEIPT,64)
                val paired=if(info.has("requests")) (sensorRequest+q).sha256()==info.getString("requests")
                    else stagedHash in PREVIOUS
                if(image!=null && ack!=null && report!=null && paired) {
                    val hash=runCatching { Snapshot.validate(BuildFamily.EARLY,q,ack,image) }.getOrNull()
                    if(cancel && stagedHash==HASH && report.hardware==HardwareMatch.SUPPORTED &&
                        ack.contentEquals(q) && interruptedCopy(image,q)) interrupted=image
                    if(hash!=null && !File(current,INTERRUPTED).exists()) {
                        val proof=chipProof(image,hash,q,ack,sensorRequest,reportBytes)
                        backup=packageChip(folder,proof,id)
                        imageHash=hash
                        removals[Snapshot.IMAGE]=image
                        removals[Snapshot.RECEIPT]=ack
                    }
                }
                removals[Snapshot.REQUEST]=q
            }
        }
        if(!cancel) check(report!=null && (!p.withBackup || backup!=null)) {
            "The original module is back in place. The check is incomplete. Keep the card connected and review the files."
        }
        if(requestPresent) removals[SensorReport.REQUEST]=sensorRequest
        // A disconnect between create and write can leave a zero-byte file.
        // These names were reserved before staging. Save the exact prefix on the
        // phone and only remove a partial copy after an explicit cancellation.
        val placeholders=mutableSetOf<String>()
        fun staged(name:String,expected:ByteArray,allowPrefix:Boolean=cancel) {
            // Never replace a complete request already matched above with a
            // shorter prefix. Final cleanup must re-read that exact proof.
            if(name in removals) return
            val actual=optional(name,expected.size) ?: return
            val matches=if(actual.size==expected.size) actual.contentEquals(expected)
                else allowPrefix && actual.contentEquals(expected.copyOf(actual.size))
            if(matches) {
                removals[name]=actual
                if(name in outputs) placeholders.add(name)
            }
        }
        staged(STAGE,helper)
        staged(SensorReport.REQUEST,sensorRequest)
        if(p.withBackup) staged(Snapshot.REQUEST,read(Snapshot.REQUEST))
        if(cancel && outputs.any { File(current,"claim-$it").isFile }) {
            val partial=!File(current,"reserved").exists()
            val slots=reservations(info)
            for((name,bytes) in slots) {
                val claim=File(current,"claim-$name")
                if(claim.isFile && claim.readText()==bytes.sha256()) staged(name,bytes,partial)
            }
            if(interrupted!=null && !partial && read("reserved").contentEquals(byteArrayOf(1)) &&
                removals[STAGE].contentEquals(helper) && Snapshot.RECEIPT in placeholders &&
                slots.all { (name,data) ->
                    val claim=File(current,"claim-$name")
                    claim.isFile && claim.readText()==data.sha256()
                }) {
                // Save outside verified/ and before deleting any evidence. If
                // interrupted, repeat only against the same on-card bytes.
                keep(current,INTERRUPTED,interrupted)
                guard(d,info)
                exact(d,ORIGINAL,original)
                for((name,data) in removals) exact(d,name,data)
                d.delete(exact(d,Snapshot.IMAGE,interrupted))
            }
        }
        // Complete the private record before any removal. A crash here still leaves
        // the original running. A retry only touches byte-identical private copies.
        check(local.mkdirs() || local.isDirectory)
        for((name,data) in removals) {
            // Keep a canceled placeholder out of the verified result namespace.
            keep(local,if(name in placeholders) "reserved-$name" else name,data)
        }
        keep(local,"done",byteArrayOf(1))
        for((name,data) in removals) {
            guard(d,info)
            exact(d,ORIGINAL,original)
            if(d.lookup(null,name)!=null) d.delete(exact(d,name,data))
        }
        val left=d.children().map { it.key }.filter { it in reserved }
        exact(d,ORIGINAL,original)
        if(!cancel && left.isEmpty() && imageHash!=null) keep(local,IMAGE_HASH,imageHash.toByteArray())
        val done=File(storage,"check-$id")
        check(!done.exists() && current.renameTo(done))
        return Result(report,backup,done,left)
    }
}
