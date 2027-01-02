package computer.jakub.hackmera.camera

/** A USB address identifies a single attachment only. The Android tree
 * permission is for the volume, so it remains usable after switching ports. */
internal data class CameraCard(val address:String,val volume:String,val grant:String?) {
    val key get()="$address|$volume"

    fun shouldAsk(previous:String?,paused:Boolean)=grant==null && !paused && previous!=key

    companion object {
        private val fat=Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}")

        fun rootId(authority:String?,documentId:String):String? {
            if(authority!="com.android.externalstorage.documents" || !documentId.endsWith(':')) return null
            return documentId.dropLast(1).takeIf(fat::matches)?.uppercase()
        }

        /** Unmounted and unidentified removable volumes count towards ambiguity. */
        fun single(volumes:List<String?>)=volumes.singleOrNull()?.takeIf(fat::matches)?.uppercase()

        fun match(address:String?,volume:String?,remembered:Set<String>,
                  readable:Set<String>,root:(String)->String?):CameraCard? {
            if(address==null || volume==null || !fat.matches(volume)) return null
            val id=volume.uppercase()
            val uri=remembered.singleOrNull { it in readable && root(it)==id }
            return CameraCard(address,id,uri)
        }
    }
}

/** The phone's own SD slot or a drive still disappearing from Android
 * can look like the only mounted volume before the USB card is ready. */
internal class CardMountHistory {
    private var existing:String?=null

    fun accepts(connected:Boolean,volume:String?,sawConnection:Boolean):Boolean {
        if(!connected) existing=volume
        // InstallWatch can observe an empty interval even on phones that
        // omit the final volume-unmounted broadcast.
        if(sawConnection) existing=null
        return connected && volume!=null && !volume.equals(existing,ignoreCase=true)
    }
}
