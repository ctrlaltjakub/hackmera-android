package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Test

class CameraPreviewTest {
    @Test fun everyScenarioIsOnlyInMemory() {
        for(scene in Scene.entries) {
            val demo=PreviewCamera(scene)
            val ui=CameraUi(demo)
            assertNull(ui.device)
            assertNull(ui.live.updatePort)
            assertFalse(ui.canConfirmOwnerRestore)
            assertFalse(ui.ownerInstallPending)
            assertFalse(ui.ownerReinstallEligible)
            assertTrue(scene.title.isNotBlank())
            ui.card?.let { card ->
                assertSame(card,ui.card)
                assertEquals("preview",card.drive.id)
                val entry=card.files.firstOrNull() ?: Entry("photo","photo",0,0)
                assertTrue(runCatching { card.drive.open(entry) }.isFailure)
                assertTrue(runCatching { card.drive.create(null,"test") }.isFailure)
                assertTrue(runCatching { card.drive.delete(entry) }.isFailure)
                assertTrue(runCatching { card.drive.writeNew(entry) {} }.isFailure)
            }
        }
        assertEquals(Scene.entries.size,Scene.entries.distinctBy { it.title }.size)
        assertEquals(FirstInstall.Phase.entries.toSet(),Scene.entries.map { it.install }.toSet())
        assertEquals(HybridUpdate.Phase.entries.toSet(),Scene.entries.map { it.update }.toSet())
        assertEquals(HybridRestore.Phase.entries.toSet(),Scene.entries.map { it.restore }.toSet())
    }

    @Test fun statesUseRealCardChecksAndKeepUncertaintyVisible() {
        fun ui(scene:Scene)=CameraUi(PreviewCamera(scene))
        val stock=ui(Scene.STOCK)
        assertTrue(stock.firstInstallEligible)
        assertEquals(HardwareMatch.UNKNOWN,stock.live.hardware)
        assertFalse(ui(Scene.EXISTING_DRIVE).firstInstallEligible)
        assertFalse(ui(Scene.LOW_SPACE).firstInstallEligible)
        assertFalse(ui(Scene.AFTER_RESTORE).firstInstallEligible)
        for(scene in listOf(Scene.UNSUPPORTED_SENSOR,Scene.UNSUPPORTED_DISPLAY)) {
            val bad=ui(scene)
            assertEquals(HardwareMatch.UNSUPPORTED,bad.live.hardware)
            assertFalse(bad.firstInstallEligible)
            assertFalse(bad.hybridOffered)
            assertFalse(bad.verifiedForRestore)
        }
        assertEquals(HardwareMatch.UNSUPPORTED,ui(Scene.PREVIOUS_UNSUPPORTED).recentCheck?.hardware)
        assertEquals(HardwareMatch.UNKNOWN,ui(Scene.PREVIOUS_UNSUPPORTED).live.hardware)
        assertFalse(ui(Scene.READ_ONLY).canWriteCard)
        assertFalse(ui(Scene.PROTECTED).canWriteCard)
        assertNotNull(ui(Scene.SYNC_CONFLICT).syncReview)
        assertTrue(ui(Scene.OTHER_MOD).softwareNotice!!.contains("Toolkit"))
        assertTrue(ui(Scene.FILM_MOD).softwareNotice!!.contains("Film Mods"))
        assertTrue(ui(Scene.RAW_MOD).softwareNotice!!.contains("Charmera RAW"))
        assertNotNull(ui(Scene.UNKNOWN_MODULE).softwareNotice)
        assertNull(ui(Scene.MISMATCH).matchedLink)
        assertNotNull(ui(Scene.CURRENT).installedLink)
        assertNull(ui(Scene.CURRENT).matchedLink)
        assertTrue(ui(Scene.WEB).hybridOffered)
        assertNull(ui(Scene.WEB).matchedLink)
    }

    @Test fun installUpdateRestoreAndReset() {
        val demo=PreviewCamera(Scene.STOCK)
        val ui=CameraUi(demo)
        demo.start(PreviewWork.DOWNLOAD)
        demo.finish()
        assertTrue(ui.originalReady)
        ui.prepareFirstInstall(ui.card!!,true,true,true)
        demo.finish()
        assertEquals(Scene.INSTALL_READY,demo.scene)
        assertNull(ui.installedLink)
        ui.refresh()
        demo.finish()
        assertNotNull(ui.installedLink)
        ui.clearFirstInstall(ui.card!!,true)
        demo.finish()
        assertTrue(ui.settings.delayedStartup)
        assertEquals(Scene.CURRENT,demo.scene)
        demo.show(Scene.UPDATE)
        assertTrue(ui.hybridOffered)
        assertNotNull(ui.matchedLink)
        ui.updateExtension(ui.card!!,true)
        demo.finish()
        assertEquals(HybridUpdate.Phase.RESTART,ui.transfer)
        ui.refresh()
        demo.finish()
        assertEquals(HybridUpdate.Phase.CONFIRMED,ui.transfer)
        ui.closeSoftware()
        assertFalse(ui.verifiedForRestore)
        ui.restoreGuide=true
        ui.beginCheck(ui.card!!,true,true)
        demo.finish()
        assertNotNull(ui.pendingCheck)
        ui.refresh()
        demo.finish()
        assertTrue(ui.verifiedForRestore)
        ui.restoreKodak(ui.card!!,true,true,false)
        demo.finish()
        assertTrue(ui.restorePending)
        ui.refresh()
        demo.finish()
        assertTrue(ui.card!!.pending.isNotEmpty())
        ui.clearRestore(ui.card!!,true)
        demo.finish()
        assertTrue(ui.card!!.afterRestore)
        assertFalse(ui.firstInstallEligible)
        val fresh=CameraUi(PreviewCamera(demo.initial))
        assertTrue(fresh.firstInstallEligible)
        assertFalse(fresh.originalReady)
        assertFalse(fresh.settings.delayedStartup)
    }

    @Test fun waitingAndInterruptedStatesCannotClaimCompletion() {
        for(scene in Scene.entries.filter { it.install!=FirstInstall.Phase.NONE && it!=Scene.INSTALL_DONE }) {
            val ui=CameraUi(PreviewCamera(scene))
            assertNull(scene.title,ui.installedLink)
            assertFalse(ui.canWriteCard)
        }
        val web=PreviewCamera(Scene.WEB)
        val ui=CameraUi(web)
        ui.beginCheck(ui.card!!,true,true)
        web.finish()
        ui.refresh()
        web.finish()
        assertTrue(ui.verifiedForMigration)
        assertTrue(ui.hybridOffered)
        assertFalse(ui.verifiedForRestore)
        assertFalse(CameraUi(PreviewCamera(Scene.LATE_WEB)).hybridOffered)
        assertNull(CameraUi(PreviewCamera(Scene.CHECK_MISMATCH)).matchedProgram)
    }

    @Test fun settingsAreSessionLocalAndRestartAppliesThem() {
        val camera=PreviewCamera(Scene.CURRENT)
        val ui=CameraUi(camera)
        ui.updateSettings(ui.settings.copy(raw=true))
        camera.sync(camera.library)
        camera.finish()
        assertEquals(false,ui.card?.applied)
        camera.refresh()
        camera.finish()
        assertEquals(true,ui.card?.applied)
        assertEquals(true,ui.card?.config?.settings?.raw)
        assertEquals(false,CameraUi(PreviewCamera(Scene.CURRENT)).settings.raw)
        ui.disconnect()
        assertNull(ui.card)
        assertTrue(ui.paused)
        ui.reconnect()
        camera.finish()
        assertEquals(true,ui.card?.config?.settings?.raw)
    }
}
