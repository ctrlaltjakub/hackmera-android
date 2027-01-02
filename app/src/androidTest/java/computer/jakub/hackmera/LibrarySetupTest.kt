package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.provider.DocumentsContract
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** Isolated settings, no camera or actual folder grants. */
class LibrarySetupTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    @get:Rule val test=createComposeRule()
    private val prefix=UUID.randomUUID().toString()
    private val preferences=mutableSetOf<String>()
    private val app=object:Application() {
        init { attachBaseContext(context) }
        override fun getNoBackupFilesDir():File=folder.root
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            preferences+=prefix+name
            return context.getSharedPreferences(prefix+name,mode)
        }
    }

    @After fun cleanup() { preferences.forEach { context.deleteSharedPreferences(it) } }

    @Test fun aPhoneLibraryMustBeTheExactDocumentsTreeOnInternalStorage() {
        val provider="com.android.externalstorage.documents"
        fun root(id:String)=DocumentsContract.buildTreeDocumentUri(provider,id)
        assertTrue(LibraryStore.accepts(root("primary:Documents")))
        assertTrue(LibraryStore.accepts(root("primary:Documents/Hackmera")))
        for(id in listOf("primary:","primary:Pictures","primary:Documents/Hackmera/RAW","0403-0201:Documents"))
            assertFalse(LibraryStore.accepts(root(id)))
        assertFalse(LibraryStore.accepts(DocumentsContract.buildTreeDocumentUri("other","primary:Documents")))
        val child=DocumentsContract.buildDocumentUriUsingTree(root("primary:Documents"),"primary:Documents/other")
        assertFalse(LibraryStore.accepts(child))
    }

    @Test fun oldDismissalAndCancelledPickerCannotEnableImportsOnAReinstall() {
        app.getSharedPreferences("library-setup",Context.MODE_PRIVATE).edit().putBoolean("dismissed",true).apply()
        app.getSharedPreferences("workshop",Context.MODE_PRIVATE).edit().putBoolean("automaticImport",true).apply()
        lateinit var hub:Hub
        test.setContent { hub=viewModel<Hub> { Hub(app).also { it.phoneLibrary.start() } } }
        test.waitUntil(10_000) { hub.galleryReady }
        test.runOnIdle {
            val library=hub.phoneLibrary
            assertEquals(LibraryStep.DOCUMENTS,library.step)
            assertFalse(library.ready)
            hub.phoneFolderPending=true
            library.choose(LibraryStep.DOCUMENTS,null)
            assertFalse(hub.phoneFolderPending)
            assertFalse(library.ready)
            hub.importMedia(emptyList())
            assertTrue(library.showSetup)
            assertNull(hub.busy)
            assertNull(hub.problem)
            library.requestSave()
            assertFalse(library.waiting)
        }
    }
}
