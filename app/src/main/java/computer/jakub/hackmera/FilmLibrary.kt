package computer.jakub.hackmera

import android.content.SharedPreferences
import computer.jakub.hackmera.film.Simulation
import org.json.JSONArray

/** Offer a new bundled film once. Never replace a saved film, change a camera
 * slot or re-add a film the user deleted. An explicitly empty library stays empty. */
internal fun loadFilmLibrary(prefs:SharedPreferences):List<Simulation> {
    val example=Simulation.example()
    val seen="bundledFilm"
    val stored=prefs.getString("recipes",null)
    val films=if(stored==null) listOf(example) else runCatching {
        val array=JSONArray(stored)
        List(array.length()) { Simulation.fromJson(array.getJSONObject(it)) }
    }.getOrElse { return emptyList() }
    if(prefs.getString(seen,null)==example.id) return films

    val editor=prefs.edit().putString(seen,example.id)
    if(films.isEmpty() || films.any { it.cardId==example.cardId || it.cameraName==example.cameraName }) {
        editor.apply()
        return films
    }
    // Keep the existing order and original JSON, including any optional fields.
    editor.putString("recipes",JSONArray(stored).put(example.json()).toString()).apply()
    return films+example
}
