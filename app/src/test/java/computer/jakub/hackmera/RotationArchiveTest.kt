package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class RotationArchiveTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex(File("src/main/assets/legacy.json").readText())
    private val photo="DCIM/PICT0001.jpg"
    private val marker="HMETA/PICT0001.ROT"
    private val recipe="Hackmera2/800/01/"+" ".repeat(19)+"/"+"0".repeat(112)
    private fun ByteArray.putText(at:Int,value:String) { value.toByteArray().copyInto(this,at) }
    private val jpeg=ByteArray(2300).apply {
        putText(6,"Exif\u0000\u0000")
        putText(187,"Hackmera")
        putText(236,recipe)
        putText(396,"1".repeat(32))
        putText(204,"2026:01:01 00:00:00")
    }
    private fun raw(id:String)=ByteArray(1_844_224).apply {
        putText(0,"II*\u0000")
        putText(404,"Hackmera")
        putText(512,recipe)
        putText(832,id.repeat(32))
        putText(432,"2026:01:01 00:00:00")
    }
    private val turn=CardTurn.from(jpeg,3)
    private fun drive(vararg files:Pair<String,ByteArray>):TestDrive {
        val root=folder.newFolder()
        for((name,bytes) in files) root.resolve(name).apply { parentFile!!.mkdirs();writeBytes(bytes) }
        return TestDrive(root)
    }
    private fun archive(d:Drive,full:Boolean)=Archives.save(inspect(d,releases),releases,folder.newFolder(),full){}.file
    private fun zip(vararg files:Pair<String,ByteArray>):File=folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { out ->
            for((path,bytes) in files) {
                out.putNextEntry(ZipEntry(path))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    @Test fun bothBackupsRestoreEditsOnlyToVerifiedExposurePartners() {
        for(id in listOf("1","2")) {
            val negative=raw(id)
            val d=drive(photo to jpeg,"RAW/PICT0001.DNG" to negative,marker to turn.bytes())
            for(full in listOf(true,false)) {
                val file=archive(d,full)
                ZipFile(file).use { z ->
                    assertArrayEquals(turn.bytes(),z.getInputStream(z.getEntry(marker)).use { it.readBytes() })
                    if(full) {
                        val receipt=z.getInputStream(z.getEntry("backup.json")).use { JSONObject(it.reader().readText()) }
                        assertEquals(turn.bytes().sha256(),receipt.getJSONObject("sha256").getString(marker))
                    }
                }
                val library=Collection(folder.newFolder())
                val report=RestoreMedia.zipReport(file,library){}
                assertEquals(2,report.imported)
                val expected=mutableMapOf("original:${jpeg.sha256()}" to 3)
                if(id=="1") expected["original:${negative.sha256()}"]=3
                assertEquals(expected,report.turns)
                assertEquals(setOf(jpeg.sha256(),negative.sha256()),library.scan().map { it.digest }.toSet())
            }
        }
    }

    @Test fun staleCorruptAndUnrelatedMarkersDoNotEscapeOrEditAPhoto() {
        val invalid=listOf(
            turn.bytes().copyOf(51),turn.bytes().apply { this[6]=(this[6].toInt() xor 1).toByte() },
            turn.copy(size=jpeg.size+1L).bytes(),turn.copy(check=turn.check xor 1).bytes(),
            turn.copy(digest="0".repeat(64)).bytes(),
            CardTurn.from(jpeg.copyOf().apply { this[50]=17 },1).bytes()
        )
        val library=Collection(folder.newFolder())
        val entries=listOf(photo to jpeg,"HMETA/PICT9999.ROT" to turn.bytes(),"HMETA/OTHER.ROT" to turn.bytes())
        for(bytes in invalid) {
            val files=(entries+(marker to bytes)).toTypedArray()
            val d=drive(*files)
            for(full in listOf(true,false)) ZipFile(archive(d,full)).use { z ->
                assertFalse(z.entries().asSequence().any { it.name.endsWith(".ROT") })
            }
            assertTrue(RestoreMedia.zipReport(zip(*files),library){}.turns.isEmpty())
        }
        assertEquals(jpeg.sha256(),library.scan().single().digest)
    }

    @Test fun importingAnotherTurnForSameMediaDoesNotDuplicateOriginalsOrGuessBetweenConflictingEdits() {
        val library=Collection(folder.newFolder())
        assertTrue(RestoreMedia.zipReport(zip(photo to jpeg),library){}.turns.isEmpty())
        for(angle in 0..3) {
            val file=zip(photo to jpeg,marker to turn.copy(angle=angle).bytes())
            assertEquals(mapOf("original:${jpeg.sha256()}" to angle),RestoreMedia.zipReport(file,library){}.turns)
        }
        assertEquals(1,library.scan().size)
        val conflict=zip(photo to jpeg,marker to turn.bytes(),"DCIM/PICT0002.JPG" to jpeg,
            "HMETA/PICT0002.ROT" to turn.copy(angle=1).bytes())
        assertTrue(RestoreMedia.zipReport(conflict,library){}.turns.isEmpty())
    }

    @Test fun missingOrReplacedMarkerInFullBackupFailsBeforeWriting() {
        val hashes=JSONObject().put(photo,jpeg.sha256()).put(marker,turn.bytes().sha256())
        val receipt=JSONObject().put("schema",1).put("kind","card").put("sha256",hashes)
        val manifest="backup.json" to receipt.toString().toByteArray()
        val library=Collection(folder.newFolder())
        for(file in listOf(zip(photo to jpeg,manifest),zip(photo to jpeg,manifest,marker to turn.copy(angle=2).bytes()))) {
            assertThrows(IllegalArgumentException::class.java) { RestoreMedia.zipReport(file,library){} }
            assertTrue(library.scan().isEmpty())
        }
    }

    @Test fun changedMarkerWithSameSizeAndTimestampIsRejectedOnBackupAndFolderRestore() {
        val d=drive(photo to jpeg,marker to turn.bytes())
        val paths=JSONArray()
        val chunks=JSONObject()
        for((path,data) in listOf(photo to jpeg,marker to turn.bytes())) {
            paths.put(JSONArray(listOf(path,data.size)))
            chunks.put(path,JSONArray().put(data.sha256()))
        }
        d.root.resolve("backup.json").writeText(JSONObject().put("source","c".repeat(64))
            .put("files",paths).put("chunks",chunks).toString())
        val library=Collection(folder.newFolder())
        assertEquals(mapOf("original:${jpeg.sha256()}" to 3),RestoreMedia.webReport(d,library){}.turns)
        fun changed()=object:Drive by d {
            var reads=0
            override fun open(file:Entry):InputStream = if(file.path==marker && ++reads==2)
                turn.copy(angle=1).bytes().inputStream() else d.open(file)
        }
        for(full in listOf(true,false)) assertThrows(IllegalStateException::class.java) { archive(changed(),full) }
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.webReport(changed(),library){} }
    }
}
