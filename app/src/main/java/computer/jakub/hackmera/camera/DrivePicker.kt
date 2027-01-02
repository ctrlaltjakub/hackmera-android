package computer.jakub.hackmera.camera

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract

internal fun Uri.cameraRootId():String?=runCatching {
    if(scheme!="content" || !DocumentsContract.isTreeUri(this) ||
        pathSegments.size!=2 || query!=null || fragment!=null) return null
    CameraCard.rootId(authority,DocumentsContract.getTreeDocumentId(this))
}.getOrNull()

internal fun Uri.phoneLibraryTree():Boolean=runCatching {
    val id=DocumentsContract.getTreeDocumentId(this).lowercase()
    authority=="com.android.externalstorage.documents" && (id=="primary:documents" ||
        id=="primary:documents/hackmera" || id.startsWith("primary:documents/hackmera/"))
}.getOrDefault(false)

/** Never infer a drive from Android's list order or a human-readable label.
 * A second removable drive, even while mounting, leaves the choice manual. */
internal fun mountedCameraVolume(context:Context):StorageVolume?=runCatching {
    val drives=context.getSystemService(StorageManager::class.java)?.storageVolumes
        ?.filter { it.isRemovable && !it.isPrimary && it.state!=Environment.MEDIA_REMOVED } ?: return null
    if(CameraCard.single(drives.map { it.uuid })==null) return null
    drives.single().takeIf { it.state==Environment.MEDIA_MOUNTED || it.state==Environment.MEDIA_MOUNTED_READ_ONLY }
}.getOrNull()

/** Suggest the sole mounted removable volume. The Android picker still owns
 * the decision. A suggestion never grants permission or establishes identity. */
fun cameraPicker(context:Context,usbSeen:Boolean,previous:String?,expected:String?=null):Intent {
    val volume=if(usbSeen) mountedCameraVolume(context) else null
    check(expected==null || volume?.uuid.equals(expected,ignoreCase=true))
    val suggested=if(volume!=null && Build.VERSION.SDK_INT>=29)
        runCatching { volume.createOpenDocumentTreeIntent() }.getOrNull() else null
    val tree=suggested ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        val initial=volume?.uuid?.let {
            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","$it:")
        } ?: previous?.let(Uri::parse)?.takeIf { !usbSeen && it.cameraRootId()!=null }
        if(initial!=null) putExtra(DocumentsContract.EXTRA_INITIAL_URI,initial)
    }
    return tree.apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }
}
