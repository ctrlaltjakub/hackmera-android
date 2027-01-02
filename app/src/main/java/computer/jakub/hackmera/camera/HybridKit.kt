package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.Simulation
import java.io.InputStream

/** Only the verified program and resource region survives import. The
 * settings and private media of a chip backup never enter an update. */
internal class OriginalProgram private constructor(private val program:ByteArray) {
    fun copy()=program.copyOf()

    companion object {
        const val LENGTH=0x169000
        const val CHIP=0x200000
        const val DIGEST="5b352e46f1f52175cb4da2278be8db32ecc36be4943424d58cfd8e2cc9c4386f"
        const val NAME="JH_5408202505201029_0852C329.bin"
        fun read(input:InputStream):OriginalProgram {
            val data=ByteArray(CHIP)
            var size=0
            try {
                while(size<data.size) {
                    val n=input.read(data,size,data.size-size)
                    if(n<0) break
                    require(n>0) { "The original software could not be read." }
                    size+=n
                }
                require((size==LENGTH || size==CHIP) && input.read()==-1) {
                    "Choose the original program or a complete camera chip backup."
                }
                if(size==CHIP) require((LENGTH until 0x170000).all { data[it]==(-1).toByte() }) {
                    "This backup has an unexpected layout. The camera has not been changed."
                }
                val program=data.copyOf(LENGTH)
                require(program.sha256()==DIGEST) {
                    "This isn’t the verified Kodak v008 original. A modified backup cannot serve as the original."
                }
                return OriginalProgram(program)
            } finally { data.fill(0) }
        }
    }
}

/** Local, in-memory preparation only. There is deliberately no Drive or
 * file picker here. A matching input image cannot prove a camera's identity. */
internal class HybridKit private constructor(private val loader:ByteArray,private val extension:ByteArray) {
    companion object {
        const val VERSION="0.3.15-dev"
        const val BUILD=0x30fL
        val previousLinks=mapOf(
            "0.3.1-dev" to 0x301L,"0.3.2-dev" to 0x302L,"0.3.3-dev" to 0x303L,
            "0.3.4-dev" to 0x304L,"0.3.5-dev" to 0x305L,"0.3.6-dev" to 0x306L,
            "0.3.7-dev" to 0x307L,"0.3.8-dev" to 0x308L,"0.3.9-dev" to 0x309L,
            "0.3.10-dev" to 0x30aL,"0.3.11-dev" to 0x30bL,"0.3.12-dev" to 0x30cL,"0.3.13-dev" to 0x30dL,
            "0.3.14-dev" to 0x30eL
        )
        fun stampMenu(version:String?)=version==VERSION || version!=null && version in previousLinks
        fun remoteMenu(version:String?)=version==VERSION || (previousLinks[version] ?: 0L)>=0x304L
        fun automaticSave(version:String?)=version==VERSION || (previousLinks[version] ?: 0L)>=0x303L

        // A phone upgrade can interrupt cleanup of a verified earlier transfer.
        // Prepare new operations with the current module only.
        const val MODULE_032="d0b61b87fad468ce6c286b9dcbe21a7f4401489133d928f3040399832e083556"
        const val MODULE_033="68386a1e61e55efa80cae325528510355c348810ac43e13081789fed312e40d0"
        const val MODULE_034="a063315d32bb1727c7479b5b9bfe252bc725a49d250dbb8c72409c9631a6c4f5"
        const val MODULE_035="1c9baf1dd2f5db36d771546da73d3003d94e735301ff8e0fd19354ddc8d8346b"
        const val MODULE_036="f45046684ac81f2edcc23f53f8d92945a1760656815def1a17a61b1c93d65391"
        const val MODULE_037="0305f1c46d5f8eb52960410e383e12073cd6823799a9389ccd2874ca449548b6"
        const val MODULE_038="bebf8cfc7bdc7405c6eaae8810e92422ca55d24ac68278bbf70026886cfde6b9"
        const val MODULE_039="0d71c438a6aca7982f1671c9d555ce2abec2f92edd493562da32c52dcd670106"
        const val MODULE_0310="29082e284282567d3060d7aa09ffa85200cd8a044b7b384979218019f15e4534"
        const val MODULE_0311="4bddf521d66b5dd70ae8a4b65aba815d6c2877c6d7a61552f3b17b35eab2b55b"
        const val MODULE_0312="26b510e5fd1cfecb94a771d0609ffd0b1980211afff8427b5a4f06c49fc3ab44"
        const val MODULE_0313="27e6b66a2b7d05d28a0172c828c90ddf5344189ee27b74bc4f2ef33fa2e71d66"
        const val PREVIOUS_MODULE="5b94e2420bfd6438e11c669465a4e839a2779eb1418abc9c820733021690ae37"
        const val MODULE="afb9213ea84fe125b22b9a963c027c004a44f8db85ce9ef2ee3953300a424633"
        fun recoveryModule(digest:String)=digest==MODULE || digest==PREVIOUS_MODULE ||
            digest==MODULE_0313 || digest==MODULE_0312 || digest==MODULE_0311 || digest==MODULE_0310 || digest==MODULE_039 || digest==MODULE_038 ||
            digest==MODULE_037 || digest==MODULE_036 || digest==MODULE_035 ||
            digest==MODULE_034 || digest==MODULE_033 || digest==MODULE_032
        const val LOADER="e7fc1eaa9dd1c6a9b44d4f17b9a89545b2fb381715ffc3f9ceb53e733d411810"
        const val DEFAULT="57dd14bd4079f974118792096fbe1ea25c9657bd52500e7acde16f2cc00ea637"
        const val DELAYED="988fd7e1ec2476ed635c7c802016a54545836b29261cc8a83fbce0e1cc0c5b62"
        // The two approved startup timings have different settings bytes.
        // Try-X is retained only to verify transfers started before alpha16.
        internal fun settingsDigest(delayedStartup:Boolean,legacy:Boolean=false)=when {
            legacy && delayedStartup -> "a3e9533c62b99f1791558b2cc7a2fcb1071e00da17bec98867d436b2a96961f6"
            legacy -> "bdbf80a62866c084c3651fa6ef42fc36827e9eff368ed3402b85a28c2dcf0448"
            delayedStartup -> "7cf528b7b06d21cdc7e104cf725d436c33a5fcd0d782f4a7b10de966b8dcf739"
            else -> "64afa92391f5e7f03c46161ca69c383febbd801787168c67567b8a63880bbcef"
        }
        private const val LOADER_OFFSET=0x21824
        private const val STAMP=0x218d0
        private const val CLOCK=0x1fae8
        private const val SOUND=0x63bc
        private const val RELEASE="202612250101"
        private const val ORIGINAL="202505201029"

        fun load(read:(String)->ByteArray):HybridKit {
            fun checked(name:String, size:Int, expected:String):ByteArray {
                val a=read("hybrid/$name.arm").copyOf()
                require(a.size==size && a.sha256()==expected) { "The Hackmera software files failed verification." }
                return a
            }
            return HybridKit(checked("loader",172,LOADER),checked("v008",65536,MODULE))
        }

        private fun name(data:ByteArray):String {
            val stamp=data.decodeToString(STAMP,STAMP+12)
            val sum=data.sumOf { it.toInt() and 255 }.toUInt().toString(16).uppercase().padStart(8,'0')
            return "JH_5408${stamp}_$sum.bin"
        }
    }

    /** The name is supplied separately and bytes are copied at both boundaries. */
    class Part(val name:String, data:ByteArray) {
        private val bytes=data.copyOf()
        val digest=bytes.sha256()
        val size get()=bytes.size
        fun copy()=bytes.copyOf()
    }

    private fun verify(match:HardwareMatch) {
        require(match==HardwareMatch.SUPPORTED) {
            if(match==HardwareMatch.UNSUPPORTED) "Unsupported hardware"
            else "Check the sensor and display on the connected camera first."
        }
    }

    fun matchesPrefix(partial:ByteArray)=partial.size<=extension.size &&
        partial.indices.all { i->partial[i]==extension[i] }

    fun module(match:HardwareMatch):Part {
        verify(match)
        return Part("HACK.BIN",extension)
    }

    fun restore(match:HardwareMatch,original:OriginalProgram):List<Part> {
        val first=module(match)
        val data=original.copy()
        check(name(data)==OriginalProgram.NAME && data.sha256()==OriginalProgram.DIGEST)
        return listOf(first,Part(OriginalProgram.NAME,data))
    }

    fun install(match:HardwareMatch,original:OriginalProgram,settings:CardFormat):List<Part> {
        return prepare(module(match),original,settings)
    }

    /** Unverified hardware can only use a fixed v008 profile. The optional
     * delay changes one instruction, with a separate approved program digest.
     * User files, sounds and camera preferences never select the profile. */
    internal fun firstInstall(match:HardwareMatch,accepted:Boolean,fullBattery:Boolean,original:OriginalProgram,
                              delayedStartup:Boolean=false):List<Part> {
        require(match==HardwareMatch.UNKNOWN && accepted && fullBattery)
        return initialParts(original,delayedStartup)
    }

    internal fun matchesStage(index:Int,original:OriginalProgram,partial:ByteArray,digest:String,
                              delayedStartup:Boolean):Boolean {
        val planned=if(index==1 && digest==settingsDigest(delayedStartup,legacy=true)) {
            Part("HACKMERA.DAT",initialSettings(Simulation.legacyExample(),delayedStartup).encode())
        } else initialParts(original,delayedStartup)[index]
        return planned.digest==digest && partial.size<planned.size && planned.copy().copyOf(partial.size).contentEquals(partial)
    }

    private fun initialSettings(film:Simulation,delayedStartup:Boolean)=
        CardFormat(listOf(film),Preferences(delayedStartup=delayedStartup),BuildFamily.EARLY)

    private fun initialParts(original:OriginalProgram,delayedStartup:Boolean):List<Part> {
        val settings=initialSettings(Simulation.example(),delayedStartup)
        val parts=prepare(Part("HACK.BIN",extension),original,settings)
        check(parts[1].digest==settingsDigest(delayedStartup))
        return parts
    }

    private fun prepare(first:Part,original:OriginalProgram,settings:CardFormat):List<Part> {
        require(settings.target==BuildFamily.EARLY) { "The settings are for a different camera." }
        val data=original.copy()
        val words=data.le()
        check(data.decodeToString(STAMP,STAMP+12)==ORIGINAL && words.u32(CLOCK)==0xeb003d88L &&
            words.u32(SOUND)==0xeb0061a3L && LOADER_OFFSET+loader.size==STAMP)
        loader.copyInto(data,LOADER_OFFSET)
        RELEASE.toByteArray().copyInto(data,STAMP)
        // Skip the reset on the first boot after preferences are cleared.
        // Leave the native clock setter and the entire resource pack intact.
        words.putInt(CLOCK,0xe1a00000.toInt())
        val delay=settings.settings.delayedStartup || settings.settings.sounds and 1==0
        if(delay) words.putInt(SOUND,0xe3a00001.toInt())
        check(data.sha256()==if(delay) DELAYED else DEFAULT)
        val config=settings.copy(settings=settings.settings.copy(delayedStartup=delay)).encode()
        check(CardFormat.decode(config).target==BuildFamily.EARLY)
        return listOf(first,Part("HACKMERA.DAT",config),Part(name(data),data))
    }
}
