package computer.jakub.hackmera

import computer.jakub.hackmera.camera.le
import computer.jakub.hackmera.camera.u16
import computer.jakub.hackmera.camera.u8
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only the dedicated minimal startup test can speak this protocol.
 * The public session ID identifies a fixture. The separate ticket stays
 * local until the user asks for exactly one restart of that fixture. */
internal class StartupSession private constructor(
    val vendor:Int, val product:Int, private val id:ByteArray, private val ticket:ByteArray
) {
    interface Wire {
        fun readReport():ByteArray?
        fun requestRestart(command:ByteArray):Boolean
    }

    data class Report(
        val cycle:Int, val sector:Int, val build:Int, val staged:Boolean, val ready:Boolean,
        val check:Int, val clock:Int
    ) {
        val expected:Int get()=if(staged) 2 else 1
    }

    companion object {
        const val TAG=0x484d
        const val STATUS=0x6a
        const val RESTART=0x6b
        const val SIZE=36
        private fun ByteArray.mark(from:Int=0,end:Int=size-4):Int {
            var h=0x811c9dc5.toInt()
            for(i in from until end) h=(h xor (this[i].toInt() and 255))*16777619
            return h
        }
        fun parse(bytes:ByteArray):StartupSession {
            require(bytes.size==SIZE && bytes.decodeToString(0,4)=="HML1")
            val b=bytes.le()
            val id=bytes.copyOfRange(8,16)
            val ticket=bytes.copyOfRange(16,32)
            require(b.getInt(32)==bytes.mark() && id.any { it!=0.toByte() } && ticket.any { it!=0.toByte() })
            require(b.u16(4)>0 && b.u16(6)>0)
            return StartupSession(b.u16(4),b.u16(6),id,ticket)
        }
    }

    fun decode(data:ByteArray):Report {
        require(data.size in setOf(156,220) && data.decodeToString(0,4)=="HMS1")
        require(data.copyOfRange(4,12).contentEquals(id))
        val b=data.le()
        val cycle=b.getInt(12)
        val next=b.getInt(16)
        val n=b.u8(20)
        val ready=b.u8(22)
        val check=b.getInt(data.size-4)
        require(n in setOf(4,6) && data.size==28+32*n && check==data.mark())
        require(b.u8(21)==0 && ready<=1 && b.u8(23)==0 && cycle in 0..6)
        require(next in 12+n..64 && (ready==0 || (cycle<6 && next<=58)))
        // All checkpoints on a single boot carry the same entry sample.
        // Bit 8 changes during initial setup. The flash divider stays put.
        val clock=b.getInt(32)
        require(clock==0x8c1d || clock==0x8d1d || clock==0x8e1d || clock==0x8f1d)
        require(cycle==0 || clock and 0x100!=0)
        var build=0
        repeat(n) { i ->
            val offset=24+i*32
            require(data.decodeToString(offset,offset+4)=="HMB1" && b.getInt(offset+24)==i+1)
            require(data.mark(offset,offset+28)==b.getInt(offset+28))
            require(b.u8(offset+4)==i+1 && b.u8(offset+5)==(if(i==1 || i==4) 255 else 0))
            require(b.getInt(offset+8)==clock && b.getInt(offset+12)==0x8005)
            if(i==2) {
                build=b.getInt(offset+16)
                require(build in 1..2)
            }
            require(b.getInt(offset+16)==build && b.getInt(offset+20)==(if(i==3) build else 0))
            require(b.u8(offset+6)==(if(i<2) 255 else build-1))
            require(b.u8(offset+7)==(if(build==2) 2 else 0))
        }
        require(n==4 || build==1)
        return Report(cycle,next,build,n==6,ready==1,check,clock)
    }

    fun read(wire:Wire)=decode(checkNotNull(wire.readReport()))

    suspend fun restart(wire:Wire, before:Report, pause:suspend ()->Unit={delay(200)}):Report {
        check(before.ready && read(wire)==before) { "Startup report changed. Check the camera again." }
        val command=ByteArray(40)
        command.le().apply {
            put("HMRB".encodeToByteArray()); put(id); putInt(before.cycle)
            putInt(before.sector); put(ticket); putInt(command.mark())
        }
        // Never repeat a write. Even a failed USB acknowledgement may
        // have reached the camera. Only the next report proves progress.
        try {
            currentCoroutineContext().ensureActive()
            wire.requestRestart(command)
        } finally { command.fill(0) }
        repeat(40) {
            pause()
            val next=wire.readReport()?.let(::decode) ?: return@repeat
            if(next==before) return@repeat
            check(next.cycle==before.cycle+1 && next.sector==before.sector+4 &&
                next.clock==(before.clock or 0x100) && next.build==before.expected && !next.staged) { "Unexpected startup report." }
            return next
        }
        error("Restart not confirmed. Check the camera before trying again.")
    }
}
