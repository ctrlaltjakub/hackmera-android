package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private const val RECEIPT_LIMIT = 32 * 1024 * 1024
private const val CHUNK = 1024 * 1024
private val digest = Regex("[0-9a-f]{64}")
private const val MAX_FILES=120_000
private val mediaFolders=setOf("DCIM","SPIDCIM","RAW","VIDEO","HMETA")

// Match the gallery's file types, including photos at a selected folder's
// root and camera subdirectories such as DCIM/100KODAK. The stricter rules
// for sending originals back to a camera are independent of private import.
private fun cardMedia(path:String):Boolean {
    require(path.length in 1..767) { "Invalid backup path." }
    val parts=path.split('/')
    parts.forEach { it.checkedName() }
    val entry=Entry(path,path,0,0)
    if(entry.privacyMarker || entry.rotationMarker) return true
    val top=entry.key.substringBefore('/')
    if(parts.size==2 && top=="HMETA" && entry.ext=="HMR") return true
    if(parts.size>1 && (parts.size>3 || top !in mediaFolders || top=="HMETA" && parts.size>2)) return false
    return entry.type!=null
}

private fun manifest(drive:Drive,file:Entry):JSONObject {
    require(!file.directory && file.size in -1L..RECEIPT_LIMIT.toLong()) { "Invalid backup record." }
    val limit=if(file.size<0) RECEIPT_LIMIT else file.size.toInt()
    return JSONObject(drive.read(file,limit).decodeToString())
}

/** Import into private storage first. Never apply settings or firmware when recovering media. */
object RestoreMedia {
    internal data class Report(val imported:Int,val emptyCount:Int,val example:String?,
                               val turns:Map<String,Int> = emptyMap()) {
        val summary:String get() {
            val count=if(imported==1) "Imported 1 original." else "Imported $imported originals."
            return when(emptyCount) {
                0 -> count
                1 -> "$count 1 file was empty ($example)."
                else -> "$count $emptyCount files were empty, including $example."
            }
        }
    }

    fun zip(file:File,library:Collection,progress:(Float)->Unit):Int = zipReport(file,library,progress).imported

    internal fun zipReport(file:File,library:Collection,progress:(Float)->Unit):Report = ZipFile(file).use { zip ->
        require(zip.size() in 1..(MAX_FILES+1)) { "Empty or oversized backup." }
        val paths=linkedMapOf<String,ZipEntry>()
        val seen=hashSetOf<String>()
        for(entry in zip.entries()) {
            val path=entry.name.removeSuffix("/")
            val keep=cardMedia(path)
            require(seen.add(path.uppercase(Locale.ROOT))) { "Duplicate backup path." }
            if(!entry.isDirectory && (keep || path.equals("backup.json",true))) paths[path]=entry
        }
        val files=paths.map { (name,item) ->
            Entry(name,name,item.size,item.time.coerceAtLeast(0))
        }
        val drive=object:ReadOnly() {
            override val id=file.name
            override fun children(folder: Entry?)=if(folder==null)files else emptyList()
            override fun open(file: Entry): InputStream = zip.getInputStream(paths.getValue(file.path))
        }
        val receipt=files.firstOrNull { it.key=="BACKUP.JSON" }?.let { manifest(drive,it) }
        val expected=receipt?.let {
            require(it.getInt("schema")==1 && it.getString("kind")=="card")
            it.getJSONObject("sha256")
        }
        val media=files.filter { it.key!="BACKUP.JSON" }
        expected?.keys()?.forEach { if(cardMedia(it)) require(it in paths) { "A file listed in the backup is missing." } }
        val source=receipt?.optString("source")?.takeIf { digest.matches(it) }
            ?: receipt?.optString("link")?.takeUnless { it.isBlank() || it=="null" }?.toByteArray()?.sha256()
        val block=ByteArray(128*1024)
        restore(drive,source,media,library,progress,expected) { entry,stream ->
            val crc=CRC32()
            var remaining=entry.size
            while(remaining>0) {
                val n=stream.read(block,0,minOf(remaining,block.size.toLong()).toInt())
                require(n>0)
                crc.update(block,0,n)
                remaining-=n
            }
            require(stream.read()==-1 && crc.value==paths.getValue(entry.path).crc) { "Damaged backup file · ${entry.name}" }
        }
    }

    /** Web full backups store one SHA-256 per MiB, a list of original sizes and a card identifier. */
    fun web(folder:Drive,library:Collection,progress:(Float)->Unit):Int = webReport(folder,library,progress).imported

    internal fun webReport(folder:Drive,library:Collection,progress:(Float)->Unit):Report {
        val root=folder.children()
        val record=root.singleOrNull { it.key=="BACKUP.JSON" }
            ?: error("Choose a dated backup folder with backup.json inside.")
        val receipt=manifest(folder,record)
        val source=receipt.getString("source")
        val chunks=receipt.getJSONObject("chunks")
        val entries=receipt.getJSONArray("files")
        require(entries.length()<=MAX_FILES && digest.matches(source))
        // Only walk checked components under the chosen folder. Use provider
        // entries, never a document token or filesystem path from the receipt.
        val dirs=mutableMapOf<String,Map<String,Entry>>()
        var scanned=0
        fun children(parent:String):Map<String,Entry> = dirs.getOrPut(parent) {
            val list=if(parent.isEmpty()) root else {
                val dir=children(parent.substringBeforeLast('/',""))[parent.uppercase(Locale.ROOT)]
                require(dir!=null && dir.directory && dir.path==parent) { "Missing backup folder · $parent" }
                folder.children(dir)
            }
            require(list.size<=MAX_FILES+1-scanned) { "Too many backup files." }
            scanned+=list.size
            list.associateBy { it.key }.also { require(it.size==list.size) { "Duplicate backup path." } }
        }
        val listed=buildList {
            for(i in 0 until entries.length()) {
                val row=entries.getJSONArray(i)
                val path=row.getString(0)
                if(!cardMedia(path)) continue
                val item=children(path.substringBeforeLast('/',""))[path.uppercase(Locale.ROOT)]
                require(item!=null && item.path==path && !item.directory && item.size==row.getLong(1)) {
                    "Missing or incomplete backup file · $path"
                }
                add(item)
            }
        }
        val block=ByteArray(CHUNK)
        return restore(folder,source,listed,library,progress) { item,stream ->
            val digests=chunks.getJSONArray(item.path)
            require(digests.length()==((item.size+CHUNK-1)/CHUNK).toInt())
            val data=DataInputStream(stream)
            var remaining=item.size
            for(i in 0 until digests.length()) {
                val count=minOf(remaining,CHUNK.toLong()).toInt()
                data.readFully(block,0,count)
                val hash=MessageDigest.getInstance("SHA-256").apply { update(block,0,count) }.digest().hex()
                require(hash==digests.getString(i)) { "Backup has changed · ${item.name}" }
                remaining-=count
            }
            require(data.read()==-1)
        }
    }

    // Media-only ZIPs have no card identity. Use the already verified file
    // hashes in path order, independent of temporary names and ZIP ordering.
    private fun archiveSource(checked:Map<String,String>,index:Map<String,Entry>):String {
        val hash=MessageDigest.getInstance("SHA-256")
        for(key in checked.keys.sorted()) {
            // An edit alone must not create another copy of an existing original.
            if(index.getValue(key).rotationMarker) continue
            hash.update(key.toByteArray())
            hash.update(0.toByte())
            hash.update(checked.getValue(key).toByteArray())
        }
        return hash.digest().hex()
    }

    private fun restore(drive:Drive,source:String?,files:List<Entry>,library:Collection,progress:(Float)->Unit,
                        expected:JSONObject?=null,verify:(Entry,InputStream)->Unit):Report {
        require(files.size in 1..MAX_FILES && files.all { !it.directory && it.size in 0L..0xffffffffL }) { "No complete camera media in this backup." }
        val index=files.associateBy { it.key }
        require(index.size==files.size) { "Duplicate media in backup." }
        val needed=files.sumOf { it.size }
        if(needed>0) library.checkSpace(needed)
        val card=Card(drive,index,null,"",null,null,"Archive",null,null)
        require(card.media.isNotEmpty()) { "No camera photos or videos in this backup." }
        // Keep even empty files in the integrity checks and archive identity.
        // A missing file, or a zero-byte replacement for real data, still fails.
        val checked=hashMapOf<String,String>()
        for((i,entry) in files.withIndex()) {
            progress(.5f*i/files.size)
            val hash=MessageDigest.getInstance("SHA-256")
            java.security.DigestInputStream(drive.open(entry),hash).use { verify(entry,it) }
            val actual=hash.digest().hex()
            require(expected==null || actual==expected.optString(entry.path)) { "Damaged backup file · ${entry.name}" }
            checked[entry.key]=actual
        }
        val origin=source ?: archiveSource(checked,index)
        val items=card.media.filter { it.size>0 }.map { card.mediaItem(it,origin) }
        val empty=files.filter { it.size==0L && !it.rotationMarker }
        val report=Report(items.size,empty.size,empty.firstOrNull()?.name?.take(64))
        require(items.isNotEmpty()) { "${report.summary} No photo or video data could be recovered." }
        val candidates=files.asSequence().filter { it.rotationMarker && it.size==52L }.map { it.base }.toHashSet()
        val imported=mutableListOf<Item>()
        val marked=mutableListOf<Pair<Item,Int>>()
        for((i,item) in items.withIndex()) {
            progress(.5f+.5f*i/items.size)
            try {
                val turn=card.archivedTurn(item.file,checked)
                val saved=library.import(item,checked.getValue(item.file.key),item.record?.let { checked.getValue(it.key) })
                if(candidates.isNotEmpty() && saved.file.base in candidates) imported+=saved
                if(turn!=null && turn.digest==saved.digest) {
                    val jpeg=saved.open().use { it.prefix(turn.size.toInt()) }
                    if(turn==CardTurn.from(jpeg,turn.angle)) marked+=saved to turn.angle
                }
            } catch(e:Exception) {
                // Earlier verified items survive a later transfer failure.
                if(e is java.util.concurrent.CancellationException || i==0 && report.emptyCount==0) throw e
                throw IllegalStateException("${report.copy(imported=i).summary} " +
                    "Stopped at ${item.file.name.take(64)}. The backup is unchanged.",e)
            }
        }
        if(marked.isEmpty()) return report
        val pairs=verifiedPairs(imported)
        val turns=mutableMapOf<String,Int>()
        val conflicts=mutableSetOf<String>()
        for((photo,angle) in marked) {
            // Only independent capture evidence can extend a JPEG edit to RAW.
            for(key in listOfNotNull(photo.rotationKey,pairs[photo.key]?.rotationKey)) {
                val previous=turns.put(key,angle)
                if(previous!=null && previous!=angle) conflicts+=key
            }
        }
        return report.copy(turns=turns-conflicts)
    }

    private abstract class ReadOnly:Drive {
        final override val canWrite=false
        override fun create(folder:Entry?,name:String,directory:Boolean):Entry=error("Read only")
        override fun rename(file:Entry,name:String):Entry=error("Read only")
        override fun delete(file:Entry):Unit=error("Read only")
        override fun writeNew(file:Entry,write:(OutputStream)->Unit):Unit=error("Read only")
    }
}
