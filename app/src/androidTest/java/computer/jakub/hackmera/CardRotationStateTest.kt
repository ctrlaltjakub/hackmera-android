package computer.jakub.hackmera

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.PhotoPrivacy
import computer.jakub.hackmera.media.Rotations
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.UUID

/** Private scratch preferences and synthetic move receipts, no gallery or USB. */
@RunWith(AndroidJUnit4::class) class CardRotationStateTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    private val name="rotation-sync-test-"+UUID.randomUUID()
    private val prefs=context.getSharedPreferences(name,0)
    private val photo=byteArrayOf(1).sha256()
    private val raw=byteArrayOf(2).sha256()
    private val reused=byteArrayOf(3).sha256()
    private fun key(hash:String)="original:$hash"

    @After fun cleanup() { context.deleteSharedPreferences(name) }

    @Test fun rapidTurnsSurviveReconnectAndAnExplicitResetWinsOverOldExports() {
        val first=Rotations(prefs)
        repeat(3) { first.rotate(key(photo),key(raw)) }
        val inFlight=first.forCard(emptyList())
        assertEquals(mapOf(photo to 3,raw to 3),inFlight)
        val next=Rotations(prefs)
        next.rotate(key(raw))
        assertTrue(next.adoptCard(inFlight).isEmpty())
        next.recover(key(photo),3)
        val reset=mapOf(photo to 0,raw to 0)
        assertEquals(reset,next.forCard(emptyList()))
        assertEquals(reset,Rotations(prefs).forCard(emptyList()))
        assertEquals(0,next.get(key(photo)))
        assertEquals(0,next.get(key(raw)))
    }

    @Test fun incomingTurnsUpdateOnlyUntilEditedAndDoNotEchoToOtherCards() {
        val first=Rotations(prefs)
        val changed=first.adoptCard(mapOf(photo to 2))
        assertTrue(first.affected(key(photo),changed))
        assertFalse(first.affected(key(raw),changed))
        assertTrue(first.adoptCard(mapOf(photo to 2)).isEmpty())
        assertTrue(first.forCard(emptyList(),setOf(photo)).isEmpty())
        val next=Rotations(prefs)
        assertEquals(2,next.get(key(photo)))
        next.adoptCard(mapOf(photo to 0))
        next.recover(key(photo),3)
        assertEquals(0,next.get(key(photo)))
        next.rotate(key(photo))
        assertTrue(next.adoptCard(mapOf(photo to 3)).isEmpty())
        assertEquals(mapOf(photo to 1),next.forCard(emptyList()))
        assertThrows(IllegalArgumentException::class.java) { next.adoptCard(mapOf(raw to 4)) }
        assertThrows(IllegalArgumentException::class.java) { next.adoptCard(mapOf("PICT0001" to 3)) }
    }

    @Test fun oldPhoneAndCardOnlyEditsRequireContentEvidenceNeverAListingAlias() {
        val item=Item(Entry("DCIM/PICT0001.JPG","one",30,90),source="c",digest=photo)
        val listing=item.copy(digest="")
        prefs.edit().putInt("rotation:"+key(photo).toByteArray().sha256(),2)
            .putInt("rotation:"+key(raw).toByteArray().sha256(),3)
            .putInt("rotation:"+listing.rotationKey.toByteArray().sha256(),1).apply()
        val saved=Rotations(prefs)
        assertTrue(saved.forCard(listOf(listing,item.copy(digest=reused))).isEmpty())
        assertEquals(mapOf(photo to 2,raw to 3),saved.forCard(listOf(item),setOf(raw)))
        assertTrue(saved.adoptCard(mapOf(photo to 1,raw to 0)).isEmpty())
        saved.recover(key(photo),3)
        assertEquals(2,saved.get(key(photo)))
        saved.recover(key(reused),1)
        assertEquals(mapOf(reused to 1),saved.forCard(emptyList()))
    }

    @Test fun onlyExactCameraCandidatesRebuildTheLegacyIndexAndScheduleOnce() {
        val item=Item(Entry("DCIM/PICT0001.JPG","one",30,90),source="c",digest=photo)
        val listing=item.listingKey.toByteArray().sha256()
        val owner=key(photo).toByteArray().sha256()
        prefs.edit().putInt("rotation:$owner",0).putInt("rotation:$listing",3)
            .putString("photo:$listing",owner).apply()
        val saved=Rotations(prefs)
        assertTrue(saved.needsCandidates(emptyList()))
        assertFalse(saved.needsCandidates(listOf(item)))
        assertFalse(saved.matchCandidates(setOf("",item.listingKey,reused)))
        assertTrue(saved.matchCandidates(setOf(photo,reused)))
        val reopened=Rotations(prefs)
        assertFalse(reopened.needsCandidates(emptyList()))
        assertFalse(reopened.matchCandidates(setOf(photo)))
        assertEquals(mapOf(photo to 0),reopened.forCard(emptyList()))
    }

    @Test fun archiveCanRestoreAnExplicitResetButNeverUndoANewerPhoneChoice() {
        val store=Rotations(prefs)
        store.recover(key(photo),0)
        assertTrue(store.forCard(emptyList()).isEmpty())
        store.recoverArchive(key(photo),0)
        store.recover(key(photo),3)
        assertEquals(mapOf(photo to 0),store.forCard(emptyList()))
        store.rotate(key(photo))
        store.recoverArchive(key(photo),0)
        assertEquals(mapOf(photo to 1),Rotations(prefs).forCard(emptyList()))
    }

    @Test fun movedRawAndCardOnlyJpegShareLatestOfflineTurnAcrossRestarts() {
        val privacy=PhotoPrivacy(folder.newFolder())
        privacy.change(setOf(raw),true)
        privacy.rememberPair(raw,photo)
        val first=Rotations(prefs)
        first.rotate(key(photo))
        repeat(2) { first.rotate(key(raw)) }
        val next=Rotations(prefs)
        val changed=next.linkMoved(privacy)
        assertTrue(next.affected(key(photo),changed))
        assertEquals(2,next.get(key(photo)))
        assertTrue(next.linkMoved(privacy).isEmpty())
        next.rotate(key(photo))
        assertEquals(3,next.get(key(raw)))
        assertEquals(mapOf(photo to 3,raw to 3),Rotations(prefs).forCard(emptyList()))
        assertEquals(true,privacy.markedFrame(key(raw)))
        assertEquals(true,privacy.markedFrame(key(photo)))
    }

    @Test fun incomingJpegCanReachAMovedRawButAnAmbiguousReceiptCannot() {
        val privacy=PhotoPrivacy(folder.newFolder())
        privacy.rememberPair(raw,photo)
        val store=Rotations(prefs)
        store.linkMoved(privacy)
        store.adoptCard(mapOf(photo to 2))
        assertEquals(2,store.get(key(raw)))
        privacy.rememberPair(raw,reused)
        store.linkMoved(privacy)
        store.rotate(key(photo))
        assertEquals(2,store.get(key(raw)))
        store.rotate(key(raw))
        store.rotate(key(raw))
        assertEquals(3,store.get(key(photo)))
        assertEquals(0,store.get(key(reused)))
        assertEquals(mapOf(photo to 3,raw to 0),store.forCard(emptyList()))
    }
}
