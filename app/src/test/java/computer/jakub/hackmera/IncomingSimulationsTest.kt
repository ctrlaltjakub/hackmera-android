package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import org.junit.Assert.*
import org.junit.Test

class IncomingSimulationsTest {
    @Test fun recordedNameWinsWhenTwoSimulationsHaveIdenticalAdjustments() {
        val older=Simulation("Old")
        val renamed=Simulation("Marine")
        val captured=Capture(12,960,renamed.cameraName,renamed.values)
        assertSame(renamed,captured.recordedSimulation(listOf(older,renamed),emptyList()))
        assertSame(renamed,captured.recordedSimulation(listOf(older),listOf(renamed)))
        assertSame(older,captured.recordedSimulation(listOf(older),emptyList()))
    }
    private val source=Simulation.example().copy(name="Été")
    private fun roundTrip(vararg items:Simulation) =
        CardFormat.decode(CardFormat(items.toList(),Preferences(),BuildFamily.EARLY).encode()).films

    @Test fun truncatedLabelEndingInSpaceDoesNotCreateACameraConflictOrSecondCopy() {
        val original=source.copy(name="123456789012345678 Summer")
        val camera=roundTrip(original)
        val phone=listOf(original)
        assertEquals("123456789012345678",camera.single().name)
        assertTrue(IncomingSimulations(camera,phone,emptySet()).additions.isEmpty())
        assertFalse(SimulationSync(camera,phone).selections.single().conflict)
        val alternate=original.copy(id="other")
        assertSame(alternate,listOf(alternate).cameraCopy(camera.single()))
    }

    @Test fun recordedLabelTrimmedByCameraStillSelectsTheRightOriginal() {
        val original=source.copy(name="123456789012345678 Summer")
        val saved=roundTrip(original).single()
        val recorded=Capture(12,960,saved.name,saved.values)
        assertSame(original,recorded.recordedSimulation(listOf(source,original),emptyList()))
    }

    @Test fun allCameraCopiesPersistButSendingStaysSelective() {
        val camera=roundTrip(source,Simulation("Autumn"),Simulation("Winter"))
        val local=listOf(Simulation("Phone only"),source)
        val first=IncomingSimulations(camera,local,emptySet())
        assertEquals(camera.drop(1),first.additions)
        val saved=local+first.additions
        assertSame(source,saved.cameraCopy(camera.first()))
        assertTrue(IncomingSimulations(camera,saved,emptySet()).additions.isEmpty())
        val plan=SimulationSync(camera,saved)
        assertEquals(camera,plan.proposed(plan.initial,emptySet()))
        assertEquals(camera+local.first(),plan.proposed(plan.initial+local.first().cardId,emptySet()))
    }

    @Test fun rescansDoNotUndoEditsOrDeletesAndManualImportWorks() {
        val camera=roundTrip(source,Simulation("Autumn"))
        val previous=IncomingSimulations(camera,emptyList(),emptySet())
        val edited=listOf(previous.additions.first().copy(name="My edit"))
        assertTrue(IncomingSimulations(camera,edited,previous.receipts).additions.isEmpty())
        val manual=IncomingSimulations(camera,edited,previous.receipts,manual=true)
        assertEquals(2,manual.additions.size)
        assertNotEquals(source.cardId,manual.additions.first().cardId)
        assertTrue(IncomingSimulations(camera,edited+manual.additions,emptySet(),manual=true).additions.isEmpty())
        val plan=SimulationSync(camera,edited+manual.additions)
        assertFalse(plan.ambiguous)
        assertEquals(2,plan.selections.size)
        assertEquals(camera,plan.proposed(plan.initial,emptySet()))
        assertEquals(edited.first(),plan.proposed(plan.initial,setOf(source.cardId)).first())
    }

    @Test fun freshCameraChangeKeepsBothCopiesEvenWithSameNameAndId() {
        val old=roundTrip(source)
        val known=IncomingSimulations(old,listOf(source),emptySet())
        val changed=roundTrip(source.copy(values=neutral))
        val first=IncomingSimulations(changed,listOf(source),known.receipts)
        val new=first.additions.single()
        assertEquals(neutral,new.values)
        assertNotEquals(source.cardId,new.cardId)
        val all=listOf(source,new)
        assertTrue(IncomingSimulations(changed,all,first.receipts).additions.isEmpty())
        val art=roundTrip(source.copy(values=neutral,icon=List(256) { 0xffdd6600.toInt() }))
        assertEquals(1,IncomingSimulations(art,all,first.receipts).additions.size)
    }
}
