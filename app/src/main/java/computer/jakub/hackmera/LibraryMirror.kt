package computer.jakub.hackmera

import computer.jakub.hackmera.camera.prefix
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.privacyBytes
import computer.jakub.hackmera.media.transfer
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

private data class Part(val path:String,val time:Long,val size:Long,val value:String) {
    val large=original.matches(path) || archive.matches(path)
    val name get()="HM-file-$value.bin"
    val bytes get()=Base64.getDecoder().decode(value)
    init {
        require(time>=0 && size>=0) { INVALID }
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

private data class LibraryIndex(val parts:List<Part>,val preferences:JSONObject) {
    val objects=parts.filter { it.large }
    init {
        val records=parts.associateBy { it.path }
        require(records.size==parts.size) { INVALID }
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
        for(p in parts) files.put(JSONArray().put(p.path).put(p.time).put(p.size).put(p.value))
        return JSONObject().put("schema",1).put("files",files).put("preferences",preferences)
            .toString().toByteArray().also { check(it.size<=LIMIT) { "Too much library information to save." } }
    }
    companion object {
        fun read(volume:LibraryVolume,name:String):LibraryIndex {
            val size=volume.files.getValue(name)
            require(size in 1..LIMIT.toLong()) { INVALID }
            val bytes=volume.read(name).use { it.prefix(size.toInt()+1) }
            require(bytes.size.toLong()==size && bytes.sha256()==name.substringAfterLast('-').removeSuffix(".bin")) { INVALID }
            val data=JSONObject(bytes.decodeToString())
            require(data.getInt("schema")==1) { INVALID }
            val rows=data.getJSONArray("files")
            return LibraryIndex(List(rows.length()) { i ->
                val row=rows.getJSONArray(i)
                Part(row.getString(0),row.getLong(1),row.getLong(2),row.getString(3))
            },data.getJSONObject("preferences"))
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
        if(restore) recover(checkNotNull(prior),merge)
        val local=inventory()
        val known=prior?.objects.orEmpty().associateBy { it.path }
        val data=LibraryIndex(local.map { (path,stamp) ->
            active()
            val (time,size)=stamp
            val file=File(root,path)
            val value=when {
                original.matches(path) -> JSONObject(File(file.parentFile,"item.json")
                    .inputStream().use { it.prefix(8193) }.decodeToString()).getString("digest")
                archive.matches(path) -> known[path]?.takeIf { it.time==time && it.size==size }?.value
                    ?: file.inputStream().use { transfer(it,null,size) { active() } }
                else -> {
                    require(size<=8192) { CHANGED }
                    Base64.getEncoder().encodeToString(file.readBytes())
                }
            }
            Part(path,time,size,value)
        },snapshot())
        val bytes=data.encode()
        val digest=bytes.sha256()
        val existing=known.values.mapTo(hashSetOf()) { it.name }
        for((i,part) in data.objects.withIndex()) {
            active()
            val length=part.size+header.size
            if(part.name in volume.files) {
                check(volume.files[part.name]==length) { INVALID }
                if(part.name !in existing) volume.read(part.name).use { verify(it,part) }
                continue
            }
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
        // Retire only objects identified by the immediately preceding index.
        // Leave unrelated files and interrupted work untouched.
        if(previous!=null && previous!=current) {
            val keep=data.objects.mapTo(hashSetOf()) { it.name }
            volume.remove(previous)
            for(name in existing-keep) volume.remove(name)
        }
        return LibraryResult(restore,data.objects.count { original.matches(it.path) },
            data.objects.count { archive.matches(it.path) },
            JSONArray(data.preferences.optJSONObject("workshop")?.optString("recipes","[]") ?: "[]").length())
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

    private fun recover(index:LibraryIndex,merge:(JSONObject)->Unit) {
        progress("Restoring your phone library…")
        val stage=File(root,".library-${UUID.randomUUID()}")
        check(stage.mkdir()) { "Free some space on this phone to restore the library." }
        try {
            // Validate containment, lengths, and all bytes before exposing any
            // restored media to the app. A failed transfer leaves the source.
            val local=inventory()
            val incoming=index.objects.filterNot { part ->
                if(part.path !in local) false else {
                    val file=File(root,part.path)
                    check(file.inputStream().use { transfer(it,null,part.size) { active() } }==part.value) {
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
                check(stage.usableSpace>part.size && stage.usableSpace-part.size>8L*1024*1024) {
                    "Free some space on this phone to restore the library."
                }
                volume.read(part.name).use { input ->
                    FileOutputStream(dest).use { out -> verify(input,part,out); out.fd.sync() }
                }
                check(dest.setLastModified(part.time))
            }
            for(part in index.parts) {
                if(part.large || part.path in local) continue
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
            merge(index.preferences)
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
