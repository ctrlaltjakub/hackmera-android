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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class CardTurnsTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
    private val disk by lazy { TestDrive(folder.newFolder()) }
    private val library by lazy { Collection(folder.newFolder()) }
    private val jpeg="DCIM/PICT0001.JPG"
    private val rot="HMETA/PICT0001.ROT"
    private val pixels=ByteArray(4096) { it.toByte() }
    private val hash=pixels.sha256()
    private fun put(path:String,bytes:ByteArray)=disk.root.resolve(path).apply {
        parentFile!!.mkdirs()
        writeBytes(bytes)
    }
    private fun card(drive:Drive=disk)=inspect(drive,releases)
    private fun Card.plan(angle:Int)=planTurns(emptyList(),mapOf(hash to angle)) {}
    private fun incoming()=card().planTurns(emptyList(),emptyMap()) {}.incoming
    private fun File.replace(bytes:ByteArray) {
        val time=lastModified()
        check(length()==bytes.size.toLong())
        writeBytes(bytes)
        check(setLastModified(time))
    }
    private fun duringWrite(action:(File)->Unit):Drive=object:Drive by disk {
        override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
            disk.writeNew(file,write)
            action(File(file.token))
        }
    }

    @Test fun packetMatchesFirmwareLayoutAndRejectsDamageOrInvalidAngles() {
        val turn=CardTurn.from("abc".toByteArray(),2)
        val bytes=turn.bytes()
        assertEquals("4852543185686865030000000be9471a02000000"+
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",bytes.hex())
        assertEquals(turn,CardTurn.parse(bytes))
        for(i in bytes.indices) for(bit in 0..7) {
            val damaged=bytes.clone()
            damaged[i]=(damaged[i].toInt() xor (1 shl bit)).toByte()
            assertNull(CardTurn.parse(damaged))
        }
        assertNull(CardTurn.parse(bytes.copyOf(51)))
        assertNull(CardTurn.parse(bytes.copyOf(53)))
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(16,4)
            putInt(4,checksum(bytes,8))
        }
        assertNull(CardTurn.parse(bytes))
    }

    @Test fun anotherTurnOnAnOpenCardSkipsUnrelatedPhotosAndStillVerifiesTheTarget() {
        put(jpeg,pixels)
        val different=pixels.copyOf(7000)
        put("DCIM/PICT0002.JPG",different)
        put("HMETA/PICT0002.ROT",CardTurn.from(different,1).bytes())
        val current=card(object:Drive by disk {
            override fun open(file:Entry):InputStream {
                assertNotEquals("PICT0002",file.base)
                return disk.open(file)
            }
        })
        val phone=Item(Entry(jpeg,"phone",pixels.size.toLong(),0),digest=hash)
        val plan=current.planTurns(listOf(phone),mapOf(hash to 2),initial=false) {}
        assertEquals(jpeg,plan.changes.single().photo.key)
        assertTrue(plan.incoming.isEmpty())
        library.writeTurns(current,plan.changes,releases) {}
        assertEquals(2,incoming()[hash])
        assertEquals(1,incoming()[different.sha256()])
    }

    @Test fun followsRenumberedOriginalIgnoresReusedSlotAndOnlyWritesChanges() {
        val other=pixels.clone().also { it[7]++ }
        val source=put(jpeg,other)
        val old=CardTurn.from(pixels,1).bytes()
        val stale=put(rot,old)
        val renamed=put("DCIM/PICT0002.jpg",pixels)
        val receipt=put("HMETA/PICT0002.HMR",ByteArray(100) { 5 })
        val phone=Item(Entry(jpeg,"phone",pixels.size.toLong(),source.lastModified()),digest=hash)
        assertTrue(incoming().isEmpty())
        val initial=card()
        val plan=initial.planTurns(listOf(phone),mapOf(hash to 3)) {}
        assertEquals("DCIM/PICT0002.JPG",plan.changes.single().photo.key)
        library.writeTurns(initial,plan.changes,releases) {}
        assertEquals(mapOf(hash to 3),incoming())
        val unchanged=card()
        assertTrue(unchanged.plan(3).changes.isEmpty())
        library.writeTurns(unchanged,unchanged.plan(3).changes,releases) { fail("Unexpected write") }
        library.writeTurns(unchanged,unchanged.plan(0).changes,releases) {}
        assertEquals(mapOf(hash to 0),incoming())
        assertTrue(card().plan(0).changes.isEmpty())
        assertArrayEquals(old,stale.readBytes())
        assertArrayEquals(other,source.readBytes())
        assertArrayEquals(pixels,renamed.readBytes())
        assertArrayEquals(ByteArray(100) { 5 },receipt.readBytes())
    }

    @Test fun damagedMarkerBlocksReplacementAndAnIncorrectDigestIsNeverAdopted() {
        put(jpeg,pixels)
        val wrong=CardTurn.from(pixels,2).copy(digest=byteArrayOf(4).sha256())
        put(rot,wrong.bytes())
        assertTrue(incoming().isEmpty())
        for(bytes in listOf(ByteArray(51),ByteArray(52),ByteArray(53))) {
            val invalid=put(rot,bytes)
            assertTrue(incoming().isEmpty())
            assertThrows(IllegalStateException::class.java) { card().plan(1) }
            assertArrayEquals(bytes,invalid.readBytes())
        }
    }

    @Test fun conflictingCopiesHaveNoIncomingWinnerButOnePhoneChoiceRepairsThemAll() {
        for(number in 1..3) {
            put("DCIM/PICT000$number.JPG",pixels)
            put("HMETA/PICT000$number.ROT",CardTurn.from(pixels,if(number==2) 1 else 2).bytes())
        }
        assertTrue(incoming().isEmpty())
        val before=card()
        val plan=before.plan(3)
        assertEquals(3,plan.changes.size)
        library.writeTurns(before,plan.changes,releases) {}
        assertEquals(mapOf(hash to 3),incoming())
        assertTrue(card().plan(3).changes.isEmpty())
    }

    @Test fun cancellationBeforePublishingLeavesTheExistingTurnIntact() {
        val original=put(jpeg,pixels)
        val old=put(rot,CardTurn.from(pixels,1).bytes())
        var staged=false
        val before=card(duringWrite { staged=true })
        assertThrows(CancellationException::class.java) {
            library.writeTurns(before,before.plan(2).changes,releases) {
                if(staged) throw CancellationException("Disconnected")
            }
        }
        assertEquals(mapOf(hash to 1),incoming())
        assertArrayEquals(pixels,original.readBytes())
        assertEquals(listOf(old),old.parentFile!!.listFiles()!!.toList())
    }

    @Test fun interruptionDuringRenameCanBeRetriedWithoutEditingThePhoto() {
        val original=put(jpeg,pixels)
        put(rot,CardTurn.from(pixels,3).bytes())
        val before=card(object:Drive by disk {
            override fun rename(file:Entry,name:String):Entry=throw IOException("Unplugged")
        })
        assertThrows(IOException::class.java) {
            library.writeTurns(before,before.plan(1).changes,releases) {}
        }
        val retry=card()
        library.writeTurns(retry,retry.plan(1).changes,releases) {}
        assertEquals(mapOf(hash to 1),incoming())
        assertArrayEquals(pixels,original.readBytes())
    }

    @Test fun rechecksTheJpegAndOldMarkerAfterStagingEvenWithIdenticalSizesAndTimes() {
        for(changePhoto in listOf(true,false)) {
            val photo=put(jpeg,pixels)
            val marker=put(rot,CardTurn.from(pixels,1).bytes())
            val replacement=pixels.clone().also { it[0]++ }
            val before=card(duringWrite {
                if(changePhoto) photo.replace(replacement)
                else marker.replace(CardTurn.from(pixels,3).bytes())
            })
            assertThrows(IllegalStateException::class.java) {
                library.writeTurns(before,before.plan(2).changes,releases) {}
            }
            assertArrayEquals(if(changePhoto) replacement else pixels,photo.readBytes())
            assertEquals(if(changePhoto) 1 else 3,CardTurn.parse(marker.readBytes())?.angle)
        }
    }
}
