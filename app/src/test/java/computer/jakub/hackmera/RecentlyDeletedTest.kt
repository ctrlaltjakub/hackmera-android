package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class RecentlyDeletedTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
    private val library by lazy { Collection(folder.newFolder()) }
    private val original=ByteArray(4096) { it.toByte() }
    private val hmr=ByteArray(100).also { bytes ->
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,original.size)
            put(97,8)
            putInt(4,checksum(bytes,8))
        }
    }
    private val card by lazy {
        val drive=TestDrive(folder.newFolder())
        val dcim=drive.root.resolve("DCIM").apply { mkdir() }
        dcim.resolve("PICT0001.JPG").writeBytes(original)
        dcim.resolve("MOVI0002.AVI").writeBytes(ByteArray(4096) { 3 })
        val meta=drive.root.resolve("HMETA").apply { mkdir() }
        meta.resolve("PICT0001.HMR").writeBytes(hmr)
        inspect(drive,releases)
    }
    private val photo by lazy { card.items().single { it.type==MediaType.PHOTO } }
    private fun deleted():DeletedOriginal {
        val item=library.import(photo)
        return library.planDeletion(null,listOf(item),releases).execute().trashed.single()
    }

    @Test fun undoAfterReopeningKeepsPrivacyOriginalLocationMetadataAndPublicReceipts() {
        val items=card.items().map { library.import(it) }
        val jpeg=items.single { it.type==MediaType.PHOTO }
        assertNotNull(jpeg.shot())
        library.changePrivacy(listOf(jpeg),null,true,releases)
        val public=folder.newFile().apply { writeText("keep") }
        val link=File(jpeg.local!!.parentFile,"public-3").apply { writeText(public.toURI().toString()) }
        val skipped=mutableMapOf<String,Long>()
        val auto=AutoImports({ skipped }) { skipped.putAll(it);true }
        val result=library.planDeletion(null,items,releases).execute(auto::rememberDeletion)
        assertNull(result.failure)
        assertEquals(2,result.trashed.size)
        assertEquals(2,skipped.size)
        assertTrue(library.scan().isEmpty())
        assertFalse(link.exists())
        val reopened=Collection(library.folder)
        reopened.privacy.load()
        val entries=reopened.recentlyDeleted()
        assertEquals(result.trashed.toSet(),entries.toSet())
        val removed=entries.single { it.item.type==MediaType.PHOTO }.item
        assertTrue(removed.local!!.isFile)
        assertArrayEquals(original,removed.open().use { it.readBytes() })
        assertArrayEquals(hmr,removed.captureBytes())
        assertFalse(reopened.privacy.canPublish(removed,false))
        assertEquals(2,reopened.recoverDeleted(entries) { restored ->
            restored.forEach { skipped.remove(it.digest) }
        })
        assertTrue(skipped.isEmpty())
        assertEquals(items.toSet(),reopened.scan().toSet())
        assertTrue(reopened.recentlyDeleted().isEmpty())
        assertEquals(public.toURI().toString(),link.readText())
        assertEquals("keep",public.readText())
        assertFalse(reopened.privacy.canPublish(jpeg,false))
        assertThrows(IllegalStateException::class.java) { reopened.recoverDeleted(entries) }
        assertThrows(IllegalStateException::class.java) { reopened.purgeDeleted(entries) }
        assertEquals(items.toSet(),reopened.scan().toSet())
    }

    @Test fun purgeUsesExactlyThirtyDaysAndOnlyTouchesTheOldDeletion() {
        val first=deleted()
        val second=deleted()
        assertNotEquals(first.id,second.id)
        val bin=first.item.local!!.parentFile!!.parentFile!!.parentFile!!
        val unrelated=bin.resolve("private.txt").apply { writeText("keep") }
        assertEquals(30L*24*60*60*1000,first.expiresAt-first.deletedAt)
        assertEquals(0,library.purgeExpired(first.expiresAt-1))
        assertEquals(1,library.purgeDeleted(listOf(first)))
        assertEquals(listOf(second),library.recentlyDeleted())
        val active=library.import(photo)
        assertEquals(1,library.purgeExpired(second.expiresAt))
        assertTrue(library.recentlyDeleted().isEmpty())
        assertArrayEquals(original,active.local!!.readBytes())
        assertArrayEquals(hmr,active.captureBytes())
        assertEquals("keep",unrelated.readText())
        assertArrayEquals(original,photo.open().use { it.readBytes() })
    }

    @Test fun staleRestoreAndFailedPreferenceCommitLeaveTheBatchRecoverable() {
        val items=card.items().map { library.import(it) }
        val batch=library.planDeletion(null,items,releases).execute().trashed
        assertThrows(IllegalStateException::class.java) {
            library.recoverDeleted(batch) { error("Could not save preferences") }
        }
        assertEquals(batch.toSet(),library.recentlyDeleted().toSet())
        assertTrue(library.scan().isEmpty())
        val fresh=library.import(photo)
        assertThrows(IllegalStateException::class.java) {
            library.recoverDeleted(batch) { fail("Unexpected change to preferences") }
        }
        assertEquals(listOf(fresh),library.scan())
        assertEquals(batch.toSet(),library.recentlyDeleted().toSet())
        val other=Collection(folder.newFolder())
        assertThrows(IllegalStateException::class.java) { other.purgeDeleted(batch) }
        assertThrows(IllegalStateException::class.java) { other.recoverDeleted(batch) }
        assertTrue(batch.all { it.item.local!!.isFile })
    }

    @Test fun alteredEntriesForeignFilesAndLinksAreNeitherRestoredNorAutomaticallyPurged() {
        for(change in listOf("original","shot.hmr","item.json","extra","symbolic","timestamp")) {
            val entry=deleted()
            val file=entry.item.local!!
            val dir=file.parentFile!!
            val external=folder.newFile().apply { writeBytes(original) }
            when(change) {
                "symbolic" -> {
                    check(file.delete())
                    Files.createSymbolicLink(file.toPath(),external.toPath())
                }
                "extra" -> dir.resolve("keep").writeText("unrelated")
                "timestamp" -> {
                    val holder=dir.parentFile!!
                    val backdated=entry.id.replaceBefore('-', "1")
                    check(holder.renameTo(File(holder.parentFile,backdated)))
                }
                else -> dir.resolve(change).apply {
                    writeBytes(readBytes().apply { this[lastIndex]=(last()+1).toByte() })
                }
            }
            assertThrows(IllegalStateException::class.java) { library.recoverDeleted(listOf(entry)) }
            assertThrows(IllegalStateException::class.java) { library.purgeDeleted(listOf(entry)) }
            assertEquals(0,library.purgeExpired(Long.MAX_VALUE))
            assertArrayEquals(original,external.readBytes())
            if(change!="timestamp") assertTrue(file.exists())
            assertTrue(library.scan().isEmpty())
        }
    }
}
