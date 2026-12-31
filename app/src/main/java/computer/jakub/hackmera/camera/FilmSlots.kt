package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.Simulation
import java.util.UUID

/** A camera slot belongs to a phone film, including while its name, icon
 * or sliders are edited. The two IDs can differ after a version conflict. */
internal data class FilmSlots(
    val owners:List<String> = emptyList(),
    val selected:List<String> = owners
) {
    fun libraryOrder(phone:List<Simulation>):List<Simulation> {
        val byId=phone.associateBy { it.id }
        return selected.mapNotNull(byId::get)
    }
    fun toggle(id:String,enabled:Boolean):FilmSlots {
        if(enabled==(id in selected) || enabled && selected.size>=16) return this
        return copy(selected=if(enabled) selected+id else selected-id)
    }
    fun move(id:String,delta:Int):FilmSlots {
        val index=selected.indexOf(id)
        if(index<0 || delta !in listOf(-1,1) || index+delta !in selected.indices) return this
        return copy(selected=selected.toMutableList().apply { add(index+delta,removeAt(index)) })
    }

    /** Preserve each existing slot's camera ID (and last-used selection).
     * If a different phone film needs that ID, assign it a fresh one. */
    fun payload(camera:List<Simulation>,phone:List<Simulation>):List<Simulation> {
        val chosen=libraryOrder(phone)
        check(camera.size==owners.size && chosen.size==selected.size && chosen.size<=16) {
            "The film library changed. Reopen Films before syncing."
        }
        val onCard=owners.zip(camera).toMap()
        val used=camera.mapTo(hashSetOf()) { it.cardId }
        return chosen.map { local ->
            val owner=onCard[local.id]
            when {
                owner!=null -> local.copy(id=owner.id,enabled=true)
                used.add(local.cardId) -> local.copy(enabled=true)
                else -> generateSequence { local.copy(id=UUID.randomUUID().toString(),enabled=true) }
                    .first { used.add(it.cardId) }
            }
        }
    }

    fun changed(camera:List<Simulation>,phone:List<Simulation>) =
        owners!=selected || owners.size!=camera.size || owners.indices.any { i ->
            val local=phone.firstOrNull { it.id==owners[i] }
            local==null || !camera[i].sameLook(local)
        }

    companion object {
        /** Distinct camera slots always get distinct owners. A same-ID phone
         * edit survives an import of a different version from another card. */
        fun import(camera:List<Simulation>,phone:List<Simulation>):Pair<FilmSlots,List<Simulation>> {
            val left=phone.toMutableList()
            val exact=camera.map { film -> left.firstOrNull { it.sameOnCamera(film) }?.also { left.remove(it) } }
            val reserved=(phone+camera).mapTo(hashSetOf()) { it.cardId }
            val additions=mutableListOf<Simulation>()
            val owners=camera.mapIndexed { i,film ->
                val match=exact[i] ?: left.firstOrNull { it.sameLook(film) }?.also { left.remove(it) }
                if(match!=null) match.id else {
                    val copy=if(phone.none { it.cardId==film.cardId }) film else
                        generateSequence { film.copy(id=UUID.randomUUID().toString()) }.first { reserved.add(it.cardId) }
                    additions+=copy
                    copy.id
                }
            }
            return FilmSlots(owners) to additions
        }
    }
}
