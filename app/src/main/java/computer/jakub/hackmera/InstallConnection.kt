package computer.jakub.hackmera

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import computer.jakub.hackmera.camera.AndroidDrive
import computer.jakub.hackmera.camera.Card
import kotlinx.coroutines.delay

/** The phone may have its own SD slot. Refuse to infer ownership from a single
 * mounted card when we did not see storage arrive with this attachment. */
internal class InstallWatch {
    private var empty=false
    private var address:String?=null
    private var volume:String?=null
    private var observation=0
    var waitingForRemoval=false
        private set

    fun uncertain():Boolean {
        empty=false
        waitingForRemoval=false
        return false
    }

    fun observe(ports:List<String>,drives:List<String?>):Boolean {
        observation++
        waitingForRemoval=ports.isEmpty() && drives.isNotEmpty()
        if(ports.isEmpty()) {
            empty=drives.isEmpty()
            address=null
            volume=null
            return false
        }
        val port=ports.singleOrNull()
        if(port==null || address!=null && address!=port || drives.size>1) empty=false
        address=port
        val root=drives.singleOrNull()
        if(volume!=null && root!=volume) empty=false
        if(!empty || root==null) return false
        volume=root
        return true
    }

    // Android may report USB detachment before dropping its volume and
    // never send a final volume event. A timeout is not evidence of removal.
    suspend fun awaitRemoval(pause:suspend (Long)->Unit={ delay(it) },sample:suspend ()->VolumeRemoval) {
        if(!waitingForRemoval) return
        for(ms in longArrayOf(200,300,500,1000,2000,4000,8000,12000,15000,15000)) {
            pause(ms)
            if(!waitingForRemoval) return
            val start=observation
            val result=sample()
            if(!waitingForRemoval) return
            if(result==VolumeRemoval.STOP) break
            if(start!=observation) continue // A newer volume callback supersedes this read.
            if(result==VolumeRemoval.EMPTY) {
                empty=true
                break
            }
        }
        waitingForRemoval=false
    }
}

internal enum class VolumeRemoval {
    EMPTY, LINGERING, STOP;

    companion object {
        // Bracket the volume query with two fresh USB reads. Never combine
        // the earlier detach broadcast with a later, possibly unrelated mount.
        fun sample(noUsb:()->Boolean,noVolume:()->Boolean):VolumeRemoval=try {
            if(!noUsb()) STOP else {
                val clear=noVolume()
                when {
                    !noUsb() -> STOP
                    clear -> EMPTY
                    else -> LINGERING
                }
            }
        } catch (_:Exception) { STOP }
    }
}

/** Android exposes USB and mounted volumes separately. One stock-shaped
 * storage interface plus one removable drive is a prerequisite, never proof
 * of the installed software, sensor, display or ownership of the card. */
internal data class InstallConnection(val address:String,val tree:String) {
    companion object {
        internal fun root(authority:String?,document:String,volumes:List<String?>):Boolean {
            if(authority!="com.android.externalstorage.documents" ||
                !document.matches(Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}:"))) return false
            return document.dropLast(1).equals(volumes.singleOrNull(),ignoreCase=true)
        }

        private fun storage(dev:UsbDevice)=dev.vendorId==0x1b3f ||
            (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass==UsbConstants.USB_CLASS_MASS_STORAGE }

        private fun removable(context:Context)=context.getSystemService(StorageManager::class.java).storageVolumes.filter {
            it.isRemovable && !it.isPrimary && it.state!=Environment.MEDIA_REMOVED
        }

        private fun noUsb(context:Context)=context.getSystemService(UsbManager::class.java)
            .deviceList.values.none(::storage)

        fun removal(context:Context)=VolumeRemoval.sample({ noUsb(context) },{ removable(context).isEmpty() })

        fun observe(context:Context,devices:Collection<UsbDevice>,watch:InstallWatch)=runCatching {
            val ports=devices.filter(::storage).map { it.deviceName }
            val drives=removable(context).map { it.uuid }
            if(ports.isEmpty() && drives.isEmpty() && !noUsb(context)) watch.uncertain()
            else watch.observe(ports,drives)
        }.getOrElse { watch.uncertain() }

        fun read(context:Context,card:Card?,devices:Collection<UsbDevice>?=null):InstallConnection? {
            val drive=card?.drive as? AndroidDrive ?: return null
            return runCatching {
                val attached=devices ?: context.getSystemService(UsbManager::class.java).deviceList.values
                val d=attached.singleOrNull(::storage) ?: return null
                if(d.vendorId!=0x1b3f || d.productId!=0x8301 || d.interfaceCount!=1 ||
                    d.manufacturerName.equals("Hackmera",true) || d.productName?.startsWith("Hackmera",true)==true) return null
                val disk=d.getInterface(0)
                if(disk.interfaceClass!=UsbConstants.USB_CLASS_MASS_STORAGE ||
                    disk.interfaceSubclass!=6 || disk.interfaceProtocol!=80 || disk.endpointCount!=2 ||
                    (0..1).map { disk.getEndpoint(it).address }.toSet()!=setOf(0x81,0x02) ||
                    (0..1).any { disk.getEndpoint(it).type!=UsbConstants.USB_ENDPOINT_XFER_BULK }) return null
                val volumes=removable(context)
                if(volumes.singleOrNull()?.state!=Environment.MEDIA_MOUNTED ||
                    !root(drive.tree.authority,DocumentsContract.getTreeDocumentId(drive.tree),volumes.map { it.uuid })) return null
                InstallConnection(d.deviceName,drive.id)
            }.getOrNull()
        }
    }
}
