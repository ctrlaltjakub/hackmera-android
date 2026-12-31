package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import org.junit.Assert.*
import org.junit.Test

class PlanTest {
    @Test fun changingStartupCannotSilentlyReplaceACameraSimulation() {
        val camera = CardFormat.decode(javaClass.getResourceAsStream("/v2.hmf")!!.use { it.readBytes() })
        val local = Simulation.legacyExample()
        val sync = SimulationSync(camera.films,listOf(local))
        val exact = sync.proposed(sync.initial,emptySet())
        assertEquals(camera.films,exact)
        assertTrue(sync.selections.last().conflict)
        val changed = sync.proposed(sync.initial,setOf(local.cardId))
        assertEquals(local,changed.last())
        assertNotEquals(local,exact.last())
        assertArrayEquals(camera.revised(camera.films,Preferences(start=1)).encode(),camera.revised(exact,Preferences(start=1)).encode())
        assertEquals(camera.films.reversed(),sync.proposed(sync.initial.reversed(),emptySet()))
        assertEquals(camera.films.first(),sync.proposed(sync.initial.take(1),emptySet()).single())
    }
    @Test fun normalizedIconsDoNotTriggerFalseConflicts() {
        val local = Simulation.example()
        val card = CardFormat(listOf(local),Preferences(),BuildFamily.EARLY)
        val decoded=CardFormat.decode(card.encode()).films
        assertTrue(decoded.first().sameOnCamera(local))
        val duplicate=local.copy(name="Same ID")
        assertTrue(SimulationSync(decoded,listOf(local,duplicate)).ambiguous)
        val plan=SimulationSync(decoded,listOf(duplicate))
        assertTrue(plan.selections.single().conflict)
        assertEquals(decoded,plan.proposed(plan.initial,emptySet()))
    }
}
