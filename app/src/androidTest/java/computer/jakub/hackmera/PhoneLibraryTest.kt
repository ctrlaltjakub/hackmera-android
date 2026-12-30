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
    private fun start() {
        test.setContent {
            hub=viewModel<Hub> { Hub(app) }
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
        test.runOnIdle { hub.setVisibility(!hub.galleryPublic) }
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

    @Test fun inboundSimulationsDefaultOnAndNeverQueueOutgoingChanges() {
        start()
        val first=Simulation("Dusk")
        val second=Simulation("Dawn")
        val stock=card()
        fun withFilms(vararg items:Simulation)=stock.copy(
            config=CardFormat(items.toList(),Preferences(),BuildFamily.EARLY),
            software=Software(BuildFamily.EARLY,HybridKit.VERSION,true))
        show(withFilms(first))
        test.runOnIdle {
            assertEquals(first,hub.library.last())
            assertTrue(hub.changedLooks.isEmpty())
            hub.remove(first)
        }
        show(withFilms(first))
        test.runOnIdle { assertFalse(first in hub.library) }
        test.onNodeWithText("Settings").performClick()
        val sync=test.onNodeWithText("Auto-import film simulations")
        sync.performScrollTo().assertIsOn().performClick()
        val single=Simulation("Manual")
        show(withFilms(first,second,single))
        test.runOnIdle {
            assertFalse(second in hub.library)
            hub.save(single)
            hub.remove(single)
        }
        sync.performScrollTo().assertIsOff().performClick()
        test.runOnIdle {
            assertEquals(second,hub.library.last())
            assertFalse(first in hub.library)
            assertFalse(single in hub.library)
            assertTrue(hub.changedLooks.isEmpty())
            hub.save(second,duplicate=true)
            assertTrue(hub.changedLooks.isEmpty())
        }
    }

    @Test fun attachedStockCardAndChangedSimulationCountAreDistinct() {
        start()
        val stock=card()
        show(stock)
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("Camera drive connected").performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Choose camera drive").assertDoesNotExist()
        test.onNodeWithText("Capture").assertDoesNotExist()
        val look=Simulation.example()
        show(stock.copy(config=CardFormat(listOf(look),Preferences(),BuildFamily.EARLY),
            software=Software(BuildFamily.EARLY,HybridKit.VERSION,true)))
        test.onNodeWithText("Capture").performScrollTo().assertIsDisplayed()
        test.runOnIdle {
            hub.save(look.copy(name="Winter"))
            hub.updateSettings(hub.settings.copy(raw=true))
        }
        for(tab in listOf("Gallery","Camera","Simulations","Settings")) {
            test.onNode(hasText(tab) and SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role,
                androidx.compose.ui.semantics.Role.Tab)).performClick()
            test.onNodeWithText("1 setting · 1 simulation").assertIsDisplayed()
        }
        test.runOnIdle {
            hub.save(look)
            hub.updateSettings(Preferences())
        }
        test.onNodeWithText("1 setting · 1 simulation").assertDoesNotExist()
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
        test.onNodeWithContentDescription("PICT0001.JPG").assert(hasStateDescription("On phone"))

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
