package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.hex8
import computer.jakub.hackmera.ui.hasWebInstaller
import java.io.File
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class WebMigrationTest {
    @get:Rule val folder=TemporaryFolder()
    private val module=ByteArray(65536) { (it*7+1).toByte() }
    private val index=ReleaseIndex(JSONObject(File("src/main/assets/legacy.json").readText()).apply {
        getJSONObject("v008").getJSONObject("previous").put(module.sha256(),"0.2.7-dev")
    }.toString())
    private val config=CardFormat(emptyList(),Preferences(),BuildFamily.EARLY)
    private val root get()=folder.root
    private fun scan()=inspect(TestDrive(root),index)

    @Before fun webCard() {
        root.resolve("DCIM").mkdir()
        root.resolve("HACK.BIN").writeBytes(module)
        writeSettings(config)
    }

    private fun writeSettings(value:CardFormat) {
        val settings=value.encode()
        root.resolve("HACKMERA.DAT").writeBytes(settings)
        root.resolve("HACKLOG.TXT").writeText("Hackmera 0.2.7-dev v008 at 00100100\r\n"+
            "Applied config "+checksum(settings,8).hex8()+".\r\nReady. Films 0. RAW support 1. Startup 0.\r\n")
    }

    @Test fun earlyWebLogsWithoutFingerprintsRemainVisibleButCannotConfirmStartup() {
        for(patch in 0..3) {
            val version="0.2.$patch-dev"
            val releases=ReleaseIndex(JSONObject(File("src/main/assets/legacy.json").readText()).apply {
                getJSONObject("v008").getJSONObject("previous").put(module.sha256(),version)
            }.toString())
            root.resolve("HACKLOG.TXT").writeText("Hackmera $version v008 at 00100100\r\n"+
                "Ready. Films 0. RAW support 1. Startup 0.\r\n")
            val card=inspect(TestDrive(root),releases)
            assertTrue(card.installed)
            assertFalse(card.applied==true || HybridUpdate.offered(card) || LegacyChecks.supported(card))
            assertFalse(scan().installed)
        }
    }

    @Test fun matchingNameSizeAndAdditiveChecksumDoNotIdentifyTheProgram() {
        val fake=root.resolve("JH_5408202612250101_00000000.bin")
        fake.writeBytes(ByteArray(OriginalProgram.LENGTH))
        val card=scan()
        assertTrue(card.installed && card.applied==true)
        assertFalse(hasWebInstaller(card))
        assertTrue(fake.delete())
        assertFalse(hasWebInstaller(card))
        assertFalse(hasWebInstaller(scan()))
    }

    @Test fun recognizesIntactWebInstallersWithoutGrantingWritesOrTrustingMixedEvidence() {
        val path=System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue(path!=null)
        val original=File(checkNotNull(path)).inputStream().use { OriginalProgram.read(it) }
        val kit=HybridKit.load { File("src/main/assets",it).readBytes() }
        for(delayed in listOf(false,true)) {
            val settings=config.copy(settings=Preferences(delayedStartup=delayed))
            writeSettings(settings)
            val image=kit.install(HardwareMatch.SUPPORTED,original,settings).last()
            val installer=root.resolve(image.name)
            installer.writeBytes(image.copy())
            val card=scan()
            assertTrue(hasWebInstaller(card))
            assertFalse(card.writable || HybridUpdate.offered(card) || LegacyChecks.supported(card))
            assertEquals(image.digest,installer.readBytes().sha256())
            root.resolve("HACKMERA.DAT").writeBytes(settings.copy(generation=1).encode())
            assertFalse(hasWebInstaller(scan()))
            writeSettings(settings)
            root.resolve("HACK.BIN").writeBytes(ByteArray(65536))
            assertFalse(hasWebInstaller(scan()))
            root.resolve("HACK.BIN").writeBytes(module)
            val renamed=root.resolve("JH_5408202612250101_00000000.bin")
            assertTrue(installer.renameTo(renamed))
            assertFalse(hasWebInstaller(scan()))
            assertTrue(renamed.renameTo(installer))
            for(extra in listOf("HACK.INI","JH_OTHER.bin","HMXFER.DAT","HI012345.TAG","HR012345.TAG")) {
                val file=root.resolve(extra)
                file.writeText("unrelated")
                assertFalse(extra,hasWebInstaller(scan()))
                assertTrue(file.delete())
            }
            val damaged=image.copy()
            val first=damaged[0x21824]
            assertNotEquals(first,damaged[0x21825])
            damaged[0x21824]=damaged[0x21825]
            damaged[0x21825]=first
            installer.writeBytes(damaged) // Same filename and sum, changed loader.
            assertFalse(hasWebInstaller(scan()))
            assertTrue(installer.delete())
            assertTrue(HybridUpdate.offered(scan()))
        }
        root.resolve(OriginalProgram.NAME).writeBytes(original.copy())
        assertFalse(hasWebInstaller(scan()))
    }
}
