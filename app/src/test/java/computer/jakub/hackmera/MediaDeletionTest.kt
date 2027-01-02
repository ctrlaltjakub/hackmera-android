package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CancellationException

class MediaDeletionTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
    private val library by lazy { Collection(folder.newFolder()) }
    private val jpg="DCIM/PICT0001.JPG"
    private val raw="RAW/PICT0001.DNG"
    private val hmr="HMETA/PICT0001.HMR"
    private val avi="DCIM/MOVI0002.AVI"
    private val pixels=ByteArray(4096) { it.toByte() }

    private fun camera()=TestDrive(folder.newFolder()).also { it.root.resolve("DCIM").mkdir() }
    private fun TestDrive.put(name:String,bytes:ByteArray=pixels)=root.resolve(name).apply {
        parentFile!!.mkdirs()
        writeBytes(bytes)
    }
    private fun Card.item(path:String)=items().single { it.file.path==path }
    private fun TestDrive.card()=inspect(this,releases)
    private fun record(mode:Int=0,size:Int=pixels.size)=ByteArray(100).also { bytes ->
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,size)
            put(16,mode.toByte())
            put(18,1)
            put(97,8)
            putInt(4,checksum(bytes,8))
        }
    }

    // The extension's own header and a completely blank sensor plane.
    private val dng by lazy {
        val module=File("src/main/assets/hybrid/v008.arm").readBytes()
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        check(at>=0)
        module.copyOfRange(at,at+740).copyOf(1_843_940)
    }
    private fun paired()=camera().apply {
        put(jpg)
        put(raw,dng)
        put(hmr,record())
    }
    private fun File.replaceLastByte() {
        val time=lastModified()
        RandomAccessFile(this,"rw").use {
            val end=it.length()-1
            it.seek(end)
            val b=it.read()
            it.seek(end)
            it.write(b xor 1)
        }
        check(setLastModified(time))
    }
    private fun plan(card:Card?,vararg items:Item)=library.planDeletion(card,items.toList(),releases)
    private fun refuse(card:Card?,vararg items:Item) {
        assertThrows(IllegalStateException::class.java) { plan(card,*items) }
    }
    private fun DeletionResult.assertStopped(expected:Int=0) {
        assertNotNull(failure)
        assertEquals(expected,removed.size)
        assertTrue(summary.contains(failure!!))
    }

    @Test fun sameSettingsAndReusedNumberWithDifferentTimesStaySeparate() {
        val drive=paired()
        val image=drive.root.resolve(jpg)
        val negative=drive.root.resolve(raw)
        assertTrue(negative.setLastModified(image.lastModified()+3_600_000))
        val card=drive.card()
        assertTrue(verifiedPairs(card.items()).isEmpty())
        val phone=card.items().map { library.import(it) }
        assertTrue(verifiedPairs(phone).isEmpty())
        assertEquals(listOf(jpg),plan(card,card.item(jpg)).items.map { it.file.key })
    }

    @Test fun movedReceiptRejectsAnotherExposureWithTheSameNumberTimeAndRecipe() {
        val drive=paired()
        val card=drive.card()
        val image=library.import(card.item(jpg))
        val negative=library.import(card.item(raw))
        assertEquals(2,verifiedPairs(library.scan()).size)
        library.privacy.rememberPair(negative.digest,(pixels+1.toByte()).sha256())
        assertTrue(verifiedPairs(library.scan()).isEmpty())
        assertEquals(listOf(image),plan(null,image).items)
    }

    @Test fun deletionDefaultsToExactlyTheDisplayedFileOnBothDevicesAndRejectsStaleThumbnails() {
        for(name in listOf(jpg,raw)) {
            val drive=paired()
            val card=drive.card()
            val saved=card.items().map { library.import(it) }
            val chosen=listOf(saved.single { it.file.key==name })
            val pairs=verifiedPairs(saved)
            val plans=library.planGalleryRemoval(chosen,card,releases)
            val checked=checkNotNull(plans.camera).digests
            assertNull(plans.options(chosen,pairs,checked.mapValues { "0".repeat(64) }))
            val options=checkNotNull(plans.options(chosen,pairs,checked))
            assertEquals(if(name==jpg) "Also delete RAW" else "Also delete JPEG",options.companion)
            for(both in listOf(true,false)) {
                val review=if(both) checkNotNull(options.together) else options.selected
                val expected=if(both) setOf(jpg,raw) else setOf(name)
                for(side in listOf(review.camera,review.phone))
                    assertEquals(expected,checkNotNull(side).items.map { it.file.key }.toSet())
            }
            val camera=checkNotNull(options.selected.camera)
            assertNull(camera.executeKeepingPhone(checkNotNull(options.selected.phone)).failure)
            assertTrue(drive.root.resolve(if(name==raw) jpg else raw).exists())
        }
    }

    @Test fun eitherPartnerExpandsToBothAndOneValidatedRecordOnlyOnTheReviewedCard() {
        for(selected in listOf(jpg,raw)) {
            val drive=paired()
            val video=drive.put(avi)
            val internal=drive.put("SPIDCIM/PICT0001.JPG")
            val unrelated=drive.put("HMETA/PICT0008.HMR",record())
            val card=drive.card()
            val phone=library.import(card.item(jpg))
            val request=mutableListOf(card.item(selected))
            val review=library.planDeletion(card,request,releases)
            request.add(card.item(avi))
            assertSame(card,review.card)
            assertTrue(review.hasInferredPairs)
            assertEquals(setOf(jpg,raw),review.items.map { it.file.path }.toSet())
            assertEquals(1,review.records)
            assertEquals(pixels.size+dng.size+100L,review.bytes)
            for(name in listOf(jpg,raw,hmr)) assertTrue(drive.root.resolve(name).exists())
            val result=review.execute(beforePrivateDelete={ fail("Camera deletion must not suppress phone imports") })
            assertNull(result.failure)
            assertEquals(2,result.removed.size)
            assertEquals(1,result.records)
            for(name in listOf(jpg,raw,hmr)) assertFalse(drive.root.resolve(name).exists())
            for(file in listOf(video,internal,phone.local!!)) assertArrayEquals(pixels,file.readBytes())
            assertArrayEquals(record(),unrelated.readBytes())
        }
    }

    @Test fun oneMixedReviewIncludesBothSidesButOnlyExactCopiesAndTheirOwnPartners() {
        val drive=paired()
        val localOnly=library.import(drive.card().item(jpg))
        val second="DCIM/PICT0003.JPG"
        drive.put(second,pixels+1.toByte())
        val imported=library.import(drive.card().item(second))
        drive.put(jpg,pixels+2.toByte())
        drive.put(avi,pixels+3.toByte())
        val current=drive.card()
        val choices=library.planGalleryRemoval(listOf(localOnly,imported,current.item(avi)),current,releases)
        val phone=checkNotNull(choices.phone)
        val camera=checkNotNull(choices.camera)
        assertEquals(setOf(localOnly,imported),phone.items.toSet())
        assertEquals(setOf(avi,second),camera.items.map { it.file.path }.toSet())
        assertNull(camera.execute().failure)
        assertEquals(setOf(jpg,raw),drive.card().items().map { it.file.path }.toSet())
        assertEquals(setOf(localOnly,imported),library.scan().toSet())
        assertNull(phone.execute().failure)
        assertTrue(library.scan().isEmpty())
    }

    @Test fun oneMixedPrivacyChangeVerifiesCameraAndPrivateOriginals() {
        val drive=camera()
        drive.put(jpg)
        val saved=library.import(drive.card().item(jpg))
        val second="DCIM/PICT0003.JPG"
        drive.put(second,pixels+1.toByte())
        val card=drive.card()
        val remote=card.item(second)
        assertEquals(2,library.changePrivacy(listOf(saved,remote),card,true,releases))
        assertTrue(library.privacy.load().contains(saved.digest))
        assertTrue(library.privacy.load().contains((pixels+1.toByte()).sha256()))
        assertThrows(IllegalArgumentException::class.java) {
            library.changePrivacy(listOf(saved,remote),drive.card(),false,releases)
        }
        val fresh=drive.card()
        assertEquals(2,library.changePrivacy(listOf(fresh.item(second),saved),fresh,false,releases))
        assertTrue(library.privacy.load().isEmpty())
    }

    @Test fun explicitDuplicatesAreRemovedOnceAndCannotBeReplayedOnANewFile() {
        val drive=paired()
        drive.put(avi)
        val card=drive.card()
        val plan=plan(card,card.item(jpg),card.item(avi),card.item(raw),card.item(jpg))
        assertEquals(3,plan.items.size)
        assertEquals(3,plan.execute().removed.size)
        val next=drive.put(avi)
        plan.execute().assertStopped()
        assertTrue(next.exists())
    }

    @Test fun stockCardHandlesSingleOriginalMissingRawMissingRecordAndEmptyCapture() {
        val drive=camera()
        drive.put(jpg)
        drive.put(hmr,record())
        drive.put(avi,byteArrayOf())
        drive.put("RAW/PICT0004.R10")
        val card=drive.card()
        val review=library.planDeletion(card,card.items(),releases)
        assertEquals(3,review.items.size)
        assertEquals(1,review.records)
        val result=review.execute()
        assertNull(result.failure)
        assertEquals(3,result.removed.size)
        assertTrue(drive.card().files.isEmpty())
    }

    @Test fun unverifiedOrAbsentCompanionsAreNeverDeletedByNumber() {
        for(bytes in listOf(null,record(2),record(size=1),ByteArray(100),ByteArray(99))) {
            val drive=camera()
            drive.put(jpg)
            val negative=drive.put(raw,dng)
            val sidecar=bytes?.let { drive.put(hmr,it) }
            val card=drive.card()
            val review=plan(card,card.item(jpg))
            assertEquals(1,review.items.size)
            val valid=bytes.contentEquals(record(2))
            assertEquals(if(valid) 1 else 0,review.records)
            assertNull(review.execute().failure)
            assertArrayEquals(dng,negative.readBytes())
            if(sidecar!=null && !valid) assertArrayEquals(bytes,sidecar.readBytes())
        }
    }

    @Test fun ambiguousMatchingNegativesDoNotJoinTheSelection() {
        val drive=paired()
        val second=drive.put("DCIM/100KODAK/PICT0001.DNG",dng)
        val card=drive.card()
        val review=plan(card,card.item(jpg))
        assertEquals(listOf(jpg),review.items.map { it.file.path })
        assertNull(review.execute().failure)
        assertTrue(second.exists())
        assertTrue(drive.root.resolve(raw).exists())
        assertFalse(drive.root.resolve(hmr).exists())
    }

    @Test fun aCorrectionToRecordedSettingsWithTheSameSizeAndDateInvalidatesReview() {
        val drive=paired()
        val card=drive.card()
        val review=plan(card,card.item(jpg))
        val time=drive.root.resolve(hmr).lastModified()
        assertTrue(drive.put(hmr,record(2)).setLastModified(time))
        assertEquals(card.index,drive.card().index)
        review.execute().assertStopped()
        assertArrayEquals(record(2),drive.root.resolve(hmr).readBytes())
        assertEquals(2,drive.card().media.size)
    }

    @Test fun aMissingOrReplacedPartAfterReviewStopsTheEntireSelectionBeforeDeletion() {
        for(path in listOf(jpg,raw,hmr,avi,"missing","replacement")) {
            val drive=paired()
            drive.put(avi)
            val card=drive.card()
            val review=plan(card,card.item(avi),card.item(jpg))
            when(path) {
                "missing" -> assertTrue(drive.root.resolve(raw).delete())
                "replacement" -> drive.put("HMLINK.ID","Hackmera 12345678-9abc-4def-89ab-cdef12345678".toByteArray())
                else -> drive.root.resolve(path).replaceLastByte()
            }
            val changed=drive.card()
            if(path in setOf(jpg,raw,hmr,avi)) assertEquals(card.index,changed.index)
            review.execute().assertStopped()
            assertEquals(changed.index,drive.card().index)
        }
    }

    @Test fun cannotRemoveInternalCameraFilesArbitraryFoldersBackupOrReadOnlyMedia() {
        val drive=camera()
        for(name in listOf("SPIDCIM/PICT0001.JPG","PICT0001.JPG","DCIM/other.JPG","DCIM/100KODAK/PICT0001.JPG"))
            drive.put(name)
        val valid=drive.put(avi)
        val card=drive.card()
        for(item in card.items().filter { it.file.key!=avi }) {
            assertFalse(item.canDeleteOriginal)
            refuse(card,card.item(avi),item)
        }
        val locked=inspect(TestDrive(drive.root,false),releases)
        refuse(locked,locked.item(avi))
        drive.put("backup.json")
        val backup=drive.card()
        refuse(backup,backup.item(avi))
        assertTrue(valid.isFile)
    }

    @Test fun removableDocumentMustHaveTheExactCardRootPathAndAuthority() {
        val provider="com.android.externalstorage.documents"
        val volume="1234-ABcd:"
        val file=Entry(jpg,volume+jpg,123,0)
        assertTrue(removableMediaPath(provider,volume,file))
        assertFalse(removableMediaPath(provider,volume,file.copy(token=volume+avi)))
        assertFalse(removableMediaPath(provider,volume,file.copy(directory=true)))
        assertFalse(removableMediaPath("another.provider",volume,file))
        for(root in listOf("primary:",volume+"Pictures/",volume+"Backup/","downloads:"))
            assertFalse(removableMediaPath(provider,root,file.copy(token=root+jpg)))
    }

    @Test fun rejectsAliasedTokensMixedLocationsWrongCardAndForeignPrivateLibrary() {
        val drive=camera()
        val video=drive.put(avi)
        drive.put(jpg)
        val card=drive.card()
        val phone=library.import(card.item(avi))
        val other=Collection(folder.newFolder()).import(card.item(avi))
        refuse(null)
        refuse(null,other)
        refuse(card,phone)
        refuse(null,phone,card.item(jpg))
        refuse(card,card.item(jpg),phone)
        refuse(card,drive.card().item(jpg))
        refuse(card,card.item(jpg).copy(file=card.item(jpg).file.copy(token=video.absolutePath)))
        val ambiguous=object:Drive by drive {
            override fun children(folder:Entry?)=drive.children(folder).map {
                if(it.key==jpg) it.copy(token=video.absolutePath) else it
            }
        }
        val alias=inspect(ambiguous,releases)
        refuse(alias,alias.item(avi))
        assertTrue(video.isFile)
        assertTrue(other.local!!.isFile)
        assertTrue(phone.local!!.isFile)
    }

    @Test fun cameraCancellationAndLateChangesStopAtTheLastVerifiedRemoval() {
        for(change in listOf("cancel","rewrite","installer")) {
            val drive=camera()
            val first=drive.put(avi)
            val next=drive.put(jpg)
            val wrapped=object:Drive by drive {
                override fun delete(file:Entry) {
                    assertEquals(avi,file.key)
                    drive.delete(file)
                    if(change=="rewrite") next.replaceLastByte()
                }
            }
            val card=inspect(wrapped,releases)
            val review=plan(card,card.item(avi),card.item(jpg))
            val result=review.execute {
                if(!first.exists()) {
                    if(change=="cancel") throw CancellationException()
                    if(change=="installer") drive.put("JH_123.BIN")
                }
            }
            result.assertStopped(1)
            assertEquals(avi,result.removed.single().file.key)
            assertTrue(next.exists())
        }
    }

    @Test fun unconfirmedProviderDeletesAreNeverRetriedOrCountedAsSuccess() {
        for(lost in listOf(true,false)) {
            val drive=camera()
            drive.put(jpg)
            val keep=drive.put(avi)
            var calls=0
            val wrapped=object:Drive by drive {
                override fun delete(file:Entry) {
                    calls++
                    if(lost) {
                        drive.delete(file)
                        throw IOException("Reply lost")
                    }
                }
            }
            val card=inspect(wrapped,releases)
            val review=plan(card,card.item(jpg),card.item(avi))
            review.execute().assertStopped()
            review.execute().assertStopped()
            assertEquals(1,calls)
            assertTrue(keep.exists())
        }
    }

    @Test fun failureAtTheRecordReportsTheJpegAndLeavesTheRemainingNegative() {
        val drive=paired()
        val wrapped=object:Drive by drive {
            override fun delete(file:Entry) {
                if(file.key==hmr) throw IOException("Drive disconnected")
                drive.delete(file)
            }
        }
        val card=inspect(wrapped,releases)
        val result=plan(card,card.item(jpg)).execute()
        result.assertStopped(1)
        assertEquals(jpg,result.removed.single().file.key)
        assertEquals(0,result.records)
        assertFalse(drive.root.resolve(jpg).exists())
        assertTrue(drive.root.resolve(hmr).isFile)
        assertTrue(drive.root.resolve(raw).isFile)
    }

    @Test fun previewDoesNotWriteLegacyReceiptsAndAChangedPrivateGalleryLinkStopsDeletion() {
        val card=paired().card()
        val item=library.import(card.item(jpg))
        val folder=item.local!!.parentFile!!
        val receipt=File(folder,"item.json")
        val old=org.json.JSONObject(receipt.readText()).apply { remove("recordDigest") }.toString()
        receipt.writeText(old)
        val link=File(folder,"public").apply { writeText("first") }
        val review=plan(null,item)
        assertEquals(1,review.records)
        assertEquals(old,receipt.readText())
        link.writeText("other")
        review.execute(beforePrivateDelete={ fail("Unexpected suppression") }).assertStopped()
        assertEquals("other",link.readText())
        assertEquals(old,receipt.readText())
        assertTrue(item.local!!.exists())
    }

    @Test fun privateSelectionIncludesBothPartnersAndLeavesCameraAndSharedFilesAlone() {
        val drive=paired()
        val card=drive.card()
        val external=folder.newFile().apply { writeBytes(pixels) }
        val originals=card.items().map { library.import(it) }
        val privatePhoto=originals.single { it.type==MediaType.PHOTO }
        for(name in listOf("public","public-1","public-2","public-3"))
            File(privatePhoto.local!!.parentFile,name).writeText(external.toURI().toString())
        val review=plan(null,privatePhoto)
        assertNull(review.card)
        assertEquals(2,review.items.size)
        assertEquals(1,review.records)
        var calls=0
        val result=review.execute(beforePrivateDelete={ suppressed ->
            assertEquals(originals.map { it.key }.toSet(),suppressed.map { it.key }.toSet())
            assertTrue(suppressed.all { it.local!!.isFile })
            calls++
        })
        assertEquals(1,calls)
        assertNull(result.failure)
        assertEquals(2,result.removed.size)
        assertEquals(1,result.records)
        assertTrue(library.scan().isEmpty())
        assertArrayEquals(pixels,external.readBytes())
        assertEquals(card.index,drive.card().index)
        assertTrue(library.import(card.item(jpg)).local!!.isFile)
    }

    @Test fun privateCopyOfInternalPhotoAndVideoCanBeRemovedWithoutChangingTheCard() {
        val drive=camera()
        drive.put("SPIDCIM/PICT0001.JPG")
        drive.put(avi)
        val card=drive.card()
        val items=card.items().map { library.import(it) }
        assertTrue(items.all { it.canDeleteOriginal })
        assertEquals(2,library.planDeletion(null,items,releases).execute().removed.size)
        assertTrue(library.scan().isEmpty())
        assertEquals(card.index,drive.card().index)
    }

    @Test fun changedPrivateOriginalRecordReceiptOrUnknownFileStopsBeforeSuppression() {
        for(change in listOf("original","shot.hmr","item.json","extra","missing","symbolic")) {
            val drive=paired()
            val card=drive.card()
            val copies=Collection(folder.newFolder())
            val items=card.items().map { copies.import(it) }
            val jpeg=items.single { it.type==MediaType.PHOTO }
            val review=copies.planDeletion(null,listOf(jpeg),releases)
            val original=jpeg.local!!
            val dir=original.parentFile!!
            val other=folder.newFile().apply { writeBytes(pixels) }
            when(change) {
                "extra" -> dir.resolve("keep").writeText("unrelated")
                "missing" -> assertTrue(dir.resolve("shot.hmr").delete())
                "symbolic" -> {
                    assertTrue(original.delete())
                    Files.createSymbolicLink(original.toPath(),other.toPath())
                }
                else -> dir.resolve(change).replaceLastByte()
            }
            review.execute(beforePrivateDelete={ fail("Unexpected suppression") }).assertStopped()
            assertArrayEquals(pixels,other.readBytes())
            assertTrue(items.all { it.local!!.exists() })
        }
    }

    @Test fun failureToSavePrivateSuppressionOrALateReplacementStopsDeletion() {
        for(failToSave in listOf(true,false)) {
            val drive=camera()
            drive.put(avi)
            val item=library.import(drive.card().item(avi))
            val review=plan(null,item)
            review.execute(beforePrivateDelete={
                if(failToSave) throw IOException("Preferences unavailable")
                item.local!!.replaceLastByte()
            }).assertStopped()
            assertTrue(item.local!!.exists())
            if(!failToSave) assertNotEquals(item.digest,item.local!!.readBytes().sha256())
        }
    }

    @Test fun rawOnlyKeepsBothJpegsRecordsVideosAndPrivacyWhenThePairIsVerified() {
        val drive=paired()
        drive.put(avi)
        val first=drive.card()
        library.changePrivacy(first.items().filter { it.type!=MediaType.VIDEO },first,true,releases)
        val card=drive.card()
        val originals=card.items().map { library.import(it) }
        val remaining=originals.filter { it.type!=MediaType.RAW }
        val expected=card.files.filter { it.key!=raw }.associate { it.key to drive.root.resolve(it.path).readBytes() }
        assertEquals(2,verifiedPairs(originals).size)
        val phone=library.planDeletion(null,originals,releases,rawOnly=true)
        assertTrue(phone.rawOnly)
        assertEquals(listOf(raw),phone.items.map { it.file.key })
        assertEquals(0,phone.records)
        val undone=phone.execute().trashed
        assertEquals(remaining.toSet(),library.scan().toSet())
        assertNotNull(library.scan().single { it.type==MediaType.PHOTO }.shot())
        assertEquals(1,library.recoverDeleted(undone))
        assertEquals(2,verifiedPairs(library.scan()).size)
        val camera=library.planDeletion(card,card.items(),releases,rawOnly=true)
        assertFalse(camera.hasInferredPairs)
        val result=camera.execute()
        assertNull(result.failure)
        assertTrue(result.trashed.isEmpty())
        assertEquals(listOf(raw),result.removed.map { it.file.path })
        assertEquals(expected.keys,drive.card().files.map { it.key }.toSet())
        for((name,bytes) in expected) assertArrayEquals(bytes,drive.root.resolve(name).readBytes())
        assertEquals(true,library.privacy.marked(originals.single { it.type==MediaType.RAW }))
        assertThrows(IllegalStateException::class.java) {
            library.planDeletion(null,remaining,releases,rawOnly=true)
        }
    }

    private fun move(card:Card,skipped:Map<String,Long> = emptyMap(),active:()->Boolean={true},
                     verified:(Item,Item)->Unit={_,_->}):DeletionResult=runBlocking {
        AutoImports({skipped}) { false }.moveRaw(card,card.items(),library,releases,active,verified)
    }

    private fun movedMarkedPair(importJpeg:Boolean=false):TestDrive {
        val drive=paired()
        val card=drive.card()
        assertEquals(2,library.changePrivacy(card.items(),card,true,releases))
        val marked=drive.card()
        if(importJpeg) marked.items().forEach { library.import(it) }
        assertEquals(1,move(marked).removed.size)
        assertFalse(drive.root.resolve(raw).exists())
        assertEquals(2,drive.card().files.count { it.privacyMarker })
        return drive
    }

    @Test fun unmarkingAnImportedPairAfterMovingItsRawSurvivesAReconnect() {
        val drive=movedMarkedPair(importJpeg=true)
        val phone=Collection(library.folder)
        val selected=phone.scan()
        assertEquals(2,verifiedPairs(selected).size)
        phone.changePrivacy(selected,drive.card(),false,releases)
        val reopened=Collection(library.folder)
        reopened.privacy.load()
        reopened.privacy.observe(drive.card()) { reopened.scan() }
        for(item in selected) assertEquals(item.file.path,false,reopened.privacy.marked(item))
        assertFalse(drive.card().files.any { it.privacyMarker })
        assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
        assertArrayEquals(pixels,drive.root.resolve(jpg).readBytes())
        assertFalse(drive.root.resolve(raw).exists())
    }

    @Test fun aSplitPairNeedsBothExplicitUnmarksAndKeepsUnrelatedMarkers() {
        val drive=movedMarkedPair()
        val other=ByteArray(4096) { 5 }.sha256()
        val unrelated=drive.put(privacyPath(other),privacyBytes(other))
        val camera=drive.card()
        val saved=library.scan().single()
        assertEquals(1,library.changePrivacy(listOf(camera.item(jpg)),camera,false,releases))
        assertTrue(drive.root.resolve(privacyPath(saved.digest)).isFile)
        assertFalse(library.privacy.canPublish(saved,false))
        val phone=Collection(library.folder)
        assertEquals(1,phone.changePrivacy(listOf(saved),drive.card(),false,releases))
        phone.privacy.observe(drive.card()) { phone.scan() }
        assertEquals(false,phone.privacy.marked(saved))
        assertArrayEquals(dng,saved.local!!.readBytes())
        assertArrayEquals(privacyBytes(other),unrelated.readBytes())
        assertEquals(1,drive.card().files.count { it.privacyMarker })
    }

    @Test fun noMovedMarkerCleanupForAnotherCardOrUnverifiedPair() {
        val drive=movedMarkedPair()
        val saved=library.scan().single()
        val marker=drive.root.resolve(privacyPath(saved.digest))
        fun kept(card:Card=drive.card()) {
            assertEquals(0,library.changePrivacy(listOf(saved),card,false,releases))
            assertArrayEquals(privacyBytes(saved.digest),marker.readBytes())
            library.privacy.observe(card) { library.scan() }
            assertFalse(library.privacy.canPublish(saved,false))
        }
        kept(inspect(object:Drive by drive { override val id="another" },releases))
        drive.root.resolve(jpg).replaceLastByte()
        kept()
        drive.put(jpg)
        val reused=drive.put(raw,dng.clone().apply { this[lastIndex]=1 })
        kept()
        assertTrue(reused.delete())
        assertTrue(File(library.folder,".privacy/.moved").listFiles()!!.single().delete())
        kept()
    }

    @Test fun conflictingMovedRawMarkerCannotExposeThePhoneCopy() {
        val drive=movedMarkedPair()
        val saved=library.scan().single()
        val other=saved.digest.dropLast(1)+if(saved.digest.last()=='0') "1" else "0"
        val conflict=drive.put(privacyPath(saved.digest),privacyBytes(other))
        assertThrows(IllegalStateException::class.java) {
            library.changePrivacy(listOf(saved),drive.card(),false,releases)
        }
        assertFalse(library.privacy.canPublish(saved,false))
        assertArrayEquals(privacyBytes(other),conflict.readBytes())
    }

    @Test fun markingTheCameraJpegAlsoHidesItsAutomaticallyMovedRaw() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val card=drive.card()
        val phone=Collection(library.folder)
        val saved=phone.scan().single()
        val jpeg=card.item(jpg)
        assertSame(saved,verifiedPairs(listOf(jpeg,saved))[jpeg.key])
        phone.changePrivacy(listOf(jpeg),card,true,releases)
        assertEquals(true,phone.privacy.marked(saved))
        assertFalse(phone.privacy.canPublish(saved,false))
    }

    @Test fun offlinePrivacySyncWritesOnlyTheMovedJpegMarkerAndCanBeRepeated() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val saved=library.scan().single()
        library.changePrivacy(listOf(saved),null,true,releases)
        val phone=Collection(library.folder)
        repeat(2) {
            assertEquals(1,phone.syncPrivacy(listOf(saved),drive.card(),releases))
            val marker=drive.card().files.single { it.privacyMarker }
            assertEquals(pixels.sha256(),drive.readPrivacy(marker))
            assertFalse(drive.root.resolve(raw).exists())
            assertArrayEquals(pixels,drive.root.resolve(jpg).readBytes())
            assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
            assertArrayEquals(dng,saved.local!!.readBytes())
        }
        val other=Collection(folder.newFolder())
        val imported=other.import(drive.card().item(jpg))
        assertEquals(true,other.privacy.marked(imported))
    }

    @Test fun explicitPrivacySyncRejectsUnmarkedOrChangedOriginalsAndSkipsReusedNumbers() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val saved=library.scan().single()
        assertThrows(IllegalStateException::class.java) {
            library.syncPrivacy(listOf(saved),drive.card(),releases)
        }
        library.changePrivacy(listOf(saved),null,true,releases)
        drive.root.resolve(jpg).replaceLastByte()
        assertEquals(0,library.syncPrivacy(listOf(saved),drive.card(),releases))
        drive.put(jpg)
        saved.local!!.replaceLastByte()
        assertThrows(IllegalStateException::class.java) {
            library.syncPrivacy(listOf(saved),drive.card(),releases)
        }
        assertFalse(drive.card().files.any { it.privacyMarker })
        assertFalse(drive.root.resolve(raw).exists())
    }

    @Test fun explicitPrivacySyncDoesNotRemarkAnUnmarkedPartner() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val saved=library.scan().single()
        val jpeg=library.import(drive.card().item(jpg))
        library.changePrivacy(listOf(saved),null,true,releases)
        library.changePrivacy(listOf(jpeg),null,false,releases)
        assertEquals(0,library.syncPrivacy(listOf(saved),drive.card(),releases))
        assertFalse(drive.card().files.any { it.privacyMarker })
        assertEquals(true,library.privacy.marked(saved))
        assertEquals(false,library.privacy.marked(jpeg))
    }

    @Test fun markingTheMovedRawProtectsTheSameJpegOnTheCamera() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val phone=Collection(library.folder)
        val saved=phone.scan().single()
        val card=drive.card()
        phone.changePrivacy(listOf(saved),card,true,releases)
        assertEquals(true,phone.privacy.marked(card.item(jpg),"original:"+pixels.sha256()))
        assertArrayEquals(privacyBytes(pixels.sha256()),drive.root.resolve(privacyPath(pixels.sha256())).readBytes())
    }

    @Test fun markingAMovedRawOfflineBlocksSharingTheJpegAndDoesNotAffectAReusedNumber() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val phone=Collection(library.folder)
        val saved=phone.scan().single()
        val affected=mutableSetOf<String>()
        phone.changePrivacy(listOf(saved),null,true,releases,onMarked={affected.addAll(it)})
        assertEquals(setOf(pixels.sha256(),saved.digest),affected)
        val reopened=Collection(library.folder)
        reopened.privacy.load()
        val jpeg=reopened.import(drive.card().item(jpg))
        assertFalse(reopened.privacy.canPublish(jpeg,false))
        val changed=pixels.clone().apply { this[0]=42 }
        drive.put(jpg,changed)
        val reused=drive.card()
        reopened.changePrivacy(listOf(saved),reused,true,releases)
        assertFalse(drive.card().files.any { it.privacyMarker })
        assertTrue(reopened.privacy.canPublish(reopened.import(reused.item(jpg)),false))
        reopened.changePrivacy(listOf(saved),null,false,releases)
        assertFalse(reopened.privacy.canPublish(jpeg,false))
    }

    @Test fun movedRawAndUnverifiedJpegNeverShareAMarkByNumberAlone() {
        val drive=paired()
        assertTrue(drive.root.resolve(hmr).delete())
        assertEquals(1,move(drive.card()).removed.size)
        val card=drive.card()
        val phone=Collection(library.folder)
        val saved=phone.scan().single()
        phone.changePrivacy(listOf(card.item(jpg)),card,true,releases)
        assertEquals(false,phone.privacy.marked(saved))
        assertFalse(phone.privacy.canPublish(saved,false))
    }

    @Test fun failedLibraryCheckpointRetainsAllRawsOnCardAndAllowsVerifiedRetry() {
        val drive=paired()
        val second="RAW/PICT0002.DNG"
        val another=dng.clone().apply { this[lastIndex]=1 }
        drive.put(second,another)
        val card=drive.card()
        val originals=mapOf(raw to dng,second to another)
        val progress=mutableListOf<Float>()
        var saved=0
        var erasing=0
        fun attempt(fail:Boolean)=runBlocking {
            val verified=mutableSetOf<String>()
            AutoImports({emptyMap()}) { false }.moveRaw(card,card.items(),library,releases,
                {true},{source,_-> verified+=source.file.key },beforeErase={ erasing++ },checkpoint={
                    saved++
                    assertEquals(originals.keys,verified)
                    assertEquals(0,erasing)
                    val copied=library.scan().associateBy { it.file.key }
                    assertEquals(originals.keys,copied.keys)
                    for((path,bytes) in originals) {
                        assertArrayEquals(bytes,drive.root.resolve(path).readBytes())
                        assertArrayEquals(bytes,copied.getValue(path).open().use { it.readBytes() })
                    }
                    if(fail) throw IOException("Documents access revoked")
                },progress={progress+=it})
        }
        assertThrows(IOException::class.java) { attempt(true) }
        assertEquals(1,saved)
        assertEquals(0,erasing)
        assertTrue(progress.isNotEmpty() && progress.all { it<1f })
        for((path,bytes) in originals) assertArrayEquals(bytes,drive.root.resolve(path).readBytes())
        val retained=library.scan().map { it.local }.toSet()
        assertEquals(2,retained.size)
        val result=attempt(false)
        assertNull(result.failure)
        assertEquals(2,saved)
        assertEquals(2,erasing)
        assertEquals(2,result.removed.size)
        assertEquals(retained,library.scan().map { it.local }.toSet())
        for(path in originals.keys) assertFalse(drive.root.resolve(path).exists())
        assertArrayEquals(pixels,drive.root.resolve(jpg).readBytes())
        assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
    }

    @Test fun removableVolumeMismatchAtLastMomentKeepsTheOriginalAndTheBackup() {
        val drive=paired()
        val card=drive.card()
        var checked=0
        val updates=mutableListOf<Float>()
        val result=runBlocking {
            AutoImports({emptyMap()}) { false }.moveRaw(card,card.items(),library,releases,
                {true},{_,_->},beforeErase={checked++;error("Different USB device")},progress={updates.add(it)})
        }
        assertTrue(updates.isNotEmpty() && updates.all { it<1f })
        assertEquals(1,checked)
        assertNotNull(result.failure)
        assertTrue(result.removed.isEmpty())
        assertArrayEquals(dng,drive.root.resolve(raw).readBytes())
        assertArrayEquals(dng,library.scan().single().local!!.readBytes())
    }

    @Test fun moveReachesFullProgressOnlyAfterBothCardRemovalsAreVerified() {
        val drive=paired()
        val second="RAW/PICT0002.DNG"
        drive.put(second,dng)
        val card=drive.card()
        val updates=mutableListOf<Pair<Float,Int>>()
        val result=runBlocking {
            AutoImports({emptyMap()}) { false }.moveRaw(card,card.items(),library,releases,
                {true},{_,_->}) { value ->
                updates.add(value to listOf(raw,second).count { drive.root.resolve(it).exists() })
            }
        }
        assertNull(result.failure)
        assertEquals(2,result.removed.size)
        assertTrue(updates.zipWithNext().all { (a,b)->a.first<=b.first })
        assertTrue(updates.any { it.second==1 && it.first<1f })
        assertTrue(updates.dropLast(1).all { it.first<1f })
        assertEquals(1f to 0,updates.last())
        assertTrue(drive.root.resolve(jpg).exists())
    }

    @Test fun automaticRawMoveWithoutAutoImportUsesOnlyPrivateVerifiedOriginals() {
        val drive=paired()
        drive.put(avi)
        drive.put("SPIDCIM/PICT0002.DNG",dng)
        drive.put("RAW/OTHER.DNG",dng)
        val first=drive.card()
        library.changePrivacy(listOf(first.item(raw)),first,true,releases)
        val card=drive.card()
        val remaining=card.files.filterNot { it.key==raw }.associate { it.path to drive.root.resolve(it.path).readBytes() }
        var verified=0
        val result=move(card) { source,saved ->
            assertEquals(raw,source.file.key)
            assertArrayEquals(dng,drive.root.resolve(raw).readBytes())
            assertArrayEquals(dng,saved.local!!.readBytes())
            assertFalse(library.privacy.canPublish(saved,false))
            verified++
        }
        assertNull(result.failure)
        assertEquals(1,verified)
        assertEquals(1,result.removed.size)
        assertEquals(raw,library.scan().single().file.key)
        assertEquals(remaining.keys,drive.card().files.map { it.path }.toSet())
        for((name,bytes) in remaining) assertArrayEquals(bytes,drive.root.resolve(name).readBytes())
    }

    @Test fun automaticallyMovedRawReturnsBesideItsCameraJpegWithoutImportingTheJpeg() {
        val drive=paired()
        drive.put("HMLINK.ID","Hackmera 12345678-1234-4234-8234-123456789abc".toByteArray())
        val moved=move(drive.card())
        assertNull(moved.failure)
        assertEquals(listOf(raw),moved.removed.map { it.file.path })
        assertFalse(drive.root.resolve(raw).exists())
        val original=drive.card()
        val phone=Collection(library.folder)
        val saved=phone.scan().single()
        assertEquals(raw,saved.file.path)
        assertTrue(phone.privacy.movedPair(saved.digest,pixels.sha256()))
        assertEquals(1,phone.returnTo(original,listOf(saved),releases))
        val returned=drive.card()
        assertEquals(original.index.keys+raw,returned.index.keys)
        assertEquals(0,phone.returnTo(returned,listOf(saved),releases))
        assertEquals(returned.index,drive.card().index)
        for(path in listOf(jpg,hmr)) assertEquals(original.index[path],returned.index[path])
        assertArrayEquals(pixels,drive.root.resolve(jpg).readBytes())
        assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
        assertArrayEquals(dng,drive.root.resolve(raw).readBytes())
        assertArrayEquals(dng,phone.scan().single().local!!.readBytes())
    }

    @Test fun movedRawRecognizesTheSameDriveAfterItsFirstSettingsLink() {
        val drive=paired()
        assertEquals(1,move(drive.card()).removed.size)
        val saved=library.scan().single()
        drive.put("HMLINK.ID","Hackmera 12345678-1234-4234-8234-123456789abc".toByteArray())
        val linked=drive.card()
        assertNotNull(linked.link)
        assertEquals(1,library.returnTo(linked,listOf(saved),releases))
        assertArrayEquals(dng,drive.root.resolve(raw).readBytes())
        assertArrayEquals(pixels,drive.root.resolve(jpg).readBytes())
    }

    @Test fun rawReturnedAfterFirstSettingsSyncKeepsItsPairAndReusesThePrivateCopy() {
        val drive=paired()
        val index=ReleaseIndex(File("src/main/assets/legacy.json").readText())
        val prefs=Preferences(raw=true)
        drive.put("HACK.BIN",File("src/main/assets/hybrid/v008.arm").readBytes())
        drive.put("HACKMERA.DAT",CardFormat(emptyList(),prefs,BuildFamily.EARLY).encode())
        val store=mutableMapOf<String,Set<String>>()
        fun sources()=GallerySources(store::get) { key,items -> store[key]=items }
        fun boot(session:Int):Card {
            val applied=checksum(drive.root.resolve("HACKMERA.DAT").readBytes(),8)
            drive.put("HACKLOG.TXT",("Hackmera ${HybridKit.VERSION} v008 at 00100100\r\n"+
                "Link ${session.hex8()}.\r\nApplied config ${applied.hex8()}.\r\n"+
                "Ready. Films 0. RAW support 1. Startup 0.\r\n").toByteArray())
            val card=inspect(TestDrive(drive.root),index)
            val bytes=ByteArray(64)
            bytes.le().put("HLK1".toByteArray()).putInt(0x140a9109).putInt(HybridKit.BUILD.toInt())
                .putInt(applied).putInt(session).putInt(1400).putInt(48,1)
            bytes.le().putInt(60,checksum(bytes,0,60))
            assertTrue(ConnectionSync.moveReady(card,true,HybridStatus.read(bytes)))
            return card
        }
        fun moveOnly(card:Card)=runBlocking {
            val result=AutoImports({emptyMap()}) { false }.moveRaw(card,sources().items(card),
                Collection(library.folder),index,{true},{_,_->})
            assertNull(result.failure)
            assertEquals(listOf(raw),result.removed.map { it.file.key })
        }

        moveOnly(boot(1))
        val saved=library.scan().single()
        val before=inspect(drive,index)
        assertNull(before.link)
        assertEquals(jpg,before.media.single().key)
        val linked=SettingsSync(index).save(before,emptyList(),prefs.copy(flash=1))
        sources().firstLink(before,linked)
        assertNotNull(linked.link)
        assertNotEquals(saved.source,linked.items().single().source)
        assertEquals(saved.source,sources().items(linked).single().source)

        val target=boot(2)
        assertEquals(1,library.returnTo(target,listOf(saved),index))
        sources().verifiedReturn(target,inspect(target.drive,index),listOf(saved))
        // Reopen the gallery after the return, then simulate another attachment.
        val next=boot(3)
        val pairs=verifiedPairs(sources().items(next))
        moveOnly(next)
        val copies=library.scan()
        assertEquals(setOf(saved.digest),copies.map { it.digest }.toSet())
        for(copy in copies) assertArrayEquals(dng,copy.local!!.readBytes())
        assertEquals("Found ${pairs.size} paired items before the second move.",1,copies.size)
        assertEquals(saved.local,copies.single().local)
        assertEquals(2,pairs.size)
        assertArrayEquals(pixels,drive.root.resolve(jpg).readBytes())
        assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
    }

    @Test fun returningAMovedRawRequiresTheSameSourceAndRecordedPairWithNoOtherOccupants() {
        val drive=paired()
        val link="Hackmera 12345678-1234-4234-8234-123456789abc"
        val marker=drive.put("HMLINK.ID",link.toByteArray())
        val unpaired=Collection(folder.newFolder())
        unpaired.import(drive.card().item(raw))
        assertEquals(1,move(drive.card()).removed.size)
        fun refused(phone:Collection=library) {
            val card=drive.card()
            val files=card.files.associate { it.path to drive.root.resolve(it.path).readBytes() }
            val saved=phone.scan().single()
            assertThrows(IllegalArgumentException::class.java) {
                phone.returnTo(card,listOf(saved),releases)
            }
            assertEquals(card.index,drive.card().index)
            for((path,bytes) in files) assertArrayEquals(bytes,drive.root.resolve(path).readBytes())
            assertArrayEquals(dng,saved.local!!.readBytes())
        }
        refused(unpaired)
        marker.writeText(link.dropLast(1)+"d")
        refused()
        marker.writeText(link)
        drive.root.resolve(jpg).replaceLastByte()
        refused()
        drive.put(jpg)
        drive.put(hmr,record(2))
        refused()
        drive.put(hmr,record())
        for(path in listOf("DCIM/MOVI0001.AVI","VIDEO/VID0001.MP4","RAW/PICT0001.R10","DCIM/PICT0001.JPEG")) {
            val extra=drive.put(path)
            refused()
            assertTrue(extra.delete())
        }
    }

    @Test fun changedJpegOrRecordDuringMovedRawStagingPreventsPublication() {
        for(path in listOf(jpg,hmr)) {
            val drive=paired()
            assertEquals(1,move(drive.card()).removed.size)
            val saved=library.scan().single()
            // Preserve the name, length and timestamp. Even the replacement
            // HMR is valid and describes the same recipe with a different battery.
            val replacement=if(path==jpg) pixels.copyOf().apply { this[lastIndex]=1 }
                else record().apply {
                    this[96]=1
                    ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(4,checksum(this,8))
                }
            var changed=false
            val racing=object:Drive by drive {
                override fun writeNew(file:Entry,write:(java.io.OutputStream)->Unit) {
                    drive.writeNew(file,write)
                    assertTrue(file.key.startsWith("RAW/") && file.ext=="TMP")
                    assertArrayEquals(dng,drive.root.resolve(file.path).readBytes())
                    val companion=drive.root.resolve(path)
                    val time=companion.lastModified()
                    companion.writeBytes(replacement)
                    assertTrue(companion.setLastModified(time))
                    changed=true
                }
                override fun rename(file:Entry,name:String):Entry=throw AssertionError("Unexpected publication of $name")
            }
            val reviewed=inspect(racing,releases)
            assertThrows(IllegalStateException::class.java) {
                library.returnTo(reviewed,listOf(saved),releases)
            }
            assertTrue(path,changed)
            assertFalse(drive.root.resolve(raw).exists())
            for(other in listOf(jpg,hmr)) assertEquals(reviewed.index[other],drive.card().index[other])
            assertArrayEquals(replacement,drive.root.resolve(path).readBytes())
            assertArrayEquals(dng,saved.local!!.readBytes())
        }
    }

    @Test fun automaticMoveSkipsDeletedRawAndVerifiesPreviouslyImportedBytes() {
        val drive=paired()
        val card=drive.card()
        val saved=library.import(card.item(raw))
        val result=move(card,mapOf(saved.digest to saved.file.size)) { _,_-> fail("Suppressed original") }
        assertTrue(result.removed.isEmpty())
        saved.local!!.replaceLastByte()
        assertThrows(IllegalStateException::class.java) { move(card) }
        assertArrayEquals(dng,drive.root.resolve(raw).readBytes())
        saved.local!!.replaceLastByte()
        assertEquals(1,move(card).removed.size)
        assertEquals(listOf(saved),library.scan())
    }

    @Test fun automaticMoveRejectsAnUnsafeOrChangedCardAndAnIncompleteCapture() {
        val drive=paired()
        val card=drive.card()
        for(unsafe in listOf(card.copy(afterRestore=true),inspect(TestDrive(drive.root,false),releases))) {
            assertThrows(IllegalStateException::class.java) { move(unsafe) }
        }
        assertThrows(CancellationException::class.java) { move(card,active={false}) }
        assertTrue(library.scan().isEmpty())
        val pending=drive.put("JH_TEST.BIN")
        for(stale in listOf(card,drive.card())) assertThrows(IllegalStateException::class.java) { move(stale) }
        assertTrue(pending.delete())
        val wrong=drive.put(raw,pixels)
        assertThrows(IllegalArgumentException::class.java) { move(drive.card()) }
        assertArrayEquals(pixels,wrong.readBytes())
    }

    @Test fun changedPhoneOrCardBytesAndRevokedConsentStopTheWholeAutomaticBatch() {
        val second="RAW/PICT0002.DNG"
        for(change in listOf("private","card","permission")) {
            val drive=paired()
            drive.put(second,dng)
            val card=drive.card()
            var active=true
            var n=0
            fun attempt()=move(card,active={active}) { source,saved ->
                if(++n==2) when(change) {
                    "private" -> saved.local!!.replaceLastByte()
                    "card" -> drive.root.resolve(source.file.path).replaceLastByte()
                    else -> active=false
                }
            }
            when(change) {
                "private" -> assertThrows(IllegalStateException::class.java) { attempt() }
                "card" -> attempt().assertStopped()
                else -> assertThrows(CancellationException::class.java) { attempt() }
            }
            assertTrue(drive.root.resolve(raw).exists())
            assertTrue(drive.root.resolve(second).exists())
            assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
            // TestDrive reuses a synthetic ID across iterations.
            if(change=="private") library.scan().single { it.local!!.readBytes().sha256()!=it.digest }.local!!.replaceLastByte()
        }
    }

    @Test fun latePrivateReplacementAfterFirstCardDeleteNeverRemovesTheSecondRaw() {
        val drive=paired()
        drive.put("RAW/PICT0002.DNG",dng)
        val wrapped=object:Drive by drive {
            override fun delete(file:Entry) {
                drive.delete(file)
                library.scan().single { it.file.key!=file.key }.local!!.replaceLastByte()
            }
        }
        val result=move(inspect(wrapped,releases))
        result.assertStopped(1)
        assertEquals(1,drive.card().raw)
        assertArrayEquals(dng,drive.root.resolve(drive.card().items().single { it.type==MediaType.RAW }.file.path).readBytes())
    }
    @Test fun locationChoiceCanRemoveEitherSideOrBothWithTheReviewedCompanion() {
        for(mode in 0..2) {
            val drive=paired()
            val card=drive.card()
            val isolated=Collection(folder.newFolder())
            val stored=card.items().map { isolated.import(it) }
            val source=if(mode==1) card.item(jpg) else stored.first { it.type==MediaType.RAW }
            val plans=isolated.deletionChoices(isolated.planDeletion(source.card,listOf(source),releases),card,releases)
            val phone=checkNotNull(plans.phone)
            val camera=checkNotNull(plans.camera)
            assertEquals(2,camera.items.size)
            assertEquals(2,phone.items.size)
            if(mode==2) camera.recheck {}
            if(mode!=1) assertNull(phone.execute().failure)
            if(mode!=0) assertNull(camera.execute().failure)
            for(name in listOf(jpg,raw,hmr)) assertEquals(mode==0,drive.root.resolve(name).exists())
            assertEquals(if(mode==1) 2 else 0,isolated.scan().size)
        }
    }

    @Test fun rawOnlyOnBothLeavesJpegAndItsRecordOnBoth() {
        val drive=paired()
        val card=drive.card()
        val originals=card.items().map { library.import(it) }
        val plans=library.deletionChoices(library.planDeletion(null,originals,releases,rawOnly=true),card,releases)
        assertNull(checkNotNull(plans.phone).execute().failure)
        assertNull(checkNotNull(plans.camera).execute().failure)
        assertEquals(jpg,library.scan().single().file.key)
        assertEquals(jpg,drive.card().items().single().file.key)
        assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
        assertArrayEquals(record(),library.scan().single().captureBytes())
    }

    @Test fun matchingJpegBytesNeverAuthorizeRemovingDifferentOrMissingCaptureSettings() {
        for((onPhone,onCard) in listOf(null to record(),record() to null,record() to record(2),
            null to ByteArray(100),null to ByteArray(99))) {
            val drive=camera()
            val isolated=Collection(folder.newFolder())
            drive.put(jpg)
            if(onPhone!=null) drive.put(hmr,onPhone)
            val saved=isolated.import(drive.card().item(jpg))
            if(onCard!=null) drive.put(hmr,onCard) else check(drive.root.resolve(hmr).delete())
            val card=drive.card()
            assertNull(isolated.planGalleryRemoval(listOf(saved),card,releases).camera)
            assertNull(isolated.planGalleryRemoval(listOf(card.item(jpg)),card,releases).phone)
            assertTrue(saved.local!!.isFile)
            assertTrue(drive.root.resolve(jpg).isFile)
        }
    }

    @Test fun bothReviewsPinTheCaptureRecordEvenWhenTheJpegAndListingsStayTheSame() {
        val drive=camera()
        drive.put(jpg)
        drive.put(hmr,record())
        val saved=library.import(drive.card().item(jpg))
        var records=0
        val racing=object:Drive by drive {
            override fun open(file:Entry)=if(file.key==hmr && ++records==2) record(2).inputStream()
                else drive.open(file)
        }
        val card=inspect(racing,releases)
        assertThrows(IllegalStateException::class.java) {
            library.planGalleryRemoval(listOf(saved),card,releases,expandPairs=false)
        }
        assertEquals(2,records)
        val first=plan(null,saved)
        saved.local!!.parentFile!!.resolve("shot.hmr").replaceLastByte()
        assertThrows(IllegalStateException::class.java) { library.deletionChoices(first,drive.card(),releases) }
        assertTrue(drive.root.resolve(jpg).isFile)
        assertArrayEquals(record(),drive.root.resolve(hmr).readBytes())
    }

    @Test fun repeatedIdenticalFilesNeedAnExplicitSelectionEvenIfOneNumberMatches() {
        val drive=camera()
        val second="DCIM/PICT0003.JPG"
        drive.put(jpg)
        drive.put(second)
        val card=drive.card()
        val saved=library.import(card.item(jpg))
        assertNull(library.planGalleryRemoval(listOf(saved),card,releases).camera)
        val mixed=library.planGalleryRemoval(listOf(saved,card.item(second)),card,releases)
        assertEquals(listOf(second),mixed.camera!!.items.map { it.file.key })
        assertNull(mixed.camera!!.executeKeepingPhone(checkNotNull(mixed.phone)).failure)
        assertTrue(saved.local!!.isFile)
        assertTrue(drive.root.resolve(jpg).isFile)
        assertFalse(drive.root.resolve(second).exists())
    }

    @Test fun decliningPartnerExpansionKeepsBothRawsAndStillVerifiesTheSelectedJpeg() {
        val drive=paired()
        val card=drive.card()
        val saved=library.import(card.item(jpg))
        val negative=library.import(card.item(raw))
        val plans=library.planGalleryRemoval(listOf(saved),card,releases,expandPairs=false)
        val phone=checkNotNull(plans.phone)
        val camera=checkNotNull(plans.camera)
        assertEquals(listOf(saved),phone.items)
        assertEquals(listOf(jpg),camera.items.map { it.file.key })
        assertNull(camera.executeKeepingPhone(phone).failure)
        assertArrayEquals(dng,negative.local!!.readBytes())
        assertArrayEquals(dng,drive.root.resolve(raw).readBytes())
        assertFalse(drive.root.resolve(jpg).exists())
        assertFalse(drive.root.resolve(hmr).exists())
    }

    @Test fun editedPhonePhotoOrSettingsAfterReviewStopTheWholeCameraOnlyRequest() {
        for(name in listOf("original","shot.hmr")) {
            val drive=camera()
            drive.put(jpg)
            drive.put(hmr,record())
            drive.put(avi,pixels+1.toByte())
            val card=drive.card()
            val isolated=Collection(folder.newFolder())
            val photo=isolated.import(card.item(jpg))
            val plans=isolated.planGalleryRemoval(listOf(card.item(avi),photo),card,releases)
            photo.local!!.parentFile!!.resolve(name).replaceLastByte()
            plans.camera!!.executeKeepingPhone(checkNotNull(plans.phone)).assertStopped()
            for(path in listOf(avi,jpg,hmr)) assertTrue(drive.root.resolve(path).isFile)
        }
    }

    @Test fun cameraOnlyRechecksEachSurvivorEvenAfterTheFirstRemoval() {
        val drive=camera()
        val second="DCIM/PICT0003.JPG"
        drive.put(jpg)
        drive.put(second,pixels+1.toByte())
        val racing=object:Drive by drive {
            override fun delete(file:Entry) {
                drive.delete(file)
                library.scan().single { it.file.key!=file.key }.local!!.replaceLastByte()
            }
        }
        val card=inspect(racing,releases)
        val copies=card.items().map { library.import(it) }
        val plans=library.planGalleryRemoval(copies,card,releases)
        plans.camera!!.executeKeepingPhone(checkNotNull(plans.phone)).assertStopped(1)
        val survivor=drive.card().items().single()
        val edited=copies.single { it.file.key==survivor.file.key }
        assertEquals(edited.digest,drive.root.resolve(survivor.file.path).readBytes().sha256())
        assertNotEquals(edited.digest,edited.local!!.readBytes().sha256())
    }

    @Test fun oppositePlanNeverExpandsBeyondMatchingFilesAndChecksAgainBeforeRemoval() {
        val drive=paired()
        val card=drive.card()
        val saved=library.import(card.item(jpg))
        val plans=library.deletionChoices(plan(null,saved),card,releases)
        val camera=checkNotNull(plans.camera)
        assertEquals(jpg,camera.items.single().file.key)
        drive.root.resolve(jpg).replaceLastByte()
        assertThrows(IllegalStateException::class.java) { camera.recheck {} }
        camera.execute().assertStopped()
        assertNull(library.deletionChoices(plan(null,saved),drive.card(),releases).camera)
        assertTrue(drive.root.resolve(raw).isFile)
        assertTrue(saved.local!!.isFile)
    }

    @Test fun renamedOriginalSharesPrivacyAndDeletionButAReusedNumberDoesNot() {
        val drive=camera()
        val path=drive.put(jpg)
        val local=library.import(drive.card().item(jpg))
        val newName="DCIM/PICT0088.JPG"
        check(path.renameTo(drive.root.resolve(newName)))
        drive.put(jpg).replaceLastByte()
        assertEquals(1,library.changePrivacy(listOf(local),drive.card(),true,releases))
        assertEquals(1,drive.card().files.count { it.privacyMarker })
        assertEquals(1,library.changePrivacy(listOf(local),drive.card(),false,releases))
        val review=library.deletionChoices(plan(null,local),drive.card(),releases)
        assertEquals(newName,review.camera!!.items.single().file.path)
        assertNull(review.camera!!.execute().failure)
        assertTrue(path.isFile)
        assertTrue(local.local!!.exists())
    }

    @Test fun returningMissingRawToRenumberedJpegAddsOnlyTheMissingOriginal() {
        val drive=paired()
        val originals=drive.card().items().map { library.import(it) }
        check(drive.root.resolve(raw).delete())
        for(old in listOf(jpg,hmr)) check(drive.root.resolve(old).renameTo(drive.root.resolve(old.replace("0001","0088"))))
        val card=drive.card()
        val batch=pairedDestinations(card,originals) {}
        assertEquals(setOf("PICT0088"),batch.map { it.file.base }.toSet())
        assertEquals(1,library.returnTo(card,batch,releases))
        assertEquals(2,drive.card().items().size)
        assertArrayEquals(dng,drive.root.resolve(raw.replace("0001","0088")).readBytes())
    }
}
