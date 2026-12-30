package computer.jakub.hackmera.camera

/** The permission belongs to this USB attachment, not the Activity.
 * Unrelated USB broadcasts must not cancel an in-flight camera request. */
internal class RemoteAccess {
    enum class Action { UNAVAILABLE, KEEP, ASK, RETRY, OPEN }

    private var requested:String?=null
    private var connected:String?=null

    fun stopped() { connected=null }

    fun select(device:String?, granted:Boolean, retry:Boolean=false):Action {
        if(device==null) {
            connected=null
            requested=null
            return Action.UNAVAILABLE
        }
        if(!granted) {
            connected=null
            if(!retry && requested==device) return Action.RETRY
            requested=device
            return Action.ASK
        }
        requested=null
        if(connected==device) return Action.KEEP
        connected=device
        return Action.OPEN
    }
}
