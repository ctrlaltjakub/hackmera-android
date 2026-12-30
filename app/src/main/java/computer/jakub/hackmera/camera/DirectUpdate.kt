package computer.jakub.hackmera.camera

import java.security.SecureRandom
import java.util.zip.CRC32

private fun ByteArray.crc(length:Int=size) = CRC32().also { it.update(this,0,length) }.value
private const val HEADER=40
private const val BLOCK=496

data class UpdatePort(
    val hardware:Hardware,val sequence:Long,val activeBuild:Long,val stage:Int,val available:Boolean,
    val length:Int,val transferred:Int,val candidate:Long,val ticket:String,val checksum:Long,val cardReceipt:Long
) {
    fun matches(c:CameraReport)=c.board==hardware.board && c.sensor==hardware.sensor &&
        c.build==activeBuild && c.sequence==sequence && sequence!=0L
    companion object {
        fun read(bytes:ByteArray):UpdatePort {
            val b=bytes.le()
            require(bytes.size==64 && bytes.decodeToString(0,4)=="HMA1" && b.u32(60)==bytes.crc(60))
            require(b.u16(20)==1 && b.u8(22) in 0..3 && b.u8(23) in 0..1)
            val length=b.getInt(24)
            val sent=b.getInt(28)
            val target=b.u32(32)
            val ticket=bytes.copyOfRange(40,56).hex()
            require(length in 0..FirmwareInfo.MAX && sent in 0..length)
            if(b.u8(22)==0) require(length==0 && target==0L && ticket=="0".repeat(32))
            else require(length>=4352 && target>b.u32(8) && ticket!="0".repeat(32) &&
                (if(b.u8(22)==1) sent<length else sent==length))
            return UpdatePort(Hardware.read(b,12),b.u32(4),b.u32(8),b.u8(22),b.u8(23)==1,length,
                sent,target,ticket,b.u32(56),b.u32(36))
        }
    }
}

/** No file writes on this path. A transfer only requests a review on the
 * physical camera. A later live report is needed to confirm installation. */
object DirectUpdate {
    interface Wire {
        fun camera():CameraReport
        fun status():UpdatePort
        fun send(request:Int,index:Int,bytes:ByteArray):Boolean
    }
    fun blocked(camera:CameraReport,port:UpdatePort,info:FirmwareInfo):String?=when {
        !port.matches(camera) || !camera.responding || !camera.confirmed ->
            "The live hardware check didn’t confirm a working camera."
        !port.hardware.supportedComponents -> "This camera needs a confirmed SP140A sensor and 0x9109 display."
        port.hardware !in info.profiles -> "This version doesn’t support all the hardware in this camera."
        info.build<=camera.build -> "This camera already has this release or a newer one."
        camera.battery!=3 -> "Fully charge the camera before updating."
        camera.ejected || camera.protected -> "Reconnect with a writable card."
        port.stage!=0 -> "A transfer has already started. Check the camera before starting another."
        !port.available -> "The camera isn’t ready to accept an update."
        else -> null
    }

    fun transfer(expected:CameraReport,prepared:UpdatePort,firmware:Firmware,wire:Wire,
                 accepted:Boolean,backedUp:Boolean,beforeApproval:(String)->Unit={},progress:(Float)->Unit={}):UpdatePort {
        check(accepted && backedUp) { "Review the risks and finish the backup first." }
        val camera=wire.camera()
        val actual=wire.status()
        check(camera.sameSession(expected) && actual==prepared) { "The connection changed. Check the camera again." }
        val info=firmware.info
        blocked(camera,actual,info)?.let { error(it) }
        val binary=firmware.contents()
        val checksum=binary.crc()
        val nonce=ByteArray(16).also { SecureRandom().nextBytes(it) }
        val ticket=nonce.hex()
        val start=ByteArray(HEADER)
        val b=start.le()
        b.put("HMUP".toByteArray()).putInt(camera.sequence.toInt()).putInt(camera.build.toInt())
            .putInt(info.build.toInt()).putInt(binary.size).put(nonce).putInt(start.crc(36).toInt())
        var completed=false
        fun verify(stage:Int):UpdatePort {
            val status=wire.status()
            check(status.matches(camera) && status.hardware==actual.hardware && status.cardReceipt==actual.cardReceipt && status.stage==stage &&
                status.ticket==ticket && status.available && status.length==binary.size &&
                status.transferred==binary.size && status.candidate==info.build && status.checksum==checksum) {
                "The camera couldn’t verify the transfer. Choose Cancel on the camera if prompted."
            }
            return status
        }
        try {
            progress(0f)
            check(wire.send(0x50,0,start)) { "The camera didn’t accept the update request." }
            for(pos in binary.indices step BLOCK) {
                val end=minOf(binary.size,pos+BLOCK)
                val part=nonce+binary.copyOfRange(pos,end)
                check(wire.send(0x51,pos/BLOCK,part)) { "Transfer interrupted. Reconnect and try again." }
                progress(end.toFloat()/binary.size)
            }
            verify(2)
            val seal=start.copyOf(44)
            seal.le().putInt(40,checksum.toInt())
            // A missing acknowledgement can follow a successful request.
            // Query the live receipt first. Never send an approval twice.
            beforeApproval(ticket)
            wire.send(0x52,0,seal)
            val receipt=verify(3)
            completed=true
            return receipt
        } finally {
            if(!completed) runCatching { wire.send(0x53,0,start) }
        }
    }
}
