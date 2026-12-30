package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SnapshotTest {
    private val early=BuildFamily.EARLY
    private fun word(data:ByteArray, n:Int, v:Int) {
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(n,v)
    }
    private fun receipt(req:ByteArray,image:ByteArray):ByteArray = req.copyOf().apply {
        this[7]=2
        word(this,12,checksum(image))
        word(this,60,checksum(this,0,60))
    }

    @Test fun receiptMustBelongToBothReadsAndToThisRequest() {
        val image=ByteArray(Snapshot.SIZE) { (it*7+3).toByte() }
        "SPII".toByteArray().copyInto(image)
        val r=Snapshot.request(early)
        val ack=receipt(r,image)
        assertEquals(image.sha256(),Snapshot.validate(early,r,ack,image))
        fun invalid(request:ByteArray=r,receipt:ByteArray=ack,bytes:ByteArray=image,family:BuildFamily=early) {
            assertThrows(IllegalArgumentException::class.java) {
                Snapshot.validate(family,request,receipt,bytes)
            }
        }
        invalid(request=Snapshot.request(early))
        invalid(family=BuildFamily.LATE)
        invalid(receipt=ack.copyOf(63))
        invalid(receipt=r)
        invalid(receipt=ack.copyOf().also { it[7]=1;word(it,60,checksum(it,0,60)) })
        invalid(bytes=image.copyOf(image.size-1))
        invalid(bytes=image.copyOf().also { it[image.lastIndex]=0 })
        val unknown=ByteArray(Snapshot.SIZE)
        invalid(receipt=receipt(r,unknown),bytes=unknown)
    }

    @Test fun sensorChallengeCannotBeReused() {
        for(family in listOf(early,BuildFamily.LATE)) {
            val r=SensorReport.request(family)
            val a=r.copyOf()
            a[3]='I'.code.toByte()
            a[6]=if(family==early) 1 else 2
            a[7]=5
            a[8]=if(family==early) 0x3c else 0x36
            a[9]=if(family==early) 1 else -1
            a[10]=a[9]
            repeat(3) { i ->
                a[12+i*2]=if(family==early) 10 else 0x32
                a[13+i*2]=if(family==early) 0x14 else 0x97.toByte()
            }
            word(a,60,checksum(a,0,60))
            assertEquals(family,SensorReport.parse(r,a).family)
            assertThrows(IllegalArgumentException::class.java) { SensorReport.parse(SensorReport.request(family),a) }
            for(i in listOf(6,7,8,9,10,12,14,16)) {
                val damaged=a.copyOf()
                damaged[i]=0x7f
                word(damaged,60,checksum(damaged,0,60))
                assertNull(SensorReport.parse(r,damaged).family)
            }
        }
    }

    @Test fun privateExperimentalCameraIsExcludedFromPublicRestore() {
        val dir=System.getenv("HACKMERA_TEST_LAB")?.let(::File) ?: return
        val image=File(dir,Snapshot.IMAGE).readBytes()
        try {
            Snapshot.validate(early,File(dir,Snapshot.REQUEST).readBytes(),File(dir,Snapshot.RECEIPT).readBytes(),image)
            val report=SensorReport.parse(File(dir,SensorReport.REQUEST).readBytes(),File(dir,SensorReport.RESULT).readBytes())
            assertEquals(HardwareMatch.SUPPORTED,report.hardware)
            assertEquals(InstalledProgram.Match.LAB,InstalledProgram.classify(image))
            assertThrows(IllegalArgumentException::class.java) { OriginalProgram.read(image.inputStream()) }
        } finally { image.fill(0) }
    }

    @Test fun optionalPrivateOwnerReadback() {
        val folder=System.getenv("HACKMERA_TEST_SNAPSHOT")?.let(::File) ?: return
        val req=File(folder,Snapshot.REQUEST).readBytes()
        if(File(folder,SensorReport.RESULT).exists()) {
            val report=SensorReport.parse(File(folder,SensorReport.REQUEST).readBytes(),File(folder,SensorReport.RESULT).readBytes())
            assertEquals(early, report.family)
            assertEquals(0x140a,report.value)
        }
        val saved=File(folder,"Installed Hackmera chip snapshot")
        val digest=Snapshot.validate(early,req,File(saved,Snapshot.RECEIPT).readBytes(),File(saved,Snapshot.IMAGE).readBytes())
        assertEquals(File(saved,"sha256.txt").readText().substringBefore(' '),digest)
    }
}
