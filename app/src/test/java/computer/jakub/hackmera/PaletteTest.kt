package computer.jakub.hackmera

import computer.jakub.hackmera.film.*
import org.junit.Assert.*
import org.junit.Test

class PaletteTest {
    private val source=Palette("Simply 9",listOf(-1),"Someone","simply-9")
    private fun saved(name:String,rgb:Int = -2)=Palette(name,listOf(rgb))
    @Test fun oldCopiesKeepTheirOrderAndNeverStealALaterTitle() {
        val old=listOf(saved("Simply 9 copy"),saved("Simply 9 copy",-3),saved("Simply 9 copy 2",-4),
            saved(" simply 9 "),saved("Simply 9 COPY",-5))
        val fresh=distinguishPalettes(old,listOf(source))
        assertEquals(old.map{it.colors},fresh.map{it.colors})
        assertEquals(listOf("Simply 9 copy","Simply 9 copy 3","Simply 9 copy 2","simply 9 2","Simply 9 COPY 4"),
            fresh.map{it.title})
        assertEquals(fresh,distinguishPalettes(fresh,listOf(source)))
        assertEquals("Simply 9 copy 5",paletteTitle(source.title,fresh+source,copy=true))
        assertTrue(paletteInUse(" SIMPLY 9 ",fresh+source))
        assertFalse(paletteInUse("Simply 9 copy",fresh+source,0))
    }
    @Test fun copiesAndImportsStayEditable() {
        val all=listOf(source,saved("Imported"),saved("New palette"))
        assertEquals("Simply 9 copy",paletteTitle(source.title,all,copy=true))
        assertEquals("Imported 2",paletteTitle("Imported",all))
        assertEquals("New palette 2",paletteTitle("New palette",all))
        assertEquals("Blue",paletteTitle("Blue",all))
        val label="🎨".repeat(40)
        val a=paletteTitle(label,all,true)
        val b=paletteTitle(label,all+saved(a),true)
        assertTrue(a.length<=80 && b.length<=80 && a!=b)
        for(s in listOf(a,b)) assertEquals(s,s.encodeToByteArray().decodeToString())
    }
}
