package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.Simulation
import java.util.UUID

/** Compare the precise name, artwork and settings the camera can store.
 * RGB888 on the phone and RGB565 on the display round differently. */
internal fun Simulation.sameLook(other: Simulation): Boolean {
    // CardFormat trims the 19-character field, which can end inside a longer name.
    if (values != other.values || cameraName.trim() != other.cameraName.trim()) return false
    val a = iconForCard()
    val b = other.iconForCard()
    return a.indices.all { i -> a[i].rgb565() == b[i].rgb565() }
}

fun Simulation.sameOnCamera(other: Simulation) = cardId == other.cardId && sameLook(other)

/** Reuse a high precision original, even if a past import assigned it a new ID. */
internal fun List<Simulation>.cameraCopy(camera:Simulation) =
    firstOrNull { it.sameOnCamera(camera) } ?: firstOrNull { it.sameLook(camera) }

/** A receipt describes one exact camera version. Editing or deleting it on the phone
 * must not cause another copy to appear each time the drive is scanned. */
internal fun Simulation.receipt() = buildString {
    append(cardId).append('/').append(cameraName.trim()).append('/')
    values.forEach { append(it).append(',') }
    iconForCard().forEach { append(it.rgb565()).append(',') }
}.toByteArray().sha256()

internal class IncomingSimulations(camera:List<Simulation>, phone:List<Simulation>,
                                   seen:Set<String>, manual:Boolean=false) {
    private val reserved=(camera+phone).mapTo(mutableSetOf()) { it.cardId }
    val additions=mutableListOf<Simulation>()
    val receipts=seen.toMutableSet()

    init {
        for (simulation in camera) {
            if (!receipts.add(simulation.receipt()) && !manual) continue
            if (phone.cameraCopy(simulation)!=null) continue
            val copy=if (phone.none { it.cardId==simulation.cardId }) simulation
                else generateSequence { simulation.copy(id=UUID.randomUUID().toString()) }
                    .first { reserved.add(it.cardId) }
            additions.add(copy)
        }
    }
}

data class SimulationChoice(val original: Simulation?, val local: Simulation?) {
    val id = (original ?: requireNotNull(local)).cardId
    val conflict = original != null && local != null && !original.sameOnCamera(local)
    fun choose(usePhone: Boolean) = (if (original == null || usePhone && conflict) requireNotNull(local)
        else original).copy(enabled=true)
}

class SimulationSync(camera: List<Simulation>, phone: List<Simulation>) {
    private val source = camera.associateBy { it.cardId }
    private val library = phone.associateBy { it.cardId }
    // A copy already present under a different ID is not a second slot to send.
    private val extra = library.keys.filter { it !in source && camera.cameraCopy(library.getValue(it))==null }
    val selections = (source.keys + extra).map { SimulationChoice(source[it],library[it]) }
    val initial = source.keys.toList()
    val ambiguous = source.size != camera.size || library.size != phone.size || library.keys.any { it >= 0 }

    fun proposed(order: List<Int>, replace: Set<Int>): List<Simulation> {
        require(order.distinct().size==order.size)
        return order.map { id -> selections.single { it.id==id }.choose(id in replace) }
    }
}
