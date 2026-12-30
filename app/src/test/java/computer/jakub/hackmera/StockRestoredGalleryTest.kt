package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.ui.GalleryIndex
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StockRestoredGalleryTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun previousModuleOnAStockCardLeavesSelectedImportsAndManagementAvailable()=runBlocking {
        val root=folder.newFolder()
        val cardDrive=TestDrive(root)
        val releases=ReleaseIndex(File("src/main/assets/legacy.json").readText())
        val history=RestoreHistory(folder.newFolder())
        val module=File("src/main/assets/hybrid/v008.arm").readBytes()
        fun put(name:String,bytes:ByteArray) {
            root.resolve(name).apply { parentFile!!.mkdirs();writeBytes(bytes) }
        }
        val config=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY).encode()
        put("HACK.BIN",module)
        put("HACKMERA.DAT",config)
        put("HMLINK.ID","Hackmera 12345678-9abc-4def-89ab-cdef12345678".toByteArray())
        put("HACKLOG.TXT",("Hackmera ${HybridKit.VERSION} v008 at 00100100\r\nLink 00000017.\r\nApplied config "+
            checksum(config,8).hex8()+".\r\nReady. Films 0. RAW support 1. Startup 0.\r\n").toByteArray())
        for(i in 0..1) put("HMST$i.DAT",ByteArray(28).apply {
            "HMS1".toByteArray().copyInto(this)
            config.copyInto(this,8,4,8)
            le().putInt(12,i+1)
            le().putInt(4,checksum(this,8))
        })
        put("RAWPAIR.TXT","PICT0048".toByteArray())
        put("HMVOL.TXT","volume".toByteArray())
        val rawAt=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        val raw=module.copyOfRange(rawAt,rawAt+740).copyOf(1_843_940)
        fun photo(i:Int)="PICT"+i.toString().padStart(4,'0')
        val ids=(1..48).filter { it !in listOf(8,38,47) }
        for(i in ids) put((if(i==1)"SPIDCIM/" else "DCIM/")+photo(i)+".JPG",ByteArray(4096){ i.toByte() })
        for(i in listOf(8,38,47)) put("DCIM/MOVI"+i.toString().padStart(4,'0')+".AVI",ByteArray(8192){ i.toByte() })
        for(i in ids.takeLast(24)) put("HMETA/"+photo(i)+".HMR",ByteArray(100).apply {
            "HMR1".toByteArray().copyInto(this)
            le().putInt(8,4096)
            this[18]=1
            this[97]=8
            le().putInt(4,checksum(this,8))
        })
        for(i in listOf(40,41,48)) put("RAW/"+photo(i)+".DNG",raw.copyOf().apply { this[lastIndex]=i.toByte() })
        fun inventory()=root.walk().filter { it.isFile }.associate { it.relativeTo(root).path to it.readBytes().sha256() }
        val initial=inventory()
        val stale=inspect(cardDrive,releases)
        assertNull(stale.problem)
        assertTrue(stale.installed)
        history.remember(stale)
        fun scan()=inspect(cardDrive,releases).let { it.copy(afterRestore=history.applies(it)) }
        val card=scan()
        assertTrue(card.afterRestore && !card.installed && card.writable)
        assertEquals(listOf(83,45,3,3),listOf(card.files.size,card.photos,card.raw,card.videos))
        val gallery=GallerySources({null},{_,_->}).items(card)
        val index=GalleryIndex(verifiedPairs(gallery))
        assertEquals(51,gallery.size)
        assertEquals(48,gallery.count { index.inCategory(it,null) })
        assertFalse(gallery.single { it.isInternal }.canDeleteOriginal)
        val selected=index.originals(gallery.filter { it.file.name in setOf("PICT0048.JPG","MOVI0047.AVI") })
        assertEquals(setOf("PICT0048.JPG","PICT0048.DNG","MOVI0047.AVI"),selected.map { it.file.name }.toSet())
        val library=Collection(folder.newFolder())
        assertEquals(3,library.importCard(selected).verified)
        val copies=library.scan()
        assertEquals(3,copies.size)
        copies.forEach { assertEquals(initial[it.file.path],it.local!!.readBytes().sha256()) }
        val archives=folder.newFolder()
        val full=Archives.save(card,releases,archives,true) {}
        val media=Archives.save(card,releases,archives,false) {}
        assertEquals(83,full.count)
        assertEquals(75,media.count)
        for(backup in listOf(full,media)) ZipFile(backup.file).use { zip ->
            if(backup.full) {
                val receipt=JSONObject(zip.getInputStream(zip.getEntry("backup.json")).bufferedReader().use { it.readText() })
                assertFalse(receipt.has("cameraSoftware"))
                assertEquals(HybridKit.VERSION,receipt.getString("cardModule"))
            }
            (if(backup.full) initial.keys else initial.keys.filter { it.contains('/') }).forEach { name ->
                assertEquals(initial[name],zip.getInputStream(zip.getEntry(name)).use { it.readBytes().sha256() })
            }
        }
        assertEquals(initial,inventory())
        val plan=library.planDeletion(card,selected,releases)
        assertEquals(3,plan.items.size)
        assertEquals(1,plan.records)
        val result=plan.execute()
        assertNull(result.failure)
        assertEquals(initial-selected.map { it.file.path }-"HMETA/PICT0048.HMR",inventory())
        val deleted=scan()
        assertTrue(deleted.afterRestore && !deleted.installed && deleted.writable)
        library.returnTo(deleted,copies,releases)
        assertEquals(initial,inventory())
        assertTrue(scan().afterRestore)
    }
}
