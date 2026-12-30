package computer.jakub.hackmera

import computer.jakub.hackmera.camera.RemoteKey
import computer.jakub.hackmera.camera.RemoteLink
import computer.jakub.hackmera.camera.RemoteWire
import computer.jakub.hackmera.media.Avi
import computer.jakub.hackmera.media.Pcm
import computer.jakub.hackmera.media.bytes
import java.io.RandomAccessFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/** Offline guest exercises phone controls and produces synthetic media on its virtual card. */
class HybridRemoteTest {
    private class Bridge(process:Process):RemoteWire {
        private val output=DataOutputStream(process.outputStream)
        private val input=DataInputStream(process.inputStream)

        // Test harness only. A real Remote session never shares the drive.
        fun checkRecording() {
            val size=input.readInt()
            require(size in 65536..3*1024*1024)
            val movie=File.createTempFile("hybrid-remote-", ".avi")
            try {
                movie.writeBytes(ByteArray(size).also { input.readFully(it) })
                RandomAccessFile(movie,"r").use { file ->
                    val avi=Avi.read(file)
                    assertEquals(1440,avi.width)
                    assertEquals(1080,avi.height)
                    assertEquals(30.0,avi.fps,0.01)
                    assertTrue(avi.duration>=2.0)
                    assertEquals(Pcm(1,16,16000),avi.pcm)
                    assertTrue(avi.audio.size>=2)
                    avi.audio.forEachIndexed { index,packet ->
                        assertEquals(index*16000L,packet.startSample)
                        val bytes=file.bytes(packet)
                        assertEquals(32000,bytes.size)
                        assertEquals(17+index,bytes.first().toInt())
                    }
                    val distinct=avi.frames.distinctBy { it.offset }
                    assertTrue(distinct.size>=10)
                    assertTrue(avi.frames.size>distinct.size)
                    // Independent pixel decoding happens in the guest harness.
                    // Read every indexed packet through the phone gallery path.
                    val scans=distinct.map { packet ->
                        val jpeg=file.bytes(packet)
                        assertTrue(jpeg.size>625)
                        assertEquals(255,jpeg[0].toInt() and 255)
                        assertEquals(216,jpeg[1].toInt() and 255)
                        jpeg[624].toInt() and 255
                    }
                    assertEquals(setOf(0x28,0x5a),scans.toSet())
                }
            } finally { movie.delete() }
        }

        private fun header(op:Int,value:Int,index:Int,size:Int) {
            output.writeByte(op)
            output.writeShort(value)
            output.writeShort(index)
            output.writeShort(size)
        }

        override fun read(request:Int,value:Int,index:Int,size:Int):ByteArray {
            header(request,value,index,size)
            output.flush()
            return ByteArray(size).also { input.readFully(it) }
        }

        override fun send(bytes:ByteArray)=transfer(0x57,bytes)
        override fun sendFiles(bytes:ByteArray)=transfer(0x58,bytes)
        private fun transfer(op:Int,bytes:ByteArray):Boolean {
            header(op,1,0,bytes.size)
            output.write(bytes)
            output.flush()
            return input.readUnsignedByte()==1
        }
    }

    @Test(timeout=150000) fun playAndShutterOnEmulatedHybridCamera() = exercise(false)

    @Test(timeout=150000) fun recordStopAndReadNativeMovie() = exercise(true)

    @Test(timeout=270000) fun settingsAndSavedPhotos() = exercise(video=false,navigation=true)

    @Test(timeout=150000) fun switchFromIdleMenuToFiles() = exercise(video=false,files=true)

    private fun exercise(video:Boolean,navigation:Boolean=false,files:Boolean=false) {
        Assume.assumeTrue(System.getenv("HACKMERA_TEST_REMOTE_HYBRID")=="yes")
        val python=System.getenv("HACKMERA_TEST_ARM_PYTHON")
        val build=System.getenv("HACKMERA_TEST_FIRMWARE")
        val original=System.getenv("LEGACY8")
        Assume.assumeTrue(!python.isNullOrBlank() && !build.isNullOrBlank() && !original.isNullOrBlank())
        val script=when {
            files -> "remote_files.py"
            navigation -> "remote_navigation.py"
            video -> "remote_video.py"
            else -> "remote_usb.py"
        }
        val process=ProcessBuilder(python,"-B","migration/$script","--bridge","--candidate-remote")
            .directory(File(checkNotNull(build)).absoluteFile.parentFile)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        // Interrupting a JUnit thread alone cannot unblock a pipe read.
        val watchdog=Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task,"hybrid-remote-timeout").apply { isDaemon=true }
        }
        try {
            watchdog.schedule(Runnable { process.destroyForcibly() },if(navigation) 240 else 120,TimeUnit.SECONDS)
            // The simulator boots on the first read. Keep its process watchdog
            // separate from the phone's deadline for a physical USB screen.
            val bridge=Bridge(process)
            val link=RemoteLink(bridge,nanoTime={ 0L })
            var screen=link.read()
            assertEquals(2,screen.mode)
            assertTrue(screen.ready)
            assertTrue(screen.limited)
            if(files) {
                assertTrue(screen.canSwitchToFiles)
                screen=link.read()
                assertTrue(link.switchToFiles(screen))
            } else if(navigation) hybridNavigation { key,held ->
                val command=screen.command
                link.press(screen,key,held)
                screen=link.read()
                assertEquals(command+1,screen.command)
                screen
            } else {
                val expectedModes=if(video) listOf(4,5,4,2) else listOf(3,3,2)
                for((index,mode) in expectedModes.withIndex()) {
                    assertTrue(!screen.supports(RemoteKey.POWER))
                    assertEquals(screen.mode==3 || screen.mode==4,screen.supports(RemoteKey.BACK))
                    val key=when {
                        index==0 -> RemoteKey.PLAY
                        mode==2 -> RemoteKey.BACK
                        else -> RemoteKey.SHUTTER
                    }
                    val command=screen.command
                    link.press(screen,key,false)
                    screen=link.read()
                    assertEquals(mode,screen.mode)
                    assertEquals(2,screen.result)
                    assertEquals(if(command==-1) 1 else command+1,screen.command)
                }
            }
            assertTrue(screen.supports(RemoteKey.PLAY) && !screen.supports(RemoteKey.BACK))
            process.outputStream.close()
            if(video) bridge.checkRecording()
            assertTrue("The hybrid bridge did not exit after EOF",process.waitFor(10,TimeUnit.SECONDS))
            assertEquals(0,process.exitValue())
        } finally {
            watchdog.shutdownNow()
            if(process.isAlive) process.destroyForcibly()
            process.inputStream.close()
        }
    }
}
