package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import org.junit.Assert.*
import org.junit.Test

class FilmIconTest {
    @Test fun everyLetterAndDigitHasAStableMarkOnEachWrap() {
        val initials="ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789?"
        for(style in 0 until FilmIcon.count) {
            val icons=initials.map { FilmIcon.draw(it.toString(),style) }
            assertEquals(initials.length,icons.distinct().size)
            assertTrue(icons.all { it.size==256 && it.any { c -> c==0 } && it.distinct().size>=5 })
            assertEquals(FilmIcon.draw(" Éclair",style),FilmIcon.draw("evergreen",style))
            assertEquals(FilmIcon.draw("Łódź 400",style),FilmIcon.draw("L",style))
            assertEquals(FilmIcon.draw("?",style),FilmIcon.draw("",style))
        }
        val variants=(0 until FilmIcon.count).map { FilmIcon.draw("Amber",it) }
        assertTrue(variants.distinct().size>=4)
    }

    @Test fun editedArtworkIsNeverTreatedAsAnInitial() {
        assertNull(FilmIcon.styleOf(Simulation.example()))
        assertNull(FilmIcon.styleOf(Simulation("Blank")))
        val old=Recipe.read(javaClass.getResourceAsStream("/web.png")!!.use { it.readBytes() })
        assertNull(FilmIcon.styleOf(old))
        for(style in 0 until FilmIcon.count) {
            val icon=FilmIcon.draw("Amber",style)
            val film=Simulation("Amber",icon=icon)
            assertEquals(style,FilmIcon.styleOf(film))
            assertNull(FilmIcon.styleOf(film.copy(icon=icon.toMutableList().apply { set(0,-1) })))
        }
    }

    @Test fun recipeAndCameraFormatsCarryTheRenderedPixels() {
        val png=javaClass.getResourceAsStream("/cover.png")!!.use { it.readBytes() }
        for(style in 0 until FilmIcon.count) {
            val film=Simulation("Gold",icon=FilmIcon.draw("Gold",style))
            assertEquals(film,Recipe.read(Recipe.embed(png,film)))
            assertEquals(film,Recipe.read(film.json().toString().toByteArray()))
            val card=CardFormat(listOf(film),Preferences(),BuildFamily.EARLY)
            val back=CardFormat.decode(card.encode()).films.single()
            assertEquals(film.icon.map { it.rgb565() },back.icon.map { it.rgb565() })
        }
    }
}
