package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaImportTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
    private val jpeg=ByteArray(2300) { it.toByte() }
    private fun camera():TestDrive {
        val root=folder.newFolder()
        File(root,"DCIM").mkdir()
        File(root,"HMETA").mkdir()
        return TestDrive(root)
    }
    private fun record(mode:Int=1,size:Int=jpeg.size)=ByteArray(100).also { bytes ->
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,size)
            put(16,mode.toByte())
            put(18,1)
            put(97,8)
            putInt(4,checksum(bytes,8))
        }
    }

    @Test fun directImportSkipsEmptyCapturesAndVerifiesEveryRemainingOriginalBeforeSharing()=runBlocking {
        val source=camera()
        assertTrue(source.root.resolve("RAW").mkdir())
        val files=linkedMapOf(
            "DCIM/MOVI0001.AVI" to byteArrayOf(),
            "DCIM/PICT0002.JPG" to jpeg,
            "RAW/PICT0003.DNG" to byteArrayOf(),
            "RAW/PICT0004.DNG" to ByteArray(1500){4},
            "DCIM/PICT0005.JPG" to byteArrayOf(),
            "DCIM/MOVI0006.AVI" to ByteArray(3000){6}
        )
        files.forEach { (name,bytes)->source.root.resolve(name).writeBytes(bytes) }
        val indexed=inspect(source,releases).items().associateBy { it.file.path }
        val items=files.keys.map(indexed::getValue)
        val library=Collection(folder.newFolder())
        val progress=mutableListOf<Float>()
        val checked=mutableListOf<String>()
        val published=mutableListOf<String>()
        val report=library.importCard(items,publish={ saved ->
            assertEquals(checked.last(),saved.file.path)
            published.add(saved.file.path)
            if(saved.type==MediaType.RAW) throw IOException("Gallery unavailable")
        },verified={ original,saved ->
            assertSame(indexed.getValue(saved.file.path),original)
            assertNotNull(saved.local)
            assertEquals(files.getValue(saved.file.path).sha256(),saved.digest)
            checked.add(saved.file.path)
        }) { progress.add(it) }
        assertEquals(3,report.verified)
        assertEquals(3,report.empty)
        assertEquals(1,report.unshared)
        assertTrue(report.summary.contains("Skipped 3 empty files, including MOVI0001.AVI"))
        assertTrue(report.summary.contains("1 couldn’t be added"))
        val originals=files.filterValues { it.isNotEmpty() }.keys
        assertEquals(originals.toList(),checked)
        assertEquals(checked,published)
        assertEquals((1..items.size).map { it.toFloat()/items.size },progress)
        assertEquals(originals,library.scan().map { it.file.path }.toSet())
        // A stock card can be missing RAW entirely. Creating that directory
        // and adding our own earlier files must not look like a card swap.
        val target=camera()
        assertEquals(3,library.returnTo(inspect(target,releases),library.scan(),releases))
        for(name in originals) assertArrayEquals(files.getValue(name),target.root.resolve(name).readBytes())
    }

    @Test fun photosAndVideosShareOneNumberEvenAcrossPrefixesAndFolders() {
        val source=camera()
        val library=Collection(folder.newFolder())
        val photo="DCIM/PICT0047.JPG"
        val safe="DCIM/PICT0048.JPG"
        val movies=listOf("DCIM/MOVI0047.avi","VIDEO/MOVI0047.AVI","DCIM/MOV0047.MOV","VIDEO/VID0047.mp4")
        for(path in movies+photo+safe) source.root.resolve(path).apply {
            parentFile!!.mkdirs()
            writeBytes(jpeg)
        }
        val saved=inspect(source,releases).items().associate { it.file.path to library.import(it) }
        fun conflict(target:TestDrive,vararg names:String) {
            val card=inspect(target,releases)
            assertThrows(IllegalArgumentException::class.java) {
                library.returnTo(card,(listOf(safe)+names).map(saved::getValue),releases)
            }
            assertEquals(card.index,inspect(target,releases).index)
        }
        for(movie in movies) {
            conflict(camera(),photo,movie)
            for((first,second) in listOf(photo to movie,movie to photo)) {
                val target=camera()
                val original=listOf(saved.getValue(first))
                assertEquals(1,library.returnTo(inspect(target,releases),original,releases))
                assertEquals(0,library.returnTo(inspect(target,releases),original,releases))
                conflict(target,second)
                assertArrayEquals(jpeg,target.root.resolve(first).readBytes())
            }
        }
    }

    @Test fun conflictingIncomingNumbersRefuseTheWholeBatchBeforeCreatingAnything() {
        val source=camera()
        val target=camera()
        val library=Collection(folder.newFolder())
        val safe="DCIM/MOVI0099.AVI"
        val jpg="DCIM/PICT0001.jpg"
        val jpegAlt="DCIM/PICT0001.JPEG"
        val raw="RAW/PICT0001.DNG"
        val rawAlt="RAW/PICT0001.R10"
        val movie="VIDEO/PICT0001.AVI"
        val paths=listOf(safe,jpg,jpegAlt,raw,rawAlt,movie,"DCIM/PICT0001.MOV")
        for(path in paths) source.root.resolve(path).apply { parentFile!!.mkdirs();writeBytes(jpeg) }
        val saved=inspect(source,releases).items().associate { it.file.path to library.import(it) }
        val before=inspect(target,releases)
        fun conflict(a:Item,b:Item) {
            val failure=assertThrows(IllegalArgumentException::class.java) {
                library.returnTo(before,listOf(saved.getValue(safe),a,b),releases)
            }
            assertTrue(failure.message.orEmpty().contains("PICT0001"))
            assertEquals(before.index,inspect(target,releases).index)
        }
        val photo=saved.getValue(jpg)
        val negative=saved.getValue(raw)
        conflict(photo,saved.getValue(jpegAlt))
        conflict(negative,saved.getValue(rawAlt))
        conflict(photo,saved.getValue(movie))
        conflict(saved.getValue(movie),saved.getValue("DCIM/PICT0001.MOV"))
        val other=inspect(source,releases).copy(link="Hackmera 12345678-1234-4234-8234-123456789abc")
        val unrelated=library.import(other.items().single { it.file.path==raw })
        assertNotEquals(photo.source,unrelated.source)
        conflict(photo,unrelated)

        // Separate numbers from distinct sources and a same-source untagged
        // pair remain transferable, including a retry after only the RAW arrived.
        val video=library.import(other.items().single { it.file.path==safe })
        assertEquals(1,library.returnTo(before,listOf(negative),releases))
        val batch=listOf(video,photo,negative)
        assertEquals(2,library.returnTo(inspect(target,releases),batch,releases))
        assertEquals(0,library.returnTo(inspect(target,releases),batch,releases))
    }

    private fun exposure(source:TestDrive,negativeId:String) {
        val recipe="Hackmera2/800/01/"+" ".repeat(19)+"/"+"0".repeat(112)
        fun ByteArray.putText(at:Int,value:String) { value.toByteArray().copyInto(this,at) }
        val photo=jpeg.copyOf().apply {
            putText(6,"Exif\u0000\u0000")
            putText(187,"Hackmera")
            putText(236,recipe)
            putText(396,"1".repeat(32))
            this[428]=0
            putText(204,"2026:01:01 00:00:00")
        }
        val negative=ByteArray(1_844_224).apply {
            putText(0,"II*\u0000")
            putText(404,"Hackmera")
            putText(512,recipe)
            putText(832,negativeId)
            putText(432,"2026:01:01 00:00:00")
        }
        source.root.resolve("DCIM/PICT0001.JPG").writeBytes(photo)
        source.root.resolve("RAW").mkdirs()
        source.root.resolve("RAW/PICT0001.DNG").writeBytes(negative)
    }

    @Test fun conflictingExposureIdsOnOneSourceCannotBeReturnedAsOneShot() {
        val source=camera()
        val target=camera()
        val library=Collection(folder.newFolder())
        fun imported(id:String):List<Item> {
            exposure(source,id.repeat(32))
            return inspect(source,releases).items().map { library.import(it) }
        }
        val mismatch=imported("2")
        assertTrue(verifiedPairs(mismatch).isEmpty())
        val before=inspect(target,releases)
        assertThrows(IllegalArgumentException::class.java) { library.returnTo(before,mismatch,releases) }
        assertEquals(before.index,inspect(target,releases).index)
        val pair=imported("1")
        assertEquals(2,verifiedPairs(pair).size)
        assertEquals(2,library.returnTo(before,pair,releases))
    }

    @Test fun allEmptyDirectImportReportsNoCopiesAndNeverPublishes()=runBlocking {
        val source=camera()
        assertTrue(source.root.resolve("DCIM/PICT0001.JPG").createNewFile())
        val library=Collection(folder.newFolder())
        val progress=mutableListOf<Float>()
        val report=library.importCard(inspect(source,releases).items(),publish={ fail("Empty public copy") },
            verified={ _,_->fail("Empty private copy") }) { progress.add(it) }
        assertEquals(0,report.verified)
        assertEquals(1,report.empty)
        assertEquals(0,report.unshared)
        assertEquals("No originals were imported. Skipped 1 empty file (PICT0001.JPG).",report.summary)
        assertEquals(listOf(1f),progress)
        assertTrue(library.scan().isEmpty())
    }

    @Test fun aChangedLengthIsNeverReportedAsAnEmptyCapture()=runBlocking {
        val source=camera()
        val path=source.root.resolve("DCIM/PICT0001.JPG")
        val library=Collection(folder.newFolder())
        for(initiallyEmpty in listOf(true,false)) {
            path.writeBytes(if(initiallyEmpty) byteArrayOf() else jpeg)
            val reviewed=inspect(source,releases).items()
            path.writeBytes(if(initiallyEmpty) jpeg else byteArrayOf())
            val result=runCatching {
                library.importCard(reviewed,publish={ fail("Changed original") }) { fail("Unexpected progress") }
            }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertTrue(library.scan().isEmpty())
        }
    }

    @Test fun canceledAndFailedBatchesStillPublishTheirVerifiedOriginals()=runBlocking {
        val source=camera()
        val path=source.root.resolve("DCIM/PICT0001.jpg")
        path.writeBytes(jpeg)
        val original=inspect(source,releases).items().single()
        val library=Collection(folder.newFolder())
        val committed=CompletableDeferred<Unit>()
        var visible=emptyList<Item>()
        val batch=launch {
            library.importing({ visible=it }) {
                library.import(original)
                committed.complete(Unit)
                awaitCancellation()
            }
        }
        committed.await()
        batch.cancelAndJoin()
        assertTrue(batch.isCancelled)
        assertArrayEquals(jpeg,visible.single().open().use { it.readBytes() })

        source.root.resolve("DCIM/PICT0002.jpg").writeBytes(jpeg)
        val next=inspect(source,releases).items().single { it.file.base=="PICT0002" }
        assertTrue(path.delete())
        val failed=runCatching {
            library.importing({ visible=it }) {
                library.import(next)
                library.import(original)
            }
        }
        assertTrue(failed.isFailure)
        assertEquals(2,visible.size)
        assertEquals(library.scan(),visible)
    }

    @Test fun slowInitialScanCannotReplaceANewerImport()=runBlocking {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.jpg").writeBytes(jpeg)
        val original=inspect(source,releases).items().single()
        val library=Collection(folder.newFolder())
        val release=CompletableDeferred<Unit>()
        val sizes=mutableListOf<Int>()
        val initial=launch(start=CoroutineStart.UNDISPATCHED) {
            library.rescan { release.await();sizes.add(it.size) }
        }
        val update=launch(start=CoroutineStart.UNDISPATCHED) {
            library.importing({ sizes.add(it.size) }) { library.import(original) }
        }
        release.complete(Unit)
        joinAll(initial,update)
        assertEquals(listOf(0,1),sizes)
    }

    @Test fun galleryAndWriterAgreeOnWhichOriginalsCanGoBack() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.jpg").writeBytes(jpeg)
        val library=Collection(folder.newFolder())
        val original=inspect(source,releases).items().single()
        val local=library.import(original)
        assertFalse(original.canReturnToCard)
        assertTrue(local.canReturnToCard)
        val target=camera()
        val card=inspect(target,releases)
        for(path in listOf("SPIDCIM/PICT0001.jpg","DCIM/NESTED/PICT0001.jpg","DCIM/renamed.jpg")) {
            val unsupported=local.copy(file=local.file.copy(path=path))
            assertFalse(unsupported.canReturnToCard)
            assertThrows(IllegalArgumentException::class.java) {
                library.returnTo(card,listOf(local,unsupported),releases)
            }
        }
        assertTrue(target.root.resolve("DCIM").listFiles()!!.isEmpty())
    }

    @Test fun changedDestinationAndDisconnectBeforeRenameNeverPublishTheCopy() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.jpg").writeBytes(jpeg)
        val library=Collection(folder.newFolder())
        val local=library.import(inspect(source,releases).items().single())
        val target=camera()
        val reviewed=inspect(target,releases)
        val existing=target.root.resolve("DCIM/PICT0023.jpg")
        existing.writeBytes(jpeg)
        assertThrows(IllegalArgumentException::class.java) { library.returnTo(reviewed,listOf(local),releases) }
        val card=inspect(target,releases)
        assertThrows(CancellationException::class.java) {
            library.returnTo(card,listOf(local),releases) {
                if(existing.parentFile!!.listFiles()!!.any { it.extension=="TMP" })
                    throw CancellationException("Camera disconnected")
            }
        }
        assertFalse(target.root.resolve(local.file.path).exists())
        assertNull(temporary(target))
        assertArrayEquals(jpeg,existing.readBytes())
    }

    private fun movie(library:Collection):Item {
        val source=camera()
        source.root.resolve("DCIM/MOVI0007.AVI").writeBytes(ByteArray(1_100_000) { (it*7).toByte() })
        return library.import(inspect(source,releases).items().single())
    }
    private fun temporary(d:TestDrive)=d.root.resolve("DCIM").listFiles()!!.singleOrNull { it.extension=="TMP" }

    // FAT timestamps can remain unchanged across different writes.
    private fun replaceLastByte(file:File) {
        val time=file.lastModified()
        RandomAccessFile(file,"rw").use {
            val end=it.length()-1
            it.seek(end)
            val byte=it.read()
            it.seek(end)
            it.write(byte xor 1)
        }
        assertTrue(file.setLastModified(time))
    }

    @Test fun skippedMovieMustStillMatchBeforeReportingSuccess() {
        val library=Collection(folder.newFolder())
        val movie=movie(library)
        val target=camera()
        val dest=movie.local!!.copyTo(target.root.resolve(movie.file.path))
        var changed=false
        val drive=object:Drive by target {
            override fun open(file:Entry):InputStream {
                if(changed || file.key!=movie.file.key) return target.open(file)
                val original=dest.readBytes().inputStream()
                replaceLastByte(dest)
                changed=true
                return original
            }
        }
        val reviewed=inspect(drive,releases)
        assertThrows(IllegalStateException::class.java) {
            library.returnTo(reviewed,listOf(movie),releases)
        }
        assertTrue(changed)
        assertEquals(reviewed.index,inspect(drive,releases).index)
        assertNotEquals(movie.digest,dest.readBytes().sha256())
    }

    private fun changedCompanion(source:TestDrive,existing:String,missing:String) {
        val library=Collection(folder.newFolder())
        val items=inspect(source,releases).items().map { library.import(it) }
        if(items.size==2) assertEquals(2,verifiedPairs(items).size)
        val target=camera()
        val dest=target.root.resolve(existing)
        dest.parentFile!!.mkdirs()
        source.root.resolve(existing).copyTo(dest)
        val drive=object:Drive by target {
            override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                target.writeNew(file,write)
                replaceLastByte(dest)
            }
        }
        val reviewed=inspect(drive,releases)
        assertThrows(IllegalStateException::class.java) {
            library.returnTo(reviewed,items,releases)
        }
        assertNotEquals(source.root.resolve(existing).readBytes().sha256(),dest.readBytes().sha256())
        assertEquals(reviewed.index[existing],inspect(drive,releases).index[existing])
        assertFalse(target.root.resolve(missing).exists())
    }

    @Test fun changedJpegMustNotReceiveThePreviousShotsRecord() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.JPG").writeBytes(jpeg)
        source.root.resolve("HMETA/PICT0001.HMR").writeBytes(record())
        changedCompanion(source,"DCIM/PICT0001.JPG","HMETA/PICT0001.HMR")
    }

    @Test fun changedNegativeMustNotReceiveThePreviousShotsJpeg() {
        val source=camera()
        exposure(source,"1".repeat(32))
        changedCompanion(source,"RAW/PICT0001.DNG","DCIM/PICT0001.JPG")
    }

    @Test fun newMovieHasOnePostRenameReadAndSkippedMovieHasTwoChecks() {
        val library=Collection(folder.newFolder())
        val movie=movie(library)
        val target=camera()
        var reads=0
        val drive=object:Drive by target {
            override fun open(file:Entry):InputStream {
                if(file.key==movie.file.key) reads++
                return target.open(file)
            }
        }
        assertEquals(1,library.returnTo(inspect(drive,releases),listOf(movie),releases))
        assertEquals(1,reads)
        reads=0
        assertEquals(0,library.returnTo(inspect(drive,releases),listOf(movie),releases))
        assertEquals(2,reads)
    }

    @Test fun changedLinkDuringPreflightPreventsBothWritingAndReportingAnExistingCopy() {
        val library=Collection(folder.newFolder())
        val item=movie(library)
        for(exists in listOf(false,true)) {
            val target=camera()
            val dest=target.root.resolve(item.file.path)
            if(exists) item.local!!.copyTo(dest)
            val link=target.root.resolve("HMLINK.ID")
            link.writeText("Hackmera 12345678-9abc-4def-89ab-cdef12345678")
            val reviewed=inspect(target,releases)
            val modified=link.lastModified()
            var changed=false
            assertThrows(IllegalStateException::class.java) {
                library.returnTo(reviewed,listOf(item),releases) {
                    if(!changed) {
                        link.writeText("Hackmera 87654321-9abc-4def-89ab-cdef12345678")
                        assertTrue(link.setLastModified(modified))
                        changed=true
                    }
                }
            }
            assertTrue(changed)
            assertEquals(exists,dest.exists())
            if(exists) assertEquals(item.digest,dest.readBytes().sha256())
            assertNull(temporary(target))
        }
    }

    @Test fun changedDestinationDuringStagingNeverPublishesOrDeletesAnUncertainCopy() {
        val library=Collection(folder.newFolder())
        val item=movie(library)
        for(mode in listOf("link","installer","companion","read-only")) {
            val target=camera()
            val link=target.root.resolve("HMLINK.ID")
            link.writeText("Hackmera 12345678-9abc-4def-89ab-cdef12345678")
            var changed=false
            val drive=object:Drive by target {
                override val canWrite get()=mode!="read-only" || !changed
                override fun delete(file:Entry) { fail("Deleted a file after the drive changed") }
            }
            val reviewed=inspect(drive,releases)
            assertThrows(IllegalStateException::class.java) {
                library.returnTo(reviewed,listOf(item),releases) {
                    if(!changed && (temporary(target)?.length() ?: 0L)>0L) {
                        when(mode) {
                            "link" -> link.writeText("Hackmera 87654321-9abc-4def-89ab-cdef12345678")
                            "installer" -> target.root.resolve("JH_123.bin").writeText("pending")
                            "companion" -> target.root.resolve("DCIM/MOVI0007.MOV").writeText("another file")
                        }
                        changed=true
                    }
                }
            }
            assertTrue(mode,changed)
            assertFalse(mode,target.root.resolve(item.file.path).exists())
            assertNotNull(mode,temporary(target))
            if(mode=="companion") assertEquals("another file",target.root.resolve("DCIM/MOVI0007.MOV").readText())
        }
    }

    @Test fun destinationChangeBetweenFilesLeavesTheFirstAndStopsBeforeWritingTheNext() {
        val source=camera()
        val paths=listOf("DCIM/PICT0001.JPG","DCIM/PICT0002.JPG")
        paths.forEach { source.root.resolve(it).writeBytes(jpeg) }
        val library=Collection(folder.newFolder())
        val items=inspect(source,releases).items().sortedBy { it.file.name }.map { library.import(it) }
        val target=camera()
        val first=target.root.resolve(paths.first())
        val pending=target.root.resolve("JH_123.bin")
        assertThrows(IllegalStateException::class.java) {
            library.returnTo(inspect(target,releases),items,releases) {
                if(first.exists() && !pending.exists()) pending.writeText("pending")
            }
        }
        assertArrayEquals(jpeg,first.readBytes())
        assertEquals("pending",pending.readText())
        assertFalse(target.root.resolve(paths.last()).exists())
        assertNull(temporary(target))
    }

    @Test fun partialReturnRefreshesTheSameCardAndCanResumeWithoutASecondCopy() {
        val source=camera()
        val paths=listOf("DCIM/PICT0001.JPG","DCIM/PICT0002.JPG")
        paths.forEach { source.root.resolve(it).writeBytes(jpeg) }
        val library=Collection(folder.newFolder())
        val items=inspect(source,releases).items().sortedBy { it.file.name }.map { library.import(it) }
        val target=camera()
        val prior=inspect(target,releases).copy(afterRestore=true)
        val first=target.root.resolve(paths.first())
        assertThrows(CancellationException::class.java) {
            library.returnTo(prior,items,releases) {
                if(first.isFile) throw CancellationException("Second original canceled")
            }
        }
        assertThrows(IllegalArgumentException::class.java) { library.returnTo(prior,items,releases) }
        val refreshed=checkNotNull(prior.afterInterruptedReturn(releases))
        assertTrue(refreshed.afterRestore)
        assertEquals(1,refreshed.photos)
        assertEquals(1,library.returnTo(refreshed,items,releases))
        assertEquals(2,inspect(target,releases).photos)
        target.root.resolve("JH_123.bin").writeText("pending")
        assertNull(prior.afterInterruptedReturn(releases))
    }

    @Test fun cancellationDuringMovieWriteOrReadbackRemovesOnlyTheOwnedCopy() {
        for(readback in listOf(false,true)) {
            val library=Collection(folder.newFolder())
            val item=movie(library)
            val target=camera()
            val old=target.root.resolve("HMETA/HM123456.TMP").also { it.writeText("unrelated") }
            var reading=false
            val d=object:Drive by target {
                override fun open(file:Entry):InputStream {
                    if(file.ext=="TMP") reading=true
                    return target.open(file)
                }
            }
            var stopped=0L
            assertThrows(CancellationException::class.java) {
                library.returnTo(inspect(d,releases),listOf(item),releases) {
                    val file=temporary(target)
                    if(file!=null && file.length()>0 && reading==readback) {
                        stopped=file.length()
                        throw CancellationException("Stop")
                    }
                }
            }
            if(readback) assertEquals(item.file.size,stopped) else assertTrue(stopped in 1L until item.file.size)
            assertTrue(target.root.resolve("DCIM").listFiles()!!.isEmpty())
            assertEquals("unrelated",old.readText())
            assertEquals(item.digest,item.local!!.readBytes().sha256())
            assertEquals(1,library.returnTo(inspect(d,releases),listOf(item),releases))
        }
    }

    @Test fun interruptedMovieRemainsIfOwnershipOrEitherCopyIsUncertain() {
        for(mode in listOf("private tail","temp bytes","drive","parent","temp token","late token",
            "target","detached","private gone","temp length")) {
            val library=Collection(folder.newFolder())
            val item=movie(library)
            val target=camera()
            var stopping=false
            var opened=false
            var deletes=0
            val d=object:Drive by target {
                override val id get()=if(stopping && mode=="drive") "another camera" else target.id
                override fun children(folder:Entry?):List<Entry> {
                    if(stopping && mode=="detached") throw IOException("Unplugged")
                    val parent=if(folder?.key=="DCIM") folder.copy(token=target.root.resolve("DCIM").absolutePath) else folder
                    return target.children(parent).map { e ->
                        if(stopping && ((mode=="parent" && e.key=="DCIM") ||
                            (e.ext=="TMP" && (mode=="temp token" || mode=="late token" && opened))))
                            e.copy(token="another document")
                        else e
                    }
                }
                override fun open(file:Entry):InputStream {
                    if(stopping && file.ext=="TMP") opened=true
                    return target.open(file)
                }
                override fun delete(file:Entry) { deletes++;target.delete(file) }
            }
            val dest=target.root.resolve(item.file.path)
            assertThrows(CancellationException::class.java) {
                library.returnTo(inspect(d,releases),listOf(item),releases) {
                    val temp=temporary(target)
                    if(temp!=null && temp.length()>0) {
                        stopping=true
                        when(mode) {
                            "private tail" -> RandomAccessFile(item.local!!,"rw").use { f ->
                                f.seek(f.length()-1)
                                val n=f.read()
                                f.seek(f.length()-1)
                                f.write(n xor 1)
                            }
                            "private gone" -> assertTrue(item.local!!.delete())
                            "temp bytes" -> RandomAccessFile(temp,"rw").use { it.write(123) }
                            "temp length" -> RandomAccessFile(temp,"rw").use { it.setLength(it.length()-1) }
                            "target" -> dest.writeText("another movie")
                        }
                        throw CancellationException("Stop")
                    }
                }
            }
            assertEquals(mode,0,deletes)
            val left=checkNotNull(temporary(target))
            assertTrue(mode,left.length() in 1L until item.file.size)
            if(mode=="target") assertEquals("another movie",dest.readText()) else assertFalse(dest.exists())
        }
    }

    @Test fun providerCancellationAndUncertainRenameNeverTriggerDeletion() {
        for(afterRename in listOf(false,true)) {
            val library=Collection(folder.newFolder())
            val item=movie(library)
            val target=camera()
            val d=object:Drive by target {
                override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
                    target.writeNew(file,write)
                    if(!afterRename) throw CancellationException("Provider stopped")
                }
                override fun rename(file:Entry,name:String):Entry {
                    target.rename(file,name)
                    throw CancellationException("No reply to rename")
                }
                override fun delete(file:Entry) { throw AssertionError("Unexpected cleanup after a provider failure") }
            }
            assertThrows(CancellationException::class.java) {
                library.returnTo(inspect(d,releases),listOf(item),releases)
            }
            val left=target.root.resolve("DCIM").listFiles()!!.single()
            assertEquals(item.digest,left.readBytes().sha256())
            assertEquals(afterRename,left.name==item.file.name)
        }
    }

    @Test fun publishedMovieIsAlwaysVerifiedEvenIfCancellationArrivesDuringRename() {
        for(damaged in listOf(false,true)) {
            val library=Collection(folder.newFolder())
            val item=movie(library)
            val target=camera()
            var renamed=false
            var verified=false
            val d=object:Drive by target {
                override fun rename(file:Entry,name:String)=target.rename(file,name).also { renamed=true }
                override fun open(file:Entry):InputStream {
                    if(renamed && file.key==item.file.key) {
                        verified=true
                        if(damaged) return ByteArray(item.file.size.toInt()).inputStream()
                    }
                    return target.open(file)
                }
            }
            val e=runCatching {
                library.returnTo(inspect(d,releases),listOf(item),releases) {
                    if(renamed) throw CancellationException("Late cancellation")
                }
            }.exceptionOrNull()
            assertTrue(verified)
            if(damaged) assertEquals("Copy failed verification.",e?.message)
            else assertTrue(e is CancellationException)
            assertEquals(item.digest,target.root.resolve(item.file.path).readBytes().sha256())
            assertNull(temporary(target))
        }
    }

    @Test fun canceledJpegLeavesItsVerifiedRecordAndCanResumeWithoutReplacement() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.jpg").writeBytes(jpeg)
        source.root.resolve("HMETA/PICT0001.HMR").writeBytes(record())
        val library=Collection(folder.newFolder())
        val item=library.import(inspect(source,releases).items().single())
        val target=camera()
        assertThrows(CancellationException::class.java) {
            library.returnTo(inspect(target,releases),listOf(item),releases) {
                if(temporary(target)!=null) throw CancellationException("Stop JPEG")
            }
        }
        assertArrayEquals(record(),target.root.resolve("HMETA/PICT0001.HMR").readBytes())
        assertTrue(target.root.resolve("DCIM").listFiles()!!.isEmpty())
        assertEquals(1,library.returnTo(inspect(target,releases),listOf(item),releases))
        assertArrayEquals(jpeg,target.root.resolve(item.file.path).readBytes())
    }

    @Test fun onlyTheNumberedCameraJpgOwnsTheRecordOnCardPhoneAndBackup() {
        val source=camera()
        val owner="DCIM/PICT0001.jpg"
        val paths=listOf(owner,"PICT0001.JPG","DCIM/100KODAK/PICT0001.JPG","SPIDCIM/PICT0001.JPG",
            "DCIM/PICT0001.JPEG","DCIM/PICT0001.AVI","RAW/PICT0001.DNG","DCIM/OTHER.JPG")
        for((i,path) in paths.withIndex()) source.root.resolve(path).apply {
            parentFile!!.mkdirs()
            writeBytes(jpeg.copyOf().also { it[0]=i.toByte() })
        }
        source.root.resolve("HMETA/PICT0001.HMR").writeBytes(record())
        source.root.resolve("HMETA/OTHER.HMR").writeBytes(record(2))
        val card=inspect(source,releases)
        fun checkOwners(items:List<Item>) {
            assertEquals(paths.toSet(),items.map { it.file.path }.toSet())
            assertEquals(owner,items.single { it.record!=null }.file.path)
            assertEquals(owner,items.single { it.shot()!=null }.file.path)
            assertArrayEquals(record(),items.single { it.file.path==owner }.captureBytes())
        }
        checkOwners(card.items())
        val direct=Collection(folder.newFolder())
        card.items().forEach { direct.import(it) }
        val archive=Archives.save(card,releases,folder.newFolder(),true){}.file
        val restored=Collection(folder.newFolder())
        assertEquals(paths.size,RestoreMedia.zip(archive,restored){})
        for(library in listOf(direct,restored)) {
            val items=library.scan()
            checkOwners(items)
            for(item in items) {
                val data=checkNotNull(item.local)
                val sidecar=File(data.parentFile,"shot.hmr")
                assertEquals(item.file.path==owner,sidecar.exists())
                assertArrayEquals(source.root.resolve(item.file.path).readBytes(),data.readBytes())
            }
            val target=camera()
            val photo=items.single { it.file.path==owner }
            assertEquals(2,library.returnTo(inspect(target,releases),listOf(photo),releases))
            assertArrayEquals(record(),target.root.resolve("HMETA/PICT0001.HMR").readBytes())
        }
    }

    @Test fun replacedTruncatedOrMissingPrivateRecordStopsTheWholeReturnBeforeWrites() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.JPG").writeBytes(jpeg)
        val metadata=source.root.resolve("HMETA/PICT0001.HMR")
        metadata.writeBytes(record())
        val root=folder.newFolder()
        val library=Collection(root)
        val original=inspect(source,releases).items().single()
        val photo=library.import(original)
        val video=movie(library)
        val sidecar=File(photo.local!!.parentFile,"shot.hmr")
        val target=camera()
        val before=inspect(target,releases)
        for(change in listOf(record(2),record().copyOf(99),null)) {
            if(change==null) assertTrue(sidecar.delete()) else sidecar.writeBytes(change)
            val reopened=Collection(root).scan().single { it.type==MediaType.PHOTO }
            for(item in listOf(photo,reopened)) {
                assertNull(item.shot())
                val failure=assertThrows(IllegalArgumentException::class.java) {
                    library.returnTo(before,listOf(video,item),releases)
                }
                assertTrue(failure.message.orEmpty().contains("capture settings"))
                assertEquals(before.index,inspect(target,releases).index)
            }
        }
        metadata.writeBytes(record(2))
        assertThrows(IllegalArgumentException::class.java) { library.import(original) }
        assertFalse(sidecar.exists())
        metadata.writeBytes(record())
        val repaired=library.import(original)
        assertEquals(photo.key,repaired.key)
        assertEquals(2,library.returnTo(before,listOf(repaired),releases))
        assertArrayEquals(record(),target.root.resolve("HMETA/PICT0001.HMR").readBytes())
    }

    @Test fun unrecordedJpegCannotAcquireSettingsFromAnUnexpectedPrivateFile() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.JPG").writeBytes(jpeg)
        val library=Collection(folder.newFolder())
        val photo=library.import(inspect(source,releases).items().single())
        File(photo.local!!.parentFile,"shot.hmr").writeBytes(record())
        val next=library.scan().single()
        assertNull(next.shot())
        val target=camera()
        val before=inspect(target,releases)
        assertThrows(IllegalArgumentException::class.java) { library.returnTo(before,listOf(next),releases) }
        assertEquals(before.index,inspect(target,releases).index)
        // A later matching card import supplies independent evidence.
        source.root.resolve("HMETA/PICT0001.HMR").writeBytes(record())
        val verified=library.import(inspect(source,releases).items().single())
        assertArrayEquals(record(),verified.captureBytes())
        assertEquals(2,library.returnTo(before,listOf(verified),releases))
    }

    @Test fun oldPhoneReceiptsKeepTheirIdentityAndPinOnlyTheCameraOwnersRecord() {
        val source=camera()
        source.root.resolve("DCIM/PICT0001.JPG").writeBytes(jpeg)
        source.root.resolve("PICT0001.JPG").writeBytes(jpeg)
        source.root.resolve("HMETA/PICT0001.HMR").writeBytes(record())
        val root=folder.newFolder()
        val library=Collection(root)
        val imported=inspect(source,releases).items().map { library.import(it) }
        for(item in imported) {
            val dir=item.local!!.parentFile
            val receipt=File(dir,"item.json")
            val old=org.json.JSONObject(receipt.readText())
            old.remove("recordDigest")
            receipt.writeText(old.toString())
            File(dir,"shot.hmr").writeBytes(record())
            File(dir,"public-1").writeText("previous public copy")
        }
        val upgraded=Collection(root).scan()
        assertEquals(imported.map { it.key }.toSet(),upgraded.map { it.key }.toSet())
        for(item in upgraded) {
            val data=checkNotNull(item.local)
            val dir=data.parentFile
            assertEquals("previous public copy",File(dir,"public-1").readText())
            assertArrayEquals(jpeg,data.readBytes())
            assertArrayEquals(record(),File(dir,"shot.hmr").readBytes())
        }
        val photo=upgraded.single { it.canReturnToCard }
        assertNull(upgraded.single { !it.canReturnToCard }.shot())
        assertArrayEquals(record(),photo.captureBytes())
        val target=camera()
        assertEquals(2,library.returnTo(inspect(target,releases),listOf(photo),releases))
        File(photo.local!!.parentFile,"shot.hmr").writeBytes(record(2))
        val changed=Collection(root).scan().single { it.canReturnToCard }
        assertNull(changed.shot())
        assertThrows(IllegalArgumentException::class.java) {
            library.returnTo(inspect(camera(),releases),listOf(changed),releases)
        }
    }

    @Test fun repeatedImportCompletesMissingCaptureSettingsAndCanSendThemBack() {
        val source=camera()
        val photo=File(source.root,"DCIM/PICT0001.jpg").also { it.writeBytes(jpeg) }
        val library=Collection(folder.newFolder())
        fun import()=library.import(inspect(source,releases).items().single())
        val first=import()
        assertNull(first.shot())
        val metadata=File(source.root,"HMETA/PICT0001.HMR")
        metadata.writeBytes(record())
        assertTrue(photo.setLastModified(photo.lastModified()+60000))
        val next=import()
        assertNotEquals(first,next)
        assertEquals(first.key,next.key)
        assertEquals(first.rotationKey,next.rotationKey)
        assertEquals(1,next.shot()!!.mode)
        assertEquals(next,import())
        assertTrue(metadata.delete())
        assertTrue(import().shot()!!.withRaw)
        val items=library.scan()
        assertEquals(1,items.size)
        val target=camera()
        assertEquals(2,library.returnTo(inspect(target,releases),items,releases))
        assertEquals(0,library.returnTo(inspect(target,releases),items,releases))
        assertArrayEquals(record(),File(target.root,"HMETA/PICT0001.HMR").readBytes())
        assertArrayEquals(jpeg,File(target.root,"DCIM/PICT0001.jpg").readBytes())
    }

    @Test fun conflictingSettingsForIdenticalPhotoNeverReplacePrivateRecord() {
        val source=camera()
        File(source.root,"DCIM/PICT0001.jpg").writeBytes(jpeg)
        val metadata=File(source.root,"HMETA/PICT0001.HMR")
        metadata.writeBytes(record())
        val library=Collection(folder.newFolder())
        library.import(inspect(source,releases).items().single())
        metadata.writeBytes(record(2))
        val changed=inspect(source,releases).items().single()
        assertThrows(IllegalArgumentException::class.java) { library.import(changed) }
        assertArrayEquals(record(),library.scan().single().captureBytes())
        assertArrayEquals(record(2),metadata.readBytes())
    }

    @Test fun malformedOrStaleRecordDoesNotPreventImportOrAttachToJpeg() {
        val source=camera()
        File(source.root,"DCIM/PICT0001.jpg").writeBytes(jpeg)
        val metadata=File(source.root,"HMETA/PICT0001.HMR")
        val library=Collection(folder.newFolder())
        for(bytes in listOf(record().copyOf(101),record().copyOf(99),record(size=1),ByteArray(100))) {
            metadata.writeBytes(bytes)
            val item=library.import(inspect(source,releases).items().single())
            assertNull(item.captureBytes())
            assertArrayEquals(jpeg,item.open().use { it.readBytes() })
        }
        metadata.writeBytes(record())
        val item=inspect(source,releases).items().single()
        assertThrows(IllegalArgumentException::class.java) { library.import(item,recordHash=record(2).sha256()) }
        assertNull(library.scan().single().shot())
    }

    @Test fun damagedPrivateReceiptCannotBeReportedAsSuccessfulReimport() {
        val source=camera()
        File(source.root,"DCIM/PICT0001.jpg").writeBytes(jpeg)
        val library=Collection(folder.newFolder())
        val item=inspect(source,releases).items().single()
        val local=library.import(item).local!!
        File(local.parentFile,"item.json").writeText("")
        assertThrows(IllegalArgumentException::class.java) { library.import(item) }
        assertArrayEquals(jpeg,local.readBytes())
    }
}
