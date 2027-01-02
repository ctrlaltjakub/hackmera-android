package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.OutputStream

class PhotoPrivacyTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"a","previous":{}},"v012":{"version":"2","sha256":"b","previous":{}}}""")
    private val photo="DCIM/PICT0001.JPG"
    private val raw="RAW/PICT0001.DNG"
    private val movie="DCIM/MOVI0002.AVI"
    private val image=ByteArray(4096) { it.toByte() }
    private val data=mapOf(photo to image,raw to ByteArray(4096) { 7 },movie to ByteArray(4096) { 9 })
    private val marker=privacyPath(image.sha256())
    private fun library()=Collection(folder.newFolder())
    private fun camera(vararg paths:String):TestDrive {
        val root=folder.newFolder()
        root.resolve("DCIM").mkdir()
        for(path in paths) root.resolve(path).apply {
            parentFile!!.mkdirs()
            writeBytes(data.getValue(path))
        }
        return TestDrive(root)
    }

    @Test fun markOnCameraProtectsBothOriginalsBeforeImportAndAnOverrideNeverRemovesTheMark()=runBlocking {
        val drive=camera(photo,raw,movie)
        val start=inspect(drive,releases)
        val selected=start.items().filter { it.type!=MediaType.VIDEO }
        val first=library()
        assertEquals(2,first.changePrivacy(selected,start,true,releases))
        val card=inspect(drive,releases)
        assertEquals(2,card.files.count { it.privacyMarker })
        val other=library()
        val frame="original:${data.getValue(raw).sha256()}"
        assertNull(other.privacy.markedFrame(frame))
        other.privacy.load()
        assertEquals(false,other.privacy.markedFrame(frame))
        other.privacy.observe(card) { other.scan() }
        assertEquals(true,other.privacy.markedFrame(frame))
        val shown=mutableListOf<String>()
        val items=card.items()
        val jpg=items.single { it.type==MediaType.PHOTO }
        assertNull(other.privacy.marked(jpg))
        assertEquals(true,other.privacy.marked(jpg,"original:${image.sha256()}"))
        val imported=other.importCard(items,publish={
            if(other.privacy.canPublish(it,false)) shown.add(it.file.path)
        })
        assertEquals(3,imported.verified)
        assertEquals(listOf(movie),shown)
        val reloaded=Collection(other.folder)
        reloaded.privacy.load()
        val photos=reloaded.scan().filter { it.type!=MediaType.VIDEO }
        for(item in photos) {
            assertEquals(item.type==MediaType.PHOTO,reloaded.privacy.canPublish(item,true))
            assertFalse(reloaded.privacy.canPublish(item,false))
            assertEquals(true,reloaded.privacy.marked(item))
            assertArrayEquals(data.getValue(item.file.path),item.open().use { it.readBytes() })
        }
        assertEquals(2,reloaded.changePrivacy(photos,card,false,releases))
        assertTrue(inspect(drive,releases).files.none { it.privacyMarker })
        assertEquals(listOf(photo),photos.filter { reloaded.privacy.canPublish(it,false) }.map { it.file.path })
        assertEquals(false,reloaded.privacy.markedFrame(frame))
        for((path,bytes) in data) assertArrayEquals(bytes,drive.root.resolve(path).readBytes())
    }

    @Test fun mixedSelectionProtectsTheVideoBeforeImportAndLetsItBeUnmarkedSeparately()=runBlocking {
        val drive=camera(photo,movie)
        val before=inspect(drive,releases)
        val phone=library()
        val video=before.items().single { it.type==MediaType.VIDEO }
        val hash=data.getValue(movie).sha256()
        assertNull(phone.privacy.marked(video))
        phone.privacy.load()
        assertEquals(false,phone.privacy.marked(video))
        assertEquals(2,phone.changePrivacy(before.items(),before,true,releases))
        assertNull(phone.privacy.marked(video))
        assertEquals(true,phone.privacy.marked(video,hash))
        val card=inspect(drive,releases)
        val other=library()
        other.privacy.load()
        val clip=card.items().single { it.type==MediaType.VIDEO }
        assertNull(other.privacy.marked(clip))
        assertNull(other.privacy.marked(clip,hash))
        other.privacy.observe(card) { other.scan() }
        assertEquals(true,other.privacy.marked(clip,hash))
        var published=false
        other.importCard(card.items(),publish={ if(other.privacy.canPublish(it,false)) published=true })
        assertFalse(published)
        val saved=other.scan().single { it.type==MediaType.VIDEO }
        assertTrue(other.privacy.canPublish(saved,true))
        assertEquals(1,other.changePrivacy(listOf(saved),card,false,releases))
        assertTrue(other.privacy.canPublish(saved,false))
        assertEquals(marker,inspect(drive,releases).files.single { it.privacyMarker }.key)
        assertArrayEquals(data.getValue(movie),drive.root.resolve(movie).readBytes())
    }

    @Test fun offlineVideoMarkSyncsByFullContentsEvenWhenTwoMoviesShareAPoster() {
        val drive=camera(movie)
        val original=ByteArray(600_000) { it.toByte() }
        val file=drive.root.resolve(movie).apply { writeBytes(original) }
        val phone=library()
        val saved=phone.import(inspect(drive,releases).items().single())
        assertEquals(0,phone.changePrivacy(listOf(saved),null,true,releases))
        val reopened=Collection(phone.folder)
        reopened.privacy.load()
        assertFalse(reopened.privacy.canPublish(saved,false))
        val replacement=original.clone().apply { this[lastIndex]=1 }
        file.writeBytes(replacement)
        val reused=inspect(drive,releases)
        assertEquals(false,reopened.privacy.marked(reused.items().single(),replacement.sha256()))
        assertEquals(0,reopened.syncPrivacy(listOf(saved),reused,releases))
        val renamed=drive.root.resolve("DCIM/MOVI0003.AVI").apply { writeBytes(original) }
        assertEquals(1,reopened.syncPrivacy(listOf(saved),inspect(drive,releases),releases))
        val marked=inspect(drive,releases)
        assertEquals(saved.digest,drive.readPrivacy(marked.files.single { it.privacyMarker }))
        val selected=marked.items().single { it.file.name==renamed.name }
        assertEquals(1,reopened.changePrivacy(listOf(selected),marked,false,releases))
        assertTrue(inspect(drive,releases).files.none { it.privacyMarker })
        assertTrue(reopened.privacy.canPublish(saved,false))
        assertArrayEquals(replacement,file.readBytes())
        assertArrayEquals(original,renamed.readBytes())
    }

    @Test fun renamedPhotoStillCannotBePublishedAsAVideo() {
        val drive=camera(movie)
        drive.root.resolve(movie).writeBytes(image)
        drive.root.resolve(marker).apply { parentFile!!.mkdirs();writeBytes(privacyBytes(image.sha256())) }
        val library=library()
        library.privacy.load()
        val file=library.import(inspect(drive,releases).items().single())
        assertEquals(MediaType.VIDEO,file.type)
        assertEquals(true,library.privacy.marked(file))
        assertFalse(library.privacy.canPublish(file,false))
    }

    @Test fun offlineMarkSurvivesReimportAndAnIdenticalReturnSendsOnlyMetadata()=runBlocking {
        val source=camera(photo)
        val card=inspect(source,releases)
        val phone=library()
        val saved=phone.import(card.items().single())
        assertEquals(0,phone.changePrivacy(listOf(saved),null,true,releases))
        assertFalse(source.root.resolve(marker).exists())
        val reopened=Collection(phone.folder)
        reopened.privacy.load()
        reopened.privacy.observe(card) { reopened.scan() }
        var shared=false
        reopened.importCard(card.items(),publish={ shared=reopened.privacy.canPublish(it,false) })
        assertFalse(shared)
        assertEquals(1,reopened.returnTo(card,listOf(saved),releases))
        val fresh=inspect(source,releases)
        assertArrayEquals(privacyBytes(saved.digest),source.root.resolve(marker).readBytes())
        assertEquals(0,reopened.returnTo(fresh,listOf(saved),releases))
        val target=camera()
        assertEquals(2,reopened.returnTo(inspect(target,releases),listOf(saved),releases))
        assertArrayEquals(image,target.root.resolve(photo).readBytes())
        assertArrayEquals(privacyBytes(saved.digest),target.root.resolve(marker).readBytes())
    }

    @Test fun automaticImportLearnsNewPrivacyOnAnAlreadyImportedPhotoWithoutPublishing()=runBlocking {
        val drive=camera(photo)
        val phone=library()
        val before=inspect(drive,releases)
        val saved=phone.import(before.items().single())
        library().changePrivacy(before.items(),before,true,releases)
        val card=inspect(drive,releases)
        val auto=AutoImports({emptyMap()},{true})
        var shared=false
        for(target in listOf(phone,library())) {
            target.privacy.load()
            val report=auto.copyNew(card,card.items(),target,{true},{_,_->},{
                shared=target.privacy.canPublish(it,false)
            }) {}
            assertEquals(if(target===phone) 0 else 1,report.verified)
            assertFalse(shared)
            assertFalse(target.privacy.canPublish(saved,false))
        }
        assertEquals(card.index,inspect(drive,releases).index)
    }

    @Test fun reusedNamesAndDamagedOrCollidingMarkersCannotChangeAnotherOriginal() {
        val drive=camera(photo)
        val phone=library()
        val card=inspect(drive,releases)
        val saved=phone.import(card.items().single())
        val next=image.clone().apply { this[0]=42 }
        drive.root.resolve(photo).writeBytes(next)
        val reused=inspect(drive,releases)
        assertEquals(0,phone.changePrivacy(listOf(saved),reused,true,releases))
        assertFalse(drive.root.resolve(marker).exists())
        val replacement=phone.import(reused.items().single())
        assertEquals(false,phone.privacy.marked(replacement))
        val other=saved.digest.take(8)+"0".repeat(56)
        drive.root.resolve(photo).writeBytes(image)
        val flag=drive.root.resolve(marker)
        flag.parentFile!!.mkdirs()
        for(bytes in listOf(privacyBytes(other),"partial".toByteArray())) {
            flag.writeBytes(bytes)
            val fresh=inspect(drive,releases)
            for(mark in listOf(true,false)) {
                assertThrows(IllegalStateException::class.java) {
                    phone.changePrivacy(listOf(saved),fresh,mark,releases)
                }
                assertFalse(phone.privacy.canPublish(saved,false))
                assertArrayEquals(bytes,flag.readBytes())
            }
        }
    }

    @Test fun unreadableCardMarkerBlocksSharingAnExistingPhoneCopy() {
        val drive=camera(photo)
        val phone=library()
        phone.privacy.load()
        val local=phone.import(inspect(drive,releases).items().single())
        assertTrue(phone.privacy.canPublish(local,false))
        drive.root.resolve(marker).apply { parentFile!!.mkdirs();writeText("partial") }
        phone.privacy.observe(inspect(drive,releases)) { phone.scan() }
        assertNull(phone.privacy.marked(local))
        assertFalse(phone.privacy.canPublish(local,false))
        assertFalse(phone.privacy.canPublish(local,true))
    }

    @Test fun anInterruptedMarkerCannotPublishAnUnprotectedCameraPhoto() {
        val phone=library()
        val item=phone.import(inspect(camera(photo),releases).items().single())
        phone.changePrivacy(listOf(item),null,true,releases)
        val target=camera()
        val interrupted=object:Drive by target {
            override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                check(file.path.startsWith("DCIM/HMPRIV/"))
                error("Disconnected")
            }
        }
        val card=inspect(interrupted,releases)
        assertThrows(IllegalStateException::class.java) { phone.returnTo(card,listOf(item),releases) }
        assertFalse(target.root.resolve(photo).exists())
        assertFalse(phone.privacy.canPublish(item,false))
    }

    @Test fun unreadablePrivacyStorageBlocksSharingAndAFailedWriteKeepsTheWholeSelectionCovered() {
        val phone=library()
        val selected=inspect(camera(photo,raw),releases).items().map { phone.import(it) }
        phone.privacy.load()
        val damaged=phone.folder.resolve(".privacy").apply { writeText("unavailable") }
        val reopened=Collection(phone.folder)
        assertThrows(IllegalStateException::class.java) { reopened.privacy.load() }
        assertThrows(IllegalStateException::class.java) {
            phone.changePrivacy(selected,null,true,releases)
        }
        for(item in selected) {
            assertNull(reopened.privacy.marked(item))
            assertFalse(reopened.privacy.canPublish(item,true))
            assertEquals(true,phone.privacy.marked(item))
            assertFalse(phone.privacy.canPublish(item,false))
        }
        assertEquals("unavailable",damaged.readText())
    }

    @Test fun bothKindsOfPrivateBackupRetainTheFlag() {
        val drive=camera(photo)
        val start=inspect(drive,releases)
        library().changePrivacy(start.items(),start,true,releases)
        for(full in listOf(false,true)) {
            val zip=Archives.save(inspect(drive,releases),releases,folder.newFolder(),full) {}
            val restored=library()
            assertEquals(1,RestoreMedia.zip(zip.file,restored) {})
            val item=restored.scan().single()
            assertEquals(true,restored.privacy.marked(item))
            assertArrayEquals(image,item.open().use { it.readBytes() })
        }
    }
}
