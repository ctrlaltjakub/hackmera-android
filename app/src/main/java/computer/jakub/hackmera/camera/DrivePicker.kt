package computer.jakub.hackmera.camera

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract

/** Suggest the sole mounted removable volume. The Android picker still owns
 * the decision. A suggestion never grants permission or establishes identity. */
fun cameraPicker(context:Context,usbSeen:Boolean,previous:String?):Intent {
    val tree=if(usbSeen && Build.VERSION.SDK_INT>=29) runCatching {
        context.getSystemService(StorageManager::class.java)?.storageVolumes
            ?.filter { it.isRemovable && !it.isPrimary && it.state in
                setOf(Environment.MEDIA_MOUNTED,Environment.MEDIA_MOUNTED_READ_ONLY) }
            ?.singleOrNull()?.createOpenDocumentTreeIntent()
    }.getOrNull() else null
    return (tree ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        if(previous!=null) putExtra(DocumentsContract.EXTRA_INITIAL_URI,Uri.parse(previous))
    }).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }
}
