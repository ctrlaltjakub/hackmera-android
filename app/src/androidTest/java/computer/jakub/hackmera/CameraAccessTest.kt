package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.cameraRootId
import computer.jakub.hackmera.camera.phoneLibraryTree
import computer.jakub.hackmera.ui.DeveloperSettings
import computer.jakub.hackmera.ui.Page
import computer.jakub.hackmera.ui.Theme
import java.io.File
import java.util.UUID
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

/** Work in isolated preferences with fictional drive names and no real grants. */
class CameraAccessTest {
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
    private fun tree(id:String)=DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents",id)
    private lateinit var hub:Hub
    @After fun cleanup() { preferences.forEach { context.deleteSharedPreferences(it) } }
    private fun open() {
        test.setContent {
            hub=viewModel<Hub> { Hub(app) }
            Theme { Page { DeveloperSettings(hub) } }
        }
        test.waitForIdle()
    }

    @Test fun onlyACompleteTreeForARemovableDriveCanBeACameraGrant() {
        val camera=tree("afe2-11da:")
        assertEquals("AFE2-11DA",camera.cameraRootId())
        assertFalse(camera.phoneLibraryTree())
        assertNull(tree("afe2-11da:DCIM").cameraRootId())
        assertNull(DocumentsContract.buildDocumentUriUsingTree(camera,"afe2-11da:").cameraRootId())
        for(folder in listOf("primary:Documents","primary:Documents/Hackmera","primary:Documents/Hackmera/RAW",
            "primary:documents/HACKMERA/Photos")) {
            assertNull(tree(folder).cameraRootId())
            assertTrue(tree(folder).phoneLibraryTree())
        }
        assertNull(Uri.parse("file:///storage/afe2-11da").cameraRootId())
    }

    @Test fun pendingChoiceResumesOnlyItsOwnPickerAndRejectsAPhoneLibrary() {
        open()
        test.runOnIdle {
            hub.phoneFolderPending=true
            assertFalse(hub.chooseFolder())
            hub.phoneFolderPending=false
            val key="/dev/bus/usb/001/020|AFE2-11DA"
            hub.restorePicker(key,key)
            assertTrue(hub.cameraPickerPending)
            assertFalse(hub.chooseFolder())
            hub.folderResult(null)
            assertFalse(hub.cameraPickerPending)
            assertEquals(key,hub.presentedCard)
            assertTrue(hub.chooseFolder())
            hub.folderResult(tree("primary:Documents/Hackmera"))
            assertTrue(hub.problem.orEmpty().contains("phone library"))
            assertFalse(hub.cameraPickerPending)
            assertNull(hub.busy)
            assertNull(hub.saved)
        }
    }

    @Test fun developerResetForgetsOneMigratedCameraAndRearmsTheNextConnection() {
        val first=tree("AFE2-11DA:")
        val other=tree("BADC-1234:")
        Assume.assumeTrue(context.contentResolver.persistedUriPermissions.none { it.uri==first || it.uri==other })
        val roots=app.getSharedPreferences("camera-roots",Context.MODE_PRIVATE)
        roots.edit().putStringSet("trees",setOf(other.toString())).apply()
        val workshop=app.getSharedPreferences("workshop",Context.MODE_PRIVATE)
        workshop.edit().putString("uri",first.toString()).putBoolean("paused",true).apply()
        open()
        val before=test.runOnIdle {
            hub.observing(true)
            hub.resumed=true
            assertEquals(setOf(first.toString(),other.toString()),roots.getStringSet("trees",emptySet()))
            hub.library
        }
        test.onNodeWithText("Developer settings").performClick()
        test.onNodeWithText("Forget my Charmera").performScrollTo().assertIsEnabled().performClick()
        test.runOnIdle {
            assertEquals(setOf(other.toString()),roots.getStringSet("trees",emptySet()))
            assertNull(hub.saved)
            assertFalse(hub.paused)
            assertFalse(hub.cameraPickerPending)
            assertEquals(before,hub.library)
            assertFalse(workshop.contains("uri"))
        }
    }
}
