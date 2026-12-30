package computer.jakub.hackmera

import computer.jakub.hackmera.film.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class StudioEditsTest {
    @Test fun modifiedOnlyUsesTheActualInitialValueOfEachDial() {
        assertTrue(modifiedDials(neutral).isEmpty())
        assertEquals(1,neutral[dials.indexOfFirst { it.key=="size" }])
        for(i in dials.indices) {
            val adjusted=neutral.toMutableList()
            adjusted[i]=dials[i].max
            assertEquals(listOf(i),modifiedDials(adjusted))
            adjusted[i]=dials[i].initial
            assertTrue(modifiedDials(adjusted).isEmpty())
        }
    }

    @Test fun versionsPreserveAllSettingsAndLeaveSharedRecipesUnchanged() {
        val original=Simulation.example()
        val dark=FilmVersion("Shadow detail",dials.map { it.min })
        val light=FilmVersion("Daylight",dials.map { it.max })
        val versions=listOf(dark,light,FilmVersion("Original",original.values))
        val restored=readVersions(encodeVersions(versions))
        assertEquals(versions,restored)
        val edited=original.copy(values=restored.first().values)
        assertEquals(original.cardId,edited.cardId)
        assertEquals(original.icon,edited.icon)
        val recipe=edited.json().toString()
        assertFalse(recipe.contains(dark.name))
        assertEquals(edited,Recipe.read(recipe.toByteArray()))
    }

    @Test fun damagedHistoryCannotTurnIntoAValidLook() {
        val original=encodeVersions(listOf(FilmVersion("Indoor",neutral)))
        for(value in listOf(1000,1.5,"2")) {
            val broken=JSONArray(original)
            broken.getJSONObject(0).getJSONArray("values").put(0,value)
            assertTrue(runCatching { readVersions(broken.toString()) }.isFailure)
        }
        val truncated=JSONArray(original)
        truncated.getJSONObject(0).put("values",JSONArray(neutral.dropLast(1)))
        assertTrue(runCatching { readVersions(truncated.toString()) }.isFailure)
    }
}
