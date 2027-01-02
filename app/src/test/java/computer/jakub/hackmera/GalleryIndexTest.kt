package computer.jakub.hackmera

import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.MediaType
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.GalleryIndex
import computer.jakub.hackmera.ui.GalleryDisplay
import computer.jakub.hackmera.ui.GalleryTags
import computer.jakub.hackmera.ui.GalleryMerge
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

    @Test fun refreshingAnAlbumDoesNotTemporarilyTurnEveryNegativeIntoASecondTile() {
        val view=GalleryDisplay()
        val photo=jpeg.copy(digest=first)
        val negative=raw.copy(digest=second)
        val local=listOf(photo,negative)
        val start=view.pending(null,local,emptyList())
        assertEquals(setOf(negative.key),start.deferredRaw)
        assertTrue(start.pairedPhotos.isEmpty())
        view.verified(null,local,emptyList(),setOf(photo.key,negative.key),start)
        val labels=mapOf(photo.key to GalleryTags(look="ONE"))
        view.labeled(labels)
        val refresh=view.pending(null,local.reversed()+other,emptyList())
        assertEquals(setOf(photo.key),refresh.pairedPhotos)
        assertEquals(setOf(negative.key),refresh.deferredRaw)
        assertEquals(labels,refresh.labels)
        val removed=view.pending(null,listOf(negative),emptyList())
        assertTrue(removed.deferredRaw.isEmpty())
        assertTrue(removed.pairedPhotos.isEmpty())
        // A changed capture record has the same Item.key. Reusing the
        // former badge here would imply an unverified relationship.
        val replaced=listOf(photo.copy(recordDigest=second),negative)
        val pending=view.pending(null,replaced,emptyList())
        assertTrue(pending.pairedPhotos.isEmpty())
        assertTrue(pending.labels.isEmpty())
        view.verified(null,replaced,emptyList(),emptySet(),pending)
        assertTrue(view.pending(null,replaced,emptyList()).deferredRaw.isEmpty())
    }

    @Test fun mergedTimelineUsesOnlyVerifiedBytesEvenWhenNamesOrNumbersChange() {
        val moved=jpeg.copy(file=jpeg.file.copy(path="DCIM/PICT0002.JPG"),digest=first)
        val reused=jpeg.copy(digest=second)
        val merged=GalleryMerge(listOf(moved,reused),listOf(jpeg),emptyMap(),mapOf(jpeg.key to moved),
            mapOf(jpeg.key to ImportCheck(first,true)))
        assertEquals(listOf(moved,reused),merged.items)
        assertEquals(moved.key,merged.resolve(jpeg.key))
        assertEquals(reused.key,merged.resolve(reused.key))
        assertEquals(true,merged.checks[moved.key]?.saved)
        assertEquals(false,merged.checks[reused.key]?.saved)
        val failed=GalleryMerge(listOf(reused),listOf(jpeg),emptyMap(),emptyMap(),emptyMap())
        assertEquals(listOf(reused,jpeg),failed.items)
        assertNull(failed.checks[reused.key])
        assertNull(failed.checks[jpeg.key])
    }

    @Test fun completePairPrefersLocalAndPartialPairOffersImportOfOnlyTheMissingOriginal() {
        val image=jpeg.copy(digest=first)
        val negative=raw.copy(digest=second)
        val linked=mapOf(jpeg.key to image)
        val partial=mapOf(jpeg.key to ImportCheck(first,true),raw.key to ImportCheck("",false))
        val split=GalleryMerge(listOf(image),listOf(jpeg,raw),pairs,linked,partial)
        assertEquals(listOf(jpeg,raw),split.items)
        assertEquals(pairs,split.pairs)
        assertEquals(jpeg.key,split.resolve(image.key))
        assertEquals(true,split.present(jpeg))
        assertEquals(false,split.present(raw))
        assertEquals(image,split.phoneCopy(jpeg))
        assertEquals(listOf(raw),GalleryIndex(split.pairs,split.checks).importBatch(listOf(jpeg),false,true))
        val localPair=mapOf(image.key to negative,negative.key to image)
        val full=GalleryMerge(listOf(image,negative),listOf(jpeg,raw),pairs+localPair,linked+(raw.key to negative),
            partial+(raw.key to ImportCheck(second,true)))
        assertEquals(listOf(image,negative),full.items)
        assertEquals(localPair,full.pairs)
        assertEquals(image.key,full.resolve(jpeg.key))
        assertTrue(requireNotNull(GalleryIndex(full.pairs,full.checks).cameraReturn(listOf(image))).missing.isEmpty())
        val moved=GalleryMerge(listOf(image,negative),listOf(jpeg),localPair,linked,
            mapOf(jpeg.key to ImportCheck(first,true)))
        assertEquals(true,moved.present(image))
        assertEquals(false,moved.present(negative))
        assertEquals(listOf(negative),requireNotNull(
            GalleryIndex(moved.pairs,moved.checks).cameraReturn(listOf(image))).missing)
    }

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

    @Test fun batchSkipsEachVerifiedOriginalAndRetriesOnlyUncheckedOrMissingFiles() {
        val saved=mapOf(jpeg.key to ImportCheck(first,true),raw.key to ImportCheck(second,true))
        val complete=GalleryIndex(pairs,saved)
        val visible=listOf(jpeg)
        assertTrue(complete.importBatch(visible,newOnly=false,grouped=true).isEmpty())
        assertEquals(listOf(jpeg,raw),complete.originals(visible))
        assertEquals(listOf(other),complete.importBatch(visible+other,newOnly=false,grouped=true))

        val unknown=GalleryIndex(pairs,saved-raw.key)
        assertEquals(listOf(raw),unknown.importBatch(visible,newOnly=false,grouped=true))
        assertTrue(unknown.importBatch(visible,newOnly=true,grouped=true).isEmpty())
        val removed=GalleryIndex(pairs,saved+(raw.key to ImportCheck(second,false)))
        assertEquals(listOf(raw),removed.importBatch(visible,newOnly=false,grouped=true))
        assertEquals(listOf(raw),removed.importBatch(visible,newOnly=true,grouped=true))
        assertEquals(listOf(raw),removed.importBatch(visible,newOnly=false,grouped=false))
        assertTrue(removed.importBatch(visible,newOnly=true,grouped=false).isEmpty())
        val jpegOnly=GalleryIndex(pairs,saved+(jpeg.key to ImportCheck(first,false)))
        assertEquals(listOf(jpeg),jpegOnly.importBatch(listOf(raw),newOnly=false,grouped=false))
        val none=GalleryIndex(pairs)
        assertEquals(listOf(jpeg,raw),none.importBatch(listOf(jpeg,raw),newOnly=false,grouped=true))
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

    @Test fun cameraReturnWaitsForProofAndSkipsExistingShotsEvenInMixedSelections() {
        val saved=mapOf(jpeg.key to ImportCheck(first,true),raw.key to ImportCheck(second,true))
        val both=listOf(jpeg,raw)
        assertNull(GalleryIndex(pairs,saved-raw.key).cameraReturn(listOf(jpeg)))
        val complete=GalleryIndex(pairs,saved)
        assertTrue(requireNotNull(complete.cameraReturn(both)).originals.isEmpty())
        assertTrue(requireNotNull(complete.cameraReturn(listOf(raw))).missing.isEmpty())
        assertNull(complete.cameraReturn(both+other))
        val mixed=GalleryIndex(pairs,saved+(other.key to ImportCheck("3".repeat(64),false)))
        val transfer=requireNotNull(mixed.cameraReturn(both+other))
        assertEquals(listOf(other),transfer.missing)
        assertEquals(listOf(other),transfer.originals)
    }

    @Test fun cameraReturnCountsOnlyTheMissingHalfButChecksTheEntirePairBeforeWriting() {
        val index=GalleryIndex(pairs,mapOf(jpeg.key to ImportCheck(first,true),raw.key to ImportCheck(second,false)))
        val transfer=requireNotNull(index.cameraReturn(listOf(jpeg)))
        assertEquals(listOf(raw),transfer.missing)
        assertEquals(listOf(jpeg,raw),transfer.originals)
        assertEquals(transfer,index.cameraReturn(listOf(jpeg,raw)))
    }
}
