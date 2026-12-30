package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.camera.InstalledProgram.Match
import java.io.File
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test

class InstalledProgramTest {
    @Test fun previousResultsRemainVisibleWithoutBeingTreatedAsLive() {
        for(result in InstalledProgram.Match.values().toList()+null) {
            assertNull(InstalledProgram.historyWarning(result,true))
            val warning=InstalledProgram.historyWarning(result,false)
            val suspect=result in setOf(InstalledProgram.Match.OTHER_MOD,InstalledProgram.Match.UNKNOWN,
                InstalledProgram.Match.ORIGINAL)
            assertEquals(suspect,warning!=null)
            if(suspect) assertTrue(checkNotNull(warning).contains("Check the connected camera again"))
        }
    }

    @Test fun closingOnlyAcknowledgesACompletedTransferAfterCleanup() {
        for(state in HybridUpdate.Phase.values()) {
            assertEquals(state,state.onClose(true))
            val next=if(state==HybridUpdate.Phase.CONFIRMED) HybridUpdate.Phase.NONE else state
            assertEquals(next,state.onClose(false))
        }
    }


    private val slots=listOf(0x121e00 to 4096,0x123200 to 2048,0x15fc00 to 5632,0x162400 to 8704,0x164600 to 6144)
    private fun sound(chip:ByteArray,slot:Pair<Int,Int>,length:Int=12) {
        val (at,size)=slot
        val rate=if(at==0x121e00 || at==0x15fc00) 11025 else 8000
        val step=if(at==0x121e00) 2 else 1
        chip.fill(0,at,at+size)
        val b=chip.le()
        b.position(at)
        b.put("RIFF".toByteArray()).putInt(length+36).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(1).putInt(rate).putInt(rate*step).putShort(step.toShort()).putShort((step*8).toShort())
        b.put("data".toByteArray()).putInt(length)
    }

    @Test fun noPartialImageOrSoundsAloneCanIdentifySoftware() {
        for(size in listOf(0,0x100000,OriginalProgram.LENGTH,0x170000,0x1e0000,
            OriginalProgram.CHIP-1,OriginalProgram.CHIP+1)) {
            assertEquals(Match.UNKNOWN,InstalledProgram.classify(ByteArray(size)))
        }
        val chip=ByteArray(OriginalProgram.CHIP){-1}
        for(slot in slots) sound(chip,slot)
        assertTrue(InstalledProgram.validSounds(chip))
        assertEquals(ProgramIdentity.UNKNOWN,InstalledProgram.identify(chip))
    }

    @Test fun onlyExactDiagnosticHashIsRecognizedAndNeverAsARelease() {
        val diagnostic="2447244ada4a993e2563a58017d21cbb1007b0e0f9e561a711475cdf0c824da0"
        assertEquals(Match.LAB,InstalledProgram.exactV008(diagnostic))
        assertEquals(ProgramIdentity.UNKNOWN,Match.LAB.identity)
        assertEquals(Match.UNKNOWN,InstalledProgram.exactV008(diagnostic.dropLast(1)+"1"))
        assertEquals(Match.UNKNOWN,InstalledProgram.exactV008(HybridKit.MODULE))
    }

    @Test fun everyReplacementMustFitAndHaveACanonicalHeaderAndCleanPadding() {
        val chip=ByteArray(OriginalProgram.CHIP)
        slots.forEach { sound(chip,it,it.second-44) }
        assertTrue(InstalledProgram.validSounds(chip))
        for(slot in slots) {
            val (at,size)=slot
            for(length in listOf(-1,Int.MAX_VALUE,0,size-43)) {
                sound(chip,slot,length)
                assertFalse(InstalledProgram.validSounds(chip))
            }
            sound(chip,slot)
            for(offset in listOf(0,4,8,12,16,20,22,24,28,32,34,36,40,size-1)) {
                val old=chip[at+offset]
                chip[at+offset]=(old.toInt() xor 1).toByte()
                assertFalse("slot $at offset $offset",InstalledProgram.validSounds(chip))
                chip[at+offset]=old
            }
            assertTrue(InstalledProgram.validSounds(chip))
        }
        sound(chip,slots.first(),1)
        assertFalse(InstalledProgram.validSounds(chip))
    }

    private fun original():OriginalProgram {
        val path=System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue(path!=null)
        return File(checkNotNull(path)).inputStream().use(OriginalProgram::read)
    }

    @Test fun webRecognitionCoversBothStartupModesAndOnlySoundChanges() {
        val original=original()
        val base=original.copy()
        val chip=ByteArray(OriginalProgram.CHIP){-1}
        base.copyInto(chip)
        chip.fill(23,0x170000)
        assertEquals(Match.ORIGINAL,InstalledProgram.classify(chip))
        sound(chip,slots.first())
        assertEquals(Match.UNKNOWN,InstalledProgram.classify(chip))
        val kit=HybridKit.load { File("src/main/assets",it).readBytes() }
        for(delay in listOf(false,true)) {
            val settings=CardFormat(emptyList(),Preferences(delayedStartup=delay),BuildFamily.EARLY)
            val exact=kit.install(HardwareMatch.SUPPORTED,original,settings).last().copy()
            exact.copyInto(chip)
            assertEquals(Match.HACKMERA,InstalledProgram.classify(chip))
            for(slot in slots) {
                sound(chip,slot)
                assertEquals(Match.WEB_SOUNDS,InstalledProgram.classify(chip))
            }
            val before=chip.sha256()
            assertEquals(ProgramIdentity.HACKMERA,InstalledProgram.identify(chip))
            assertEquals(before,chip.sha256())
            for(at in listOf(0,0x63bc,0x1fae8,0x21824,0x218d0,0x121dff,0x122000,0x122e00,
                0x161600,0x165e00,OriginalProgram.LENGTH-1,OriginalProgram.LENGTH,0x16ffff)) {
                val old=chip[at]
                chip[at]=(old.toInt() xor 1).toByte()
                assertEquals("offset $at",Match.UNKNOWN,InstalledProgram.classify(chip))
                chip[at]=old
            }
            // The previous web installer preserved the original clock instruction.
            base.copyInto(chip,0x1fae8,0x1fae8,0x1faec)
            assertEquals(Match.EARLY_WEB,InstalledProgram.classify(chip))
            exact.copyInto(chip)
            base.copyInto(chip,0x1fae8,0x1fae8,0x1faec)
            assertEquals(Match.EARLY_WEB,InstalledProgram.classify(chip))
        }
    }

    @Test fun externalProgramMatchesAfterUserSettingsChange() {
        val path=System.getenv("HACKMERA_TEST_EXTERNAL_UPDATE")
        Assume.assumeTrue(path!=null)
        val update=File(checkNotNull(path)).inputStream().use { it.prefix(0x1e0001) }
        assertEquals(ProgramIdentity.OTHER_MOD,ModificationEvidence.image(update))
        val chip=ByteArray(OriginalProgram.CHIP){-1}
        update.copyInto(chip)
        chip.fill(42,0x170000)
        assertEquals(Match.OTHER_MOD,InstalledProgram.classify(chip))
        chip[0]=(chip[0].toInt() xor 1).toByte()
        assertEquals(Match.UNKNOWN,InstalledProgram.classify(chip))
    }
}
