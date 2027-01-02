package computer.jakub.hackmera.media

import computer.jakub.hackmera.camera.*

/** A mixed timeline selection needs a single confirmation. Expand each
 * selected shot against its own source first, then include exact copies on
 * the other device. A copy must never pull in an unselected partner there. */
internal fun Collection.planGalleryRemoval(
    items:List<Item>,attached:Card?,releases:ReleaseIndex,
    cameraItems:(Card)->List<Item> = { it.items() },
    rawOnly:Boolean=false,expandPairs:Boolean=true,active:()->Unit={}
):DeletionChoices {
    require(items.isNotEmpty() && items.all { it.card==null || it.card===attached })
    val (local,remote)=items.partition { it.card==null }
    fun choices(selected:List<Item>):DeletionChoices {
        val primary=planDeletion(selected.first().card,selected,releases,cameraItems,rawOnly,expandPairs,active)
        return deletionChoices(primary,attached,releases,cameraItems,active)
    }
    if(remote.isEmpty() || local.isEmpty()) return choices(items)
    val phone=choices(local)
    val camera=choices(remote)
    fun combine(direct:MediaDeletion,matched:MediaDeletion?):MediaDeletion {
        if(matched==null) return direct
        val reviewed=direct.reviewed
        check(matched.reviewed.all { (key,target) -> key !in reviewed || reviewed[key]==target }) {
            "The files changed. Reopen Gallery and review the selection."
        }
        val extra=matched.items.filter { it.key !in reviewed }
        if(extra.isEmpty()) return direct
        // Both existing plans already include their exact approved partners.
        return planDeletion(direct.card,direct.items+extra,releases,cameraItems,rawOnly,
            expandPairs=false,checkActive=active).also {
            check(it.reviewed==reviewed+matched.reviewed) {
                "The files changed. Reopen Gallery and review the selection."
            }
        }
    }
    return DeletionChoices(combine(checkNotNull(phone.phone),camera.phone),
        combine(checkNotNull(camera.camera),phone.camera))
}

/** One review supplies both states of the companion switch. No USB scan
 * or wider selection is allowed when the user changes their mind. */
internal data class RemovalOptions(val selected:DeletionChoices,val together:DeletionChoices?=null,
                                   val companion:String?=null)

internal fun DeletionChoices.options(requested:List<Item>,shown:Map<String,Item>,
                                     checks:Map<String,String>):RemovalOptions? {
    val reviewed=phone?.reviewed.orEmpty()+camera?.reviewed.orEmpty()
    if(reviewed.any { (key,target) -> checks[key]?.takeIf { it.isNotEmpty() }?.let { it!=target.digest }==true })
        return null
    val direct=requested.map { reviewed[it.key] ?: return null }
    if(direct.isEmpty()) return null
    if(phone?.rawOnly==true || camera?.rawOnly==true) return RemovalOptions(this)
    val picked=direct.mapTo(hashSetOf()) { it.item.key }
    val extra=direct.mapNotNull { target ->
        val other=shown[target.item.key] ?: return@mapNotNull null
        if(other.key in picked || target.item.card!==other.card) return@mapNotNull null
        reviewed[other.key]?.takeIf { it.item.group==target.item.group && it.item.type!=target.item.type }
    }.distinctBy { it.item.key }
    fun only(items:List<DeletionTarget>)=DeletionChoices(phone?.retaining(items),camera?.retaining(items))
    val selected=only(direct)
    if(extra.isEmpty()) return RemovalOptions(selected)
    val label=when(extra.map { it.item.type }.distinct().singleOrNull()) {
        MediaType.RAW -> if(extra.size==1) "Also delete RAW" else "Also delete ${extra.size} RAW files"
        MediaType.PHOTO -> if(extra.size==1) "Also delete JPEG" else "Also delete ${extra.size} JPEGs"
        else -> "Also delete ${extra.size} companion files"
    }
    return RemovalOptions(selected,only(direct+extra),label)
}
