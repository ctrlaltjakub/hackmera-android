package computer.jakub.hackmera

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import org.junit.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Explicit opt-in checks Android TLS, network responses and atomic storage.
 * Never touches the user's selected reference, a USB device or the gallery. */
@RunWith(AndroidJUnit4::class) class ReferenceDownloadTest {
    @Test fun actualAndroidDownload() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("fetchReference")=="yes")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(app.noBackupFilesDir,"test-reference-"+UUID.randomUUID())
        val store=OriginalStore(directory)
        try {
            val program=store.download()
            Assert.assertEquals(OriginalProgram.DIGEST,program.copy().sha256())
            Assert.assertArrayEquals(program.copy(),OriginalStore(directory).current()!!.copy())
        } finally {
            store.clear()
            if(directory.exists()) Assert.assertTrue(directory.delete())
        }
    }
}
