package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.zip.ZipFile

internal class TestDrive(val root:File, override val canWrite:Boolean=true): Drive {
    override val id="lab"
    var damageStaging=false
    var failRename=false
    var replaces=false
    private fun entry(f:File) = Entry(f.relativeTo(root).invariantSeparatorsPath,f.absolutePath,
        if(f.isDirectory) 0 else f.length(),f.lastModified(),f.isDirectory)
    override fun children(folder:Entry?)=(folder?.let { File(it.token) }?:root).listFiles()!!.map(::entry)
    override fun open(file: Entry):InputStream = File(file.token).inputStream()
    override fun create(folder:Entry?,name:String,directory:Boolean):Entry {
        check(canWrite)
        val f=File(folder?.let {File(it.token)} ?:root,name.checkedName())
        check(if(directory)f.mkdir() else f.createNewFile())
        return entry(f)
    }
    override fun delete(file:Entry) {
        check(canWrite && !file.directory && File(file.token).delete())
    }
    override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
        check(canWrite && file.size==0L)
        File(file.token).outputStream().use(write)
        if(damageStaging && file.name=="HMPEND.TMP")File(file.token).writeBytes(byteArrayOf(1))
    }
    override fun rename(file:Entry,name:String):Entry {
        check(canWrite)
        if(failRename && file.name=="HMPEND.TMP")error("Test interruption")
        val src=File(file.token)
        val dest=File(src.parentFile,name)
        check(!dest.exists() && src.renameTo(dest))
        return entry(dest)
    }
}

class TransferTest {
    @get:Rule val folder=TemporaryFolder()
    private val module=ByteArray(65536){(it*19).toByte()}
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"${module.sha256()}","previous":{}},"v012":{"version":"2","sha256":"other","previous":{}}}""")
    private val config=CardFormat(listOf(Simulation.example()),Preferences(),BuildFamily.EARLY)
    private fun drive(hack:Boolean=true):TestDrive {
        val root=folder.newFolder()
        File(root,"DCIM").mkdir()
        File(root,"DCIM/PICT0001.jpg").writeBytes(ByteArray(1024){ it.toByte() })
        File(root,"DCIM/MOVI0002.avi").writeBytes(ByteArray(1_500_000){ 5 })
        File(root,"RAW").mkdir()
        File(root,"RAW/PICT0001.DNG").writeBytes(ByteArray(1000){ 7 })
        if(hack) {
            File(root,"HACKMERA.DAT").writeBytes(config.encode())
            File(root,"HACK.BIN").writeBytes(module)
            File(root,"HACKLOG.TXT").writeText("Hackmera 1 v008 at 00100100\r\nApplied config "+
                checksum(config.encode(),8).hex8()+".\r\nReady. Films 1. RAW support 1.\r\n")
        }
        return TestDrive(root)
    }
    @Test fun remainingShotsIgnoreTruncatedFilesAndAccountForCardAllocation() {
        val drive=drive()
        val free=10L*1024*1024
        val initial=inspect(drive,releases).copy(freeBytes=free)
        assertNull(initial.shotsLeft)
        File(drive.root,"DCIM/PICT0002.jpg").writeBytes(ByteArray(100000))
        File(drive.root,"HACKLOG.TXT").appendText("Volume 953856 clusters of 32768 bytes.\r\n")
        val verified=inspect(drive,releases).copy(freeBytes=free)
        assertEquals(64L,verified.shotsLeft)
        assertFalse(verified.shotsIncludeRaw)
        val raw=config.copy(settings=config.settings.copy(raw=true))
        assertEquals(5L,verified.copy(config=raw).shotsLeft)
        assertEquals("about 64 more shots (JPEG)",verified.shotEstimate(false))
        assertEquals("about 5 more shots (JPEG + RAW)",verified.copy(config=raw).shotEstimate(false))
        assertEquals("about 64 more shots (JPEG)",verified.copy(config=raw).shotEstimate(true))
        assertNull(verified.copy(freeBytes=null).shotEstimate(true))
        assertTrue(verified.copy(config=raw).shotsIncludeRaw)
        assertFalse(verified.copy(config=raw,afterRestore=true).shotsIncludeRaw)
        assertNull(verified.copy(freeBytes=null).shotsLeft)
    }

    @Test fun physicalCardInventoryWithoutWriteAccess() {
        val path=System.getenv("HACKMERA_TEST_CARD") ?: return
        val index=ReleaseIndex(File("src/main/assets/legacy.json").readText())
        val c=inspect(TestDrive(File(path),false),index)
        assertTrue(c.installed)
        assertFalse(c.writable)
        assertTrue(c.applied==true)
        val raws=c.items().filter {it.type==MediaType.RAW}
        assertTrue(raws.isNotEmpty())
        for(raw in raws) {
            val decoded=raw.open().use { Raw.decode(it.readBytes()) }
            assertEquals(1152000,decoded.packed.size)
            assertNotNull(decoded.capture)
        }
        val pairs=verifiedPairs(c.items())
        val photos=c.items().filter { it.type==MediaType.PHOTO }
        for(photo in photos) {
            if(photo.record!=null && photo.shot()==null) assertFalse(photo.key in pairs)
            if(photo.shot()?.withRaw==true && raws.any { it.group==photo.group }) assertNotNull(pairs[photo.key])
        }
        println("Matched ${pairs.size/2} pairs from ${raws.size} RAW candidates")
        val avi=c.media.first { it.ext=="AVI" }
        RandomAccessFile(avi.token,"r").use { file ->
            val idx=Avi.read(file)
            assertTrue(idx.frames.isNotEmpty() && idx.audio.isNotEmpty())
            for(frame in idx.frames.distinct()) assertEquals(0xff.toByte(),file.bytes(frame)[0])
            println("Indexed ${idx.frames.size} frames, ${idx.audio.size} PCM packets and ${raws.size} RAW photos locally.")
        }
    }

    @Test fun syncPreservesTheModuleAndWaitsForStartup() {
        val drive=drive()
        val card=inspect(drive,releases)
        assertTrue(card.installed && card.applied==true)
        val next=SettingsSync(releases).save(card,emptyList(),Preferences(raw=true))
        assertTrue(next.installed)
        assertFalse(next.applied!!)
        assertTrue(next.config!!.settings.raw)
        assertTrue(next.config!!.films.isEmpty())
        assertArrayEquals(module,File(drive.root,"HACK.BIN").readBytes())
        assertNull(drive.lookup(null,"HMPREV.TMP"))
        assertThrows(IllegalStateException::class.java){ SettingsSync(releases).save(card,emptyList(),Preferences()) }
    }
    @Test fun firstSettingsSyncKeepsRotationKeysAndOriginalPrivateAndPublicCopies() {
        val drive=drive()
        val before=inspect(drive,releases)
        assertNull(before.link)
        val store=mutableMapOf<String,Set<String>>()
        fun sources()=GallerySources(store::get) { key,items -> store[key]=items }
        val library=Collection(folder.newFolder())
        val initial=sources().items(before).associateBy { it.file.key }
        val copies=initial.mapValues { (_,item) -> library.import(item) }
        val photo=copies.getValue("DCIM/PICT0001.JPG")
        val receipt=File(photo.local!!.parentFile,"public-1")
        receipt.writeText("previous published copy")
        val after=SettingsSync(releases).save(before,emptyList(),Preferences(raw=true))
        assertNotNull(after.link)
        assertNotEquals(initial.values.first().source,after.items().first().source)
        sources().firstLink(before,after)
        // Recreate the resolver and reopen the same drive, as after restarting.
        val next=sources().items(inspect(TestDrive(drive.root),releases))
        for(item in next) {
            val prior=initial.getValue(item.file.key)
            assertEquals(prior.rotationKey,item.rotationKey)
            assertEquals(copies.getValue(item.file.key).local,library.import(item).local)
        }
        assertEquals(3,library.scan().size)
        assertEquals("previous published copy",receipt.readText())

        // Even a replacement with an identical listing must be read and
        // hashed again before the app can reuse an existing phone copy.
        val path=File(drive.root,"DCIM/PICT0001.jpg")
        path.writeBytes(ByteArray(photo.file.size.toInt()){ 9 })
        assertTrue(path.setLastModified(photo.file.modified))
        val replacement=sources().items(inspect(drive,releases)).single { it.type==MediaType.PHOTO }
        assertNotEquals(photo.local,library.import(replacement).local)
        assertEquals(4,library.scan().size)
    }

    @Test fun firstLinkDoesNotAdoptChangedEntriesNewCapturesOrAnotherDrive() {
        val original=drive()
        val before=inspect(original,releases)
        val old=before.items().first().source
        val store=mutableMapOf<String,Set<String>>()
        val sources=GallerySources(store::get) { key,items -> store[key]=items }
        val after=SettingsSync(releases).save(before,emptyList(),Preferences(raw=true))
        val marker=after.items().first().source
        sources.firstLink(before,after.copy(drive=TestDrive(original.root)))
        assertTrue(store.isEmpty())
        val raw=File(original.root,"RAW/PICT0001.DNG")
        raw.appendBytes(byteArrayOf(1))
        val linked=inspect(original,releases)
        sources.firstLink(before,linked)
        val photo=File(original.root,"DCIM/PICT0001.jpg")
        assertTrue(photo.setLastModified(photo.lastModified()+60000))
        File(original.root,"DCIM/PICT0002.jpg").writeBytes(photo.readBytes())
        val refreshed=inspect(original,releases)
        sources.firstLink(linked,refreshed)
        val items=sources.items(refreshed)
        assertEquals(old,items.single { it.type==MediaType.VIDEO }.source)
        assertTrue(items.filter { it.type!=MediaType.VIDEO }.all { it.source==marker })
        val other=object:Drive by original { override val id="different drive" }
        assertTrue(sources.items(linked.copy(drive=other)).all { it.source==marker })
        val another=linked.copy(link="Hackmera 12345678-1234-4234-8234-123456789abc")
        assertEquals(another.items(),sources.items(another))
    }

    @Test fun blankCameraNamesNeverTouchTheCard() {
        val drive=drive()
        val card=inspect(drive,releases)
        val sync=SettingsSync(releases)
        for(name in listOf("\u0301","\u0301"+" ".repeat(19)+"A")) {
            // Previous phone libraries remain readable so the user can rename the simulation.
            val imported=Simulation.fromJson(Simulation(name).json())
            assertTrue(imported.cameraName.isBlank())
            val error=assertThrows(IllegalArgumentException::class.java) {
                sync.save(card,listOf(imported),Preferences(raw=true))
            }
            assertEquals(BLANK_CAMERA_LABEL,error.message)
            assertEquals(card.index,inspect(drive,releases).index)
            assertArrayEquals(config.encode(),File(drive.root,"HACKMERA.DAT").readBytes())
        }
        val choices=listOf(Simulation("\u0301",enabled=false),Simulation("Été"))
        val next=sync.save(card,choices,Preferences(raw=true))
        assertEquals("ETE",next.config!!.films.single().name)
    }

    @Test fun unreadableSettingsFailBeforeCreatingAnyCardFiles() {
        val drive=drive()
        val card=inspect(drive,releases)
        val values=neutral.toMutableList()
        val film=Simulation("Bright",values=values)
        // Simulate a bad output independently of the camera-name check.
        values[0]=dials[0].max+1
        assertThrows(IllegalArgumentException::class.java) {
            SettingsSync(releases).save(card,listOf(film),Preferences())
        }
        assertEquals(card.index,inspect(drive,releases).index)
        assertArrayEquals(config.encode(),File(drive.root,"HACKMERA.DAT").readBytes())
    }

    @Test fun noPartialSettingsOrMixedInstallers() {
        for(mode in 0..3) {
            val drive=drive()
            val snapshot=inspect(drive,releases)
            when(mode) {
                0->drive.damageStaging=true
                1->drive.failRename=true
                2->File(drive.root,"JH_FUTURE.bin").writeText("unknown")
                3->File(drive.root,"HACK.BIN").writeBytes(ByteArray(65536))
            }
            assertTrue(runCatching { SettingsSync(releases).save(snapshot,emptyList(),Preferences()) }.isFailure)
            assertArrayEquals(config.encode(),File(drive.root,"HACKMERA.DAT").readBytes())
            assertFalse(inspect(drive,releases).writable)
        }
    }

    @Test fun staleModificationFilesBlockChangesButAllowBackup() {
        val d=drive()
        val before=inspect(d,releases)
        assertEquals(before.software,before.modifications.hackmera)
        val support=File(d.root,"Support").apply { mkdir() }
        File(support,"sample.jpg").writeText("unrelated")
        val marker=File(support,"MonoTab.bin").apply { writeText("old") }
        val mixed=inspect(d,releases)
        assertEquals(before.media,mixed.media)
        assertEquals(before.software,mixed.modifications.hackmera)
        assertEquals(listOf("SUPPORT/MONOTAB.BIN"),mixed.modifications.otherTraces)
        assertTrue(mixed.problem!!.contains("MONOTAB.BIN"))
        assertFalse(mixed.installed)
        assertFalse(mixed.writable)
        assertThrows(IllegalStateException::class.java) {
            SettingsSync(releases).save(before,emptyList(),Preferences())
        }
        assertNull(d.lookup(null,"HMLINK.ID"))
        assertArrayEquals(config.encode(),File(d.root,"HACKMERA.DAT").readBytes())
        val backup=Archives.save(mixed,releases,folder.newFolder(),false){}
        assertEquals(before.media.size,backup.count)
        assertEquals("old",marker.readText())
    }

    @Test fun unrecognizedCardsWithOtherFilesRemainReadable() {
        val d=drive(false)
        File(d.root,"hack.ini").writeText("left over")
        val card=inspect(d,releases)
        assertFalse(card.writable)
        assertNull(card.modifications.hackmera)
        assertFalse(card.modifications.unknownModule)
        assertEquals(listOf("HACK.INI"),card.modifications.otherTraces)
        assertEquals(3,card.media.size)
    }

    @Test fun mediaBackupRetainsVerifiedFilmRecipeAndAllowsReturningARealDngPair() {
        val source=drive(false)
        val jpg="DCIM/PICT0001.jpg"
        val raw="RAW/PICT0001.DNG"
        val hmr="HMETA/PICT0001.HMR"
        // Use the header generated by hybrid/firmware/tools/dng_header.py
        // inside our shipped module, with a blank 1280 × 720 sensor plane.
        val module=File("src/main/assets/hybrid/v008.arm").readBytes()
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        assertTrue(at>=0)
        val negative=module.copyOfRange(at,at+740).copyOf(1_843_940)
        assertEquals(0,Raw.decode(negative).capture?.mode)
        source.root.resolve(raw).writeBytes(negative)
        val receipt=ByteArray(100)
        java.nio.ByteBuffer.wrap(receipt).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,source.root.resolve(jpg).length().toInt())
            put(18,1)
            put(97,8)
            putInt(4,checksum(receipt,8))
        }
        source.root.resolve("HMETA").mkdir()
        source.root.resolve(hmr).writeBytes(receipt)
        source.root.resolve("HMETA/PICT0002.HMR").writeBytes(receipt)
        source.root.resolve("DCIM/PICT0003.JPG").writeBytes(ByteArray(1024))
        source.root.resolve("HMETA/PICT0003.HMR").writeBytes(ByteArray(100))
        source.root.resolve("HACKLOG.TXT").writeText("Private startup log")
        val card=inspect(source,releases)
        assertEquals(2,verifiedPairs(card.items()).size)
        val media=Archives.save(card,releases,folder.newFolder(),false){}
        ZipFile(media.file).use {
            assertEquals(card.media.map { it.path }.toSet()+hmr,it.entries().asSequence().map { it.name }.toSet())
        }
        val library=Collection(folder.newFolder())
        assertEquals(card.media.size,RestoreMedia.zip(media.file,library){})
        val items=library.scan().filter { it.file.base=="PICT0001" }
        assertEquals(2,verifiedPairs(items).size)
        val dest=TestDrive(folder.newFolder())
        assertTrue(dest.root.resolve("DCIM").mkdir())
        assertEquals(3,library.returnTo(inspect(dest,releases),items,releases))
        for(path in listOf(jpg,raw,hmr)) assertArrayEquals(source.root.resolve(path).readBytes(),dest.root.resolve(path).readBytes())
    }

    @Test fun backupVerifiesAndDoesNotIncludeInstallers() {
        val d=drive()
        File(d.root,"JH_PENDING.bin").writeText("pending")
        val card=inspect(d,releases)
        val dest=folder.newFolder()
        val full=Archives.save(card,releases,dest,true){}
        ZipFile(full.file).use {
            assertNotNull(it.getEntry("backup.json"))
            assertNotNull(it.getEntry("HACKMERA.DAT"))
            assertNull(it.getEntry("JH_PENDING.bin"))
            assertNotNull(it.getEntry("DCIM/MOVI0002.avi"))
        }
        val library=Collection(folder.newFolder())
        assertEquals(3,RestoreMedia.zip(full.file,library){})
        assertEquals(3,library.scan().size)
        val media=Archives.save(card,releases,dest,false){}
        ZipFile(media.file).use {assertEquals(3,it.size())}
        assertEquals(3,RestoreMedia.zip(media.file,Collection(folder.newFolder())){})
        val bad=File(dest,"bad.zip")
        java.util.zip.ZipOutputStream(bad.outputStream()).use {
            it.putNextEntry(java.util.zip.ZipEntry("../DCIM/PICT0001.jpg"))
            it.write(42)
        }
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.zip(bad,library){} }
        val stop=folder.newFolder()
        assertTrue(runCatching {Archives.save(card,releases,stop,true){ if(it>.35) error("detached") }}.isFailure)
        assertTrue(stop.listFiles()!!.isEmpty())
    }

    @Test fun separateSyncOfMediaOnStockAndModifiedCameras() {
        for(mod in listOf(false,true)) {
            val d=drive(mod)
            val card=inspect(d,releases)
            val library=Collection(folder.newFolder())
            for(i in 0..1) card.items().forEach { library.import(it) }
            val files=library.scan()
            assertEquals(3,files.size)
            assertEquals(0,library.returnTo(card,files,releases))
            val old=File(d.root,"DCIM/PICT0001.jpg")
            val original=old.readBytes()
            old.writeBytes(ByteArray(original.size))
            assertThrows(IllegalArgumentException::class.java) { library.returnTo(card,files,releases) }
            assertArrayEquals(ByteArray(original.size),old.readBytes())
            old.writeBytes(original)
            assertTrue(old.delete())
            assertEquals(1,library.returnTo(inspect(d,releases),files,releases))
            assertArrayEquals(original,old.readBytes())
            val target=drive(mod)
            val view=inspect(target,releases)
            view.media.forEach { target.delete(it) }
            library.returnTo(inspect(target,releases),files,releases)
            val restored=inspect(target,releases)
            assertEquals(3,restored.media.size)
            card.media.forEach {f ->
                assertArrayEquals(d.open(f).use { it.readBytes() },target.open(restored.index.getValue(f.key)).use { it.readBytes() })
            }
        }
    }
    @Test fun newFirmwarePairsSurvivePhoneImportAndIgnoreUnrelatedRaw() {
        val path=System.getenv("HACKMERA_TEST_FIRMWARE")?.let(::File) ?: return
        val d=drive()
        val src=File(path,"PICT0013")
        fun copy(ext:String,dir:String) = File("$src.$ext").copyTo(File(d.root,"$dir/PICT0013.$ext"))
        val jpg=copy("JPG","DCIM")
        val raw=copy("DNG","RAW")
        val card=inspect(d,releases)
        val pairs=verifiedPairs(card.items())
        assertEquals(2,pairs.size)
        val shot=pairs.values.first { it.type==MediaType.RAW }
        assertEquals(960,Raw.decode(shot.open().use {it.readBytes()}).capture!!.width)
        val library=Collection(folder.newFolder())
        card.items().forEach { library.import(it) }
        assertEquals(2,verifiedPairs(library.scan()).size)
        RandomAccessFile(raw,"rw").use { f->
            f.seek(832)
            val byte=f.read()
            f.seek(832)
            f.write(if(byte==48)49 else 48)
        }
        assertTrue(verifiedPairs(card.items()).isEmpty())
        assertTrue(jpg.exists())
    }

    private fun webReceipt(d:TestDrive,media:List<Entry>):org.json.JSONObject {
        val entries=org.json.JSONArray()
        val chunks=org.json.JSONObject()
        for(entry in media) {
            entries.put(org.json.JSONArray(listOf(entry.path,entry.size)))
            val blocks=org.json.JSONArray()
            d.open(entry).use { input ->
                while(true) {
                    val data=input.prefix(1024*1024)
                    if(data.isEmpty()) break
                    blocks.put(data.sha256())
                }
            }
            chunks.put(entry.path,blocks)
        }
        return org.json.JSONObject().put("source","a".repeat(64)).put("files",entries).put("chunks",chunks)
    }

    @Test fun importLegacyWebBackupWithVerifiedChunks() {
        val d=drive()
        File(d.root,"backup.json").writeText(webReceipt(d,inspect(d,releases).media).toString())
        val privateCopies=Collection(folder.newFolder())
        assertEquals(3,RestoreMedia.web(d,privateCopies){})
        assertEquals(3,privateCopies.scan().size)
        File(d.root,"DCIM/PICT0001.jpg").writeBytes(ByteArray(1024))
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.web(d,privateCopies){} }
    }
    private fun mediaTree():TestDrive = drive(false).also { d ->
        for(path in listOf("DCIM/100KODAK/PICT0002.JPG","SPIDCIM/100KODAK/PICT0002.JPG",
            "VIDEO/2026-01/MOVI0099.AVI","DCIM/Copy 1.jpeg","PICT0300.jpg","PICT0400.BIN","Negative.R10","Root.MOV")) {
            val file=d.root.resolve(path)
            file.parentFile!!.mkdirs()
            file.writeText(path)
        }
    }

    private fun assertRestored(d:TestDrive,files:List<Entry>,library:Collection) {
        val items=library.scan()
        assertEquals(files.size,items.size)
        assertEquals(files.map { it.path }.toSet(),items.map { it.file.path }.toSet())
        for(item in items) {
            assertEquals(d.root.resolve(item.file.path).readBytes().sha256(),item.digest)
            assertEquals(item.digest,item.open().use { transfer(it,null,item.file.size) })
        }
    }

    @Test fun bothAndroidZipKindsPreserveNestedAndRootOriginalsAcrossTemporaryNames() {
        val d=mediaTree()
        val card=inspect(d,releases)
        assertTrue(card.media.any { it.path=="Root.MOV" })
        assertTrue(card.media.any { it.path=="DCIM/100KODAK/PICT0002.JPG" })
        for(full in listOf(false,true)) {
            val library=Collection(folder.newFolder())
            val archive=Archives.save(card,releases,folder.newFolder(),full){}.file
            val renamed=archive.copyTo(folder.newFolder().resolve("archive73915.zip"))
            assertEquals(card.media.size,RestoreMedia.zip(archive,library){})
            assertRestored(d,card.media,library)
            val first=library.scan().map { it.rotationKey }.toSet()
            assertEquals(card.media.size,RestoreMedia.zip(renamed,library){})
            assertRestored(d,card.media,library)
            assertEquals(first,library.scan().map { it.rotationKey }.toSet())
            if(full) assertEquals(setOf(d.id.toByteArray().sha256()),library.scan().map { it.source }.toSet())
        }
    }

    private fun zip(vararg entries:Pair<String,String>):File {
        val file=folder.newFolder().resolve("archive.zip")
        java.util.zip.ZipOutputStream(file.outputStream()).use { out ->
            for((name,data) in entries) {
                out.putNextEntry(java.util.zip.ZipEntry(name))
                out.write(data.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    @Test fun receiptlessZipUsesVerifiedContentIndependentOfOrdering() {
        val library=Collection(folder.newFolder())
        val first="PICT0001.jpg" to "abc"
        val second="DCIM/100KODAK/PICT0002.jpg" to "def"
        RestoreMedia.zip(zip(first,second),library){}
        val identity=library.scan().map { it.source }.distinct().single()
        RestoreMedia.zip(zip(second,first),library){}
        assertEquals(2,library.scan().size)
        val other=Collection(folder.newFolder())
        RestoreMedia.zip(zip(first.first to "xyz",second),other){}
        assertNotEquals(identity,other.scan().map { it.source }.distinct().single())
    }

    @Test fun rootEntryMustMatchTheFullZipReceiptBeforeAnyImport() {
        val photo="PICT0001.JPG"
        val nested="DCIM/100KODAK/PICT0002.JPG"
        val hashes=org.json.JSONObject().put(photo,"original".toByteArray().sha256())
            .put(nested,"valid".toByteArray().sha256())
        val receipt="backup.json" to org.json.JSONObject().put("schema",1).put("kind","card")
            .put("sha256",hashes).toString()
        val valid=nested to "valid"
        for(bad in listOf(zip(receipt,valid),zip(receipt,valid,photo to "changed"),
            zip(valid,"dcim/100kodak/pict0002.jpg" to "duplicate"),
            zip(valid,"DCIM/../PICT0003.JPG" to "unsafe"))) {
            val library=Collection(folder.newFolder())
            assertThrows(IllegalArgumentException::class.java) { RestoreMedia.zip(bad,library){} }
            assertTrue(library.scan().isEmpty())
        }
    }

    @Test fun webBackupWalksOnlyListedFoldersAndChecksEveryChunkBeforeImport() {
        val d=mediaTree()
        val files=inspect(d,releases).media
        val manifest=webReceipt(d,files)
        val log=d.root.resolve("backup.json")
        log.writeText(manifest.toString())
        val library=Collection(folder.newFolder())
        assertEquals(files.size,RestoreMedia.web(d,library){})
        assertRestored(d,files,library)
        assertEquals(setOf("a".repeat(64)),library.scan().map { it.source }.toSet())
        val folderPath="DCIM/100KODAK"
        val nested="$folderPath/PICT0002.JPG"
        val checked=files.filter { it.path!=nested }+files.single { it.path==nested }
        val tail=webReceipt(d,checked)
        tail.getJSONObject("chunks").getJSONArray(nested).put(0,"0".repeat(64))
        val partial=Collection(folder.newFolder())
        for(bad in listOf(tail,webReceipt(d,files+files.first()))) {
            log.writeText(bad.toString())
            assertThrows(IllegalArgumentException::class.java) { RestoreMedia.web(d,partial){} }
            assertTrue(partial.scan().isEmpty())
        }
        for(path in listOf("DCIM/../PICT0300.jpg","DCIM//PICT0300.jpg","/PICT0300.jpg",
            "DCIM/100KODAK/PICT0300.jpg","DCIM/404/PICT0001.jpg")) {
            val bad=org.json.JSONObject(manifest.toString())
            bad.getJSONArray("files").getJSONArray(0).put(0,path)
            log.writeText(bad.toString())
            assertThrows(IllegalArgumentException::class.java) { RestoreMedia.web(d,partial){} }
            assertTrue(partial.scan().isEmpty())
        }
        log.writeText(manifest.toString())
        d.root.resolve("DCIM/MOVI0002.avi").let { movie ->
            RandomAccessFile(movie,"rw").use { it.seek(it.length()-1);it.write(99) }
        }
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.web(d,partial){} }
        assertTrue(partial.scan().isEmpty())
    }

    @Test fun webChangesAfterVerificationCannotEnterTheLibrary() {
        val d=mediaTree()
        val photo=inspect(d,releases).media.single { it.path=="PICT0300.jpg" }
        d.root.resolve("backup.json").writeText(webReceipt(d,listOf(photo)).toString())
        var reads=0
        val changed=object:Drive by d {
            override fun open(file:Entry):InputStream {
                if(file.key==photo.key && ++reads==2) return ByteArray(photo.size.toInt()).inputStream()
                return d.open(file)
            }
        }
        val library=Collection(folder.newFolder())
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.web(changed,library){} }
        assertEquals(2,reads)
        assertTrue(library.scan().isEmpty())
    }

    @Test fun emptyCapturesStayInBothZipKindsAndDoNotBlockValidOriginals() {
        val d=drive(false)
        val empty=listOf("DCIM/PICT0008.JPG","RAW/PICT0008.DNG","DCIM/MOVI0007.AVI")
        val sidecar="HMETA/PICT0001.HMR"
        d.root.resolve("HMETA").mkdir()
        for(name in empty+sidecar) assertTrue(d.root.resolve(name).createNewFile())
        val card=inspect(d,releases)
        val valid=card.media.filter { it.size>0 }
        assertEquals(3,valid.size)
        for(full in listOf(false,true)) {
            val archive=Archives.save(card,releases,folder.newFolder(),full){}.file
            val original=archive.readBytes().sha256()
            val expected=if(full) empty+sidecar else empty
            ZipFile(archive).use { zip ->
                expected.forEach { assertEquals(0L,zip.getEntry(it).size) }
            }
            val library=Collection(folder.newFolder())
            val report=RestoreMedia.zipReport(archive,library){}
            assertEquals(valid.size,report.imported)
            assertEquals(expected.size,report.emptyCount)
            assertTrue(report.summary.contains("Imported 3 originals"))
            assertTrue(report.summary.contains("${expected.size} files were empty"))
            assertRestored(d,valid,library)
            assertTrue(library.scan().all { it.record==null })
            assertEquals(original,archive.readBytes().sha256())
            assertEquals(3,RestoreMedia.zip(archive,library){})
            assertRestored(d,valid,library)
        }
    }

    @Test fun allEmptyArchiveReportsNoRecoverableDataAndMissingBytesStillFailVerification() {
        val empty="DCIM/PICT0001.jpg"
        val valid="DCIM/PICT0002.jpg"
        val library=Collection(folder.newFolder())
        val problem=assertThrows(IllegalArgumentException::class.java) {
            RestoreMedia.zipReport(zip(empty to ""),library){}
        }
        assertTrue(problem.message.orEmpty().contains("Imported 0 originals"))
        assertTrue(problem.message.orEmpty().contains("1 file was empty"))
        val hashes=org.json.JSONObject().put(empty,"lost".toByteArray().sha256())
            .put(valid,"valid".toByteArray().sha256())
        val receipt=org.json.JSONObject().put("schema",1).put("kind","card").put("sha256",hashes)
        val corrupted=zip(valid to "valid",empty to "","backup.json" to receipt.toString())
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.zipReport(corrupted,library){} }
        assertTrue(library.scan().isEmpty())
    }

    @Test fun webBackupRequiresEmptyChunkListAndRealEofForAnEmptyEntry() {
        val d=drive(false)
        val path="DCIM/PICT0004.jpg"
        assertTrue(d.root.resolve(path).createNewFile())
        val media=inspect(d,releases).media
        val manifest=webReceipt(d,media)
        val record=d.root.resolve("backup.json")
        record.writeText(manifest.toString())
        val library=Collection(folder.newFolder())
        val report=RestoreMedia.webReport(d,library){}
        assertEquals(3,report.imported)
        assertEquals(1,report.emptyCount)
        assertTrue(report.summary.contains("PICT0004.jpg"))
        assertRestored(d,media.filter { it.size>0 },library)

        val failed=Collection(folder.newFolder())
        val extra=object:Drive by d {
            override fun open(file:Entry):InputStream =
                if(file.path==path) byteArrayOf(66).inputStream() else d.open(file)
        }
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.webReport(extra,failed){} }
        manifest.getJSONObject("chunks").getJSONArray(path).put(ByteArray(0).sha256())
        record.writeText(manifest.toString())
        assertThrows(IllegalArgumentException::class.java) { RestoreMedia.webReport(d,failed){} }
        assertTrue(failed.scan().isEmpty())
    }

    @Test fun lateReadFailureReportsOnlyCommittedOriginalsAndVerifiedEmptyCount() {
        val d=drive(false)
        val valid=d.root.resolve("DCIM/PICT0001.jpg")
        val changed=d.root.resolve("DCIM/PICT0002.jpg")
        changed.writeText("modified after verification")
        assertTrue(valid.setLastModified(1_700_000_100_000L))
        assertTrue(changed.setLastModified(1_700_000_000_000L))
        assertTrue(d.root.resolve("DCIM/PICT0003.jpg").createNewFile())
        val media=inspect(d,releases).media.filter { it.ext=="JPG" }
        d.root.resolve("backup.json").writeText(webReceipt(d,media).toString())
        var reads=0
        val unstable=object:Drive by d {
            override fun open(file:Entry):InputStream {
                if(file.name==changed.name && ++reads==2) return ByteArray(file.size.toInt()).inputStream()
                return d.open(file)
            }
        }
        val library=Collection(folder.newFolder())
        val problem=assertThrows(IllegalStateException::class.java) { RestoreMedia.webReport(unstable,library){} }
        assertTrue(problem.message.orEmpty().contains("Imported 1 original."))
        assertTrue(problem.message.orEmpty().contains("1 file was empty"))
        assertEquals(valid.name,library.scan().single().file.name)
    }

    @Test fun paletteParsingAndStrokeRules() {
        val palettes=Palette.readAll(File("src/main/assets/palettes.json").readText(),true)
        assertEquals(11,palettes.size)
        assertEquals(9,palettes.first().colors.size)
        assertTrue(palettes.all {it.author.isNotBlank()})
        assertEquals(Palette.parse("#ffffff 005500").colors, Palette.parse("GIMP Palette\n255 255 255 white\n0 85 0 green").colors)
        val s=paint(List(256){0},0,255,PixelTool.PEN,-1)
        assertEquals(16,s.count { it!=0 })
        assertEquals(120,paint(s,15,15,PixelTool.FILL,-2).count {it==-2})
        assertEquals(s,paint(s,15,15,PixelTool.PAN,-1))
    }
}
