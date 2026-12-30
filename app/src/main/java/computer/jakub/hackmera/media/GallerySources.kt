package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.Card
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256

/** Settings sync can give an existing card its first HMLINK.ID. Keep the
 * earlier gallery identity for unchanged originals on that drive only.
 * A later capture uses the marker. Import still checks the full bytes and
 * capture record before reusing a private copy or a public gallery receipt. */
internal class GallerySources(
    private val read:(String)->Set<String>?,
    private val write:(String,Set<String>)->Unit
) {
    private fun key(card:Card):String? {
        val link=card.link ?: return null
        return (card.drive.id+"\u0000"+link).toByteArray().sha256()
    }

    private fun Entry.signature()="$key|$size|$modified".toByteArray().sha256()

    fun firstLink(before:Card,after:Card) {
        val key=key(after) ?: return
        if(before.link!=null || before.drive!==after.drive || before.drive.id.isBlank() ||
            !before.installed || !after.installed || before.software!=after.software) return
        val unchanged=after.media.asSequence().filter {
            it.size>0 && before.index[it.key]==it
        }.map { it.signature() }.toSet()
        if(unchanged.isNotEmpty()) write(key,unchanged)
    }

    fun items(card:Card):List<Item> {
        val entries=key(card)?.let(read) ?: return card.items()
        val previous=card.drive.id.toByteArray().sha256()
        return card.items().map { item ->
            if(item.file.signature() in entries) item.copy(source=previous) else item
        }
    }
}
