package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*

/** A mixed timeline selection needs a single confirmation. Expand each
 * selected shot against its own source first, then include exact copies on
 * the other device. A copy must never pull in an unselected partner there. */
internal fun Collection.planGalleryRemoval(
    items:List<Item>,attached:Card?,releases:ReleaseIndex,
    cameraItems:(Card)->List<Item> = { it.items() },
    rawOnly:Boolean=false,active:()->Unit={}
):DeletionChoices {
    require(items.isNotEmpty() && items.all { it.card==null || it.card===attached })
    val (local,remote)=items.partition { it.card==null }
    fun choices(selected:List<Item>):DeletionChoices {
        val primary=planDeletion(selected.first().card,selected,releases,cameraItems,rawOnly=rawOnly,checkActive=active)
        return deletionChoices(primary,attached,releases,cameraItems,active)
    }
    if(remote.isEmpty() || local.isEmpty()) return choices(items)
    val phone=choices(local)
    val camera=choices(remote)
    fun combine(direct:MediaDeletion,matched:MediaDeletion?):MediaDeletion {
        if(matched==null) return direct
        val digests=direct.digests
        check(matched.digests.all { (key,hash) -> key !in digests || digests[key]==hash }) {
            "The files changed. Reopen Gallery and review the selection."
        }
        val extra=matched.items.filter { it.key !in digests }
        if(extra.isEmpty()) return direct
        // Both existing plans already include their exact approved partners.
        return planDeletion(direct.card,direct.items+extra,releases,cameraItems,rawOnly,
            expandPairs=false,checkActive=active).also {
            check(it.digests==digests+matched.digests) {
                "The files changed. Reopen Gallery and review the selection."
            }
        }
    }
    return DeletionChoices(combine(checkNotNull(phone.phone),camera.phone),
        combine(checkNotNull(camera.camera),phone.camera))
}
