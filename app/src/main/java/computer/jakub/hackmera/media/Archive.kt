package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.*

internal fun transfer(
    source: InputStream, target: OutputStream?, size: Long, progress: (Long) -> Unit = {}
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128*1024)
    var count=0L
    while(true) {
        val n=source.read(buffer)
        if(n<0) break
        check(n>0 && count+n<=size) { "A file changed during the transfer." }
        digest.update(buffer,0,n)
        target?.write(buffer,0,n)
        count+=n
        progress(n.toLong())
    }
    check(count==size) { "The drive disconnected or returned an incomplete file." }
    return digest.digest().hex()
}

data class Backup(val file: File, val count: Int, val total: Long, val full: Boolean)

// A reused picture number identifies a possible marker only. Callers must
// compare the result with CardTurn.from() on the JPEG they actually copied.
internal fun Card.archivedTurn(photo:Entry,checked:Map<String,String>?=null):CardTurn? {
    if(photo.type!=MediaType.PHOTO || photo.key!="DCIM/${photo.base}.JPG") return null
    val marker=index["HMETA/${photo.base}.ROT"] ?: return null
    if(!marker.rotationMarker || marker.size!=52L) return null
    val bytes=drive.read(marker,52)
    require(checked==null || checked[marker.key]==bytes.sha256()) { "Backup has changed · ${marker.name}" }
    return CardTurn.parse(bytes)?.takeIf { it.size==photo.size }
}

object Archives {
    private val extras = setOf("HACK.BIN","HACKLOG.TXT","HACKMERA.DAT","HMLINK.ID","HMST0.DAT","HMST1.DAT","HMINTRO.DAT",
        "HMVOL.TXT","RAWPAIR.TXT")+NativeSettings.names+ModificationEvidence.supportFiles
    private fun files(card: Card,full: Boolean):List<Entry> {
        if(full) return card.files.filter {
            it.type!=null || it.key in extras || it.privacyMarker || it.rotationMarker && it.size==52L ||
                it.key.startsWith("HMETA/") && it.ext=="HMR"
        }.sortedBy { it.key }
        // On the hybrid camera the 100-byte settings record is part of the
        // photograph. Without it a restored JPEG cannot verify its RAW partner.
        return buildList {
            addAll(card.files.filter { it.privacyMarker || it.rotationMarker && it.size==52L })
            for(f in card.media) {
                add(f)
                if(f.size>0 && f.type==MediaType.PHOTO) card.mediaItem(f,"").record?.let { add(it) }
            }
        }.sortedBy { it.key }
    }

    // Write inside the private archive directory so the phone can never back up to the camera itself.
    fun save(card: Card, releases: ReleaseIndex, folder: File, full: Boolean, progress: (Float) -> Unit): Backup {
        val src = files(card,full)
        require(src.any { !it.rotationMarker }) { "There are no files to back up." }
        require(src.all { it.size>=0 }) { "The card didn't report all file sizes. Try reconnecting it." }
        val sum = src.sumOf { it.size }
        check(folder.mkdirs() || folder.isDirectory)
        require(folder.usableSpace > sum + src.size*1024L + 16L*1024*1024) { "Free some space on this phone first." }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss",Locale.ROOT).format(Date())
        val prefix = if (full) "Hackmera-card-" else "Hackmera-media-"
        val file = File(folder,prefix+stamp+".zip")
        require(!file.exists()) { "A backup with this name exists. Please try again in a second." }
        val pending = File.createTempFile("saving-",".part",folder)
        var transferred = 0L
        var last=-1
        val advance: (Long) -> Unit = {
            transferred+=it
            val pct=(transferred*1000/(sum*2).coerceAtLeast(1)).toInt()
            if (pct!=last) { progress((pct/1000f).coerceAtMost(0.999f)); last=pct }
        }
        try {
            val included=ArrayList<Entry>(src.size)
            val hashes=JSONObject()
            // DCIM sorts before HMETA. Retain the tiny verified markers,
            // never a second copy of the photos or a second USB photo read.
            val turns=mutableMapOf<String,CardTurn>()
            val receipt=JSONObject().put("schema",1).put("kind","card").put("sha256",hashes)
                .put("source",(card.link?:card.drive.id).toByteArray().sha256()).put("link",card.link).put("created",System.currentTimeMillis())
                // A restored Kodak camera can still carry the previous module.
                .put("cameraSoftware",card.software?.version?.takeUnless { card.afterRestore })
                .put("cardModule",card.software?.version?.takeIf { card.afterRestore })
            FileOutputStream(pending).use { output ->
                ZipOutputStream(BufferedOutputStream(output,256*1024)).use { zip ->
                    zip.setLevel(Deflater.NO_COMPRESSION)
                    for(f in src) {
                        f.path.split('/').forEach { it.checkedName() }
                        val turn=card.archivedTurn(f)
                        val stream=if(turn!=null) {
                            // CardTurn.parse caps the matching JPEG at 16 MiB.
                            val jpeg=card.drive.open(f).use { input ->
                                input.prefix(turn.size.toInt()).also {
                                    check(it.size.toLong()==f.size && input.read()==-1) { "A photo changed during backup." }
                                }
                            }
                            if(turn==CardTurn.from(jpeg,turn.angle)) turns[f.base]=turn
                            jpeg.inputStream()
                        } else if(f.rotationMarker) {
                            val verified=turns.remove(f.base)
                            if(verified==null) {
                                advance(f.size*2)
                                continue
                            }
                            verified.bytes().inputStream()
                        } else if(!full && f.ext=="HMR") {
                            val bytes=card.drive.read(f,100)
                            val owner=card.index.getValue("DCIM/${f.base}.JPG")
                            if(Capture.fromRecord(bytes,owner.size)==null) {
                                // Save the original photo even if its metadata is damaged.
                                advance(f.size*2)
                                continue
                            }
                            bytes.inputStream()
                        } else null
                        included.add(f)
                        zip.putNextEntry(ZipEntry(f.path).apply { if (f.modified>0) time=f.modified })
                        val hash=(stream ?: card.drive.open(f)).use { transfer(it,zip,f.size,advance) }
                        hashes.put(f.path,hash)
                        zip.closeEntry()
                    }
                    if(full) {
                        zip.putNextEntry(ZipEntry("backup.json"))
                        zip.write(receipt.toString().toByteArray())
                        zip.closeEntry()
                    }
                    zip.finish()
                    zip.flush()
                    output.fd.sync()
                }
            }
            ZipFile(pending).use { zip ->
                require(zip.size()==included.size+(if (full) 1 else 0))
                for(f in included) {
                    val entry = requireNotNull(zip.getEntry(f.path))
                    check(entry.size==f.size)
                    val hash=zip.getInputStream(entry).use { transfer(it,null,f.size,advance) }
                    check(hash==hashes.getString(f.path)) { "Verification failed for ${f.name}." }
                }
                if(full) check(zip.getInputStream(zip.getEntry("backup.json")).use {
                    it.readBytes().contentEquals(receipt.toString().toByteArray())
                })
            }
            val after=inspect(card.drive,releases)
            check(src==files(after,full) && card.link==after.link && card.config==after.config) {
                "The card changed before verification. Please try again."
            }
            // Settings and rotation markers can change in place without a
            // size or timestamp change. Recheck their bytes before publishing.
            for(f in included) if(f.rotationMarker || full && f.key in ModificationEvidence.supportFiles) {
                val current=card.drive.open(f).use { transfer(it,null,f.size) }
                check(current==hashes.getString(f.path)) { "The card changed before verification. Please try again." }
            }
            progress(.999f)
            check(!file.exists() && pending.renameTo(file)) { "Couldn't finish saving the backup." }
            return Backup(file,included.size,included.sumOf { it.size },full)
        } finally {
            pending.delete()
        }
    }
}
