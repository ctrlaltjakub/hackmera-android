package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.CancellationException

class DerivedMediaTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
    private val library by lazy { Collection(folder.newFolder()) }
    private val drive by lazy { TestDrive(folder.newFolder()).also { it.root.resolve("DCIM").mkdir() } }
    private val shot="DCIM/PICT0001.JPG"
    private val pixels=ByteArray(4096) { it.toByte() }

    private fun put(path:String,bytes:ByteArray)=File(drive.root,path).apply {
        parentFile!!.mkdirs()
        writeBytes(bytes)
    }

    // The Android suite verifies the actual EXIF JPEG writer. Use distinct
    // opaque payloads to exercise destination planning without a codec.
    private fun copy(path:String,data:ByteArray,developed:Boolean):Item {
        val source=(if(developed) "developed:" else "")+data.sha256()
        val item=Item(Entry(path,"input",data.size.toLong(),1234L),source=source)
        return library.store(item,data.sha256(),null,{}) { data.inputStream() }
    }

    @Test fun developedRecipeRoundTripsUnicodeAndAllSignedDialsWithoutSourceIdentifiers() {
        val base=Simulation.example()
        val values=dials.mapIndexed { i,dial -> if(i%2==0) dial.min else dial.max }
        val sim=base.copy(name="Żółć / 昼 🌙",values=values)
        for(width in listOf(800,960)) {
            val label=developedTag(width,sim)
            assertTrue(label.all { it.code in 32..126 })
            assertEquals(label,developedTag(width,sim.copy(id="another",enabled=false)))
            val capture=checkNotNull(developedCapture(label))
            assertEquals(capture,Raw.description(label))
            assertEquals(width,capture.width)
            assertEquals(sim.name,capture.name)
            assertEquals(56,capture.values!!.size)
            assertEquals(values,capture.values)
            assertFalse(capture.withRaw)
            assertNull(capture.target)
            assertNull(capture.battery)
            assertNull(capture.flash)
        }
    }

    @Test fun malformedOrNoncanonicalTagsCannotCreateARecipe() {
        val tag=developedTag(960,Simulation.example())
        val prefix=tag.substringBeforeLast('/')+"/"
        val badValues=Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(56) { -128 })
        for(bad in listOf("",tag.replace("960/","1280/"),tag.replace("960/","0960/"),tag+"=",
                tag.dropLast(2),tag+"/extra",prefix+badValues,prefix+"%%",
                DEVELOPED_TAG+"960//"+tag.substringAfterLast('/'),DEVELOPED_TAG+"A".repeat(513))) {
            assertNull(bad,developedCapture(bad))
            assertNull(bad,Raw.description(bad))
        }
        assertThrows(IllegalArgumentException::class.java) { developedTag(640,Simulation.example()) }
    }

    @Test fun explicitReturnReservesCameraAndBatchNumbersWrapsAroundAndSkipsVerifiedDuplicates() {
        val existing=put("DCIM/PICT9999.JPG",pixels)
        val raw=put("RAW/PICT0002.DNG",byteArrayOf(2))
        val orphan=put("HMETA/PICT0003.HMR",byteArrayOf(3))
        val original=copy(shot,pixels,false)
        val derived=copy(shot,pixels.clone().apply { this[0]=42 },true)
        val second=copy(shot,pixels.clone().apply { this[0]=43 },true)
        library.changePrivacy(listOf(derived),null,true,releases)
        val requested=listOf(derived,original,second,derived)
        val card=inspect(drive,releases)
        val targets=returnDestinations(card,requested) {}
        assertEquals(listOf(shot,"DCIM/PICT0004.JPG","DCIM/PICT0005.JPG"),targets.map { it.file.path })
        assertSame(original,targets.first())
        assertEquals(shot,derived.file.path)
        assertEquals(4,library.returnTo(card,targets,releases))
        val after=inspect(drive,releases)
        for(item in targets) assertArrayEquals(item.local!!.readBytes(),File(drive.root,item.file.path).readBytes())
        assertEquals(derived.digest,drive.readPrivacy(after.files.single { it.privacyMarker }))
        assertArrayEquals(pixels,existing.readBytes())
        assertArrayEquals(byteArrayOf(2),raw.readBytes())
        assertArrayEquals(byteArrayOf(3),orphan.readBytes())
        assertEquals(0,library.returnTo(after,returnDestinations(after,requested) {},releases))
        assertEquals(after.index,inspect(drive,releases).index)
    }

    @Test fun developedCopiesSkipTrailingMoviesAndIncomingVideoNumbersOnRepeat() {
        put("DCIM/PICT0046.JPG",byteArrayOf(1))
        put("DCIM/MOVI0047.avi",byteArrayOf(2))
        val first=copy(shot,pixels,true)
        fun targets(vararg items:Item)=returnDestinations(inspect(drive,releases),items.toList()) {}
        assertEquals("DCIM/PICT0048.JPG",targets(first).single().file.path)
        // The newest number can be a movie with a gap before it.
        put("VIDEO/MOVI0049.AVI",byteArrayOf(3))
        assertEquals("DCIM/PICT0050.JPG",targets(first).single().file.path)
        val video=copy("DCIM/MOVI0050.AVI",byteArrayOf(4),false)
        val second=copy(shot,pixels.clone().apply { this[0]=42 },true)
        val batch=targets(first,video,first,second)
        assertEquals(listOf(video.file.path,"DCIM/PICT0051.JPG","DCIM/PICT0052.JPG"),batch.map { it.file.path })
        assertEquals(3,library.returnTo(inspect(drive,releases),batch,releases))
        val retry=targets(video,first,second)
        assertEquals(batch.map { it.file.path },retry.map { it.file.path })
        assertEquals(0,library.returnTo(inspect(drive,releases),retry,releases))
    }

    @Test fun developedJpegNeverReusesAHiddenCopyAndSkipsMoviesAfterWrapping() {
        put("DCIM/PICT0001.JPG",pixels)
        put("DCIM/MOVI0001.AVI",byteArrayOf(1))
        put("VIDEO/MOVI0002.AVI",byteArrayOf(2))
        put("DCIM/MOVI9999.AVI",byteArrayOf(3))
        val derived=copy(shot,pixels,true)
        val card=inspect(drive,releases)
        val targets=returnDestinations(card,listOf(derived)) {}
        assertEquals("DCIM/PICT0003.JPG",targets.single().file.path)
        assertEquals(1,library.returnTo(card,targets,releases))
    }

    @Test fun existingCompanionOrNewReservationPreventsReusingAnIdenticalJpeg() {
        val existing=put(shot,pixels)
        val derived=copy("DCIM/PICT0050.JPG",pixels,true)
        val plain=copy(shot,pixels,false)
        fun destination(batch:List<Item>)=returnDestinations(inspect(drive,releases),batch) {}.last().file.path
        assertEquals(shot,destination(listOf(derived)))
        assertEquals("DCIM/PICT0002.JPG",destination(listOf(derived,plain)))
        put("HMETA/PICT0001.HMR",ByteArray(100))
        assertEquals("DCIM/PICT0002.JPG",destination(listOf(derived)))
        val initial=inspect(drive,releases)
        val plan=returnDestinations(initial,listOf(derived)) {}
        val conflict=put(plan.single().file.path,pixels.clone().apply { this[0]=31 })
        assertThrows(IllegalArgumentException::class.java) { library.returnTo(initial,plan,releases) }
        assertEquals(31,conflict.readBytes().first().toInt())
        assertArrayEquals(pixels,existing.readBytes())
    }

    @Test fun cancellationAndAnExhaustedNumberRangeNeverChangeCardOrPhone() {
        val derived=copy(shot,pixels,true)
        val card=inspect(drive,releases)
        val taken=(1..9999).map { n ->
            Entry("RAW/PICT"+n.toString().padStart(4,'0')+".DNG","token$n",1,0)
        }.associateBy { it.key }
        assertThrows(IllegalStateException::class.java) {
            returnDestinations(card.copy(index=card.index+taken),listOf(derived)) {}
        }
        assertThrows(CancellationException::class.java) {
            returnDestinations(card,listOf(derived)) { throw CancellationException() }
        }
        assertEquals(card.index,inspect(drive,releases).index)
        assertArrayEquals(pixels,derived.local!!.readBytes())
    }

    private val status=ImportStatus()
    private var reads=0
    private var broken=false
    private val watched by lazy {
        object:Drive by drive {
            override fun open(file:Entry):InputStream {
                reads++
                if(broken) throw IOException("Disconnected")
                return drive.open(file)
            }
        }
    }

    private fun results(card:Card,phone:List<Item>,stars:Boolean=false,active:()->Boolean={true}) =
        runBlocking {
            val found=linkedMapOf<String,Pair<String,Boolean>>()
            status.scan(card.items(),phone,stars,active) { item,hash,saved ->
                found[item.file.key]=hash to saved
            }
            found
        }

    @Test fun badgesAreVerifiedOnBothSidesAndCachedOnlyForThisCardAndPhoneList() {
        val image=put(shot,pixels)
        val card=inspect(watched,releases)
        val saved=library.import(card.items().single())
        val phone=listOf(saved)
        reads=0
        val trueResult=pixels.sha256() to true
        assertEquals(trueResult,results(card,phone)[shot])
        assertEquals(trueResult,results(card,phone,stars=true)[shot])
        assertEquals(1,reads)
        val altered=pixels.clone().apply { this[0]=91 }
        saved.local!!.writeBytes(altered)
        assertEquals(pixels.sha256() to false,results(card,listOf(saved))[shot])
        saved.local!!.writeBytes(pixels)
        assertEquals(trueResult,results(card,phone)[shot])
        val time=image.lastModified()
        image.writeBytes(altered)
        assertTrue(image.setLastModified(time))
        val fresh=inspect(watched,releases)
        assertEquals(card.index,fresh.index)
        assertEquals(altered.sha256() to false,results(fresh,phone)[shot])
    }

    @Test fun badgeScanAvoidsImpossibleReadsButStillResolvesFavouriteHashesAndRetriesFailures() {
        put(shot,pixels)
        put("DCIM/MOVI0002.AVI",byteArrayOf())
        val card=inspect(watched,releases)
        reads=0
        val empty=emptyList<Item>()
        assertEquals(mapOf(shot to ("" to false)),results(card,empty))
        assertEquals(0,reads)
        broken=true
        assertTrue(results(card,empty,stars=true).isEmpty())
        broken=false
        assertEquals(mapOf(shot to (pixels.sha256() to false)),results(card,empty,stars=true))
        assertEquals(2,reads)
    }

    @Test fun cancelledScanDoesNotReportOrCacheAPartialRead() {
        put(shot,ByteArray(512*1024))
        val card=inspect(watched,releases)
        reads=0
        val empty=emptyList<Item>()
        assertThrows(CancellationException::class.java) { results(card,empty,true) { reads==0 } }
        assertEquals(1,reads)
        assertEquals(false,results(card,empty,true)[shot]?.second)
        assertEquals(2,reads)
    }
}
