package computer.jakub.hackmera

import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Optional code for a personally authorized camera. Requires a digest supplied
 * at runtime outside the repository. A temporary file test needs a second flag.
 * Output contains only counts. All temporary app-private originals are removed. */
@RunWith(AndroidJUnit4::class) class LinkedDriveTest {
    /** Separate opt-in. Write only unique inert test names, compare with
     * independent reads, then remove only exact test data. No camera edits. */
    @Test fun roundTripTestFile() {
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("probe")=="temporary")
        val expected=args.getString("cardDigest")
        Assume.assumeTrue(expected!=null && expected.matches(Regex("[0-9a-f]{64}")))
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val saved=checkNotNull(app.getSharedPreferences("workshop",Context.MODE_PRIVATE).getString("uri",null))
        val d=AndroidDrive(app.contentResolver,Uri.parse(saved),true)
        val releases=ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use {it.readText()})
        fun sameCard():Card {
            val card=inspect(d,releases)
            check(card.link?.toByteArray()?.sha256()==expected && card.writable && card.installed)
            return card
        }
        val before=sameCard()
        val suffix=UUID.randomUUID().toString().take(6).uppercase(java.util.Locale.ROOT)
        val a="HT$suffix.TMP"
        val b="HR$suffix.TMP"
        check(d.lookup(null,a)==null && d.lookup(null,b)==null)
        val body=ByteArray(2*1024*1024+57){ i -> ((i*67) xor (i ushr 5) xor suffix.hashCode()).toByte() }
        val empty=d.create(null,a)
        try {
            d.writeNew(empty) { it.write(body) }
            val file=checkNotNull(sameCard().index[a])
            check(d.read(file,body.size).contentEquals(body))
            d.rename(file,b)
            val renamed=checkNotNull(sameCard().index[b])
            check(d.read(renamed,body.size).contentEquals(body))
        } finally {
            for(name in listOf(a,b)) {
                val exact=sameCard().index[name] ?: continue
                if(exact.size==body.size.toLong() && d.read(exact,body.size).contentEquals(body)) d.delete(exact)
            }
        }
        val after=sameCard()
        assertTrue(before.files.map { it.key to it.size }.toMap()==after.files.map { it.key to it.size }.toMap())
        assertTrue(after.config==before.config)
    }

    @Test fun checkLinkedCamera() {
        val expected=InstrumentationRegistry.getArguments().getString("cardDigest")
        Assume.assumeTrue(expected!=null && expected.matches(Regex("[0-9a-f]{64}")))
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val saved=checkNotNull(app.getSharedPreferences("workshop",Context.MODE_PRIVATE).getString("uri",null))
        val d=AndroidDrive(app.contentResolver,Uri.parse(saved),false)
        val auth=d.lookup(null,"HMLINK.ID") ?: error("No marker on selected card")
        check(d.read(auth,64).decodeToString().trim().toByteArray().sha256()==expected)
        val releases=ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use {it.readText()})
        val c=inspect(d,releases)
        assertFalse(c.writable)
        assertTrue(c.installed)
        val scratch=File(app.cacheDir,"test-"+UUID.randomUUID())
        check(scratch.mkdir())
        try {
            val files=c.items()
            val pairs=verifiedPairs(files)
            val backup=Archives.save(c,releases,scratch,true){}
            assertTrue(backup.count>=files.size)
            InstrumentationRegistry.getArguments().getString("inventory")?.let { digest ->
                java.util.zip.ZipFile(backup.file).use { zip ->
                    val receipt=zip.getInputStream(zip.getEntry("backup.json")).bufferedReader().use {it.readText()}
                    val hashes=org.json.JSONObject(receipt).getJSONObject("sha256")
                    val rows=hashes.keys().asSequence().map { it.uppercase(java.util.Locale.ROOT)+"="+hashes.getString(it) }
                    check(rows.sorted().joinToString("\n").toByteArray().sha256()==digest) { "Preflight inventory changed" }
                }
            }
            val library=computer.jakub.hackmera.media.Collection(File(scratch,"photos"))
            val count=RestoreMedia.zip(backup.file,library){}
            assertEquals(files.size,count)
            val copied=library.scan()
            assertEquals(pairs.size,verifiedPairs(copied).size)
            var developed=0
            var videos=0
            var decoded=0
            for(item in copied) {
                when(item.type) {
                    MediaType.RAW -> {
                        val raw=Raw.decode(item.open().use { it.prefix(Raw.MAX+1) })
                        val w=raw.capture?.width ?: 960
                        val preview=Engine.develop(Frame(raw=raw.packed,width=w),raw.capture?.values ?: neutral)
                        assertTrue(preview.width>0 && preview.height>0)
                        preview.recycle()
                        developed++
                    }
                    MediaType.VIDEO -> {
                        if(item.file.ext!="AVI") continue
                        RandomAccessFile(item.local,"r").use { file ->
                            val avi=Avi.read(file)
                            assertTrue(avi.frames.isNotEmpty())
                            val frame=file.bytes(avi.frames.first())
                            checkNotNull(BitmapFactory.decodeByteArray(frame,0,frame.size)).recycle()
                            videos++
                        }
                    }
                    MediaType.PHOTO -> {
                        val info=BitmapFactory.Options().also { it.inJustDecodeBounds=true }
                        item.open().use { BitmapFactory.decodeStream(it,null,info) }
                        assertTrue(info.outWidth>0 && info.outHeight>0)
                        decoded++
                    }
                }
            }
            assertEquals(c.photos,decoded)
            assertEquals(c.raw,developed)
            val result="checked photos=$decoded raw=$developed avi=$videos pairs=${pairs.size/2} files=${backup.count}"
            InstrumentationRegistry.getInstrumentation().sendStatus(1,android.os.Bundle().apply {
                putString("stream",result)
            })
        } finally { assertTrue(scratch.deleteRecursively()) }
    }
}
