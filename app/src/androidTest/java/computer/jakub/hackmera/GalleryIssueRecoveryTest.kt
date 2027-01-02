package computer.jakub.hackmera

import android.app.Application
import android.content.ContentResolver
import android.content.ContentUris
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.GalleryIssue
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.Rotations
import computer.jakub.hackmera.media.payload
import computer.jakub.hackmera.media.sharedLink
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Opt in with -e systemGallery emulator. Only generated files and isolated
 * preferences are used, including the ledger from the first running Hub. */
class GalleryIssueRecoveryTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    @get:Rule val test=createComposeRule()
    private val prefix="HM-recovery-"+UUID.randomUUID()
    private val preferences=ConcurrentHashMap.newKeySet<String>()
    private val app=object:Application() {
        init { attachBaseContext(context) }
        override fun getNoBackupFilesDir():File=folder.root
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            preferences+=prefix+name
            return context.getSharedPreferences(prefix+name,mode)
        }
    }
    private val resolver=context.contentResolver
    private val notes get()=app.getSharedPreferences("gallery-issues",0)
    private val library by lazy { Collection(folder.root.resolve("gallery")) }
    private var enabled=false
    private var launch by mutableIntStateOf(0)
    private lateinit var hub:Hub

    @Before fun emulator() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("systemGallery")=="emulator")
        Assume.assumeTrue(Build.VERSION.SDK_INT>=30)
        check(Build.MODEL.startsWith("sdk_gphone") && Build.HARDWARE.startsWith("ranchu"))
        enabled=true
    }

    @After fun cleanup() {
        if(!enabled) return
        if(::hub.isInitialized) test.runOnIdle { hub.viewModelScope.cancel() }
        for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        preferences.forEach { context.deleteSharedPreferences(it) }
    }

    private fun store(name:String,colour:Int):Item {
        val image=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888)
        val out=ByteArrayOutputStream()
        try {
            image.eraseColor(colour)
            check(image.compress(Bitmap.CompressFormat.JPEG,90,out))
        } finally { image.recycle() }
        val jpeg=out.toByteArray()
        val data=if(name.endsWith(".avi")) avi(jpeg) else jpeg
        val entry=Entry("DCIM/$prefix-$name",name,data.size.toLong(),1700000000000L)
        return library.store(Item(entry,source=prefix.toByteArray().sha256()),data.sha256(),null,{}) { data.inputStream() }
    }

    private data class Row(val uri:Uri,val name:String,val generation:Long,val modified:Long,val taken:Long,val pending:Int)

    // Include Android's numbered copies and pending rows. A rewrite of the
    // very same bytes would change GENERATION_MODIFIED even if dated back.
    private fun rows():Set<Row> = buildSet {
        val columns=arrayOf(MediaColumns._ID,MediaColumns.DISPLAY_NAME,MediaColumns.GENERATION_MODIFIED,
            MediaColumns.DATE_MODIFIED,MediaColumns.DATE_TAKEN,MediaColumns.IS_PENDING)
        val query=Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaColumns.OWNER_PACKAGE_NAME}=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,arrayOf("$prefix%",context.packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE)
        }
        for(store in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            checkNotNull(resolver.query(store,columns,query,null)).use { cursor ->
                while(cursor.moveToNext()) add(Row(ContentUris.withAppendedId(store,cursor.getLong(0)),
                    cursor.getString(1),cursor.getLong(2),cursor.getLong(3),cursor.getLong(4),cursor.getInt(5)))
            }
        }
    }

    private fun publish() {
        test.setContent {
            hub=viewModel(key="session-$launch") { Hub(app,compactGallery=true).also { it.phoneLibrary } }
        }
        test.waitUntil(30_000) { ::hub.isInitialized && hub.galleryReady }
        assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
        assertEquals(hub.phone.size,rows().size)
        for(item in hub.phone) assertEquals(checkNotNull(item.sharedLink()),item.payload()?.public?.uri)
    }

    private fun restart() {
        val old=hub
        test.runOnIdle {
            old.viewModelScope.cancel()
            launch++
        }
        test.waitUntil(30_000) { hub!==old && hub.galleryReady }
        assertNull(hub.problem)
    }

    @Test fun startupClearsStaleIssuesForVerifiedPhotosAndVideoWithoutWritingToTheGallery() {
        val plain=store("plain.jpg",0xff417528.toInt())
        val rotated=store("rotated.jpg",0xff189233.toInt())
        val video=store("clip.avi",0xff543015.toInt())
        Rotations(app.getSharedPreferences("workshop",0)).rotate(rotated.rotationKey)
        publish()
        val before=rows()
        assertEquals(3,before.size)
        assertTrue(notes.edit().putString(plain.digest,GalleryIssue.WRITE.name)
            .putString(rotated.digest,GalleryIssue.READ.name).putString(video.digest,GalleryIssue.LINK.name).commit())

        restart()
        assertEquals(before,rows())
        assertEquals(1,hub.rotation(rotated.rotationKey))
        assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
        assertTrue(notes.all.toString(),notes.all.isEmpty())
        assertFalse(hub.showGalleryFailures)
        assertFalse(hub.earlierImportsPending)
        for(item in listOf(plain,rotated,video))
            assertEquals(item.digest,item.open().use { it.readBytes().sha256() })
    }

    @Test fun startupKeepsUnappliedRotationExternalEditAndMissingLinkWhileClearingOnlyVerifiedSuccess() {
        val good=store("good.jpg",0xff831455.toInt())
        val pending=store("pending.jpg",0xff215264.toInt())
        val edited=store("edited.jpg",0xff625411.toInt())
        val missing=store("missing.jpg",0xff667198.toInt())
        publish()
        // The edit was saved but the app stopped before publishing it.
        Rotations(app.getSharedPreferences("workshop",0)).rotate(pending.rotationKey)
        // Change just the year of the exported EXIF date, preserving size.
        val uri=Uri.parse(checkNotNull(edited.sharedLink()))
        val changed=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        val year=changed.toString(Charsets.ISO_8859_1).indexOf("2023:11:")
        check(year>=0)
        changed[year+3]='4'.code.toByte()
        checkNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(changed) }
        // Without proof of ownership a missing row must remain unresolved.
        assertTrue(app.getSharedPreferences("gallery-ledger",0).edit().remove(missing.digest).commit())
        assertEquals(1,resolver.delete(Uri.parse(checkNotNull(missing.sharedLink())),null,null))
        assertTrue(notes.edit().putString(good.digest,GalleryIssue.WRITE.name)
            .putString(pending.digest,GalleryIssue.WRITE.name).putString(edited.digest,GalleryIssue.READ.name).commit())
        val before=rows()

        restart()
        assertEquals(before,rows())
        assertArrayEquals(changed,checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        assertEquals(1,hub.rotation(pending.rotationKey))
        val remaining=setOf(pending.digest,edited.digest,missing.digest)
        assertEquals(remaining,hub.galleryFailures.map { it.item.digest }.toSet())
        assertEquals(remaining,notes.all.keys)
        assertEquals(GalleryIssue.LINK.name,notes.getString(missing.digest,null))
        assertTrue(hub.showGalleryFailures)
        assertTrue(hub.earlierImportsPending)
    }
}
