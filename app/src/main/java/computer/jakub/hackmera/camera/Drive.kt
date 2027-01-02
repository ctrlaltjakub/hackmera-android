package computer.jakub.hackmera.camera

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale

/** Names below a selected folder. Never interpret a document provider's URI as a filename. */
data class Entry(val path: String, val token: String, val size: Long, val modified: Long, val directory: Boolean = false) {
    val key = path.uppercase(Locale.ROOT)
    val name get() = path.substringAfterLast('/')
    val base get() = key.substringAfterLast('/').substringBeforeLast('.')
    val ext get() = key.substringAfterLast('.')
}

interface Drive {
    val id: String
    val canWrite: Boolean
    fun children(folder: Entry? = null): List<Entry>
    fun open(file: Entry): InputStream
    fun create(folder: Entry?, name: String, directory: Boolean = false): Entry
    fun rename(file: Entry, name: String): Entry
    fun delete(file: Entry)
    fun writeNew(file: Entry, write: (OutputStream) -> Unit)
    fun available(): Long? = null
}

fun String.checkedName(): String {
    require(isNotBlank() && length <= 255 && !endsWith('.') && !endsWith(' ') &&
        none { it.code < 32 || it in "/\\:\"*?<>|" }) { "Unsafe file name. Nothing has been overwritten." }
    return this
}

fun Drive.lookup(folder: Entry?, name: String): Entry? {
    val matches = children(folder).filter { it.name.equals(name,true) }
    require(matches.size < 2) { "Two items have the same camera name." }
    return matches.firstOrNull()
}

fun InputStream.prefix(limit: Int): ByteArray {
    require(limit in 0..(32*1024*1024+1))
    val b = ByteArray(limit)
    var n=0
    while (n < limit) {
        val c = read(b,n,limit-n)
        if (c<0) break
        check(c!=0) { "The drive stopped responding." }
        n+=c
    }
    return if(n==limit) b else b.copyOf(n)
}
fun Drive.read(file: Entry, limit: Int): ByteArray {
    require(!file.directory && file.size <= limit) { "Unexpected size for ${file.name}." }
    val data = open(file).use { it.prefix(limit+1) }
    require(data.size <= limit && (file.size < 0 || data.size.toLong()==file.size)) { "Incomplete file. Reconnect and check the card." }
    return data
}
fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this).hex()

enum class MediaType(val label: String) { PHOTO("JPEG"), RAW("RAW"), VIDEO("Videos") }
val Entry.type: MediaType? get() = when {
    directory -> null
    ext=="JPG" || ext=="JPEG" -> MediaType.PHOTO
    ext in setOf("AVI","MOV","MP4") -> MediaType.VIDEO
    ext in setOf("DNG","R10","RF16","RAW") || (ext=="BIN" && base.matches(Regex("PICT[0-9]{4}"))) -> MediaType.RAW
    else -> null
}

data class Software(val family: BuildFamily, val version: String, val current: Boolean)
class ReleaseIndex(json: String) {
    private val map = buildMap {
        val root = org.json.JSONObject(json)
        for ((key,family) in listOf("v008" to BuildFamily.EARLY, "v012" to BuildFamily.LATE)) {
            val item = root.getJSONObject(key)
            val prev = item.getJSONObject("previous")
            for (hash in prev.keys()) put(hash,Software(family,prev.getString(hash),false))
            put(item.getString("sha256"),Software(family,item.getString("version"),true))
        }
    }
    operator fun get(hash: String?) = map[hash]
}

// A verified one-start helper is not a release. The parked file and request
// still force read-only mode. Only LegacyChecks can verify and finish the transfer.
private fun Map<String,Entry>.checking(digest:String?) = digest==LegacyChecks.HASH &&
    get(Snapshot.PARKED)?.directory==false && get(SensorReport.REQUEST)?.directory==false

private fun Map<String,Entry>.evidence(module:Software?,digest:String?,log:String) =
    ModificationEvidence.card(if(checking(digest)) values.filterNot { it.key=="HACK.BIN" } else values,module,log)

data class Card(
    val drive: Drive,
    val index: Map<String,Entry>,
    val config: CardFormat?,
    val log: String,
    val software: Software?,
    val link: String?,
    val problem: String?,
    val freeBytes: Long?,
    val photoHint: String?,
    val lastReport: CameraReport?=null,
    val slot:Int?=null,
    private val module:Software?=null,
    private val moduleDigest:String?=null,
    internal val afterRestore:Boolean=false
) {
    internal val modifications by lazy { index.evidence(module,moduleDigest,log) }
    val files = index.values.filter { !it.directory }
    val media = files.filter { it.type != null }.sortedByDescending { it.modified }
    val photos = media.count { it.type == MediaType.PHOTO }
    val raw = media.count { it.type == MediaType.RAW }
    val videos = media.count { it.type == MediaType.VIDEO }
    val mediaBytes = media.sumOf { it.size.coerceAtLeast(0) }
    val shotsIncludeRaw get() = installed && config?.settings?.raw==true
    val shotsLeft: Long? get() = remainingShots(shotsIncludeRaw)
    internal fun shotEstimate(moveRaw:Boolean):String? {
        val raw=shotsIncludeRaw && !moveRaw
        val count=remainingShots(raw) ?: return null
        val format=if(raw) "JPEG + RAW" else "JPEG"
        return "about $count more ${if(count==1L) "shot" else "shots"} ($format)"
    }
    private fun remainingShots(includeRaw:Boolean):Long? {
        // A truncated thumbnail or placeholder should never make a nearly
        // full drive look empty. Use recent camera JPEGs on the SD card only.
        val free=freeBytes?.takeIf { it>=0 } ?: return null
        val unit=Regex("""(?m)^Volume \d+ clusters of (\d+) bytes\.""")
            .find(log)?.groupValues?.get(1)?.toLongOrNull()
            ?.takeIf { it in 512L..65536L && (it and (it-1))==0L } ?: 1L
        fun allocated(bytes:Long)=(bytes+unit-1)/unit*unit
        val jpeg=media.asSequence().filter {
            it.type==MediaType.PHOTO && it.key.startsWith("DCIM/") && it.size in 4096L..4_194_304L
        }.take(12).map { allocated(it.size) }.toList().average()
        if(!jpeg.isFinite()) return null
        val raw=if(includeRaw) allocated(740L+1280*720*2) else 0L
        val record=if(installed && lastReport==null) allocated(100L) else 0L
        return free/(jpeg.toLong()+raw+record)
    }
    val pending = files.filter { !it.key.contains('/') && (it.key.startsWith("JH_") || it.key=="HMXFER.DAT") }
    val installed = !afterRestore && config != null && software != null && problem == null
    internal val startup = if(lastReport==null) StartupLog.read(log) else null
    val applied = if(afterRestore) null else config?.fingerprint?.let {
        if(lastReport!=null) lastReport.applied==it
        else startup?.fingerprint==it && startup.films==config.films.size
    }
    // The startup log observes the camera's date switch. Keep that reading out
    // of settings so an unrelated sync cannot turn inheritance into an override.
    internal val stampAtStartup:Int? = if(installed && applied==true &&
        software?.family==BuildFamily.EARLY && HybridKit.stampMenu(software.version) &&
        config!=null && config.settings.photoStamp.code<2)
        Regex("""(?m)^Photo stamp ([012])\.$""").findAll(log).singleOrNull()?.groupValues?.get(1)?.toInt()
    else null
    val title get() = when {
        afterRestore -> "Camera card · previous restore"
        lastReport!=null && problem==null -> "Hackmera ${lastReport.version} · card"
        installed -> "Hackmera ${software?.version}"
        problem!=null -> "Check camera files"
        else -> "Camera card"
    }
    val updating = index.keys.any { HybridUpdate.reserved.matches(it) }
    internal val restoring = index.keys.any { HybridRestore.reserved.matches(it) }
    internal val installing = index.keys.any { FirstInstall.reserved.matches(it) }
    val writable get() = drive.canWrite && !installing && problem == null && pending.isEmpty() && !updating && !restoring && "DCIM" in index

    fun settingsFingerprint() = listOf(drive.id,link,software,moduleDigest,config,log,index["HACKMERA.DAT"],pending,problem,lastReport,slot,NativeSettings.names.map(index::get))
}

private val compact = setOf(
    "6b94583ec30ea92aa1e539d0425b4af39a3dba0bcdfcb86b935b319879ee0320",
    "7610a609da3323887ea6eb9eb86a302ace990ecbf93e8759411bbfa2eb7bf58b",
    "f69f612f151058f9e025d3a3c8456fd96cc60389dfe73182e9a489e424743b5f",
    "edd8fde89be91ff783f11f6128f0236d8b1a250bb6b5b30165025165a760afd6"
)
private val detailed = setOf(
    "70ee962b2f2b835446395c07e2f622e32b6b6ea8771ce80c5916c3851bc02ece",
    "f4d5fd6aa4a7748f41f32676e0f940b728a14e9beaf838574058373ed712366c",
    "74e45dbc8ad30761dc0d7eeaf72a8ecf544df0eb9cf1c36f629f5d60228ca518",
    "fbe0b2ec07f3c87be43314d5fb112cbf8fbc0b4aa178bae51a6ee4708fdedaa3"
)

fun jpegHint(bytes: ByteArray): String? {
    if (bytes.size<624) return null
    if (bytes.copyOf(624).sha256() in compact) return "Short JPEG header · several sensor types share this format."
    if (bytes.size<1424) return null
    val b = bytes.copyOf(1424)
    for (at in listOf(0x36c,0x50a,0x51e)) b.fill(0,at,at+19)
    return if (b.sha256() in detailed) "Long JPEG header · resembles the v006/v008 format. This cannot identify the sensor." else null
}

internal const val STARTUP_MISMATCH="The card files and startup record do not confirm a matching Hackmera version. You can still back up media."

/** Read-only inspection. Neither the USB identity nor a file on a movable card proves the installed hardware. */
fun inspect(drive: Drive, releases: ReleaseIndex): Card {
    val index = linkedMapOf<String, Entry>()
    fun scan(folder: Entry?, depth: Int) {
        val seen = hashSetOf<String>()
        val children = drive.children(folder)
        for (f in children) {
            // Only inspect the dedicated RAW support file. Other files here are not camera media.
            if (folder?.key=="SUPPORT" && f.key!="SUPPORT/MONOTAB.BIN") continue
            require(f.path == (folder?.let { it.path+"/" } ?: "")+f.name.checkedName())
            require(seen.add(f.key) && index.put(f.key,f)==null) { "Duplicate file names. Check the drive." }
            require(index.size<=120_000) { "This folder is too large. Select the camera drive." }
            if (f.directory && (depth==0 && f.key in setOf("DCIM","SPIDCIM","RAW","HMETA","VIDEO","SUPPORT")
                    || depth==1 && folder?.key in setOf("DCIM","SPIDCIM","VIDEO"))) scan(f,depth+1)
        }
    }
    scan(null,0)
    require(index["DCIM"]?.directory==true || "HACKMERA.DAT" in index ||
        index.values.any { it.type!=null }) { "Choose the camera drive that contains DCIM, or a folder of camera photos." }
    val issues = mutableListOf<String>()
    fun bytes(key: String, limit: Int): ByteArray? {
        val f = index[key] ?: return null
        return try { drive.read(f,limit) } catch (_: Exception) {
            issues.add("Could not verify $key. Changes are disabled.")
            null
        }
    }
    val log = bytes("HACKLOG.TXT",4096)?.decodeToString().orEmpty()
    val states=listOfNotNull(bytes("HMST0.DAT",40),bytes("HMST1.DAT",40))
    val modern=try { NativeSettings.read(index,states,::bytes) }
        catch (_:Exception) {
            issues.add("The two settings copies or their connection records don’t agree. Back up this card before changing it.")
            null
        }
    if(modern!=null && (!modern.report.confirmed || !modern.report.responding || modern.report.protected))
        issues.add("The last camera check didn’t confirm a working, writable device. You can still back up media.")
    // A saved report cannot vouch for a module on this removable card.
    val moduleDigest = bytes("HACK.BIN",65536)?.sha256()
    val module = releases[moduleDigest]
    val evidence = index.evidence(module,moduleDigest,log)
    evidence.warning?.let(issues::add)
    if (modern!=null && evidence.hackmera!=null)
        issues.add("This card has both a legacy Hackmera module and newer camera records. Check which software is running before making changes.")
    val software = modern?.let { Software(BuildFamily.UNSPECIFIED,it.report.version,false) } ?: module
    val config = modern?.selected ?: bytes("HACKMERA.DAT",9504)?.let {
        try {
            CardFormat.decode(it,states)
        } catch (_: Exception) { issues.add("Camera settings are damaged. Keep the original file."); null }
    }
    val boot = StartupLog.read(log)
    val link = bytes("HMLINK.ID",64)?.decodeToString()?.trim()
    if (link!=null && !link.matches(Regex("Hackmera [a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}"))) {
        issues.add("Camera link is invalid. No changes were made.")
    }
    if (index.keys.any { it in Snapshot.files || it==SensorReport.REQUEST || it==SensorReport.RESULT }) issues.add("Finish or cancel the software backup before changing the camera.")
    if ("BACKUP.JSON" in index) issues.add("This is a backup folder. Select the camera to make changes.")
    if (index["DCIM"]?.directory!=true) issues.add("This folder is read-only in Hackmera. Pick the drive containing DCIM to sync.")
    if (index.keys.any { it in setOf("HMPEND.TMP","HMPREV.TMP") }) issues.add("A settings transfer was interrupted. Check both versions before making changes.")
    if (modern==null && !index.checking(moduleDigest) && index.keys.any { it in setOf("HACK.BIN","HACKLOG.TXT","HACKMERA.DAT") } &&
        (config==null || software==null || config.target!=software.family || boot==null ||
            !boot.identifies(software) ||
            (boot.fingerprint==config.fingerprint && boot.films!=config.films.size))) {
        issues.add(STARTUP_MISMATCH)
    }
    // A card can move between installations with different startup timing.
    // Keep the on-disk fingerprint for verification and use the reported
    // switch for editing and the next sync only after a matching startup.
    val effective=if(issues.isEmpty() && modern==null && boot?.delayedStartup!=null &&
        software?.family==BuildFamily.EARLY && config?.target==BuildFamily.EARLY &&
        boot.identifies(software) && boot.fingerprint!=null && boot.fingerprint==config.fingerprint &&
        boot.films==config.films.size) {
        val prefs=config.settings
        config.copy(settings=prefs.copy(delayedStartup=boot.delayedStartup,
            sounds=if(boot.delayedStartup) prefs.sounds else prefs.sounds or 1))
    } else config
    val pics = index.values.filter { it.key.startsWith("DCIM/") && it.type==MediaType.PHOTO }.sortedByDescending { it.modified }
    val rawNames = index.values.filter { it.type==MediaType.RAW }.mapTo(hashSetOf()) { it.base }
    val hint = pics.lastOrNull { "HMETA/${it.base}.HMR" !in index && it.base !in rawNames }?.let { sample ->
        runCatching { drive.open(sample).use { jpegHint(it.prefix(1424)) } }.getOrNull()
    }
    return Card(drive,index,effective,log,software,link,issues.distinct().joinToString(" ").ifBlank { null },
        runCatching { drive.available() }.getOrNull(),hint,modern?.report,modern?.slot,module,moduleDigest)
}
