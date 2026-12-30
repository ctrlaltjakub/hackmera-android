package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.Archives
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.RestoreMedia
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModificationArchiveTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex(File("src/main/assets/legacy.json").readText())

    private fun drive()=TestDrive(folder.newFolder(),false).apply {
        root.resolve("DCIM").mkdir()
        root.resolve("hack.ini").writeText("film1 = saved")
    }

    @Test fun settingsAloneCanBeSavedFromAReadOnlyCard() {
        val d=drive()
        val card=inspect(d,releases)
        assertFalse(card.writable)
        val out=Archives.save(card,releases,folder.newFolder(),true){}
        assertEquals(1,out.count)
        ZipFile(out.file).use { zip ->
            assertEquals("film1 = saved",zip.getInputStream(zip.getEntry("hack.ini")).bufferedReader().use { it.readText() })
        }
        assertEquals("film1 = saved",d.root.resolve("hack.ini").readText())
    }

    @Test fun fullBackupsProtectOnlyKnownSupportFilesAndMediaImportIgnoresThem() {
        val d=drive()
        val photo="DCIM/PICT0001.jpg"
        val support=setOf("hack.ini","HACKKEYS.TXT","HackTime.txt","HACKEDGE.TXT","LASTFILM.DAT",
            "SENSOR.TXT","Support/MonoTab.bin")
        val unrelated=setOf("JH_5408202511041200_0852BD83.bin","JH_UNKNOWN.bin","HACK.INI.BAK",
            "DCIM/LASTFILM.DAT","Support/PRIVATE.BIN","PERSONAL.TXT")
        for(path in support+unrelated+photo) {
            val file=d.root.resolve(path)
            file.parentFile!!.mkdirs()
            file.writeText("Private test data for $path")
        }
        val card=inspect(d,releases)
        assertFalse(card.writable)
        assertEquals(support.map { it.uppercase() }.toSet(),ModificationEvidence.supportFiles)
        for(full in listOf(true,false)) {
            val out=Archives.save(card,releases,folder.newFolder(),full){}
            val files=if(full) support+photo else setOf(photo)
            assertEquals(files.size,out.count)
            ZipFile(out.file).use { zip ->
                val expected=if(full) files+"backup.json" else files
                assertEquals(expected,zip.entries().asSequence().map { it.name }.toSet())
                fun content(name:String)=zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
                val hashes=if(full) JSONObject(content("backup.json").decodeToString()).getJSONObject("sha256") else null
                if(full) assertEquals(files,hashes!!.keys().asSequence().toSet())
                for(path in files) {
                    val original=d.root.resolve(path).readBytes()
                    assertArrayEquals(original,content(path))
                    if(full) assertEquals(original.sha256(),hashes!!.getString(path))
                }
            }
            val library=Collection(folder.newFolder())
            assertEquals(1,RestoreMedia.zip(out.file,library){})
            assertEquals(photo,library.scan().single().file.path)
        }
        for(path in support+unrelated) assertEquals("Private test data for $path",d.root.resolve(path).readText())
    }

    @Test fun aSameSizeSettingsRewriteWithTheSameDatePreventsPublication() {
        val d=drive()
        val card=inspect(d,releases)
        val settings=d.root.resolve("hack.ini")
        val before=settings.lastModified()
        val output=folder.newFolder()
        var changed=false
        assertThrows(IllegalStateException::class.java) {
            Archives.save(card,releases,output,true) { progress ->
                if(!changed && progress>.5f) {
                    changed=true
                    settings.writeText("film1 = other")
                    assertTrue(settings.setLastModified(before))
                }
            }
        }
        assertTrue(changed)
        assertEquals("film1 = other",settings.readText())
        assertTrue(output.listFiles()!!.isEmpty())
    }
}
