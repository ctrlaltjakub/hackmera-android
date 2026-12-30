package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SettingsDraftsTest {
    @get:Rule val folder=TemporaryFolder()
    private val first="Hackmera 12345678-9abc-4def-89ab-cdef12345678"
    private val second="Hackmera 22345678-9abc-4def-89ab-cdef12345678"
    private val module=ByteArray(65536){ (it*9).toByte() }
    private val releases=ReleaseIndex("""{"v008":{"version":"${HybridKit.VERSION}","sha256":"${module.sha256()}","previous":{}},"v012":{"version":"2","sha256":"other","previous":{}}}""")
    private val base=Preferences()
    private val drafts=SettingsDrafts()

    private fun drive(marker:String?=first):TestDrive {
        val root=folder.newFolder()
        root.resolve("DCIM").mkdir()
        root.resolve("HACK.BIN").writeBytes(module)
        marker?.let { root.resolve("HMLINK.ID").writeText(it) }
        return TestDrive(root).also { save(it,base) }
    }
    private fun save(d:TestDrive,settings:Preferences) {
        val data=CardFormat(emptyList(),settings,BuildFamily.EARLY).encode()
        d.root.resolve("HACKMERA.DAT").writeBytes(data)
        d.root.resolve("HACKLOG.TXT").writeText("Hackmera ${HybridKit.VERSION} v008 at 00100100\r\n"+
            "Applied config ${checksum(data,8).hex8()}.\r\nReady. Films 0. RAW support 1.\r\n")
    }

    // Recreate the tracker on every operation. Only its serialized record survives.
    private val saved=mutableMapOf<String,String>()
    private fun receipts()=SettingsReceipts(saved::get) { key,value ->
        if(value==null) saved.remove(key) else saved[key]=value
    }
    private fun send(d:TestDrive,settings:Preferences):Card {
        val before=inspect(d,releases)
        return SettingsSync(releases).save(before,emptyList(),settings).also { receipts().verified(before,it) }
    }
    private fun cameraEdit(d:TestDrive,flash:Int) {
        val config=d.root.resolve("HACKMERA.DAT").readBytes()
        val state=ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
        state.put("HMS1".toByteArray()).putInt(0).putInt(checksum(config,8)).putInt(1).putInt(0)
        state.put(byteArrayOf(0,flash.toByte(),1,0,31,0,1,0))
        state.putInt(4,checksum(state.array(),8))
        d.root.resolve("HMST1.DAT").writeBytes(state.array())
    }

    @Test fun revertedFileAndMatchingOldBootLogDoNotProveTheSyncWorked() {
        val d=drive(null)
        val requested=base.copy(raw=true,photoStamp=PhotoStamp.DATE_TIME)
        val verified=send(d,requested)
        assertNotNull(verified.link)
        assertFalse(verified.applied!!)
        assertNull(receipts().review(verified))
        assertEquals(1,saved.size)
        drafts.disconnect(verified,requested,forget=false)
        save(d,base)
        val replug=inspect(TestDrive(d.root),releases)
        assertTrue(replug.applied!!)
        assertEquals(base,drafts.load(null,requested,replug).value)
        val issue=SyncReview(SyncReview.Issue.PREVIOUS,requested)
        assertEquals(issue,receipts().review(replug))
        assertEquals(issue,receipts().review(inspect(d,releases)))
        assertEquals(replug.index,inspect(d,releases).index)
        assertEquals(base,inspect(d,releases).config!!.settings)
        receipts().dismiss(replug)
        assertNull(receipts().review(replug))
        assertTrue(saved.isEmpty())
    }

    @Test fun exactBootAcknowledgmentPreservesNewerMenuChangesAndRetiresTheReceipt() {
        val d=drive()
        val verified=send(d,base.copy(raw=true))
        val hash=verified.config!!.fingerprint!!.hex8()
        cameraEdit(d,2)
        val log=d.root.resolve("HACKLOG.TXT")
        log.writeText(log.readText().replace(Regex("Applied config [0-9a-f]{8}"),"Applied config $hash"))
        val next=inspect(TestDrive(d.root),releases)
        assertTrue(next.applied!! && next.config!!.hasSavedState)
        assertEquals(base.copy(flash=2),next.config!!.settings)
        val ambiguous=next.copy(log=next.log+"Applied config 00000000.\r\n")
        assertEquals(SyncReview.Issue.UNCONFIRMED,receipts().review(ambiguous)?.issue)
        assertFalse(saved.isEmpty())
        assertNull(receipts().review(next))
        assertTrue(saved.isEmpty())
        assertEquals(base.copy(flash=2),inspect(d,releases).config!!.settings)
        save(d,base)
        assertNull(receipts().review(inspect(d,releases)))
    }

    @Test fun repeatedPendingCopiesUseTheLastLoadedBaseAndRespectOtherChanges() {
        val d=drive()
        send(d,base.copy(raw=true))
        val latest=base.copy(start=2,filters=1)
        send(d,latest)
        assertEquals(1,saved.size)
        save(d,base)
        cameraEdit(d,1)
        val reverted=inspect(TestDrive(d.root),releases)
        val issue=receipts().review(reverted)
        assertEquals(SyncReview.Issue.PREVIOUS,issue?.issue)
        assertEquals(latest.copy(flash=1),issue?.draft)
        assertEquals(base.copy(flash=1),reverted.config!!.settings)
        assertNull(receipts().review(inspect(TestDrive(d.root,false),releases))?.draft)
    }

    @Test fun conflictingOrUnrelatedChangesAreNeverReplacedByARetry() {
        val d=drive()
        send(d,base.copy(flash=1))
        save(d,base)
        cameraEdit(d,2)
        val conflict=receipts().review(inspect(d,releases))
        assertEquals(SyncReview(SyncReview.Issue.PREVIOUS),conflict)
        save(d,base.copy(remember=false))
        val newer=inspect(d,releases)
        assertTrue(newer.applied!!)
        assertEquals(SyncReview(SyncReview.Issue.DIFFERENT),receipts().review(newer))
        assertFalse(newer.config!!.settings.remember)
        assertEquals(1,saved.size)
    }

    @Test fun crossSessionReceiptsRequireTheSameDriveMarkerAndInstallation() {
        val d=drive()
        assertNull(receipts().review(inspect(d,releases)))
        send(d,base.copy(raw=true))
        save(d,base)
        val same=inspect(d,releases)
        val other=object:Drive by d { override val id="different drive" }
        val fresh=drive(null)
        for(unrelated in listOf(
            inspect(other,releases),inspect(fresh,releases),inspect(drive(second),releases),
            inspect(drive("broken link"),releases),same.copy(software=same.software!!.copy(version="older")),
            same.copy(problem="damaged"),same.copy(afterRestore=true)
        )) assertNull(receipts().review(unrelated))
        val firstSync=send(fresh,base.copy(start=1))
        assertNotEquals(same.link,firstSync.link)
        assertNull(receipts().review(firstSync))
        assertEquals(2,saved.size)
        receipts().dismiss(firstSync)
        assertEquals(SyncReview.Issue.PREVIOUS,receipts().review(same)?.issue)
        assertEquals(1,saved.size)
        assertFalse(saved.keys.first().contains(first))
    }

    @Test fun unreadableReceiptDoesNotBlockCardInspectionOrOfferADraft() {
        val d=drive()
        val card=send(d,base.copy(start=2))
        val key=saved.keys.single()
        saved[key]=saved.getValue(key).dropLast(8)
        assertEquals(SyncReview(SyncReview.Issue.UNREADABLE),receipts().review(card))
        receipts().dismiss(card)
        assertNull(receipts().review(card))
        assertTrue(inspect(d,releases).writable)
    }

    @Test fun startupReadingNeverBecomesAnOverrideOnUnrelatedSync() {
        for((mode,reading) in listOf(PhotoStamp.CAMERA to 1,PhotoStamp.LEGACY_TIME to 2)) {
            val d=drive()
            save(d,base.copy(photoStamp=mode))
            val log=d.root.resolve("HACKLOG.TXT")
            log.writeText(log.readText().replace("Applied config","Photo stamp $reading.\r\nApplied config"))
            val card=inspect(d,releases)
            assertEquals(reading,card.stampAtStartup)
            val settings=checkNotNull(card.config).settings
            assertEquals(mode,settings.photoStamp)
            val next=SettingsSync(releases).save(card,emptyList(),settings.copy(sounds=29))
            assertNull(next.stampAtStartup)
            assertEquals(mode,next.config!!.settings.photoStamp)
            assertEquals(mode.code,d.root.resolve("HACKMERA.DAT").readBytes()[23].toInt())
        }
    }

    @Test fun ignoreAmbiguousOrUnmatchedStartupReadings() {
        val d=drive()
        val log=d.root.resolve("HACKLOG.TXT")
        log.appendText("Photo stamp 0.\r\n")
        val card=inspect(d,releases)
        assertEquals(0,card.stampAtStartup)
        assertNull(card.copy(problem="Check card").stampAtStartup)
        assertNull(card.copy(software=card.software!!.copy(version="0.2.7-dev")).stampAtStartup)
        assertNull(card.copy(log=card.log+"Photo stamp 1.\r\n").stampAtStartup)
        assertNull(card.copy(log=card.log+"Applied config 00000000.\r\n").stampAtStartup)
        assertEquals(PhotoStamp.CAMERA,card.config!!.settings.photoStamp)
    }

    @Test fun mergeUsesIndividualSettingsAndIndividualSoundAndFilterBits() {
        val before=base.copy(delayedStartup=true)
        val phone=before.copy(raw=true,filters=4095-4,sounds=31-1,flash=2)
        val camera=before.copy(start=2,remember=false,filters=4095-2048,sounds=31-16,photoStamp=PhotoStamp.DATE)
        val result=mergeSettings(before,phone,camera,BuildFamily.EARLY)
        assertFalse(result.conflict)
        assertEquals(camera.copy(raw=true,flash=2,filters=4095-2048-4,sounds=31-16-1),result.value)
        assertEquals(camera,mergeSettings(before,before,camera,BuildFamily.EARLY).value)
    }

    @Test fun conflictingChangesKeepTheDraftAndConvergingChangesAreClean() {
        val d=drive()
        val before=inspect(d,releases)
        val edit=base.copy(flash=2,photoStamp=PhotoStamp.DATE_TIME)
        val saved=base.copy(flash=1,photoStamp=PhotoStamp.DATE,start=2)
        save(d,saved)
        val after=inspect(d,releases)
        val result=drafts.load(before,edit,after)
        assertTrue(result.conflict)
        assertFalse(result.resumed)
        assertEquals(edit.copy(start=2),result.value)
        assertEquals(saved,inspect(d,releases).config!!.settings)
        val clean=mergeSettings(base,edit,edit,BuildFamily.EARLY)
        assertFalse(clean.conflict)
        assertEquals(edit,clean.value)
    }

    @Test fun independentStampFieldsMergeAndIncompatibleControlsDoNotCarryOver() {
        val before=base.copy(stamps=StampSettings(),delayedStartup=true)
        val edit=before.copy(stamps=StampSettings(photo=2),sounds=28)
        val saved=before.copy(stamps=StampSettings(video=true,order=2))
        val merged=mergeSettings(before,edit,saved,BuildFamily.UNSPECIFIED)
        assertEquals(StampSettings(2,true,2),merged.value.stamps)
        val restricted=base.copy(detail=false)
        val older=mergeSettings(before,edit.copy(raw=true,photoStamp=PhotoStamp.DATE_TIME),restricted,BuildFamily.LATE)
        assertEquals(restricted.copy(sounds=29),older.value)
    }

    @Test fun replugRestoresOnlyPhoneChangesForTheMarkedCardWithoutWriting() {
        val d=drive()
        val previous=inspect(d,releases)
        val local=base.copy(start=2,filters=1)
        drafts.disconnect(previous,local,forget=false)
        val camera=base.copy(remember=false,photoStamp=PhotoStamp.DATE)
        save(d,camera)
        val reopened=inspect(TestDrive(d.root),releases)
        val unrelatedPreview=base.copy(raw=true,sounds=17)
        val result=drafts.load(null,unrelatedPreview,reopened)
        assertTrue(result.resumed)
        assertEquals(camera.copy(start=2,filters=1),result.value)
        assertEquals(camera,inspect(d,releases).config!!.settings)
        drafts.disconnect(reopened,camera,forget=false)
        assertEquals(camera,drafts.load(null,base,reopened).value)
    }

    @Test fun differentDriveMarkerVersionAndAmbiguousOrUnwritableCardsCannotReceiveADraft() {
        val d=drive()
        val card=inspect(d,releases)
        val edit=base.copy(start=1)
        drafts.disconnect(card,edit,forget=false)
        val elsewhere=object:Drive by d { override val id="another folder" }
        for(other in listOf(
            inspect(elsewhere,releases),inspect(drive(second),releases),inspect(drive(null),releases),
            inspect(drive("broken link"),releases),inspect(TestDrive(d.root,false),releases),
            card.copy(software=card.software!!.copy(version="0.3.1-dev")),
            card.copy(problem="Check card"),card.copy(afterRestore=true)
        )) {
            val result=drafts.load(null,edit,other)
            assertFalse(result.resumed)
            assertEquals(base,result.value)
        }
        assertEquals(edit,drafts.load(null,base,card).value)
    }

    @Test fun switchingBetweenTwoMarkedCardsSeparatesDraftsAndForgetClearsThem() {
        val a=inspect(drive(first),releases)
        val b=inspect(drive(second),releases)
        val editA=base.copy(start=2)
        val editB=base.copy(raw=true)
        assertEquals(base,drafts.load(a,editA,b).value)
        assertEquals(editA,drafts.load(b,editB,a).value)
        drafts.disconnect(a,editA,forget=false)
        drafts.disconnect(null,base,forget=true)
        assertEquals(base,drafts.load(null,base,a).value)
        assertEquals(base,drafts.load(null,base,b).value)
    }

    @Test fun anUnmarkedDriveKeepsOnlyAnUnchangedOpenSession() {
        val d=drive(null)
        val card=inspect(d,releases)
        val edit=base.copy(start=1)
        assertEquals(edit,drafts.load(card,edit,inspect(d,releases)).value)
        assertEquals(base,drafts.load(card,edit,inspect(TestDrive(d.root),releases)).value)
        drafts.disconnect(card,edit,forget=false)
        assertEquals(base,drafts.load(null,edit,card).value)
        save(d,base.copy(raw=true))
        assertEquals(base.copy(raw=true),drafts.load(card,edit,inspect(d,releases)).value)
    }

    @Test fun firstVerifiedCopyCreatesTheMarkerAndKeepsLaterEditsIncludingReverts() {
        val d=drive(null)
        val card=inspect(d,releases)
        val submitted=base.copy(raw=true,start=1)
        val later=submitted.copy(raw=false,photoStamp=PhotoStamp.DATE_TIME)
        val verified=SettingsSync(releases).save(card,emptyList(),submitted)
        assertNotNull(verified.link)
        val result=drafts.load(card,later,verified,submitted)
        assertEquals(later,result.value)
        assertEquals(submitted,inspect(d,releases).config!!.settings)
        drafts.disconnect(verified,result.value,forget=false)
        assertEquals(later,drafts.load(null,base,inspect(TestDrive(d.root),releases)).value)
    }

    @Test fun changingJustTheFilmListPreservesUnsentCameraSettingsAcrossReconnect() {
        val d=drive()
        val start=inspect(d,releases)
        val set=SettingsSync(releases).save(start,listOf(computer.jakub.hackmera.film.Simulation.example()),base)
        val edits=base.copy(raw=true,photoStamp=PhotoStamp.DATE_TIME)
        val submitted=checkNotNull(set.config).settings
        val reduced=SettingsSync(releases).save(set,emptyList(),submitted)
        assertTrue(checkNotNull(reduced.config).films.isEmpty())
        assertEquals(base,inspect(d,releases).config!!.settings)
        val draft=drafts.load(set,edits,reduced,submitted)
        assertEquals(edits,draft.value)
        drafts.disconnect(reduced,draft.value,forget=false)
        assertEquals(edits,drafts.load(null,base,inspect(TestDrive(d.root),releases)).value)
    }

    @Test fun aVerifiedReadbackCannotRebaseOntoAnotherDriveOrMarker() {
        val d=drive()
        val card=inspect(d,releases)
        val local=base.copy(raw=true)
        for(other in listOf(card.copy(link=second),inspect(TestDrive(d.root),releases))) {
            assertThrows(IllegalStateException::class.java) { drafts.load(card,local,other,base) }
        }
    }
}
