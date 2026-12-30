package computer.jakub.hackmera.camera

/** A cable can stay attached across Android's Eject and Mount. An absent
 * volume is meaningful only on a device which has actually exposed it to us. */
internal class VolumeTracker {
    private var observed:String?=null
    private var prior:Access?=null
    enum class Access { READ_WRITE, READ_ONLY, UNAVAILABLE }
    data class Result(val access:Access?,val reopen:Boolean) {
        val available get()=access!=Access.UNAVAILABLE
        // A persisted grant can survive a read-only remount. Providers with
        // no identifiable volume retain the normal document grant rules.
        fun canWrite(granted:Boolean)=granted && available && access!=Access.READ_ONLY
    }
    fun update(id:String?, volumes:List<Pair<String?,Access>>):Result {
        if(id==null || !id.equals(observed,ignoreCase=true)) {
            prior=null
            observed=id
        }
        if(id==null) return Result(null,false)
        val matching=volumes.filter { id.equals(it.first,ignoreCase=true) }
        val mode=when {
            matching.size>1 -> Access.UNAVAILABLE
            matching.size==1 -> matching.single().second
            prior!=null -> Access.UNAVAILABLE
            else -> null
        }
        val changed=prior!=mode && (prior!=null || mode==Access.READ_ONLY)
        prior=mode
        return Result(mode,changed)
    }
}

/** While Android owns the folder picker, a mount notification or Activity
 * restart must not start a competing read of the previous drive. */
internal class FolderRequests {
    var pending=false
        private set
    fun begin():Boolean {
        if(pending) return false
        pending=true
        return true
    }
    fun finish() { pending=false }
    fun automatic(saved:String?,paused:Boolean,remoteOnly:Boolean)=
        saved?.takeUnless { pending || paused || remoteOnly }
}
