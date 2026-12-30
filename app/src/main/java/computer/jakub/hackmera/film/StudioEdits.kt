package computer.jakub.hackmera.film

import org.json.JSONArray
import org.json.JSONObject

// Keep just the packed sensor samples (1.15 MB per photo) in the editor.
// Decoded previews are only held for the selected photo.
internal const val STUDIO_LIMIT=12

internal fun modifiedDials(values:List<Int>):List<Int> =
    dials.indices.filter { values[it]!=dials[it].initial }

// Versions are phone-only. A restore changes the dials as one undoable edit,
// keeping the current camera identity, artwork and name.
internal data class FilmVersion(val name:String,val values:List<Int>) {
    init {
        require(name.isNotBlank() && name.codePointCount(0,name.length)<=40 && name.none { it.code<32 })
        checkLook(values)
    }
}

internal fun encodeVersions(versions:List<FilmVersion>):String = JSONArray(versions.map {
    JSONObject().put("name",it.name).put("values",JSONArray(it.values))
}).toString()

internal fun readVersions(json:String):List<FilmVersion> {
    val entries=JSONArray(json)
    return List(entries.length()) { i ->
        val v=entries.getJSONObject(i)
        val steps=v.getJSONArray("values")
        require(steps.length()==dials.size)
        FilmVersion(v.getString("name"),List(dials.size) { steps.get(it) as Int })
    }
}
