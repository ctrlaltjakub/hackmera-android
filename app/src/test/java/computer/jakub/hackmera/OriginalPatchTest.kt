package computer.jakub.hackmera

import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.camera.prefix
import computer.jakub.hackmera.media.GalleryException
import computer.jakub.hackmera.media.GalleryIssue
import computer.jakub.hackmera.media.OriginalPatch
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Base64

class OriginalPatchTest {
    private val pixels=ByteArray(180_000) { (it*7).toByte() }
    private val camera="Exif\u00002025:03:21:12:34:56".toByteArray()
    private val dated="Exif\u00002025:03:21 12:34:56+01:00,rotation=90".toByteArray()

    private fun patch(before:ByteArray,after:ByteArray)=OriginalPatch.verified(
        { before.inputStream() },before.size.toLong(),before.sha256(),{ after.inputStream() },after.size.toLong())

    @Test fun changingHeaderLengthInEitherDirectionPreservesExactOriginalAndMarks() {
        for((old,new) in listOf(camera to dated,dated to camera,camera to camera.copyOf().apply { this[0]=42 })) {
            val before=old+pixels
            val after=new+pixels
            val value=patch(before,after)
            val saved=OriginalPatch.fromJson(JSONObject(value.json().toString()))
            assertEquals(value,saved)
            assertEquals(after.sha256(),saved.sharedHash)
            assertEquals(after.size.toLong(),saved.sharedSize)
            assertEquals(if(old.size==new.size) 1 else old.size,saved.prefix.size)
            assertEquals(if(old.size==new.size) 1 else new.size,saved.skip)
            saved.open(after.inputStream()).use {
                assertEquals(before.size,it.available())
                assertTrue(it.markSupported())
                it.mark(1024)
                assertEquals(before.first().toInt(),it.read())
                assertArrayEquals(before.copyOfRange(1,513),it.prefix(512))
                it.reset()
                assertArrayEquals(before,it.readBytes())
            }
        }
    }

    @Test fun identicalMovieIsStreamedOncePerSourceAndStoresNoPayload() {
        val bytes=ByteArray(4*1024*1024) { (it*31).toByte() }
        val size=bytes.size.toLong()
        val digest=bytes.sha256()
        var originals=0
        var copies=0
        val value=OriginalPatch.verified({ originals++;bytes.inputStream() },size,digest,
            { copies++;bytes.inputStream() },size)
        assertEquals(1,originals)
        assertEquals(1,copies)
        assertEquals(0,value.skip)
        assertTrue(value.prefix.isEmpty())
        assertArrayEquals(bytes,value.open(bytes.inputStream()).use { it.readBytes() })
        bytes[1234]++
        assertThrows(GalleryException::class.java) { value.open(bytes.inputStream()).use { it.readBytes() } }
    }

    @Test fun aChangedHeaderHiddenByThePatchIsStillDetectedAlongWithBodyDamageAndLengthChanges() {
        val shared=dated+pixels
        val value=patch(camera+pixels,shared)
        for(changed in listOf(shared.copyOf().apply { this[3]++ },shared.copyOf().apply { this[lastIndex]++ },
            shared.copyOf(2),shared.copyOf(shared.size-1),shared+1.toByte())) {
            var closed=false
            val input=object:ByteArrayInputStream(changed) {
                override fun close() { closed=true;super.close() }
            }
            val failure=assertThrows(GalleryException::class.java) {
                value.open(input).use { it.readBytes() }
            }
            assertEquals(GalleryIssue.CHANGED,failure.issue)
            assertTrue(closed)
        }
    }

    @Test fun originalAndSharedLengthsAndDigestAreCheckedBeforeMigration() {
        val a=camera+pixels
        val b=dated+pixels
        val digest=a.sha256()
        val size=a.size.toLong()
        val length=b.size.toLong()
        for(delta in listOf(-1L,1L)) {
            assertThrows(IllegalStateException::class.java) {
                OriginalPatch.verified({ a.inputStream() },size+delta,digest,{ b.inputStream() },length)
            }
            assertThrows(IllegalStateException::class.java) {
                OriginalPatch.verified({ a.inputStream() },size,digest,{ b.inputStream() },length+delta)
            }
        }
        val failure=assertThrows(GalleryException::class.java) {
            OriginalPatch.verified({ a.inputStream() },size,b.sha256(),{ b.inputStream() },length)
        }
        assertEquals(GalleryIssue.READ,failure.issue)
    }

    @Test fun bodyChangesOutsideTheSampleOrChangingDuringVerificationCannotBeAdopted() {
        val before=camera+pixels
        val after=dated+pixels
        val changed=after.copyOf().apply { this[lastIndex-17]++ }
        assertThrows(GalleryException::class.java) { patch(before,changed) }
        var reads=0
        assertThrows(GalleryException::class.java) {
            OriginalPatch.verified({ before.inputStream() },before.size.toLong(),before.sha256(),
                { (if(reads++==0) after else changed).inputStream() },after.size.toLong())
        }
    }

    @Test fun theRecordCannotStoreMostOfAnImageOrAnUnboundedPrefix() {
        val tail=ByteArray(100) { 3 }
        val short=ByteArray(10) { 5 }
        val longer=ByteArray(101) { 7 }
        assertThrows(IllegalArgumentException::class.java) { patch(longer+tail,short+tail) }
        assertThrows(IllegalArgumentException::class.java) { patch(camera+short,dated+short) }
        assertThrows(IllegalArgumentException::class.java) { patch(pixels,ByteArray(65_537)+pixels) }
        val json=patch(camera+pixels,dated+pixels).json()
        fun invalid(key:String,value:Any) {
            assertThrows(IllegalArgumentException::class.java) {
                OriginalPatch.fromJson(JSONObject(json.toString()).put(key,value))
            }
        }
        invalid("skip",-1)
        invalid("skip",1L shl 32)
        invalid("sharedSize",12)
        invalid("sharedHash","garbage")
        invalid("prefix",Base64.getEncoder().encodeToString(ByteArray(65_537)))
    }
}
