package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.ui.Hackmera
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An isolated phone library. No real mount, USB identity or writable drive. */
class PhoneLibraryTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    @get:Rule val test=createComposeRule()
    private val preferences=mutableSetOf<String>()
    private val prefix=UUID.randomUUID().toString()
    private val app=object:Application() {
        init { attachBaseContext(context) }
        override fun getNoBackupFilesDir():File=folder.root
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            preferences+=prefix+name
            return context.getSharedPreferences(prefix+name,mode)
        }
    }
    private lateinit var hub:Hub
    @After fun cleanup() { preferences.forEach { context.deleteSharedPreferences(it) } }
    @Test fun bundledFilmOnFirstRunAndRestoreMatchesTheOriginalPng() {
        start()
        val example=Simulation.example()
        val png=checkNotNull(javaClass.getResourceAsStream("/films/sweet-nostalgy.png")).use { it.readBytes() }
        assertEquals("fd26e85f5e788dfdeebfd478aedc960bbf22db1572c03bfb7046bdb69b0d8ddc",png.sha256())
        assertEquals("SWEET NOSTALGY",example.name)
        assertEquals(56,example.values.size)
        assertEquals(256,example.icon.size)
        test.runOnIdle {
            assertEquals(listOf(example),hub.library)
            hub.remove(example)
            assertTrue(loadFilmLibrary(app.getSharedPreferences("workshop",Context.MODE_PRIVATE)).isEmpty())
        }
        test.onNodeWithText("Films").performClick()
        test.onNodeWithText("Restore SWEET NOSTALGY").performScrollTo().performClick()
        test.runOnIdle { assertEquals(listOf(example),hub.library) }
    }

    @Test fun upgradeOffersTheFilmOnceWithoutChangingSavedLooksOrRecreatingDeletions() {
        val prefs=app.getSharedPreferences("workshop",Context.MODE_PRIVATE)
        fun before(vararg films:Simulation) {
            prefs.edit().clear().putString("recipes",org.json.JSONArray(films.map { it.json() }).toString()).apply()
        }
        val original=Simulation.legacyExample().copy(name="My custom look")
        val newFilm=Simulation.example()
        before(original)
        repeat(2) { assertEquals(listOf(original,newFilm),loadFilmLibrary(prefs)) }
        prefs.edit().putString("recipes",org.json.JSONArray(listOf(original.json())).toString()).apply()
        assertEquals(listOf(original),loadFilmLibrary(prefs))
        for(own in listOf(newFilm,newFilm.copy(id="other"),newFilm.copy(name="My edits"))) {
            before(own)
            assertEquals(listOf(own),loadFilmLibrary(prefs))
        }
        before()
        assertTrue(loadFilmLibrary(prefs).isEmpty())
    }
    private fun start() {
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Hackmera(hub)
        }
        test.waitForIdle()
    }

    private fun card():Card {
        val image=Bitmap.createBitmap(480,360,Bitmap.Config.ARGB_8888)
        val output=ByteArrayOutputStream()
        image.eraseColor(0xff83268b.toInt())
        check(image.compress(Bitmap.CompressFormat.JPEG,97,output))
        image.recycle()
        val path="DCIM/PICT0001.JPG"
        val bytes=output.toByteArray()
        val drive=object:Drive {
            override val id="phone-fixture"
            override val canWrite=false
            override fun children(folder:Entry?):List<Entry> =
                if(folder==null) listOf(Entry("DCIM","DCIM",0,0,true))
                else listOf(Entry(path,path,bytes.size.toLong(),12345678))
            override fun open(file:Entry)=bytes.inputStream()
            override fun create(folder:Entry?,name:String,directory:Boolean):Entry=error("Unexpected create")
            override fun rename(file:Entry,name:String):Entry=error("Unexpected rename")
            override fun delete(file:Entry):Unit=error("Unexpected card delete")
            override fun writeNew(file:Entry,write:(OutputStream)->Unit):Unit=error("Unexpected write")
        }
        return inspect(drive,ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use {it.readText()}))
    }

    // The full SettingsSync path can stage, reread and replace its file here.
    // This fake accepts only the settings files. There is no actual drive.
    private inner class FilmCard(films:List<Simulation>):Drive {
        override val id="film-fixture"
        override val canWrite=true
        private val index=ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use { it.readText() })
        private val files=linkedMapOf<String,ByteArray>()
        val writing=CountDownLatch(1)
        val resume=CountDownLatch(1)
        init {
            val data=CardFormat(films,Preferences(),BuildFamily.EARLY).encode()
            files["HACKMERA.DAT"]=data
            files["HMLINK.ID"]="Hackmera 12345678-9abc-4def-89ab-cdef12345678".toByteArray()
            files["HACK.BIN"]=app.assets.open("hybrid/v008.arm").use { it.readBytes() }
            files["HACKLOG.TXT"]=("Hackmera ${HybridKit.VERSION} v008 at 00100100\r\n"+
                "Applied config ${checksum(data,8).hex8()}.\r\nReady. Films ${films.size}. RAW support 1.\r\n").toByteArray()
        }
        fun read()=inspect(this,index).also { check(it.installed && it.writable) { it.problem.orEmpty() } }
        private fun entry(name:String)=Entry(name,name,files.getValue(name).size.toLong(),1)
        override fun children(folder:Entry?)=if(folder!=null) emptyList() else
            listOf(Entry("DCIM","DCIM",0,0,true))+files.keys.map(::entry)
        override fun open(file:Entry)=files.getValue(file.name).inputStream()
        override fun create(folder:Entry?,name:String,directory:Boolean):Entry {
            check(folder==null && !directory && name=="HMPEND.TMP" && name !in files)
            files[name]=byteArrayOf()
            return entry(name)
        }
        override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
            check(file.name=="HMPEND.TMP" && files.getValue(file.name).isEmpty())
            writing.countDown()
            check(resume.await(20,TimeUnit.SECONDS))
            val bytes=ByteArrayOutputStream()
            write(bytes)
            files[file.name]=bytes.toByteArray()
        }
        override fun rename(file:Entry,name:String):Entry {
            check(name !in files && (file.name to name) in listOf(
                "HACKMERA.DAT" to "HMPREV.TMP","HMPEND.TMP" to "HACKMERA.DAT","HMPREV.TMP" to "HACKMERA.DAT"))
            files[name]=checkNotNull(files.remove(file.name))
            return entry(name)
        }
        override fun delete(file:Entry) {
            check(file.name=="HMPREV.TMP" && files.remove(file.name)!=null)
        }
    }

    // Exercise the post-scan UI with synthetic IDs only. Never grant USB access.
    private fun show(camera:Card)=test.runOnIdle {
        Hub::class.java.getDeclaredMethod("load",Card::class.java,Preferences::class.java).apply {
            isAccessible=true
        }.invoke(hub,camera,null)
    }
    private fun waitFor(matcher:SemanticsMatcher) {
        test.waitUntil(10000) { test.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun newestThreeBackupsExpandAndDeleteOnlyTheConfirmedPrivateZip() {
        val dir=File(folder.root,"backups").apply { mkdirs() }
        val files=listOf("Installed-software-example","Hackmera-media-example",
            "Hackmera-card-first","Hackmera-card-last").mapIndexed { i,name ->
            File(dir,"$name.zip").apply { writeText(name);check(setLastModified(1700000000000L+i*60000)) }
        }
        val part=File(dir,"saving.part").apply { writeText("partial") }
        start()
        val all=test.onNodeWithText("Show all 4 backups")
        val oldest=test.onNodeWithText("Installed software")
        oldest.assertDoesNotExist()
        all.performScrollTo().performClick()
        oldest.performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Show fewer").performScrollTo().performClick()
        oldest.assertDoesNotExist()
        all.performScrollTo().performClick()
        val remove=test.onNodeWithContentDescription("Remove Photos and videos ·",substring=true)
        remove.performScrollTo().performClick()
        test.onNodeWithText("Cancel").performClick()
        assertTrue(files.all { it.isFile })
        remove.performScrollTo().performClick()
        test.onNodeWithText("Remove backup").performClick()
        test.waitUntil(5000) { !files[1].exists() && hub.backups.size==3 }
        oldest.performScrollTo().assertIsDisplayed()
        all.assertDoesNotExist()
        test.onNodeWithText("Show fewer").assertDoesNotExist()
        assertTrue(listOf(files[0],files[2],files[3],part).all { it.isFile })
    }

    @Test fun identicalTimesAndSizesStillIdentifyTheRightZip() {
        val dir=File(folder.root,"backups").apply { mkdirs() }
        val files=listOf("first","other").map { id ->
            File(dir,"Hackmera-card-$id.zip").apply { writeText(id);check(setLastModified(1700000000000L)) }
        }
        start()
        val target=files.last()
        test.onNodeWithContentDescription(target.name,substring=true).performScrollTo().performClick()
        test.onNodeWithText(target.name).assertIsDisplayed()
        test.onNodeWithText("Remove backup").performClick()
        test.waitUntil(5000) { !target.exists() && hub.backups.size==1 }
        assertTrue(files.first().isFile)
    }

    @Test fun blockedBackupCannotChangeFromCloseToRemoveWhenWorkEnds() {
        val dir=File(folder.root,"backups").apply { mkdirs() }
        val file=File(dir,"Installed-software-example.zip").apply { writeText("test") }
        File(dir,"Hackmera-media-example.zip").writeText("media")
        val pending=File(folder.root,"restore-history").apply { mkdirs() }
            .resolve("test.owner").apply { writeText("pending") }
        start()
        assertNull(hub.backupLock(hub.backups.single { !it.software }))
        val remove=test.onNodeWithContentDescription("Remove Installed software ·",substring=true)
        remove.performScrollTo().performClick()
        test.onNodeWithText("Backup in use").assertIsDisplayed()
        check(pending.delete())
        test.runOnIdle { hub.runTask("Refresh backups",{}) {} }
        // Showing prior imports now runs in the background. A running task
        // legitimately locks backups, so check the dialog after it finishes.
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle { assertNull(hub.backupLock(hub.backups.single { it.software })) }
        test.onNodeWithText("Remove backup").assertDoesNotExist()
        test.onNodeWithText("Close").performClick()
        remove.performScrollTo().performClick()
        test.onNodeWithText("Remove backup").assertExists()
        test.onNodeWithText("Cancel").performClick()
        assertTrue(file.isFile)
    }

    @Test fun rawMovesAreIndependentAndNeedExplicitConsent() {
        start()
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("Capture").assertDoesNotExist()
        val move=test.onNodeWithText("Move RAWs to this phone")
        move.performScrollTo().assertIsOff().performClick()
        test.onNodeWithText("Cancel").performClick()
        move.assertIsOff().performClick()
        test.onNodeWithText("Turn on moves").performClick()
        move.assertIsOn()
        test.onNodeWithText("Auto-sync gallery").assertIsOff()
        test.onNodeWithText("Auto-sync date and time").assertIsOff()
        assertTrue(app.getSharedPreferences("workshop",Context.MODE_PRIVATE).getBoolean("moveRaw",false))
        move.performClick()
        assertFalse(hub.automaticRawMove)
    }

    @Test fun cameraFilmsAlwaysImportOnceEvenIfAutoImportWasDisabledInAnOlderApp() {
        app.getSharedPreferences("workshop",Context.MODE_PRIVATE).edit().putBoolean("automaticSimulations",false).apply()
        start()
        val first=Simulation("Dusk")
        val second=Simulation("Dawn")
        val stock=card()
        fun withFilms(vararg items:Simulation)=stock.copy(
            config=CardFormat(items.toList(),Preferences(),BuildFamily.EARLY),
            software=Software(BuildFamily.EARLY,HybridKit.VERSION,true))
        show(withFilms(first))
        show(withFilms(first,second))
        show(withFilms(first,second))
        test.runOnIdle {
            assertEquals(listOf(Simulation.example(),first,second),hub.library)
            assertFalse(hub.filmsChanged)
            assertFalse(hub.canChooseFilms)
            assertTrue(hub.filmSelected(first))
            assertTrue(hub.filmSelected(second))
        }
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("Auto-import film simulations").assertDoesNotExist()
        test.onNodeWithText("Films").performClick()
        test.onNodeWithContentDescription("Library").performClick()
        test.onNodeWithText("2 / 16 on camera").assertExists()
        test.onNodeWithContentDescription("Use Dusk on camera").assertIsOn().assertIsNotEnabled()
        test.onNodeWithText("Sync to camera").assertDoesNotExist()
    }

    @Test fun attachedStockCardAndChangedSimulationCountAreDistinct() {
        start()
        show(card())
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("Camera drive connected").performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Choose camera drive").assertDoesNotExist()
        test.onNodeWithText("Capture").assertDoesNotExist()
        val look=Simulation.example()
        show(FilmCard(listOf(look)).read())
        test.onNodeWithText("Capture").performScrollTo().assertIsDisplayed()
        test.runOnIdle {
            assertEquals(listOf(look),hub.library)
            hub.save(look.copy(name="Winter"))
            hub.updateSettings(hub.settings.copy(raw=true))
            assertTrue(hub.filmsChanged)
        }
        for(tab in listOf("Gallery","Camera","Films","Settings")) {
            test.onNode(hasText(tab) and SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role,
                androidx.compose.ui.semantics.Role.Tab)).performClick()
            test.onNodeWithText("Sync to camera").assertIsDisplayed()
        }
        test.runOnIdle {
            hub.save(look)
            hub.updateSettings(Preferences())
            assertFalse(hub.filmsChanged)
        }
        test.onNodeWithText("Sync to camera").assertDoesNotExist()
    }

    @Test fun oneTapSyncWritesOnlySelectedFilmsAndPendingSettingsWithoutAReview() {
        start()
        val drive=FilmCard(listOf(Simulation("Dawn")))
        show(drive.read())
        test.onNodeWithText("Films").performClick()
        test.onNodeWithContentDescription("Library").performClick()
        // The camera stores uppercase names. Locally created films keep their spelling.
        val dawn=test.onNodeWithContentDescription("Use DAWN on camera")
        val example=test.onNodeWithContentDescription("Use SWEET NOSTALGY on camera")
        val sync=test.onNodeWithText("Sync to camera")
        sync.assertDoesNotExist()
        example.assertIsOff().performScrollTo().performClick()
        test.onNodeWithText("2 / 16 selected for camera").assertExists()
        sync.assertIsDisplayed()
        example.assertIsOn().performClick()
        sync.assertDoesNotExist()
        dawn.assertIsOn().performScrollTo().performClick()
        example.performScrollTo().performClick()
        test.runOnIdle { hub.updateSettings(hub.settings.copy(raw=true)) }
        // Rescanning the same card before submission must preserve the draft.
        show(drive.read())
        dawn.assertIsOff()
        example.assertIsOn()
        test.runOnIdle {
            assertEquals(listOf("DAWN"),hub.card!!.config!!.films.map { it.name })
            assertTrue(hub.settings.raw)
        }
        try {
            sync.assertIsDisplayed().performClick()
            test.onNodeWithText("Review & sync").assertDoesNotExist()
            test.onNodeWithText("Syncing… Don’t unplug the camera.").assertIsDisplayed()
            assertTrue(drive.writing.await(5,TimeUnit.SECONDS))
        } finally { drive.resume.countDown() }
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle {
            assertNull(hub.problem)
            val actual=checkNotNull(drive.read().config)
            assertTrue(actual.settings.raw)
            assertTrue(Simulation.example().sameOnCamera(actual.films.single()))
            assertFalse(hub.filmsChanged)
            assertEquals(listOf("SWEET NOSTALGY","DAWN"),hub.library.map { it.name })
        }
        test.onNodeWithText("1 / 16 on camera").assertExists()
        sync.assertDoesNotExist()
    }

    @Test fun deleteExplainsLinkedFilmAndStagesCameraRemovalOnlyAfterConfirmation() {
        start()
        val drive=FilmCard(listOf(Simulation("Dawn"),Simulation("Dusk")))
        drive.resume.countDown()
        show(drive.read())
        test.onNodeWithText("Films").performClick()
        test.onNodeWithContentDescription("Library").performClick()
        val more=test.onNodeWithContentDescription("More options for DAWN")
        val sync=test.onNodeWithText("Sync to camera")
        fun review() {
            more.performScrollTo().performClick()
            test.onNodeWithText("Delete simulation").performClick()
            test.onNodeWithText("Sync to remove",substring=true).assertExists()
        }
        review()
        test.onNodeWithText("Cancel").performClick()
        sync.assertDoesNotExist()
        review()
        test.onNodeWithText("Delete").performClick()
        more.assertDoesNotExist()
        assertEquals(2,drive.read().config!!.films.size)
        show(drive.read())
        more.assertDoesNotExist()
        test.onNodeWithText("1 / 16 selected for camera").assertExists()
        sync.performClick()
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle {
            assertNull(hub.problem)
            assertEquals("DUSK",drive.read().config!!.films.single().name)
            assertFalse(hub.filmsChanged)
        }
        sync.assertDoesNotExist()
    }

    @Test fun cameraGalleryHidesImportAllAfterVerifyingEveryOriginal() {
        start()
        val camera=card()
        show(camera)
        test.onNodeWithText("Gallery").performClick()
        val batch=hasText("Import all to phone",substring=true)
        waitFor(batch and isEnabled())
        test.onNode(batch).performScrollTo().performClick()
        test.waitUntil(10000) { hub.phone.size==1 && hub.busy==null }
        waitFor(hasText("New · 0"))
        test.onNode(batch).assertDoesNotExist()
        test.onNodeWithContentDescription("PICT0001.JPG").assert(hasStateDescription("On phone and camera"))

        // A pending rescan hides the button. A failed check permits manual retry.
        val release=CountDownLatch(1)
        val unreadable=object:Drive by camera.drive {
            override fun open(file:Entry):InputStream {
                release.await(15,TimeUnit.SECONDS)
                throw IOException("Synthetic read failure")
            }
        }
        try {
            show(camera.copy(drive=unreadable))
            waitFor(hasText("New"))
            test.onNode(batch).assertDoesNotExist()
        } finally { release.countDown() }
        waitFor(hasText("Some files couldn’t be checked",substring=true))
        waitFor(batch and isEnabled())
    }

    @Test fun homeImportsOnlyNewFilesAndPhoneTrashCanRestoreAnOriginal() {
        start()
        show(card())
        waitFor(hasText("Import 1 new file"))
        test.onNodeWithText("Import 1 new file").performScrollTo().performClick()
        test.waitUntil(10000) { hub.phone.size==1 && hub.busy==null }
        waitFor(hasText("All readable originals are on this phone."))
        val hash=hub.phone.single().digest
        test.runOnIdle { hub.disconnect() }
        val shortcut=hasContentDescription("Open PICT0001.JPG")
        waitFor(shortcut)
        test.onNode(shortcut).performScrollTo().performClick()
        waitFor(hasContentDescription("Delete") and isEnabled())
        test.onNodeWithContentDescription("Delete").performClick()
        waitFor(hasText("Delete from Hackmera?"))
        test.onNodeWithText("Delete").performClick()
        test.waitUntil(10000) { hub.phone.isEmpty() && hub.busy==null && hub.deleted.size==1 }
        test.onNodeWithText("Recently deleted · 1").performScrollTo().performClick()
        test.onNodeWithContentDescription("Restore PICT0001.JPG").performClick()
        test.waitUntil(10000) { hub.phone.size==1 && hub.deleted.isEmpty() && hub.busy==null }
        assertEquals(hash,hub.phone.single().open().use { it.readBytes().sha256() })
        assertFalse(app.getSharedPreferences("skipped-originals",Context.MODE_PRIVATE).contains(hash))
    }
}
