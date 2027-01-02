package computer.jakub.hackmera

import android.content.Context
import android.content.Intent
import android.net.Uri
import computer.jakub.hackmera.camera.CameraCard
import computer.jakub.hackmera.camera.CardMountHistory
import computer.jakub.hackmera.camera.cameraRootId
import computer.jakub.hackmera.camera.mountedCameraVolume

/** Separate camera roots from phone-library, import and backup permissions.
 * A saved URI alone is never evidence that Android still grants access. */
internal class CameraGrants(private val context:Context,previous:String?) {
    private val roots=context.getSharedPreferences("camera-roots",Context.MODE_PRIVATE)
    private val resolver=context.contentResolver
    private val history=CardMountHistory()
    private val remembered get()=roots.getStringSet("trees",emptySet()).orEmpty()
    private fun store(uris:Set<String>) { roots.edit().putStringSet("trees",uris).apply() }

    init {
        // Migrate the single camera grant from alpha16 before changing cards.
        if(previous!=null && previous !in remembered && Uri.parse(previous).cameraRootId()!=null)
            store(remembered+previous)
    }

    fun attached(address:String?,connected:Boolean,sawConnection:Boolean):CameraCard? {
        val volume=mountedCameraVolume(context)?.uuid
        if(!history.accepts(connected,volume,sawConnection) || address==null) return null
        val readable=runCatching {
            resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri.toString() }
        }.getOrNull() ?: return null
        return CameraCard.match(address,volume,remembered,readable) { Uri.parse(it).cameraRootId() }
    }

    fun remember(uri:Uri,write:Boolean):Boolean {
        val id=uri.cameraRootId() ?: return false
        if(!mountedCameraVolume(context)?.uuid.equals(id,ignoreCase=true)) return false
        val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or (if(write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        return runCatching {
            resolver.takePersistableUriPermission(uri,flags)
            store(remembered.filterNot { Uri.parse(it).cameraRootId()==id }.toSet()+uri.toString())
        }.isSuccess
    }

    fun forget(uri:Uri):Boolean {
        if(uri.cameraRootId()==null || uri.toString() !in remembered) return false
        return runCatching {
            resolver.persistedUriPermissions.firstOrNull { it.uri==uri }?.let {
                resolver.releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    (if(it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0))
            }
            store(remembered-uri.toString())
        }.isSuccess
    }
}
