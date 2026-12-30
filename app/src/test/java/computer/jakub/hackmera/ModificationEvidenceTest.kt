package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.io.File

class ModificationEvidenceTest {
    private fun entry(name: String, directory: Boolean = false) = Entry(name, name, 0, 0, directory)
    private fun files(vararg paths: String) = paths.map { entry(it) }
    private val older = Software(BuildFamily.EARLY, "0.2.7-dev", false)
    private val current = Software(BuildFamily.EARLY, HybridKit.VERSION, true)

    @Test fun ordinaryPhotosSharedNamesAndRenamedFilesAreInconclusive() {
        val entries = files("RAWPAIR.TXT", "HACKLOG.TXT", "RAW/PICT0002.DNG", "RAW/PICT0003.BIN",
            "DCIM/PICT0004.JPG", "BACKUP/HACK.BIN", "HACK.INI.BAK", "SENSOR.TXT.OLD",
            "DCIM/HACKEDGE.TXT", "MONOTAB.BIN", "OLD/SUPPORT/MONOTAB.BIN",
            OriginalProgram.NAME, "JH_UNKNOWN.BIN", "JH_5408202611130001_0F14583C.BIN.OLD") +
            entry("HACK.INI", true)
        val evidence = ModificationEvidence.card(entries, older, "Hackmera 0.2.7-dev v008 at 0\nCharmera EX 1")
        assertTrue(evidence.otherTraces.isEmpty())
        assertFalse(evidence.unknownModule)
        assertNull(evidence.hackmera)
        assertNull(evidence.warning)
        assertNull(ModificationEvidence.card(emptyList()).warning)
    }

    @Test fun eachStaleFileIsOnlyACardTrace() {
        for (path in listOf("HACK.INI", "HACKKEYS.TXT", "HACKEDGE.TXT", "HACKTIME.TXT", "LASTFILM.DAT",
            "SENSOR.TXT", "SUPPORT/MONOTAB.BIN", "JH_5408202611130001_0F14583C.BIN")) {
            val evidence = ModificationEvidence.card(files(path.lowercase()))
            assertEquals(listOf(path), evidence.otherTraces)
            assertTrue(evidence.warning!!.contains(path))
            assertFalse(evidence.unknownModule)
            assertNull(evidence.hackmera)
        }
    }

    @Test fun knownThirdPartyInstallersAreHintsOnlyAtTheRoot() {
        for ((file,project) in mapOf(
            "JH_5408202511041200_0852BD83.BIN" to "Charmera Film Mods",
            "JH_5408202611110023_0F061F28.BIN" to "Charmera Toolkit",
            "JH_5408202611170027_0FB73A48.BIN" to "Charmera Toolkit",
            "JH_5408200001010001_06740348.BIN" to "Charmera RAW"
        )) {
            val evidence=ModificationEvidence.card(files(file.lowercase()))
            assertEquals(listOf(file),evidence.otherTraces)
            assertTrue(evidence.warning!!.contains(project))
            assertNull(evidence.hackmera)
            assertFalse(evidence.unknownModule)
            assertNull(ModificationEvidence.card(files("DCIM/$file","$file.bak")+entry(file,true)).warning)
        }
    }

    @Test fun toolkitStockReferencesAndSimilarNamesDoNotImplyModifications() {
        val stock=files("JH_5408202610261427_0F065D55.BIN","JH_5408202610261427_0FB74C24.BIN",
            "JH_5408202611170027_0852C329.BIN","JH_5408202611170027_0FA3C99C.BIN",
            "JH_5408202611170027_0FB77A4E.BIN","JH_5408202611170027_0FB73A49.BIN")
        assertNull(ModificationEvidence.card(stock).warning)
        assertEquals(ProgramIdentity.UNKNOWN,ModificationEvidence.identity(
            "8e1a419bf9d3996f21d267e6c3bbdc4fb52297cab5bec6c46645e31f74db754e"))
        assertEquals(ProgramIdentity.OTHER_MOD,ModificationEvidence.identity(
            "f0cced2e9cb2c1925d6d20bc54c8002c1543f9710bf5ab90032db316572507b2"))
        assertEquals(ProgramIdentity.OTHER_MOD,ModificationEvidence.identity(
            "89d8b61e8e01e7e89807c766e01e6106eb589b4f927f69b9e50b3286430c0639"))
    }

    @Test fun foreignBootRecordRequiresTheRootLogAndItsHeader() {
        for (header in listOf("Charmera EX 1.0", "Charmera mods, loaded at 0x11223344")) {
            val root = files("Hacklog.txt")
            assertEquals(listOf("HACKLOG.TXT"), ModificationEvidence.card(root, log=header).otherTraces)
            assertNull(ModificationEvidence.card(files("RAW/HACKLOG.TXT"), log=header).warning)
            assertNull(ModificationEvidence.card(root, log="diagnostics\n$header").warning)
        }
    }

    @Test fun recognizedReleaseDoesNotEraseConflictingTraces() {
        for (release in listOf(older, current, Software(BuildFamily.LATE, "0.2.7-dev", true))) {
            val root = files("hack.bin", "HACKMERA.DAT", "hacklog.txt", "RAWPAIR.TXT")
            val clean = ModificationEvidence.card(root, release)
            assertEquals(release, clean.hackmera)
            assertFalse(clean.unknownModule)
            assertNull(clean.warning)
            val mixed = ModificationEvidence.card(root + files("sensor.txt", "HACK.INI"), release, "Charmera EX 1")
            assertEquals(release, mixed.hackmera)
            assertEquals(listOf("HACK.INI", "HACKLOG.TXT", "SENSOR.TXT"), mixed.otherTraces)
            assertFalse(mixed.unknownModule)
            assertNotNull(mixed.warning)
        }
    }

    @Test fun oldLogAndSavedCameraVersionCannotIdentifyAnUnrecognizedModule() {
        val root = files("HACK.BIN", "HACKLOG.TXT", "HACKMERA.DAT")
        for (report in listOf(null, Software(BuildFamily.UNSPECIFIED, "0.2.7-dev", false))) {
            val evidence = ModificationEvidence.card(root, report, "Hackmera 0.2.7-dev v008 at 0")
            assertTrue(evidence.unknownModule)
            assertNull(evidence.hackmera)
            assertTrue(evidence.otherTraces.isEmpty())
            assertNotNull(evidence.warning)
        }
        val mixed = ModificationEvidence.card(root + files("HACK.INI"))
        assertTrue(mixed.unknownModule)
        assertEquals(listOf("HACK.INI"), mixed.otherTraces)
        assertTrue(mixed.warning!!.contains("HACK.BIN") && mixed.warning!!.contains("HACK.INI"))
    }

    @Test fun onlyExactKnownProgramFingerprintsMatch() {
        assertEquals(ProgramIdentity.ORIGINAL, ModificationEvidence.identity(OriginalProgram.DIGEST))
        for (hash in listOf(HybridKit.DEFAULT, HybridKit.DELAYED))
            assertEquals(ProgramIdentity.HACKMERA, ModificationEvidence.identity(hash))
        val raw = "cd8d50d034086c71feeec34eb1dc854fc0f7f729ca4255f4450d084baebda8f0"
        assertEquals(ProgramIdentity.OTHER_MOD, ModificationEvidence.identity(raw))
        for (value in listOf(raw.dropLast(1) + "1", HybridKit.MODULE, HybridKit.LOADER, ""))
            assertEquals(ProgramIdentity.UNKNOWN, ModificationEvidence.identity(value))
        for (size in listOf(0, 65536, 0x100000, OriginalProgram.LENGTH, 0x1e0000,
            OriginalProgram.CHIP, OriginalProgram.CHIP + 1))
            assertEquals(ProgramIdentity.UNKNOWN, ModificationEvidence.image(ByteArray(size)))
    }

    @Test fun verifiedProgramIgnoresUserDataButRequiresCorrectLayout() {
        val path = System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue(path != null)
        val data = File(checkNotNull(path)).inputStream().use { it.prefix(OriginalProgram.LENGTH) }
        assertEquals(ProgramIdentity.ORIGINAL, ModificationEvidence.image(data))
        val chip = ByteArray(OriginalProgram.CHIP) { -1 }
        data.copyInto(chip)
        chip.fill(42, 0x170000)
        assertEquals(ProgramIdentity.ORIGINAL, ModificationEvidence.image(chip))
        chip[OriginalProgram.LENGTH] = 0
        assertEquals(ProgramIdentity.UNKNOWN, ModificationEvidence.image(chip))
        data[0] = (data[0].toInt() xor 1).toByte()
        assertEquals(ProgramIdentity.UNKNOWN, ModificationEvidence.image(data))
    }
}
