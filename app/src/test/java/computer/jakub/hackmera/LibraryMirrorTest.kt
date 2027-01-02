package computer.jakub.hackmera

import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.film.FilmVersion
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.encodeVersions
import computer.jakub.hackmera.film.readVersions
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.OriginalPatch
import computer.jakub.hackmera.media.PhonePayload
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

class LibraryMirrorTest {
    @get:Rule val folder=TemporaryFolder()
    private val fake=object:LibraryVolume {
        val content=mutableMapOf<String,ByteArray>()
        var failIndex=false
        var copies=0
        override val files get()=content.mapValues { it.value.size.toLong() }
        override fun read(name:String)=content.getValue(name).inputStream()
        override fun publish(name:String,size:Long,write:(OutputStream)->Unit,verify:(InputStream)->Unit) {
            assertFalse(name in content)
            val bytes=ByteArrayOutputStream().also(write).toByteArray()
            assertEquals(size,bytes.size.toLong())
            if(failIndex && name.startsWith("HM-index-")) verify(bytes.copyOf(5).inputStream())
            bytes.inputStream().use(verify)
            content[name]=bytes
            if(name.startsWith("HM-file-")) copies++
        }
        override fun remove(name:String) { content.remove(name) }
    }
    private val jpeg=ByteArray(4096) { it.toByte() }
    private val raw=ByteArray(12344) { (it shr 8).toByte() }
    private val backup="backups/Hackmera-media-2026-04-04_031145.zip"
    private val publicReceipt="content://media/external/images/media/34"
    private val source="camera".toByteArray().sha256()
    private fun sample(root:File,path:String,data:ByteArray):File {
        val digest=data.sha256()
        val key=(source+path+digest).toByteArray().sha256()
        val dir=File(root,"gallery/$key")
        dir.mkdirs()
        File(dir,"original").writeBytes(data)
        File(dir,"item.json").writeText(JSONObject().put("path",path).put("digest",digest)
            .put("recordDigest","").put("source",source).put("modified",1432000000000L)
            .put("size",data.size).toString())
        return dir
    }
    private fun recipes(vararg films:Simulation)=JSONArray(films.map { it.json() }).toString()
    private class State(val root:File,val docs:LibraryVolume) {
        var revision:String?=null
        var prefs=JSONObject()
        fun save(connect:Boolean=revision==null)=LibraryMirror(root,docs).run(revision,connect,{ prefs },{ prefs=it }) {
            revision=it
        }
    }

    @Test fun reinstallRestoresTheWholeLibraryAndSecondSaveOnlyCopiesChanges() {
        val first=State(folder.newFolder(),fake)
        val sim=Simulation.example().copy(name="First")
        first.prefs=JSONObject().put("workshop",JSONObject().put("recipes",recipes(sim)))
        val photo=sample(first.root,"DCIM/PICT0001.JPG",jpeg)
        File(photo,"public-1").writeText(publicReceipt)
        sample(first.root,"RAW/PICT0001.DNG",raw)
        val library=Collection(File(first.root,"gallery"))
        library.privacy.rememberPair(raw.sha256(),jpeg.sha256())
        library.privacy.change(setOf(jpeg.sha256(),raw.sha256()),true)
        val saved=File(first.root,backup)
        saved.parentFile!!.mkdirs()
        saved.writeBytes(byteArrayOf(42,43))
        File(first.root,"first-install").mkdir()
        File(first.root,"first-install/install.json").writeText("never copy")
        assertEquals(LibraryResult(false,2,1,1),first.save())
        assertEquals(3,fake.copies)
        val old=first.revision
        first.save()
        assertEquals(old,first.revision)
        first.prefs.getJSONObject("workshop").put("stars",JSONArray().put(jpeg.sha256()))
        first.save()
        assertNotEquals(old,first.revision)
        assertEquals(3,fake.copies)
        assertTrue(fake.files.keys.all { it.endsWith(".bin") })
        assertEquals(4,fake.files.size)
        val second=State(folder.newFolder(),fake)
        assertEquals(LibraryResult(true,2,1,1),second.save())
        assertEquals(3,fake.copies)
        assertEquals(first.prefs.toString(),second.prefs.toString())
        val restored=Collection(File(second.root,"gallery"))
        val items=restored.scan()
        assertEquals(setOf(jpeg.sha256(),raw.sha256()),items.map { it.digest }.toSet())
        assertTrue(items.all { it.open().use { input->input.readBytes().sha256() }==it.digest })
        assertEquals(setOf(jpeg.sha256(),raw.sha256()),restored.privacy.load())
        assertTrue(restored.privacy.movedPair(raw.sha256(),jpeg.sha256()))
        assertEquals(publicReceipt,File(second.root,"gallery/${photo.name}/public-1").readText())
        val recovered=File(second.root,backup)
        assertEquals(saved.lastModified(),recovered.lastModified())
        assertArrayEquals(saved.readBytes(),recovered.readBytes())
        assertFalse(File(second.root,"first-install").exists())
    }

    @Test fun primaryRestoreReadsAlpha17IndexAndKeepsOnlyReceiptsInAppStorage() {
        val old=State(folder.newFolder(),fake)
        val photo=sample(old.root,"DCIM/PICT0001.JPG",jpeg)
        val archive=File(old.root,backup).apply { parentFile!!.mkdirs();writeBytes(raw) }
        val mark=jpeg.sha256()
        Collection(File(old.root,"gallery")).privacy.change(setOf(mark),true)
        old.save()
        val revision=checkNotNull(old.revision)
        val index=JSONObject(fake.content.getValue(revision).decodeToString())
        assertEquals(1,index.getInt("schema"))
        val files=index.getJSONArray("files")
        for(i in 0 until files.length()) assertEquals(4,files.getJSONArray(i).length())

        // Alpha17 objects can still live directly under Documents/Hackmera.
        val docs=object:LibraryVolume by fake { override val primary=true }
        val next=State(folder.newFolder(),docs)
        assertEquals(LibraryResult(true,1,1,0),next.save())
        val restored=Collection(File(next.root,"gallery"))
        val original=File(next.root,"gallery/${photo.name}/original")
        val saved=File(next.root,backup)
        assertEquals(PhonePayload(jpeg.size.toLong(),mark),PhonePayload.read(original))
        assertEquals(PhonePayload(raw.size.toLong(),raw.sha256()),PhonePayload.read(saved))
        assertTrue(original.length()<jpeg.size && saved.length()<raw.size)
        assertEquals(archive.lastModified(),saved.lastModified())
        assertEquals(jpeg.size.toLong(),restored.scan().single().file.size)
        assertEquals(setOf(mark),restored.privacy.load())
        assertEquals(LibraryResult(false,1,1,0),next.save())
        assertEquals(revision,next.revision)
        assertEquals(2,fake.copies)
        assertEquals(3,fake.files.size)
    }

    @Test fun interruptedPrimaryMoveKeepsLocalOriginalAndRecoversCommittedMarkWithoutRecopying() {
        val old=State(folder.newFolder(),fake)
        val original=File(sample(old.root,"RAW/PICT0001.DNG",raw),"original")
        old.save()
        val previous=checkNotNull(old.revision)
        val hash=raw.sha256()
        val name="HM-file-$hash.bin"
        val unrelated="HM-file-${jpeg.sha256()}.bin"
        fake.content[unrelated]=jpeg
        Collection(File(old.root,"gallery")).privacy.change(setOf(hash),true)
        val docs=object:LibraryVolume by fake {
            override val primary=true
            var moved=""
            override fun area(name:String)=moved
            override fun organize(name:String,area:String) {
                assertEquals("HM-file-$hash.bin",name)
                assertEquals("RAW",area)
                moved=area
                throw InterruptedIOException("Stopped after the folder move")
            }
        }
        val upgrade=State(old.root,docs).apply { revision=previous }
        assertThrows(InterruptedIOException::class.java) { upgrade.save() }
        val committed=checkNotNull(upgrade.revision)
        assertNotEquals(previous,committed)
        assertTrue(previous in fake.files && committed in fake.files)
        assertArrayEquals(raw,original.readBytes())
        assertArrayEquals("Hackmera library 1\n".toByteArray()+raw,fake.content.getValue(name))

        val reinstall=State(folder.newFolder(),docs)
        assertEquals(LibraryResult(true,1,0,0),reinstall.save())
        val library=Collection(File(reinstall.root,"gallery"))
        assertEquals(setOf(hash),library.privacy.load())
        val receipt=PhonePayload.read(checkNotNull(library.scan().single().local))
        assertEquals(PhonePayload(raw.size.toLong(),hash,area="RAW"),receipt)
        assertEquals(committed,reinstall.revision)
        assertEquals(1,fake.copies)
        assertEquals(setOf(committed,name,unrelated),fake.files.keys)
        assertArrayEquals(jpeg,fake.content.getValue(unrelated))
    }

    @Test fun schemaTwoRequestsGalleryAccessBeforeRestoringOrRemovingAnything() {
        val old=State(folder.newFolder(),fake)
        sample(old.root,"DCIM/PICT0001.JPG",jpeg)
        old.save()
        val previous=checkNotNull(old.revision)
        val index=JSONObject(fake.content.getValue(previous).decodeToString()).put("schema",2)
        val public=PhonePayload.PublicFile(publicReceipt,"PICT0001.JPG",false,
            OriginalPatch(0,byteArrayOf(),jpeg.size.toLong(),jpeg.sha256()))
        val files=index.getJSONArray("files")
        for(i in 0 until files.length()) {
            val row=files.getJSONArray(i)
            if(row.getString(0).endsWith("/original")) row.put(public.json())
        }
        val bytes=index.toString().toByteArray()
        fake.content["HM-index-000000000002-${bytes.sha256()}.bin"]=bytes
        val before=fake.files
        val docs=object:LibraryVolume by fake {
            override val primary=true
            override fun reconnect(files:List<PhonePayload.PublicFile>) {
                assertEquals(listOf(public),files)
                throw SecurityException("Pictures/Hackmera needs access")
            }
        }
        val fresh=State(folder.newFolder(),docs)
        assertThrows(SecurityException::class.java) { fresh.save() }
        assertTrue(fresh.root.listFiles()!!.isEmpty())
        assertNull(fresh.revision)
        assertEquals(before,fake.files)
    }

    @Test fun missingGalleryEntryRetainsItsRecordAndDoesNotBlockIndependentFiles() {
        val old=State(folder.newFolder(),fake)
        sample(old.root,"DCIM/PICT0001.JPG",jpeg)
        sample(old.root,"DCIM/PICT0002.DNG",raw)
        old.save()
        val previous=checkNotNull(old.revision)
        val index=JSONObject(fake.content.remove(previous)!!.decodeToString()).put("schema",2)
        val public=PhonePayload.PublicFile(publicReceipt,"PICT0001.JPG",false,
            OriginalPatch(0,byteArrayOf(),jpeg.size.toLong(),jpeg.sha256()))
        val files=index.getJSONArray("files")
        for(i in 0 until files.length()) {
            val row=files.getJSONArray(i)
            if(row.getString(0).endsWith("/original") && row.getString(3)==jpeg.sha256()) row.put(public.json())
        }
        val bytes=index.toString().toByteArray()
        fake.content["HM-index-000000000002-${bytes.sha256()}.bin"]=bytes
        fake.content.remove("HM-file-${jpeg.sha256()}.bin")
        val docs=object:LibraryVolume by fake { override val primary=true }
        val fresh=State(folder.newFolder(),docs)
        // The JVM has no Android resolver, exactly as if the row is unavailable.
        assertEquals(LibraryResult(true,1,0,0,1),fresh.save())
        assertEquals(raw.sha256(),Collection(File(fresh.root,"gallery")).scan().single().digest)
        repeat(2) { assertEquals(LibraryResult(false,1,0,0,1),fresh.save()) }
        val held=JSONObject(fake.content.getValue(checkNotNull(fresh.revision)).decodeToString())
        assertEquals(1,held.getJSONArray("unavailable").length())
        assertTrue(held.getJSONArray("files").toString().contains(jpeg.sha256()))
        assertEquals(1,fake.content.keys.count { it.startsWith("HM-file-") })
    }

    @Test fun resumingTheSameLibraryDoesNotBringBackDeletedItems() {
        val first=State(folder.newFolder(),fake)
        val photo=sample(first.root,"DCIM/PICT0001.JPG",jpeg)
        first.prefs=JSONObject().put("workshop",JSONObject().put("recipes",recipes(Simulation.example())))
        first.save()
        assertTrue(photo.deleteRecursively())
        first.prefs.getJSONObject("workshop").put("recipes","[]")
        assertEquals(LibraryResult(false,0,0,0),first.save(connect=true))
        assertFalse(photo.exists())
        assertEquals(LibraryResult(true,0,0,0),State(folder.newFolder(),fake).save())
    }

    @Test fun interruptedMetadataWriteKeepsTheLastCompleteSnapshotAndDeletionPropagates() {
        val first=State(folder.newFolder(),fake)
        val photo=sample(first.root,"DCIM/PICT0001.JPG",jpeg)
        val archive=File(first.root,backup)
        archive.parentFile!!.mkdirs()
        archive.writeText("a complete backup")
        first.save()
        val previous=checkNotNull(first.revision)
        fake.content["notes.txt"]="keep".toByteArray()
        photo.deleteRecursively()
        archive.delete()
        fake.failIndex=true
        assertTrue(runCatching { first.save() }.isFailure)
        assertEquals(previous,first.revision)
        assertTrue(previous in fake.content)
        assertEquals(2,fake.files.keys.count { it.startsWith("HM-file-") })
        fake.failIndex=false
        assertEquals(0,first.save().originals)
        assertFalse(previous in fake.content)
        assertTrue(fake.files.keys.none { it.startsWith("HM-file-") })
        assertEquals("keep",fake.content.getValue("notes.txt").decodeToString())
        val next=State(folder.newFolder(),fake)
        assertEquals(0,next.save().originals)
        assertFalse(File(next.root,backup).exists())
    }

    @Test fun corruptBackupOrPhotoDoesNotPartiallyRestoreOrReplaceExistingData() {
        val first=State(folder.newFolder(),fake)
        sample(first.root,"DCIM/PICT0001.JPG",jpeg)
        sample(first.root,"RAW/PICT0001.DNG",raw)
        first.save()
        fake.content.getValue("HM-file-${raw.sha256()}.bin").let { it[it.lastIndex]=1 }
        val reinstall=State(folder.newFolder(),fake)
        assertTrue(runCatching { reinstall.save() }.isFailure)
        assertFalse(File(reinstall.root,"gallery").exists())
        assertNull(reinstall.revision)
        assertTrue(checkNotNull(first.revision) in fake.files)
        val other=State(folder.newFolder(),fake)
        other.revision="unexpected revision"
        assertThrows(IllegalStateException::class.java) { other.save(false) }
        assertTrue(checkNotNull(first.revision) in fake.files)
    }

    @Test fun aSharedFolderCannotInjectAFileOutsideTheAllowedLayout() {
        val first=State(folder.newFolder(),fake)
        sample(first.root,"RAW/PICT0001.DNG",raw)
        first.save()
        val malicious=fake.content.remove(checkNotNull(first.revision))!!.decodeToString()
            .replace("original","..\\/..\\/first-install\\/install.json").toByteArray()
        fake.content["HM-index-000000000001-${malicious.sha256()}.bin"]=malicious
        val second=State(folder.newFolder(),fake)
        assertThrows(IllegalArgumentException::class.java) { second.save() }
        assertFalse(File(second.root,"first-install").exists())
        assertTrue(second.root.listFiles()!!.isEmpty())
    }

    @Test fun reinstallKeepsIdenticalLookingFilmsAndTheirSeparateVersions() {
        val first=Simulation.example().copy(id="first")
        val second=first.copy(id="second")
        val stored=recipes(first,second)
        val ids=mutableMapOf<String,String>()
        assertEquals(stored,LibraryPreferences.mergeFilms("[]",stored,ids))
        assertEquals(mapOf("first" to "first","second" to "second"),ids)
        val one=FilmVersion("One",first.values)
        val two=FilmVersion("Two",second.values)
        val versions=JSONObject().put("first",encodeVersions(listOf(one)))
            .put("second",encodeVersions(listOf(two)))
        val updates=LibraryPreferences.mergeVersions(JSONObject(),versions,ids)
        assertEquals(listOf(one),readVersions(updates.getValue("first")))
        assertEquals(listOf(two),readVersions(updates.getValue("second")))
    }

    @Test fun conflictingEditKeepsItsVersionsWhenRetryingAnInterruptedRestore() {
        val local=Simulation.example()
        val incoming=local.copy(name="Restore this edit")
        val lookalike=incoming.copy(id="unrelated")
        val stored=recipes(incoming)
        val ids=mutableMapOf<String,String>()
        val merged=LibraryPreferences.mergeFilms(recipes(local,lookalike),stored,ids)
        val target=ids.getValue(incoming.id)
        assertNotEquals(local.id,target)
        assertNotEquals(lookalike.id,target)
        assertEquals(3,JSONArray(merged).length())

        // A retry after recipes were saved, before versions or index were committed.
        val retryIds=mutableMapOf<String,String>()
        assertEquals(merged,LibraryPreferences.mergeFilms(merged,stored,retryIds))
        assertEquals(ids,retryIds)
        val localVersion=FilmVersion("On phone",local.values)
        val incomingVersion=FilmVersion("From backup",incoming.values)
        val before=JSONObject().put(local.id,encodeVersions(listOf(localVersion)))
        val versions=JSONObject().put(incoming.id,encodeVersions(listOf(incomingVersion)))
        val updates=LibraryPreferences.mergeVersions(before,versions,retryIds)
        assertEquals(setOf(target),updates.keys)
        assertEquals(listOf(incomingVersion),readVersions(updates.getValue(target)))
        before.put(target,updates.getValue(target))
        assertEquals(updates,LibraryPreferences.mergeVersions(before,versions,retryIds))
        assertEquals(listOf(localVersion),readVersions(before.getString(local.id)))
    }

    @Test fun versionsOfAnUnchangedFilmMergeWithoutReplacingLocalVersionsOrDuplicatingOnRetry() {
        val film=Simulation.example()
        val one=FilmVersion("Local",film.values)
        val two=FilmVersion("Stored",film.values)
        val local=JSONObject().put(film.id,encodeVersions(listOf(one)))
        val stored=JSONObject().put(film.id,encodeVersions(listOf(one,two)))
        val ids=mapOf(film.id to film.id)
        val result=LibraryPreferences.mergeVersions(local,stored,ids)
        assertEquals(listOf(one,two),readVersions(result.getValue(film.id)))
        assertEquals(result,LibraryPreferences.mergeVersions(JSONObject(result),stored,ids))
    }

    @Test fun mergeKeepsBothEditsAndDoesNotGrantExtraAccess() {
        val a=Simulation.example()
        val b=a.copy(name="Different edit")
        val merged=LibraryPreferences.mergeFilms(recipes(a),recipes(a,b))
        val copies=JSONArray(merged)
        assertEquals(2,copies.length())
        assertEquals(a,Simulation.fromJson(copies.getJSONObject(0)))
        val edit=Simulation.fromJson(copies.getJSONObject(1))
        assertEquals(b,edit.copy(id=b.id))
        assertNotEquals(a.cardId,edit.cardId)
        assertEquals(merged,LibraryPreferences.mergeFilms(merged,recipes(a,b)))
        for(key in listOf("uri","paused","moveRaw","nsfwGallery","galleryBackfilled")) {
            assertFalse(LibraryPreferences.allowed("workshop",key))
        }
        assertFalse(LibraryPreferences.allowed("gallery-ledger",jpeg.sha256()))
        assertTrue(LibraryPreferences.allowed("workshop","rotation:${raw.sha256()}"))
        assertTrue(LibraryPreferences.allowed("skipped-originals",jpeg.sha256()))
    }
}
