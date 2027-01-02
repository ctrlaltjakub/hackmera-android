package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.loadClip
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ClipLoaderTest {
    @get:Rule val folder=TemporaryFolder()
    private val bytes=ByteArray(350_000) { it.toByte() }
    private val video=Entry("DCIM/MOVI0001.MP4","video",bytes.size.toLong(),0)

    private fun camera(file:Entry=video,source:()->InputStream):Item {
        val drive=object:Drive by TestDrive(folder.root,false) {
            override fun open(file:Entry)=source()
        }
        val card=Card(drive,mapOf(file.key to file),null,"",null,null,null,null,null)
        return Item(file,card=card)
    }

    @Test(timeout=10_000) fun disposalDuringOpenOrReadClosesTheStreamWithoutAnotherRead()=runBlocking {
        for(pauseAt in listOf(0,2)) {
            val cache=folder.newFolder()
            val paused=CountDownLatch(1)
            val release=CountDownLatch(1)
            fun pause() {
                paused.countDown()
                check(release.await(3,TimeUnit.SECONDS))
            }
            val stream=object:ByteArrayInputStream(bytes) {
                var reads=0
                var closed=false
                override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                    if(++reads==pauseAt) pause()
                    return super.read(buffer,offset,minOf(length,4096))
                }
                override fun close() { closed=true;super.close() }
            }
            val item=camera {
                if(pauseAt==0) pause()
                stream
            }
            val job=launch(Dispatchers.Default) {
                loadClip(item,{ cache }) { _,_ -> fail("Disposed clip was displayed") }
            }
            try {
                assertTrue(paused.await(2,TimeUnit.SECONDS))
                if(pauseAt==2) assertTrue(cache.listFiles()!!.single().length()>0)
            } finally {
                job.cancel()
                release.countDown()
                job.join()
            }
            assertTrue(job.isCancelled)
            assertEquals(pauseAt,stream.reads)
            assertTrue(stream.closed)
            assertTrue(cache.listFiles()!!.isEmpty())
        }
    }

    @Test(timeout=5_000) fun disposalOnlyRemovesTheViewersOwnCopy()=runBlocking {
        val cache=folder.newFolder()
        val local=File(cache,"original").also { it.writeBytes(bytes) }
        val fromCamera=camera { bytes.inputStream() }
        val fromPhone=Item(video,local=local)
        for(item in listOf(fromCamera,fromPhone)) {
            val ready=CompletableDeferred<File>()
            val job=launch {
                loadClip(item,{ cache }) { file,index ->
                    assertNull(index)
                    ready.complete(file)
                }
            }
            try {
                val path=ready.await()
                assertEquals(item.local!=null,path==local)
                assertArrayEquals(bytes,path.readBytes())
            } finally {
                job.cancelAndJoin()
            }
            assertEquals(listOf(local),cache.listFiles()!!.toList())
            assertArrayEquals(bytes,local.readBytes())
        }
    }

    @Test(timeout=5_000) fun cameraMovieChangedAfterPrivacyCheckNeverReachesPlayback()=runBlocking {
        val cache=folder.newFolder()
        val changed=bytes.clone().apply { this[0]=1 }
        val item=camera { changed.inputStream() }.copy(digest=bytes.sha256())
        val failure=runCatching {
            loadClip(item,{ cache }) { _,_ -> fail("Changed clip was displayed") }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test(timeout=5_000) fun incompleteCopyAndInvalidAviNeverLeaveCacheFiles()=runBlocking {
        val cache=folder.newFolder()
        for(file in listOf(video.copy(size=video.size+1),video.copy(path="DCIM/MOVI0002.AVI"))) {
            val item=camera(file) { bytes.inputStream() }
            val failure=runCatching {
                loadClip(item,{ cache }) { _,_ -> fail("Invalid clip was displayed") }
            }.exceptionOrNull()
            val expected=if(file.ext=="AVI") IllegalArgumentException::class.java else IllegalStateException::class.java
            assertEquals(expected,failure?.javaClass)
            assertTrue(cache.listFiles()!!.isEmpty())
        }
    }
}
