package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class HybridStatusTest {
    @get:Rule val folder=TemporaryFolder()
    private fun response(build:Int=HybridFixtures.CURRENT):ByteArray {
        val x=ByteArray(64)
        x.le().put("HLK1".toByteArray()).putInt(0x140a9109).putInt(build).putInt(183)
            .putInt(-7).putInt(1400).putShort(2026).put(12).put(31).put(23).put(59).put(58).put(2)
            .putInt(0).putInt(0).putInt(1100)
        return finish(x)
    }
    private fun finish(x:ByteArray)=x.apply { le().putInt(60,checksum(x,0,60)) }
    private fun verify(x:ByteArray) {
        val s=HybridStatus.read(x)
        assertEquals(HardwareMatch.SUPPORTED,s.hardware)
        HybridFixtures.assertCurrent(s)
        assertEquals(2,s.camera.battery)
        assertNull(s.camera.firstYear)
        assertEquals(LocalDateTime.of(2027,1,1,0,0,1),s.camera.time)
        assertEquals(HardwareMatch.UNKNOWN,HardwareSupport.live(s.camera,null))
        val root=folder.newFolder()
        val cfg=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY,fingerprint=s.camera.applied)
        val record="Hackmera ${HybridKit.VERSION} v008 at 00100100\r\n"+
            "Link ${s.camera.sequence.toInt().hex8()}.\r\nApplied config ${s.camera.applied.hex8()}.\r\n"+
            "Ready. Films 0. RAW support 1. Startup 0.\r\n"
        val card=Card(TestDrive(root),emptyMap(),cfg,record,Software(BuildFamily.EARLY,HybridKit.VERSION,true),null,null,null,null)
        assertTrue(s.matches(card))
        assertTrue(s.matches(card.copy(log=record.padEnd(512))))
        for(extra in listOf("Hackmera 0.3.2-dev v008 at 00100100","Link truncated","Ready. Films 0.",
            "Applied config 11223344.","Applied config broken","Unexpected firmware. Stock mode.")) {
            val mixed=card.copy(log=record+extra+"\r\n")
            assertFalse(s.matches(mixed))
            assertFalse(FirstInstall.matchesStartup(mixed,s))
        }
        assertFalse(s.matches(card.copy(log=record.trimEnd())))
        assertFalse(s.matches(card.copy(log=record.replace("Films 0","Films 1"))))
        assertFalse(s.matches(card.copy(log=record+record)))
        assertFalse(s.matches(card.copy(log=record.replace("Link ","Older "))))
        assertFalse(s.matches(card.copy(config=cfg.copy(fingerprint=cfg.fingerprint!!+1))))
    }
    @Test fun latestEightBinaryBuildsMatchTheReleaseIndex() {
        val index=ReleaseIndex(File("src/main/assets/legacy.json").readText())
        val pinned=listOf(HybridKit.MODULE_038,HybridKit.MODULE_039,HybridKit.MODULE_0310,
            HybridKit.MODULE_0311,HybridKit.MODULE_0312,HybridKit.MODULE_0313,
            HybridKit.PREVIOUS_MODULE,HybridKit.MODULE)
        for(build in 0x308..0x30f) {
            val camera=HybridStatus.read(response(build)).camera
            val software=checkNotNull(index[pinned[build-0x308]])
            assertEquals(camera.version,software.version)
            assertEquals(build==0x30f,software.current)
            if(software.current) assertEquals(HybridKit.BUILD,camera.build)
            else assertEquals(HybridKit.previousLinks[camera.version],camera.build)
        }
    }
    @Test fun onlyKnownBuildsExposeLiveLevelsAndClockSync() {
        for(build in 0x301..HybridFixtures.FUTURE) {
            val x=response(build)
            if(build>=0x302) x.le().putInt(48,1)
            val camera=HybridStatus.read(finish(x)).camera
            assertEquals(HybridFixtures.version(build),camera.version)
            assertEquals(build.toLong(),camera.build)
            assertEquals(if(build in 0x303..HybridFixtures.CURRENT) 2 else null,camera.battery)
            assertEquals(if(build in 0x302..HybridFixtures.CURRENT) 2025 else null,camera.firstYear)
        }
    }
    @Test fun displayOnlyValidCurrentLevels() {
        for(build in 0x303..HybridFixtures.CURRENT) {
            for(bars in 0..3) {
                val x=response(build)
                x[31]=bars.toByte()
                assertEquals(bars,HybridStatus.read(finish(x)).camera.battery)
            }
            val invalid=response(build)
            invalid[31]=4
            assertThrows(IllegalArgumentException::class.java) { HybridStatus.read(finish(invalid)) }
        }
    }
    @Test fun noBatteryEstimateUntilTheFirstSample() {
        for(build in 0x303..HybridFixtures.CURRENT) {
            val x=response(build)
            x[31]=(-1).toByte()
            assertNull(HybridStatus.read(finish(x)).camera.battery)
        }
    }
    @Test fun startupRecordAndUptime()=verify(response())
    @Test fun actualFirmwareReply() {
        val test=System.getenv("HACKMERA_TEST_HYBRID")
        Assume.assumeTrue(test!=null)
        verify(File(test,"hybrid/status.bin").readBytes())
    }
    @Test fun otherHardwareAndChangeDetection() {
        for(i in 0..63) {
            val x=response()
            x[i]=(x[i].toInt() xor 1).toByte()
            assertThrows(IllegalArgumentException::class.java) { HybridStatus.read(x) }
        }
        fun partial(i:Int,value:Int):HybridStatus=HybridStatus.read(finish(response().apply { le().putShort(i,value.toShort()) }))
        assertEquals(HardwareMatch.UNSUPPORTED,partial(4,0x9107).hardware)
        assertEquals(HardwareMatch.UNSUPPORTED,partial(6,0x9732).hardware)
        assertEquals(HardwareMatch.UNKNOWN,partial(4,0).hardware)
        assertNull(partial(24,0).camera.time)
        assertEquals(LocalDateTime.of(2027,1,1,0,0,1),HybridStatus.read(finish(response().apply {
            le().putInt(40,-250).putInt(20,50)
        })).camera.time)
    }
}
