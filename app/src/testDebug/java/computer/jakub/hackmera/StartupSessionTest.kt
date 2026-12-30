package computer.jakub.hackmera

import computer.jakub.hackmera.camera.le
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test

class StartupSessionTest {
    private fun ByteArray.seal():ByteArray {
        var sum=0x811c9dc5.toInt()
        for(i in 0 until size-4) sum=(sum xor (this[i].toInt() and 255))*16777619
        le().putInt(size-4,sum)
        return this
    }

    private val id=ByteArray(8) { (it+3).toByte() }
    private val pair=ByteArray(36).also {
        it.le().put("HML1".encodeToByteArray()).putInt(0x12340987).put(id).put(ByteArray(16){7})
    }.seal()
    private val key=StartupSession.parse(pair)

    private fun frame(cycle:Int=0,build:Int=1,ready:Boolean=true):ByteArray {
        val n=if(cycle==0) 6 else 4
        val out=ByteArray(28+n*32)
        val data=out.le()
        data.put("HMS1".encodeToByteArray()).put(id).putInt(cycle).putInt(18+4*cycle)
        data.put(n.toByte()).put(0).put(if(ready) 1 else 0).put(0)
        repeat(n) { i ->
            val record=ByteArray(32)
            val b=record.le()
            val active=if(i<2) 0 else build
            b.put("HMB1".encodeToByteArray()).put((i+1).toByte())
            b.put(if(i==1 || i==4) -1 else 0).put((active-1).toByte()).put(if(active==2) 2 else 0)
            b.putInt(0x8f1d).putInt(0x8005).putInt(active).putInt(if(i==3) active else 0).putInt(i+1)
            data.put(record.seal())
        }
        return out.seal()
    }

    private class Fake(val first:ByteArray,val after:ByteArray?):StartupSession.Wire {
        var writes=0
        override fun readReport()=if(writes==0) first else after
        override fun requestRestart(command:ByteArray):Boolean {
            writes++
            assertEquals(40,command.size)
            assertEquals("HMRB",command.decodeToString(0,4))
            return false
        }
    }

    @Test fun noRetryOrFalseConfirmation() {
        val first=key.decode(frame())
        for(after in listOf(null,frame(),frame(1,1),frame(2,2),frame().copyOf(72))) {
            val f=Fake(frame(),after)
            assertThrows(Exception::class.java) { runBlocking { key.restart(f,first) {} } }
            assertEquals(1,f.writes)
        }
        val newer=Fake(frame(1,2),frame(2))
        assertThrows(IllegalStateException::class.java) { runBlocking { key.restart(newer,first) {} } }
        assertEquals(0,newer.writes)
        val denied=Fake(frame(ready=false),null)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { key.restart(denied,key.read(denied)) {} }
        }
        assertEquals(0,denied.writes)
    }

    @Test fun onlyFreshMatchingReportsCount() {
        val broken=frame()
        for(i in broken.indices) {
            val copy=broken.copyOf()
            copy[i]=(copy[i].toInt() xor 1).toByte()
            assertThrows(IllegalArgumentException::class.java) { key.decode(copy) }
        }
        broken[4]=0
        assertThrows(IllegalArgumentException::class.java) { key.decode(broken.seal()) }
        val f=Fake(frame(),frame(1,2))
        val next=runBlocking { key.restart(f,key.read(f)) {} }
        assertEquals(2,next.build)
        assertEquals(1,f.writes)
    }

    private fun ByteArray.withClock(clock:Int, only:Int?=null):ByteArray {
        repeat(this[20].toInt()) { row ->
            if(only==null || only==row) {
                val pos=24+row*32
                le().putInt(pos+8,clock)
                copyOfRange(pos,pos+32).seal().copyInto(this,pos)
            }
        }
        return seal()
    }

    @Test fun contradictoryClockReportsCannotConfirmAStartup() {
        val first=key.decode(frame().withClock(0x8c1d))
        for(clock in listOf(0x821d,0x8d1d)) {
            val altered=frame(1,2).withClock(clock,if(clock==0x8d1d) 2 else null)
            assertThrows(IllegalArgumentException::class.java) { key.decode(altered) }
        }
        val changed=Fake(frame().withClock(0x8c1d),frame(1,2))
        assertThrows(IllegalStateException::class.java) { runBlocking { key.restart(changed,first) {} } }
        assertEquals(1,changed.writes)
    }

    @Test(timeout=90000) fun androidDrivesTwoArmRestarts() = drive("mini_usb")
    @Test(timeout=90000) fun androidDrivesMeasuredStartupModel() = drive("standalone")
    @Test(timeout=300000) fun androidDrivesSignedCardStartup() = drive("chain")

    private fun drive(model:String) {
        val python=System.getenv("HACKMERA_TEST_ARM_PYTHON")
        val dir=System.getenv("HACKMERA_TEST_FIRMWARE")
        Assume.assumeTrue(python!=null && dir!=null)
        val p=ProcessBuilder(python,"tests/$model.py","--android")
            .directory(File(checkNotNull(dir)).absoluteFile.parentFile)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val out=DataOutputStream(p.outputStream)
        val input=DataInputStream(p.inputStream)
        try {
            val k=StartupSession.parse(ByteArray(36).also { input.readFully(it) })
            val wire=object:StartupSession.Wire {
                fun request(op:Int,size:Int) {
                    out.writeByte(op)
                    out.writeShort(1)
                    out.writeShort(StartupSession.TAG)
                    out.writeShort(size)
                }
                override fun readReport():ByteArray {
                    request(StartupSession.STATUS,256)
                    out.flush()
                    val n=input.readUnsignedShort()
                    require(n in 1..256)
                    return ByteArray(n).also { input.readFully(it) }
                }
                override fun requestRestart(command:ByteArray):Boolean {
                    request(StartupSession.RESTART,command.size)
                    out.write(command)
                    out.flush()
                    return input.readUnsignedByte()==1
                }
            }
            val first=k.read(wire)
            assertTrue(first.ready && first.staged)
            val second=runBlocking { k.restart(wire,first) {} }
            val third=runBlocking { k.restart(wire,second) {} }
            assertEquals(listOf(1,2,1),listOf(first.build,second.build,third.build))
            assertEquals(2,third.cycle)
            val expected=if(model=="standalone" || model=="chain") listOf(0x8c1d,0x8d1d,0x8d1d)
                         else listOf(0x8f1d,0x8f1d,0x8f1d)
            assertEquals(expected,listOf(first.clock,second.clock,third.clock))
            out.close()
            assertTrue(p.waitFor(10,TimeUnit.SECONDS))
            assertEquals(0,p.exitValue())
        } finally {
            p.destroyForcibly()
            input.close()
            out.close()
        }
    }
}
