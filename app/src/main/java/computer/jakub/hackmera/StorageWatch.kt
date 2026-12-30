package computer.jakub.hackmera

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import androidx.annotation.RequiresApi
import computer.jakub.hackmera.camera.AndroidDrive
import computer.jakub.hackmera.camera.Card
import computer.jakub.hackmera.camera.VolumeTracker
import computer.jakub.hackmera.camera.VolumeTracker.Access

/** Only a single storage camera and a matching removable root can start
 * automatic tasks. A phone folder, a backup and Remote are never candidates. */
internal fun cameraAddress(devices:List<UsbDevice>):String?=runCatching {
    val disk=devices.singleOrNull { d ->
        (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass==UsbConstants.USB_CLASS_MASS_STORAGE }
    } ?: return null
    if(disk.interfaceCount!=1) return null
    val known=disk.vendorId==0x1b3f && disk.productId==0x8301 ||
        disk.manufacturerName=="Hackmera" && disk.productName=="Hackmera Card"
    disk.deviceName.takeIf { known }
}.getOrNull()

internal fun cameraRoot(context:Context,card:Card):Boolean=runCatching {
    val tree=(card.drive as? AndroidDrive)?.tree ?: return false
    val roots=context.getSystemService(StorageManager::class.java).storageVolumes.filter {
        it.isRemovable && !it.isPrimary && it.state!=Environment.MEDIA_REMOVED
    }
    val root=roots.singleOrNull() ?: return false
    root.state in setOf(Environment.MEDIA_MOUNTED,Environment.MEDIA_MOUNTED_READ_ONLY) &&
        InstallConnection.root(tree.authority,DocumentsContract.getTreeDocumentId(tree),listOf(root.uuid))
}.getOrDefault(false)

@RequiresApi(30)
internal fun observeVolumes(context:Context,refresh:()->Unit):()->Unit {
    val sm=context.getSystemService(StorageManager::class.java)
    val listener=object : StorageManager.StorageVolumeCallback() {
        override fun onStateChanged(volume:StorageVolume) = refresh()
    }
    sm.registerStorageVolumeCallback(context.mainExecutor,listener)
    return { sm.unregisterStorageVolumeCallback(listener) }
}

internal fun VolumeTracker.inspect(context:Context,tree:Uri?):VolumeTracker.Result {
    val id=tree?.takeIf { it.authority=="com.android.externalstorage.documents" && DocumentsContract.isTreeUri(it) }
        ?.let { DocumentsContract.getTreeDocumentId(it).substringBefore(':') }
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}")) }
    val volumes=if(id==null) emptyList() else context.getSystemService(StorageManager::class.java).storageVolumes.map {
        it.uuid to when(it.state) {
            Environment.MEDIA_MOUNTED -> Access.READ_WRITE
            Environment.MEDIA_MOUNTED_READ_ONLY -> Access.READ_ONLY
            else -> Access.UNAVAILABLE
        }
    }
    return update(id,volumes)
}
