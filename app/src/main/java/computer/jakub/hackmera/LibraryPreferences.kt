package computer.jakub.hackmera

import android.content.Context
import android.content.SharedPreferences
import computer.jakub.hackmera.film.Palette
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.encodeVersions
import computer.jakub.hackmera.film.readVersions
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The shared directory can be changed outside Hackmera. Import only
 * user content and reversible preferences, never grants, transfer state,
 * deletion permissions, camera settings or permission to expose NSFW. */
internal class LibraryPreferences(context:Context) {
    private val groups=listOf("workshop","studio-versions","appearance","skipped-originals","gallery-sources")
        .associateWith { context.getSharedPreferences(it,Context.MODE_PRIVATE) }

    fun watch(change:()->Unit):()->Unit {
        val listeners=groups.map { (name,prefs) ->
            val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
                if(key==null || allowed(name,key)) change()
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            prefs to listener
        }
        // Keep strong references until the caller disposes the registration.
        return { listeners.forEach { (prefs,listener)->prefs.unregisterOnSharedPreferenceChangeListener(listener) } }
    }

    fun snapshot():JSONObject=JSONObject().apply {
        groups.forEach { (name,prefs) ->
            val group=JSONObject()
            prefs.all.toSortedMap().forEach { (key,value) ->
                if(allowed(name,key)) group.put(key,
                    if(value is Set<*>) JSONArray(value.filterIsInstance<String>().sorted()) else value)
            }
            put(name,group)
        }
    }

    fun merge(stored:JSONObject) {
        val current=snapshot()
        val restoredIds=mutableMapOf<String,String>()
        val recipes=stored.optJSONObject("workshop")?.opt("recipes")?.let {
            mergeFilms(current.getJSONObject("workshop").optString("recipes","[]"),it as String,restoredIds)
        }
        val updates=groups.map { (name,prefs) ->
            val local=current.getJSONObject(name)
            val group=stored.optJSONObject(name) ?: JSONObject()
            val changes=prefs.edit()
            if(name=="studio-versions") {
                for((key,value) in mergeVersions(local,group,restoredIds)) changes.putString(key,value)
                return@map changes
            }
            for(key in group.keys()) {
                if(!allowed(name,key)) continue
                val value=group.get(key)
                if(local.has(key) && value !is JSONArray && key!="recipes" && key!="palettes") continue
                when {
                    name=="appearance" -> if(value in setOf("Light","Dark","System")) changes.putString(key,value as String)
                    name=="skipped-originals" -> changes.putLong(key,(value as Number).toLong().also { require(it>0) })
                    name=="gallery-sources" || key=="stars" -> {
                        val union=hashes(local.optJSONArray(key) ?: JSONArray())+hashes(value as JSONArray)
                        changes.putStringSet(key,union)
                    }
                    key=="recipes" -> changes.putString(key,checkNotNull(recipes))
                    key=="palettes" -> {
                        val all=Palette.readAll(local.optString(key,"[]"))+Palette.readAll(value as String)
                        changes.putString(key,JSONArray(all.distinct().map { it.json() }).toString())
                    }
                    key=="automaticImport" || key=="automaticClock" -> changes.putBoolean(key,value as Boolean)
                    key.startsWith("rotation:") -> changes.putInt(key,(value as Int).also { require(it in 0..3) })
                    else -> changes.putString(key,(value as String).also { require(hash.matches(it)) })
                }
            }
            changes
        }
        for(editor in updates) check(editor.commit()) { "Couldn’t restore your phone preferences. Check storage." }
    }

    companion object {
        private val hash=Regex("[0-9a-f]{64}")
        private val id=Regex("[a-zA-Z0-9_-]{1,48}")
        private val adjustment=Regex("(rotation|starPair|pairTurn|photo):[0-9a-f]{64}")
        private val keys=setOf("stars","recipes","palettes","automaticImport","automaticClock")
        internal fun allowed(group:String,key:String)=when(group) {
            "workshop" -> key in keys || adjustment.matches(key)
            "appearance" -> key=="mode"
            "studio-versions" -> id.matches(key)
            "skipped-originals","gallery-sources" -> hash.matches(key)
            else -> false
        }
        private fun hashes(array:JSONArray)=List(array.length()) {
            (array.get(it) as String).also { value -> require(hash.matches(value)) }
        }.toSet()

        /** Film identity survives identical names, dials and icons. A conflicting
         * edit gets a stable alternate ID so retrying a partial restore finds
         * the same film even if only the recipes were committed. */
        internal fun mergeFilms(local:String,stored:String,restoredIds:MutableMap<String,String> = mutableMapOf()):String {
            fun parse(text:String):List<Simulation> {
                val list=JSONArray(text)
                return List(list.length()) { Simulation.fromJson(list.getJSONObject(it)) }
            }
            val films=parse(local).toMutableList()
            val known=films.associateBy { it.id }.toMutableMap()
            val slots=films.mapTo(hashSetOf()) { it.cardId }
            val incoming=parse(stored)
            val reserved=incoming.mapTo(hashSetOf()) { it.cardId }
            for(sim in incoming) {
                var target=sim
                var attempt=0
                while((target.cardId in slots && known[target.id]!=target) ||
                    (attempt>0 && target.cardId in reserved)) {
                    val seed="Hackmera/restore/${sim.id}/${attempt++}".toByteArray()
                    target=sim.copy(id=UUID.nameUUIDFromBytes(seed).toString())
                }
                if(target.id !in known) {
                    films+=target
                    known[target.id]=target
                    slots+=target.cardId
                }
                restoredIds.putIfAbsent(sim.id,target.id)
            }
            return JSONArray(films.map { it.json() }).toString()
        }

        internal fun mergeVersions(local:JSONObject,stored:JSONObject,restoredIds:Map<String,String>):Map<String,String> {
            val updates=mutableMapOf<String,String>()
            for(key in stored.keys()) {
                if(!allowed("studio-versions",key)) continue
                val target=restoredIds[key] ?: key
                val previous=readVersions(updates[target] ?: local.optString(target,"[]"))
                val known=previous.toSet()
                val incoming=readVersions(stored.get(key) as String)
                updates[target]=encodeVersions(previous+incoming.filterNot { it in known })
            }
            return updates
        }
    }
}
