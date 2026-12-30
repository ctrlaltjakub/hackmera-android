package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipFile

class NativeSettingsTest {
    @get:Rule val folder=TemporaryFolder()
    private val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"old","previous":{}},"v012":{"version":"2","sha256":"later","previous":{}}}""")
    private val initial=CardFormat(listOf(Simulation.example()),Preferences(delayedStartup=true,stamps=StampSettings(2,true,1)),
        BuildFamily.UNSPECIFIED)
    private fun report(config:CardFormat,sequence:Int,flags:Int=12):ByteArray {
        val p=ByteArray(64)
        val out=ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        out.put("HMU1".toByteArray()).putShort(17).putShort(0x140a)
        out.put(8,1).put(11,flags.toByte()).putInt(20,sequence).putInt(24,62521344).put(28,2)
        out.putInt(44,config.fingerprint ?: CardFormat.decode(config.encode()).fingerprint!!)
        out.putInt(60,CRC32().apply { update(p,0,60) }.value.toInt())
        return p
    }
    private fun drive()=TestDrive(folder.newFolder()).also {
        File(it.root,"DCIM").mkdir()
        File(it.root,"HMSET0.CFG").writeBytes(initial.encode())
        File(it.root,"HMUSB1.ID").writeBytes(report(initial,1))
    }

    @Test fun changesRemainPendingUntilTheCameraConfirmsThem() {
        val d=drive()
        val legacy=File(d.root,"HACKMERA.DAT").apply { writeBytes(ByteArray(150)) }
        val first=inspect(d,releases)
        assertTrue(first.writable && first.installed && first.applied==true)
        val sync=SettingsSync(releases)
        val prefs=initial.settings.copy(raw=true,filters=1,stamps=StampSettings(1,false,0))
        val second=sync.save(first,emptyList(),prefs)
        assertEquals(false,second.applied)
        assertEquals(1,second.slot)
        assertEquals(prefs,second.config!!.settings)
        val third=sync.save(second,initial.films,prefs.copy(sounds=28))
        assertEquals(1,third.slot)
        assertEquals(false,third.applied)
        assertEquals(28,third.config!!.settings.sounds)
        assertArrayEquals(initial.encode(),File(d.root,"HMSET0.CFG").readBytes())
        File(d.root,"HMUSB0.ID").writeBytes(report(third.config,2))
        val confirmed=inspect(d,releases)
        assertEquals(true,confirmed.applied)
        assertTrue(runCatching {sync.save(third,emptyList(),initial.settings)}.isFailure)
        val next=sync.save(confirmed,emptyList(),initial.settings)
        assertEquals(0,next.slot)
        assertEquals(false,next.applied)
        assertArrayEquals(ByteArray(150),legacy.readBytes())
        val backup=Archives.save(next,releases,folder.newFolder(),true){}
        ZipFile(backup.file).use { zip ->
            NativeSettings.names.forEach { assertNotNull(zip.getEntry(it)) }
        }
    }

    @Test fun interruptedPublicationKeepsConfirmedCopy() {
        for(stop in 1..4) {
            val d=drive()
            var step=0
            val unstable=object:Drive by d {
                override fun create(folder:Entry?,name:String,directory:Boolean):Entry {
                    val f=d.create(folder,name,directory)
                    if(++step==stop) error("Interrupted")
                    return f
                }
                override fun writeNew(file:Entry,write:(java.io.OutputStream)->Unit) {
                    d.writeNew(file,write)
                    if(++step==stop) error("Interrupted")
                }
                override fun rename(file:Entry,name:String):Entry {
                    if(++step==stop) error("Interrupted")
                    val f=d.rename(file,name)
                    if(++step==stop) error("Interrupted")
                    return f
                }
            }
            assertTrue(runCatching {
                SettingsSync(releases).save(inspect(unstable,releases),emptyList(),initial.settings)
            }.isFailure)
            assertArrayEquals(initial.encode(),File(d.root,"HMSET0.CFG").readBytes())
            assertTrue(inspect(d,releases).installed)
        }
    }

    @Test fun rejectUnverifiedCards() {
        val d=drive()
        for(change in listOf(report(initial,1,0),report(initial,1,76),report(initial,2),
            report(initial.copy(fingerprint=42),1),ByteArray(0))) {
            File(d.root,"HMUSB1.ID").writeBytes(change)
            val state=inspect(d,releases)
            assertFalse(state.writable)
            assertFalse(state.installed)
        }
    }

    @Test fun savedReportCannotIdentifyOrApproveACardModule() {
        val d=drive()
        val module=ByteArray(65536){it.toByte()}
        val known=ReleaseIndex("""{"v008":{"version":"1","sha256":"${module.sha256()}","previous":{}},"v012":{"version":"2","sha256":"later","previous":{}}}""")
        val before=inspect(d,known)
        assertTrue(before.installed && before.writable)
        assertNull(before.modifications.hackmera)
        val file=File(d.root,"HACK.BIN").apply { writeBytes(module) }
        for (index in listOf(releases,known)) {
            val conflict=inspect(d,index)
            assertEquals(before.lastReport,conflict.lastReport)
            assertEquals(before.software,conflict.software)
            assertFalse(conflict.writable)
            assertFalse(conflict.installed)
            assertEquals(index[module.sha256()],conflict.modifications.hackmera)
            assertEquals(index===releases,conflict.modifications.unknownModule)
            assertThrows(IllegalStateException::class.java) {
                SettingsSync(index).save(before,emptyList(),initial.settings)
            }
        }
        assertArrayEquals(module,file.readBytes())
        assertNull(d.lookup(null,"HMSET1.CFG"))
    }

    @Test fun readsSeedAndReceiptFromFirmware() {
        val path=System.getenv("HACKMERA_TEST_FIRMWARE")
        Assume.assumeTrue(path!=null && File(path,"HMUSB1.ID").exists())
        val d=drive()
        for(name in listOf("HMSET0.CFG","HMUSB1.ID")) File(path,name).copyTo(File(d.root,name),true)
        val first=inspect(d,releases)
        assertTrue(first.installed && first.applied==true)
        assertEquals("1.4.2",first.lastReport!!.version)
        val cfg=first.config!!
        assertEquals(2,cfg.films.size)
        assertEquals(2,cfg.settings.stamps?.photo)
        assertEquals(30,cfg.settings.sounds)
        val edited=cfg.settings.copy(stamps=StampSettings(2,true,2),start=2,sounds=19)
        val next=SettingsSync(releases).save(first,cfg.films.reversed(),edited)
        assertEquals(edited,next.config!!.settings)
        assertEquals(cfg.films.last().cardId,next.config.films.first().cardId)
        System.getenv("HACKMERA_TEST_RESULT")?.let {
            File(d.root,"HMSET1.CFG").copyTo(File(it),overwrite=true)
        }
    }
}
