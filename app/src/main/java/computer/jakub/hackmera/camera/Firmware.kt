package computer.jakub.hackmera.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.Signature
import java.security.spec.InvalidKeySpecException
import java.security.spec.X509EncodedKeySpec

internal fun ByteArray.le():ByteBuffer=ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
internal fun ByteBuffer.u32(pos:Int)=getInt(pos).toLong() and 0xffffffffL
internal fun ByteBuffer.u16(pos:Int)=getShort(pos).toInt() and 65535
internal fun ByteBuffer.u8(pos:Int)=get(pos).toInt() and 255

internal object PackageVerifier {
    private external fun nativeCheck(key:ByteArray,manifest:ByteArray):Boolean
    fun portable(key:ByteArray,manifest:ByteArray):Boolean {
        System.loadLibrary("hackmera")
        return nativeCheck(key,manifest)
    }
    fun verify(key:ByteArray,manifest:ByteArray):Boolean {
        if(key.size!=32 || key.all { it==0.toByte() } || manifest.size!=256) return false
        return try {
            // Standard SubjectPublicKeyInfo wrapper for the pinned raw Ed25519 public key.
            val prefix=byteArrayOf(48,42,48,5,6,3,43,101,112,3,33,0)
            val verifier=Signature.getInstance("Ed25519")
            val publicKey=KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(prefix+key))
            verifier.initVerify(publicKey)
            verifier.update(manifest,0,192)
            verifier.verify(manifest,192,64)
        } catch (_:NoSuchAlgorithmException) {
            // Some Android releases have no Ed25519 provider.
            portable(key,manifest)
        } catch (_:InvalidKeySpecException) {
            // AndroidKeyStore can advertise Ed25519 but refuse to import
            // an external X.509 public key. Verify with the camera's library.
            portable(key,manifest)
        } catch (_:java.security.GeneralSecurityException) { false }
    }
}

data class Hardware(val board:Int,val sensor:Int,val panel:Int,val flashKiB:Int) {
    init { require(board in 1..65535 && sensor in 1..65535 && panel in 1..65535 && flashKiB in 2048..65535) }
    companion object {
        internal fun read(b:ByteBuffer,pos:Int)=Hardware(b.u16(pos),b.u16(pos+2),b.u16(pos+4),b.u16(pos+6))
    }
}
@ConsistentCopyVisibility
data class FirmwareInfo internal constructor(
    val version:String,val build:Long,val size:Int,val profiles:List<Hardware>,
    val programHash:String,val manifestHash:String
) {
    companion object {
        const val MAX=520192+256
        fun parse(bytes:ByteArray,key:ByteArray):FirmwareInfo {
            require(bytes.size==256 && bytes.decodeToString(0,4)=="HMX1") { "Choose an independent Hackmera release." }
            require(PackageVerifier.verify(key,bytes)) { "This file didn’t pass the signature check." }
            val b=bytes.le()
            val n=b.u32(4)
            val length=b.u32(12)
            require(n in 1L..8L && b.u32(8)>0 && length in 4096L..(MAX-256).toLong() && length%4==0L)
            require(b.u8(16)!=0 && b.u8(19)==1 && b.u16(20)==1 &&
                (22..31).all { b.u8(it)==0 } && (32+8*n.toInt()..127).all { b.u8(it)==0 }) {
                "This release needs a different boot system."
            }
            val profiles=List(n.toInt()) { Hardware.read(b,32+it*8) }
            require(profiles.distinct().size==profiles.size)
            val version=(16..18).joinToString("."){ b.u8(it).toString() }
            return FirmwareInfo(version,b.u32(8),length.toInt()+256,profiles,bytes.copyOfRange(128,192).hex(),bytes.sha256())
        }
    }
}
class Firmware private constructor(val info:FirmwareInfo,private val data:ByteArray) {
    fun contents()=data.copyOf()
    companion object {
        fun verify(packageBytes:ByteArray,key:ByteArray,expected:FirmwareInfo?=null):Firmware {
            require(packageBytes.size in 4352..FirmwareInfo.MAX) { "The download is incomplete or too large." }
            val bytes=packageBytes.copyOf()
            val info=FirmwareInfo.parse(bytes.copyOf(256),key)
            require(expected==null || expected==info) { "The release changed. Check the version again." }
            require(info.size==bytes.size)
            val sha=MessageDigest.getInstance("SHA-512")
            sha.update(bytes,256,bytes.size-256)
            require(sha.digest().hex()==info.programHash) { "The program does not match the signed release." }
            return Firmware(info,bytes)
        }
    }
}
