package computer.jakub.hackmera.camera

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.io.InputStream

/** No profile or key can come from the network, selected file or camera.
 * A missing or malformed qualification asset closes the entire path. */
internal class ReleaseCatalog private constructor(
    private val key:ByteArray,
    private val approved:Set<Hardware>,
    private val source:(String,Int)->ByteArray
) {
    fun supports(h:Hardware)=h.supportedComponents && h in approved

    private fun allowed(hw:Hardware,info:FirmwareInfo):FirmwareInfo {
        check(supports(hw) && hw in info.profiles) {
            "No signed update for this exact board, sensor, display and memory."
        }
        return info
    }
    fun latest(hw:Hardware):FirmwareInfo {
        require(supports(hw))
        return allowed(hw,FirmwareInfo.parse(source("hackmera.hmx.header",256),key))
    }
    fun download(hw:Hardware,info:FirmwareInfo):Firmware {
        allowed(hw,info)
        return Firmware.verify(source("hackmera.hmx",info.size),key,info)
    }
    fun offline(hw:Hardware,input:InputStream):Firmware {
        require(supports(hw))
        val image=Firmware.verify(input.prefix(FirmwareInfo.MAX+1),key)
        allowed(hw,image.info)
        return image
    }

    companion object {
        private const val DOWNLOAD="https://github.com/ctrlaltjakub/hackmera-firmware/releases/latest/download/"
        fun bundled(asset:String,read:(String,Int)->ByteArray=::fetch):ReleaseCatalog {
            val json=JSONObject(asset)
            require(json.getInt("schema")==1)
            val pk=json.getString("publicKey")
            require(pk.matches(Regex("[0-9a-f]{64}")) && pk.any { it!='0' })
            val ids=json.getJSONArray("approved")
            require(ids.length() in 1..32)
            val profiles=List(ids.length()) { i->
                val p=ids.getJSONArray(i)
                require(p.length()==4)
                Hardware(p.getInt(0),p.getInt(1),p.getInt(2),p.getInt(3))
            }.toSet()
            require(profiles.size==ids.length())
            return ReleaseCatalog(ByteArray(32){pk.substring(it*2,it*2+2).toInt(16).toByte()},profiles,read)
        }
        private fun fetch(name:String,length:Int):ByteArray {
            var url=URL(DOWNLOAD+name)
            repeat(5) {
                require(url.protocol=="https" && url.userInfo==null && url.port in setOf(-1,443) &&
                    url.host in setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com"))
                val c=url.openConnection() as HttpsURLConnection
                try {
                    c.instanceFollowRedirects=false
                    c.useCaches=false
                    c.connectTimeout=8500
                    c.readTimeout=12000
                    c.setRequestProperty("Accept-Encoding","identity")
                    when(c.responseCode) {
                        301,302,303,307,308 -> url=URL(url,requireNotNull(c.getHeaderField("Location")))
                        200 -> {
                            val data=c.inputStream.use { it.prefix(length+1) }
                            require(data.size==length) { "Incomplete release. Try checking again." }
                            return data
                        }
                        else -> error("The release is unavailable. Try again later.")
                    }
                } finally { c.disconnect() }
            }
            error("Couldn’t locate the release. No changes were made.")
        }
    }
}

/** Live hardware, current card and the firmware-generated record need to agree.
 * No guess based on a photo, device name, version string or card alone. */
internal fun matchingCard(c:Card,r:CameraReport,p:UpdatePort):Boolean {
    val record=c.lastReport ?: return false
    return c.installed && c.writable && c.applied==true && record.responding && record.confirmed &&
        !record.protected && !record.ejected && p.matches(r) && r.sameSession(record) &&
        r.applied==record.applied && r.generation==record.generation && p.cardReceipt==record.recordCrc
}

internal fun preflight(card:Card,report:CameraReport,port:UpdatePort,info:FirmwareInfo):String? {
    DirectUpdate.blocked(report,port,info)?.let { return it }
    if(!matchingCard(card,report,port)) return when {
        card.pending.isNotEmpty() -> "Check the installer files on this card first."
        !card.writable -> "Open the writable camera drive, including its DCIM folder."
        card.applied==false -> "Restart the camera to load your settings and reconnect first."
        else -> "This folder doesn’t match the live camera. Choose its drive and refresh."
    }
    return null
}

internal enum class ReviewState { RECONNECT, REVIEW, OTHER_CAMERA, PREVIOUS, CHECKING, VERIFIED }
internal data class Review(
    val drive:String,val hw:Hardware,val start:Long,val previous:Long,
    val build:Long,val version:String,val ticket:String
) {
    fun serialize()=listOf(drive,hw.board,hw.sensor,hw.panel,hw.flashKiB,start,previous,build,version,ticket).joinToString("|")
    fun status(card:Card?,report:CameraReport?,port:UpdatePort?):ReviewState {
        if(report==null || port==null || card==null) return ReviewState.RECONNECT
        if(hw!=port.hardware || drive!=card.drive.id.toByteArray().sha256() || !port.matches(report))
            return ReviewState.OTHER_CAMERA
        if(report.sequence==start) return if(report.build==previous && port.stage==3 &&
            port.candidate==build && ticket==port.ticket && port.available && matchingCard(card,report,port))
                ReviewState.REVIEW else ReviewState.CHECKING
        if((report.sequence-start).toInt()<=0 || port.stage!=0 || !report.responding ||
            !report.confirmed || !matchingCard(card,report,port)) return ReviewState.CHECKING
        if(report.build==previous) return ReviewState.PREVIOUS
        return if(report.build==build && version==report.version) ReviewState.VERIFIED else ReviewState.CHECKING
    }
    companion object {
        fun read(saved:String):Review {
            val a=saved.split('|')
            require(a.size==10 && a[0].matches(Regex("[0-9a-f]{64}")) && a[9].matches(Regex("[0-9a-f]{32}")))
            require(a[8].matches(Regex("[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}")))
            return Review(a[0],Hardware(a[1].toInt(),a[2].toInt(),a[3].toInt(),a[4].toInt()),
                a[5].toLong(),a[6].toLong(),a[7].toLong(),a[8],a[9]).also {
                require(it.start in 1..0xffffffffL && it.previous in 1 until it.build && it.build<=0xffffffffL)
            }
        }
    }
}
