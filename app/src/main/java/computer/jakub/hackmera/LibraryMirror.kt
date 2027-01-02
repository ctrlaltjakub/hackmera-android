package computer.jakub.hackmera

import computer.jakub.hackmera.camera.prefix
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.privacyBytes
import computer.jakub.hackmera.media.transfer
import computer.jakub.hackmera.media.PhonePayload
import computer.jakub.hackmera.media.openPayload
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Base64
import java.util.UUID

/** Publish verifies a temporary file before renaming it. No existing object
 * may be opened for writing, even when phone storage is full. */
internal interface LibraryVolume {
    val files:Map<String,Long>
    val primary get()=false
    fun area(name:String):String=""
    fun organize(name:String,area:String) {}
    fun reconnect(files:List<PhonePayload.PublicFile>) {}
    fun read(name:String):InputStream
    fun publish(name:String,size:Long,write:(OutputStream)->Unit,verify:(InputStream)->Unit)
    fun remove(name:String)
}

private const val INVALID="This library is incomplete or changed. Check Documents/Hackmera and try again."
private const val CHANGED="The phone library changed while it was saving. Try again."
private const val LIMIT=24*1024*1024
private val indexName=Regex("""HM-index-([0-9]{12})-([0-9a-f]{64})\.bin""")
private val hashName=Regex("[0-9a-f]{64}")
private val original=Regex("gallery/[0-9a-f]{64}/original")
private val metadata=Regex("""gallery/[0-9a-f]{64}/(item\.json|shot\.hmr|public(?:-[123])?)""")
private val mark=Regex("""gallery/\.privacy/[0-9a-f]{64}""")
private val pair=Regex("""gallery/\.privacy/\.moved/[0-9a-f]{64}-[0-9a-f]{64}""")
private val archive=Regex("""backups/[a-zA-Z0-9][a-zA-Z0-9_. -]{0,192}\.zip""")
// No file has a camera filename, image extension, or image signature.
// This avoids media indexing. It is not encryption.
private val header="Hackmera library 1\n".toByteArray()

private data class Part(val path:String,val time:Long,val size:Long,val value:String,
                        val public:PhonePayload.PublicFile?=null) {
    val large=original.matches(path) || archive.matches(path)
    val name get()="HM-file-$value.bin"
    val bytes get()=Base64.getDecoder().decode(value)
    init {
        require(time>=0 && size>=0) { INVALID }
        if(public!=null) {
            require(original.matches(path))
            PhonePayload(size,value,public)
        }
        if(large) require(size in 1..Long.MAX_VALUE-header.size && hashName.matches(value)) { INVALID }
        else {
            require(size<=8192 && value.length<=11000) { INVALID }
            val decoded=bytes
            require(decoded.size.toLong()==size && when {
                metadata.matches(path) -> when(path.substringAfterLast('/')) {
                    "item.json" -> size>0
                    "shot.hmr" -> size==100L
                    else -> size in 1..4096
                }
                mark.matches(path) -> decoded.contentEquals(privacyBytes(path.substringAfterLast('/')))
                pair.matches(path) -> size==0L
                else -> false
            }) { INVALID }
        }
    }
}

private data class LibraryIndex(val parts:List<Part>,val preferences:JSONObject,
                                val unavailable:Set<String> = emptySet()) {
    val objects=parts.filter { it.large }
    init {
        val records=parts.associateBy { it.path }
        require(records.size==parts.size && unavailable.all { records[it]?.public!=null }) { INVALID }
        for(part in parts) {
            val parent=part.path.substringBeforeLast('/')
            if(metadata.matches(part.path)) require("$parent/original" in records) { INVALID }
            if(original.matches(part.path)) {
                val receipt=checkNotNull(records["$parent/item.json"]) { INVALID }
                val data=JSONObject(receipt.bytes.decodeToString())
                require(data.getString("digest")==part.value && data.getLong("size")==part.size) { INVALID }
                val digest=data.optString("recordDigest","")
                if(digest.isNotEmpty()) require(records["$parent/shot.hmr"]?.bytes?.sha256()==digest) { INVALID }
            }
        }
    }

    fun encode():ByteArray {
        val files=JSONArray()
        for(p in parts) {
            val row=JSONArray().put(p.path).put(p.time).put(p.size).put(p.value)
            if(p.public!=null) row.put(p.public.json())
            files.put(row)
        }
        val index=JSONObject().put("schema",if(objects.any { it.public!=null }) 2 else 1)
            .put("files",files).put("preferences",preferences)
        if(unavailable.isNotEmpty()) index.put("unavailable",JSONArray(unavailable.sorted()))
        return index.toString().toByteArray().also { check(it.size<=LIMIT) { "Too much library information to save." } }
    }
    companion object {
        fun read(volume:LibraryVolume,name:String):LibraryIndex {
            val size=volume.files.getValue(name)
            require(size in 1..LIMIT.toLong()) { INVALID }
            val bytes=volume.read(name).use { it.prefix(size.toInt()+1) }
            require(bytes.size.toLong()==size && bytes.sha256()==name.substringAfterLast('-').removeSuffix(".bin")) { INVALID }
            val data=JSONObject(bytes.decodeToString())
            require(data.getInt("schema") in 1..2) { INVALID }
            val rows=data.getJSONArray("files")
            val unavailable=data.optJSONArray("unavailable") ?: JSONArray()
            return LibraryIndex(List(rows.length()) { i ->
                val row=rows.getJSONArray(i)
                Part(row.getString(0),row.getLong(1),row.getLong(2),row.getString(3),row.optJSONObject(4)?.let(PhonePayload.PublicFile::read))
            },data.getJSONObject("preferences"),List(unavailable.length()) { unavailable.getString(it) }.toSet())
        }
    }
}

/** Each generation contains small metadata plus references to immutable
 * originals and backups. Only newly added large files cross SAF. The last
 * verified index remains current until the next is complete. */
internal class LibraryMirror(private val root:File,private val volume:LibraryVolume,
                             private val progress:(String)->Unit={},private val active:()->Unit={}) {

    fun run(expected:String?,connect:Boolean,snapshot:()->JSONObject,merge:(JSONObject)->Unit,
            committed:(String)->Unit):LibraryResult {
        active()
        progress("Checking Documents/Hackmera…")
        val previous=volume.files.keys.filter(indexName::matches).maxOrNull()
        check(connect || previous!=null && previous==expected) {
            "The saved library has changed. Reconnect Documents/Hackmera to review it."
        }
        val prior=previous?.let { LibraryIndex.read(volume,it) }
        val restore=prior!=null && previous!=expected
        val retry=connect && prior!=null && prior.unavailable.isNotEmpty()
        if(connect && prior!=null) volume.reconnect(prior.objects.mapNotNull { it.public })
        if(restore || retry) recover(checkNotNull(prior),merge,onlyMissing=!restore)
        val local=inventory()
        // A missing public photo must not block restoring everything else.
        // Keep its complete metadata to allow a later explicit reconnect.
        val unavailable=prior?.objects.orEmpty().filter {
            it.public!=null && it.path !in local && (restore || it.path in checkNotNull(prior).unavailable)
        }.mapTo(linkedSetOf()) { it.path }
        val deferred=prior?.parts.orEmpty().filter {
            it.path.substringBeforeLast('/')+"/original" in unavailable
        }
        val known=prior?.objects.orEmpty().associateBy { it.path }
        val data=LibraryIndex(local.map { (path,stamp) ->
            active()
            val (time,size)=stamp
            val file=File(root,path)
            val link=if(archive.matches(path) || original.matches(path)) PhonePayload.read(file) else null
            val value=when {
                original.matches(path) -> JSONObject(File(file.parentFile,"item.json")
                    .inputStream().use { it.prefix(8193) }.decodeToString()).getString("digest")
                archive.matches(path) -> link?.digest ?: file.inputStream().use { transfer(it,null,size) { active() } }
                else -> {
                    require(size<=8192) { CHANGED }
                    Base64.getEncoder().encodeToString(file.readBytes())
                }
            }
            if(link!=null) require(link.digest==value)
            Part(path,time,link?.size ?: size,value,link?.public)
        }+deferred,snapshot(),unavailable)
        val bytes=data.encode()
        val digest=bytes.sha256()
        val existing=known.values.filter { it.public==null }.mapTo(hashSetOf()) { it.name }
        for((i,part) in data.objects.withIndex()) {
            active()
            if(part.public!=null) {
                if(part.path in unavailable) continue
                // In particular, never retire alpha17's third copy just
                // because a gallery receipt exists. Re-read the exact bytes.
                if(part.name in existing || known[part.path]?.public!=part.public)
                    PhonePayload(part.size,part.value,part.public).verify()
                continue
            }
            val length=part.size+header.size
            if(part.name in volume.files) {
                check(volume.files[part.name]==length) { INVALID }
                if(part.name !in existing) volume.read(part.name).use { verify(it,part) }
                continue
            }
            check(PhonePayload.read(File(root,part.path))==null) { INVALID }
            progress("Saving file ${i+1} of ${data.objects.size}…")
            volume.publish(part.name,length,{ out ->
                out.write(header)
                val hash=File(root,part.path).inputStream().use { transfer(it,out,part.size) { active() } }
                check(hash==part.value) { CHANGED }
            },{ verify(it,part) })
        }
        active()
        check(local==inventory()) { CHANGED }
        val current=if(previous?.endsWith("-$digest.bin")==true) previous else {
            val generation=(previous?.let { indexName.matchEntire(it)!!.groupValues[1].toLong() } ?: 0L)+1
            val name="HM-index-${generation.toString().padStart(12,'0')}-$digest.bin"
            check(indexName.matches(name))
            volume.publish(name,bytes.size.toLong(),{ it.write(bytes) },{ input ->
                check(input.prefix(bytes.size+1).contentEquals(bytes)) { INVALID }
            })
            name
        }
        committed(current)
        // Commit first. A stopped migration is resumed against the same
        // index, without generating a second original or a second backup.
        val privateFiles=data.objects.filter { it.public==null }
        if(volume.primary) {
            val receipts=data.parts.associateBy { it.path }
            // A second record can refer to an existing file in the old flat
            // layout. Moving that file would invalidate the first record.
            val alreadyLinked=privateFiles.filter {
                PhonePayload.read(File(root,it.path))!=null
            }.mapTo(hashSetOf()) { it.name }
            for(part in privateFiles) {
                active()
                val originalFile=File(root,part.path)
                if(PhonePayload.read(originalFile)!=null) continue
                val area=if(archive.matches(part.path)) "Backups" else {
                    val receipt=receipts.getValue(part.path.substringBeforeLast('/')+"/item.json")
                    val path=JSONObject(receipt.bytes.decodeToString()).getString("path")
                    if(path.substringAfterLast('.').uppercase() in setOf("DNG","R10","RAW","RF16","BIN")) "RAW" else "Private"
                }
                // Alpha17 used an opaque file in the parent folder. Only move
                // that file while we still have a verified local copy.
                if(part.name !in alreadyLinked && volume.area(part.name).isEmpty()) volume.organize(part.name,area)
                val location=PhonePayload(part.size,part.value,area=volume.area(part.name))
                location.replace(originalFile,part.time)
            }
        }
        // A crash between publishing the index and retiring the older objects
        // must be recoverable. Only retire names belonging to a verified older
        // index, never untracked files that happen to have a similar name.
        val keep=privateFiles.mapTo(hashSetOf()) { it.name }
        val promoted=data.objects.filter { it.public!=null }.groupBy { it.name }
        val obsolete=volume.files.keys.filter { indexName.matches(it) && it<current }
        for(name in obsolete) {
            val old=if(name==previous) checkNotNull(prior) else LibraryIndex.read(volume,name)
            for(part in old.objects.distinctBy { it.name }) {
                if(part.public!=null || part.name in keep || part.name !in volume.files) continue
                active()
                volume.read(part.name).use { verify(it,part) }
                // On a resumed cleanup the new index may already have been
                // committed before a gallery file was moved or edited.
                for(saved in promoted[part.name].orEmpty().distinctBy { it.public }) {
                    PhonePayload(saved.size,saved.value,checkNotNull(saved.public)).verify()
                }
                active()
                volume.remove(part.name)
            }
            volume.remove(name)
        }
        return LibraryResult(restore || retry,data.objects.count { original.matches(it.path) && it.path !in unavailable },
            data.objects.count { archive.matches(it.path) },
            JSONArray(data.preferences.optJSONObject("workshop")?.optString("recipes","[]") ?: "[]").length(),unavailable.size)
    }

    private fun inventory():Map<String,Pair<Long,Long>> {
        val records=sortedMapOf<String,Pair<Long,Long>>()
        fun visit(folder:File,prefix:String) {
            if(!Files.exists(folder.toPath(),NOFOLLOW_LINKS)) return
            check(Files.isDirectory(folder.toPath(),NOFOLLOW_LINKS)) { CHANGED }
            for(file in checkNotNull(folder.listFiles()) { CHANGED }) {
                val path="$prefix/${file.name}"
                if(prefix=="gallery" && (hashName.matches(file.name) || file.name==".privacy") ||
                    path=="gallery/.privacy/.moved") visit(file,path)
                else if(archive.matches(path) || original.matches(path) || metadata.matches(path) ||
                    mark.matches(path) || pair.matches(path)) {
                    check(Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS)) { CHANGED }
                    records[path]=file.lastModified() to file.length()
                }
            }
        }
        visit(File(root,"gallery"),"gallery")
        visit(File(root,"backups"),"backups")
        return records
    }

    private fun verify(input:InputStream,part:Part,out:OutputStream?=null) {
        check(input.prefix(header.size).contentEquals(header) &&
            transfer(input,out,part.size) { active() }==part.value) { INVALID }
    }

    private fun recover(index:LibraryIndex,merge:(JSONObject)->Unit,onlyMissing:Boolean) {
        progress("Restoring your phone library…")
        val stage=File(root,".library-${UUID.randomUUID()}")
        check(stage.mkdir()) { "Free some space on this phone to restore the library." }
        try {
            // Validate containment, lengths, and all bytes before exposing any
            // restored media to the app. A failed transfer leaves the source.
            val local=inventory()
            val incoming=index.objects.filterNot { part ->
                if(onlyMissing && part.path !in index.unavailable) return@filterNot true
                if(part.path !in local) {
                    if(part.public==null || !volume.primary) false else try {
                        PhonePayload(part.size,part.value,part.public).verify()
                        false
                    } catch(cancelled:java.util.concurrent.CancellationException) { throw cancelled }
                    catch(_:Exception) { true }
                } else {
                    val file=File(root,part.path)
                    val receipt=PhonePayload.read(file,part.size)
                    // A previous restore can have placed a complete directory
                    // before committing the new folder permission.
                    if(receipt!=null && receipt.public==null) {
                        check(receipt.digest==part.value && receipt.area==volume.area(part.name)) { INVALID }
                        volume.read(part.name).use { verify(it,part) }
                    } else check(file.openPayload(part.size).use { transfer(it,null,part.size) { active() } }==part.value) {
                        "A file with this name has different contents. Both copies were kept."
                    }
                    true
                }
            }
            val restore=incoming.mapTo(hashSetOf()) { it.path }
            for((i,part) in incoming.withIndex()) {
                active()
                progress("Restoring file ${i+1} of ${incoming.size}…")
                val dest=File(stage,part.path)
                check(dest.parentFile!!.mkdirs() || dest.parentFile!!.isDirectory)
                if(volume.primary) {
                    val ref=if(part.public==null) {
                        volume.read(part.name).use { verify(it,part) }
                        PhonePayload(part.size,part.value,area=volume.area(part.name))
                    } else PhonePayload(part.size,part.value,part.public)
                    ref.write(dest,part.time)
                    continue
                }
                check(stage.usableSpace>part.size && stage.usableSpace-part.size>8L*1024*1024) {
                    "Free some space on this phone to restore the library."
                }
                volume.read(part.name).use { input ->
                    FileOutputStream(dest).use { out -> verify(input,part,out); out.fd.sync() }
                }
                check(dest.setLastModified(part.time))
            }
            for(part in index.parts) {
                if(part.large || part.path in local || onlyMissing && !metadata.matches(part.path)) continue
                if(metadata.matches(part.path) && part.path.substringBeforeLast('/')+"/original" !in restore) continue
                val dest=File(stage,part.path)
                check(dest.parentFile!!.mkdirs() || dest.parentFile!!.isDirectory)
                FileOutputStream(dest).use { it.write(part.bytes);it.fd.sync() }
                check(dest.setLastModified(part.time))
            }
            val restored=Collection(File(stage,"gallery")).scan(migrate=false)
            require(restored.size==incoming.count { original.matches(it.path) } && restored.all {
                it.file.token==(it.source+it.file.key+it.digest).toByteArray().sha256()
            }) { INVALID }
            active()
            check(inventory()==local) { CHANGED }
            if(!onlyMissing) merge(index.preferences)
            // Publish privacy markers first. Move complete photo directories
            // together so a partial restore cannot expose an unmarked photo.
            val moves=stage.walkTopDown().filter { it.isFile }.map { file ->
                val path=file.relativeTo(stage).invariantSeparatorsPath
                if(metadata.matches(path) || original.matches(path)) path.substringBeforeLast('/') else path
            }.distinct().sortedBy { !it.startsWith("gallery/.privacy/") }
            for(path in moves) {
                val dest=File(root,path)
                check(dest.parentFile!!.mkdirs() || dest.parentFile!!.isDirectory)
                check(dest.canonicalFile==File(root.canonicalFile,path)) { INVALID }
                Files.move(File(stage,path).toPath(),dest.toPath())
            }
        } finally { stage.deleteRecursively() }
    }
}
