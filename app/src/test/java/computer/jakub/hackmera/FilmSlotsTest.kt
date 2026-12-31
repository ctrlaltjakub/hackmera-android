package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.neutral
import org.junit.Assert.*
import org.junit.Test

class FilmSlotsTest {
    private val source=Simulation.example().copy(name="Été")
    private fun camera(vararg films:Simulation)=CardFormat.decode(
        CardFormat(films.toList(),Preferences(),BuildFamily.EARLY).encode()
    ).films

    @Test fun editedPhoneFilmKeepsTheOriginalCameraIdentityAndLastUsedSelection() {
        val saved=source.copy(id="other_phone_id")
        val card=camera(source)
        val (slots,added)=FilmSlots.import(card,listOf(saved))
        assertTrue(added.isEmpty())
        assertEquals(listOf(saved.id),slots.owners)
        assertFalse(slots.changed(card,listOf(saved)))
        assertNotEquals(saved.icon,card.single().icon)
        assertSame(saved,slots.libraryOrder(listOf(saved)).single())

        val edited=saved.copy(name="Winter",values=neutral,icon=saved.icon.toMutableList().apply { set(0,0xff669900.toInt()) })
        assertTrue(slots.changed(card,listOf(edited)))
        val payload=slots.payload(card,listOf(edited))
        assertEquals(edited.copy(id=card.single().id),payload.single())
        val start=CardFormat(card,Preferences(),BuildFamily.EARLY,active=source.cardId)
        val applied=CardFormat.decode(start.revised(payload,start.settings).encode())
        assertEquals(source.cardId,applied.active)
        assertFalse(slots.changed(applied.films,listOf(edited)))
        val (again,extra)=FilmSlots.import(applied.films,listOf(edited))
        assertEquals(slots,again)
        assertTrue(extra.isEmpty())
    }

    @Test fun importingACollisionProtectsLocalEditsAndPreservesBothWhenSelected() {
        val card=camera(source)
        val local=source.copy(values=neutral)
        val (slots,added)=FilmSlots.import(card,listOf(local))
        val imported=added.single()
        assertNotEquals(local.cardId,imported.cardId)
        assertTrue(imported.sameLook(source))
        val phone=listOf(local,imported)
        assertEquals(listOf(imported.id),slots.selected)
        assertFalse(slots.changed(card,phone))
        assertEquals(slots to emptyList<Simulation>(),FilmSlots.import(card,phone))

        // Moving the local edit first must not steal the linked owner's ID.
        val both=slots.toggle(local.id,true).move(local.id,-1)
        val sent=both.payload(card,phone)
        assertEquals(listOf(local.values,source.values),sent.map { it.values })
        assertEquals(source.cardId,sent.last().cardId)
        assertNotEquals(source.cardId,sent.first().cardId)
        val received=camera(*sent.toTypedArray())
        val (again,extra)=FilmSlots.import(received,phone)
        assertEquals(both.selected,again.owners)
        assertTrue(extra.isEmpty())
        assertFalse(again.changed(received,phone))
    }

    @Test fun identicalLooksInSeparateSlotsKeepTheirOwnOwnersAcrossRescans() {
        val first=source.copy(id="similar")
        val card=camera(first,source)
        val (slots,added)=FilmSlots.import(card,listOf(source))
        // The second slot's exact match must be reserved before matching by look.
        assertEquals(listOf(card.first()),added)
        assertEquals(listOf(card.first().id,source.id),slots.owners)
        val phone=listOf(source)+added
        assertEquals(slots to emptyList<Simulation>(),FilmSlots.import(card,phone))
        assertEquals(card.map { it.cardId },slots.payload(card,phone).map { it.cardId })
    }

    @Test fun swappingOutAConflictingFilmCannotTransferItsActiveSelectionToAnotherLook() {
        val card=camera(source)
        val edit=source.copy(values=neutral)
        val (slots,added)=FilmSlots.import(card,listOf(edit))
        val replacement=slots.toggle(added.single().id,false).toggle(edit.id,true)
        val payload=replacement.payload(card,listOf(edit)+added)
        assertTrue(edit.sameLook(payload.single()))
        assertNotEquals(source.cardId,payload.single().cardId)
        val original=CardFormat(card,Preferences(),BuildFamily.EARLY,active=source.cardId)
        assertEquals(0,original.revised(payload,original.settings).active)
    }

    @Test fun turningOffTheOnlyFilmKeepsThePhoneCopyAndResetsTheActiveSlot() {
        val card=camera(source)
        val phone=listOf(source)
        val slots=FilmSlots.import(card,phone).first
        val none=slots.toggle(source.id,false)
        assertTrue(none.changed(card,phone))
        assertTrue(none.payload(card,phone).isEmpty())
        assertTrue(none.payload(card,emptyList()).isEmpty())
        assertEquals(slots,none.toggle(source.id,true))
        val original=CardFormat(card,Preferences(),BuildFamily.EARLY,active=source.cardId)
        val saved=CardFormat.decode(original.revised(none.payload(card,phone),original.settings).encode())
        assertTrue(saved.films.isEmpty())
        assertEquals(0,saved.active)
        assertFalse(FilmSlots().changed(saved.films,phone))
        assertThrows(IllegalStateException::class.java) { slots.payload(card,emptyList()) }
    }

    @Test fun switchesRespectCapacityAndExplicitOrderWithoutChangingUnselectedFilms() {
        val phone=List(17) { Simulation("Roll $it",id="roll$it",enabled=false) }
        val ids=phone.map { it.id }
        val full=ids.fold(FilmSlots()) { slots,id -> slots.toggle(id,true) }
        assertEquals(ids.take(16),full.selected)
        assertSame(full,full.toggle(ids[0],true))
        assertSame(full,full.toggle(ids[16],true))
        assertSame(full,full.move(ids[0],-1))
        assertSame(full,full.move(ids[15],1))
        assertSame(full,full.move(ids[16],-1))
        assertSame(full,full.move(ids[4],2))
        val reordered=full.toggle(ids[0],false).toggle(ids[16],true).move(ids[16],-1)
        val order=ids.subList(1,15)+ids[16]+ids[15]
        assertEquals(order,reordered.libraryOrder(phone).map { it.id })
        val sent=reordered.payload(emptyList(),phone)
        assertEquals(order,sent.map { it.id })
        assertTrue(sent.all { it.enabled })
        assertTrue(phone.none { it.enabled })
        val received=camera(*sent.toTypedArray())
        val (again,extra)=FilmSlots.import(received,phone)
        assertEquals(order,again.selected)
        assertTrue(extra.isEmpty())
        assertFalse(again.changed(received,phone))
        assertTrue(again.move(ids[16],1).changed(received,phone))
    }
}
