package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import java.io.File
import org.junit.*
import org.junit.Assert.*

class HybridKitTest {
    private val kit=HybridKit.load { File("src/main/assets",it).readBytes() }
    private val match=HardwareMatch.SUPPORTED
    private val config=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY)
    private fun original():ByteArray {
        val path=System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue(path!=null)
        return File(checkNotNull(path)).readBytes().copyOf(OriginalProgram.LENGTH)
    }
    private fun parse(a:ByteArray)=a.inputStream().use(OriginalProgram::read)
    private fun rejects(block:()->Unit) { assertThrows(IllegalArgumentException::class.java) { block() } }

    @Test fun invalidArtifactsOrUnknownHardware() {
        for(name in listOf("loader","v008")) {
            rejects { HybridKit.load { path->
                File("src/main/assets",path).readBytes().apply { if(path.endsWith("/$name.arm")) this[20]=(this[20].toInt() xor 1).toByte() }
            } }
        }
        for(hw in listOf(HardwareMatch.UNKNOWN,HardwareMatch.UNSUPPORTED)) rejects { kit.module(hw) }
        val module=kit.module(match)
        assertEquals(65536,module.size)
        assertEquals(HybridKit.MODULE,module.digest)
        assertTrue(module.copy().toString(Charsets.ISO_8859_1).contains(HybridKit.VERSION+"\u0000"))
        module.copy().fill(0)
        assertEquals(module.digest,module.copy().sha256())
        for(size in listOf(0,1,OriginalProgram.LENGTH-1,OriginalProgram.LENGTH,OriginalProgram.CHIP,OriginalProgram.CHIP+1)) {
            rejects { parse(ByteArray(size)) }
        }
    }

    @Test fun rejectCrossBuildAndChangedFirmware() {
        val data=original()
        val orig=parse(data)
        for(hw in listOf(HardwareMatch.UNKNOWN,HardwareMatch.UNSUPPORTED)) {
            rejects { kit.install(hw,orig,config) }
            rejects { kit.restore(hw,orig) }
        }
        for(target in listOf(BuildFamily.LATE,BuildFamily.UNSPECIFIED)) {
            rejects { kit.install(match,orig,config.copy(target=target)) }
        }
        for(i in listOf(0,0x63bc,0x1fae8,0x21824,0x218d0,0x140000,data.lastIndex)) {
            rejects { parse(data.copyOf().apply { this[i]=(this[i].toInt() xor 1).toByte() }) }
        }
        for(key in listOf("LEGACY6","LEGACY12")) System.getenv(key)?.let { path->
            val other=File(path).readBytes()
            if(other.copyOf(OriginalProgram.LENGTH).sha256()!=OriginalProgram.DIGEST) rejects { parse(other) }
        }
        rejects { parse(kit.install(match,orig,config).last().copy()) }
    }

    @Test fun chipPrivacyAndClock() {
        val input=original()
        val chip=ByteArray(OriginalProgram.CHIP) { 0x59 }
        input.copyInto(chip)
        rejects { parse(chip) }
        chip.fill(-1,OriginalProgram.LENGTH,0x170000)
        val oldHash=chip.sha256()
        val orig=parse(chip)
        val normal=kit.install(match,orig,config)
        val muted=kit.install(match,orig,config.copy(settings=Preferences(sounds=30)))
        val restore=kit.restore(match,orig)
        assertEquals(oldHash,chip.sha256())
        assertArrayEquals(input,orig.copy())
        assertEquals(listOf("HACK.BIN",OriginalProgram.NAME),restore.map { it.name })
        assertArrayEquals(input,restore.last().copy())
        assertEquals(HybridKit.DEFAULT,normal.last().digest)
        assertEquals(HybridKit.DELAYED,muted.last().digest)
        assertEquals("JH_5408202612250101_0852BD42.bin",normal.last().name)
        assertEquals("JH_5408202612250101_0852BCD7.bin",muted.last().name)
        assertTrue(CardFormat.decode(muted[1].copy()).settings.delayedStartup)
        for(parts in listOf(normal,muted)) {
            val img=parts.last().copy()
            assertEquals(OriginalProgram.LENGTH,img.size)
            assertEquals(0xe1a00000L,img.le().u32(0x1fae8))
            for(i in input.indices) if(img[i]!=input[i]) {
                assertTrue(i in 0x21824 until 0x218dc || i in 0x1fae8..0x1faeb ||
                    parts===muted && i in 0x63bc..0x63bf)
            }
        }
    }

    @Test fun clockExtensionUsesOnlyTheReservedByteAndReadsNewerCameraChoices() {
        val old=config.encode()
        val on=config.revised(config.films,Preferences(photoStamp=PhotoStamp.DATE_TIME)).copy(generation=0).encode()
        assertEquals(PhotoStamp.DATE_TIME,CardFormat.decode(on).settings.photoStamp)
        assertEquals(PhotoStamp.CAMERA,CardFormat.decode(old).settings.photoStamp)
        assertEquals(listOf(23),(8 until on.size).filter { old[it]!=on[it] })
        fun state(time:Int,seq:Int):ByteArray {
            val s=ByteArray(28)
            "HMS1".toByteArray().copyInto(s)
            s.le().putInt(8,checksum(on,8)).putInt(12,seq)
            s[27]=time.toByte()
            s.le().putInt(4,checksum(s,8))
            return s
        }
        val off=state(2,2)
        assertEquals(PhotoStamp.OFF,CardFormat.decode(on,listOf(state(4,1),off)).settings.photoStamp)
        assertEquals(PhotoStamp.OFF,CardFormat.decode(on,listOf(off,state(5,3))).settings.photoStamp)
        for(mode in PhotoStamp.entries)
            assertEquals(mode,CardFormat.decode(on,listOf(off,state(mode.code,3))).settings.photoStamp)
        assertEquals(PhotoStamp.CAMERA,CardFormat.decode(old,listOf(state(4,3))).settings.photoStamp)
        assertEquals(PhotoStamp.DATE_TIME,CardFormat.decode(on,listOf(state(2,3).also { it[27]=1 })).settings.photoStamp)
    }

    @Test fun webToAndroidToArm() {
        val path=System.getenv("HACKMERA_HYBRID_FIXTURES")
        Assume.assumeTrue(path!=null)
        val orig=parse(original())
        // Optional isolated interoperability run. No update names or device access.
        val dest=System.getenv("HYBRID_TEST_OUTPUT")?.let(::File)
        for(mode in listOf("normal","exercise")) {
            val sample=File(path,"web-$mode.cfg").readBytes()
            val parts=kit.install(match,orig,CardFormat.decode(sample))
            assertEquals(listOf("HACK.BIN","HACKMERA.DAT"),parts.take(2).map { it.name })
            assertArrayEquals(sample,parts[1].copy())
            assertEquals(if(mode=="normal") HybridKit.DEFAULT else HybridKit.DELAYED,parts.last().digest)
            if(dest!=null) {
                check(dest.isDirectory && !dest.resolve("DCIM").exists())
                val loaded=CardFormat.decode(sample)
                val stamp=loaded.copy(settings=loaded.settings.copy(photoStamp=PhotoStamp.DATE_TIME))
                dest.resolve("$mode-time.cfg").writeBytes(kit.install(match,orig,stamp)[1].copy())
                dest.resolve("$mode.image").writeBytes(parts.last().copy())
                dest.resolve("$mode.cfg").writeBytes(parts[1].copy())
                dest.resolve("restore.image").writeBytes(kit.restore(match,orig).last().copy())
                dest.resolve("extension.arm").writeBytes(parts[0].copy())
            }
        }
    }
}
