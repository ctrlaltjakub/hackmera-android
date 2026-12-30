package computer.jakub.hackmera

import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.GalleryIndex
import computer.jakub.hackmera.ui.ImportCheck
import org.junit.Assert.*
import org.junit.Test

class GalleryIndexTest {
    private val jpeg=Item(Entry("DCIM/PICT0001.JPG","jpeg",150,42),source="one")
    private val raw=Item(Entry("RAW/PICT0001.DNG","raw",1024,42),source="one")
    private val other=raw.copy(source="two")
    private val pairs=mapOf(jpeg.key to raw,raw.key to jpeg)
    private val first="1".repeat(64)
    private val second="2".repeat(64)

    @Test fun onlyVerifiedCompanionsFoldIntoTheAllView() {
        val files=listOf(jpeg,raw,other)
        val index=GalleryIndex(pairs)
        val visible=files.filter { index.inCategory(it,null) }
        assertEquals(listOf(jpeg,other),visible)
        assertTrue(index.matchesName(jpeg,"0001.dng",true))
        assertFalse(index.matchesName(jpeg,"0001.dng",false))
        assertEquals(listOf(raw,other),files.filter { index.inCategory(it,MediaType.RAW) })
        assertEquals(listOf(jpeg),files.filter { index.inCategory(it,MediaType.PHOTO) })
        assertEquals(files,index.originals(visible))
        assertEquals(files,index.originals(files))
        assertTrue(files.all { GalleryIndex(emptyMap()).inCategory(it,null) })
    }

    @Test fun unknownAndPartiallyImportedPairsCannotClaimBothFilesAreOnPhone() {
        val one=mapOf(jpeg.key to ImportCheck(first,true))
        val unknown=GalleryIndex(pairs,one)
        assertNull(unknown.saved(jpeg))
        assertNull(unknown.saved(raw))
        assertTrue(unknown.missing(listOf(jpeg)).isEmpty())
        val partial=GalleryIndex(pairs,one+(raw.key to ImportCheck("",false)))
        assertEquals(false,partial.saved(jpeg))
        assertEquals(false,partial.saved(raw))
        assertEquals(listOf(raw),partial.missing(listOf(jpeg)))
        assertEquals(true,partial.saved(jpeg,grouped=false))
        assertEquals(false,partial.saved(raw,grouped=false))
        assertTrue(partial.missing(listOf(jpeg),grouped=false).isEmpty())
        assertEquals(listOf(raw),partial.missing(listOf(raw),grouped=false))
        val complete=GalleryIndex(pairs,one+(raw.key to ImportCheck(second,true)))
        assertEquals(true,complete.saved(jpeg))
        assertEquals(true,complete.saved(raw))
        assertNull(complete.saved(other))
        assertTrue(complete.missing(listOf(jpeg,other)).isEmpty())
    }

    @Test fun batchHidesOnlyWhenEveryOriginalInViewIsVerifiedOnPhone() {
        val saved=mapOf(jpeg.key to ImportCheck(first,true),raw.key to ImportCheck(second,true))
        val complete=GalleryIndex(pairs,saved)
        val visible=listOf(jpeg)
        assertTrue(complete.importBatch(visible,newOnly=false,grouped=true).isEmpty())
        assertEquals(listOf(jpeg,raw),complete.originals(visible))
        assertEquals(listOf(jpeg,raw,other),complete.importBatch(visible+other,newOnly=false,grouped=true))

        val unknown=GalleryIndex(pairs,saved-raw.key)
        assertEquals(listOf(jpeg,raw),unknown.importBatch(visible,newOnly=false,grouped=true))
        assertTrue(unknown.importBatch(visible,newOnly=true,grouped=true).isEmpty())
        val removed=GalleryIndex(pairs,saved+(raw.key to ImportCheck(second,false)))
        assertEquals(listOf(jpeg,raw),removed.importBatch(visible,newOnly=false,grouped=true))
        assertEquals(listOf(raw),removed.importBatch(visible,newOnly=true,grouped=true))
        assertEquals(listOf(jpeg,raw),removed.importBatch(visible,newOnly=false,grouped=false))
        assertTrue(removed.importBatch(visible,newOnly=true,grouped=false).isEmpty())
    }

    @Test fun starsFollowVerifiedBytesAcrossSourcesAndNeverJustAReusedFileNumber() {
        val index=GalleryIndex(pairs,mapOf(jpeg.key to ImportCheck(first,false)),setOf(first))
        assertTrue(index.favorite(jpeg))
        assertTrue(index.favorite(raw))
        assertFalse(index.favorite(other))
        assertTrue(index.favorite(other.copy(digest=first)))
        assertFalse(index.favorite(jpeg.copy(digest=second)))
        assertFalse(GalleryIndex(pairs,mapOf(jpeg.key to ImportCheck("",false)),setOf(first)).favorite(jpeg))
    }
}
