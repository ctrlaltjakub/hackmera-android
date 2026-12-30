package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.hex8
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StartupSoundTest {
    @get:Rule val folder=TemporaryFolder()
    private val module=ByteArray(65536)
    private val link="Link 00ab0123.\r\n"
    private val sound="Sensor family SP140A. Deferred power sound 1.\r\n"
    private val locked=sound.replace("sound 1","sound 0")

    private inner class Fixture(delayed:Boolean,version:String=HybridKit.VERSION) {
        val releases=ReleaseIndex("""{"v008":{"version":"$version","sha256":"${module.sha256()}","previous":{}},"v012":{"version":"2","sha256":"other","previous":{}}}""")
        val drive=TestDrive(folder.newFolder())
        val file=drive.root.resolve("HACKMERA.DAT")
        val log=drive.root.resolve("HACKLOG.TXT")
        val prefs=Preferences(delayedStartup=delayed,sounds=if(delayed) 18 else 19)
        val bytes=CardFormat(listOf(Simulation.example()),prefs,BuildFamily.EARLY).encode()
        val hash=checkNotNull(CardFormat.decode(bytes).fingerprint)
        val header="Hackmera $version v008 at 00100100\r\n"
        val applied="Applied config ${hash.hex8()}.\r\n"
        val ready="Ready. Films 1. RAW support 1. Startup 0.\r\n"
        val boot=header+link+applied+sound+ready
        init {
            drive.root.resolve("DCIM").mkdir()
            drive.root.resolve("HACK.BIN").writeBytes(module)
            file.writeBytes(bytes)
        }
        fun scan(text:String):Card {
            log.writeText(text)
            return inspect(drive,releases)
        }
    }

    @Test fun startupOverridesEitherCardTimingAndSyncKeepsTheInstalledChoice() {
        for(delayed in listOf(false,true)) with(Fixture(!delayed)) {
            val report=boot.replace(sound,if(delayed) sound else locked).padEnd(512)
            val card=scan(report)
            assertTrue(card.installed && card.applied==true)
            val config=checkNotNull(card.config)
            assertEquals(hash,config.fingerprint)
            assertEquals(prefs.copy(delayedStartup=delayed,sounds=19),config.settings)
            assertArrayEquals(bytes,file.readBytes())
            // Even a stale draft cannot change installed startup timing.
            val mute=prefs.copy(sounds=16)
            val next=SettingsSync(releases).save(card,config.films,mute)
            val saved=CardFormat.decode(file.readBytes())
            assertEquals(mute.copy(delayedStartup=delayed,sounds=if(delayed)16 else 17),saved.settings)
            assertEquals(saved,next.config)
            assertEquals(false,next.applied)
            assertArrayEquals(module,drive.root.resolve("HACK.BIN").readBytes())
            assertEquals(report,log.readText())
        }
    }

    @Test fun missingStaleOrAmbiguousReportsLeaveCardSettingsAndBootChecksAlone() {
        with(Fixture(false)) {
            for(text in listOf("",boot.trimEnd(),boot+boot,boot+"Stock mode.\r\n",
                boot.replace(HybridKit.VERSION,"0.2.7-dev"),boot.replace("v008","v012"),
                boot.replace("Films 1","Films 2"),boot.replace(link,link+link),
                boot.replace(link,"Link 00000000.\r\n"))) {
                val card=scan(text)
                assertFalse(card.installed)
                assertEquals(prefs,card.config?.settings)
            }
            val stale=scan(boot.replace(hash.hex8(),hash.inv().hex8()))
            assertFalse(stale.applied!!)
            assertEquals(prefs,stale.config?.settings)
            for(text in listOf(boot.replace(link,""),boot.replace(sound,""),boot+locked,
                boot.replace(sound,sound+sound),boot.replace(sound,sound+locked),
                boot.replace("sound 1.","sound 2."),boot.replace("SP140A","OV9732"),
                header+link+sound+applied+ready,header+link+applied+ready+sound)) {
                val card=scan(text)
                assertTrue(card.installed && card.applied==true)
                assertEquals(prefs,card.config?.settings)
            }
        }
    }

    @Test fun webBootHasNoUsbLinkAndOldReportsWithoutTimingKeepTheStoredChoice() {
        with(Fixture(false,"0.2.7-dev")) {
            assertEquals(true,scan(header+applied+sound+ready).config?.settings?.delayedStartup)
        }
        with(Fixture(true,"0.2.3-dev")) {
            val old=scan(header+locked+ready)
            assertTrue(old.installed)
            assertEquals(prefs,old.config?.settings)
        }
    }
}
