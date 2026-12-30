package computer.jakub.hackmera.camera

import computer.jakub.hackmera.film.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

enum class BuildFamily(val number: Int, val label: String) {
    UNSPECIFIED(0, "Unknown"), EARLY(8, "SP140A · v008"), LATE(12, "OV9732 · v012");
    companion object {
        fun of(code: Int) = entries.singleOrNull { it.number == code } ?: error("Unknown camera build.")
    }
}

data class StampSettings(val photo:Int=0, val video:Boolean=false, val order:Int=0) {
    init { require(photo in 0..2 && order in 0..2) { "Invalid date settings." } }
}

/** The web extension inherits Kodak’s switch. The first hybrid only
 * extended an existing date. New cameras can choose all three modes. */
enum class PhotoStamp(val code:Int) {
    CAMERA(0), LEGACY_TIME(1), OFF(2), DATE(3), DATE_TIME(4);
    companion object {
        fun read(code:Int)=requireNotNull(entries.firstOrNull { it.code==code }) { "Invalid photo stamp." }
    }
}

data class Preferences(
    val start: Int = 0, val flash: Int = 0, val remember: Boolean = true,
    val raw: Boolean = false, val detail: Boolean = true, val sounds: Int = 31,
    val filters: Int = 4095, val delayedStartup: Boolean = false,
    val stamps: StampSettings? = null,
    val photoStamp: PhotoStamp = PhotoStamp.CAMERA
) {
    init {
        require(start in 0..2 && flash in 0..2 && sounds in 0..31 && filters in 1..4095 && filters and 1 == 1) {
            "The saved preferences are invalid."
        }
    }
}

private fun ByteArray.view() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteArray.u(i: Int) = this[i].toInt() and 255
private fun ByteArray.bool(i: Int): Boolean {
    require(u(i) <= 1) { "Invalid switch." }
    return u(i) == 1
}
private fun ByteArray.valid(tag: String, size: Int) = this.size == size &&
    String(this,0,4,Charsets.US_ASCII) == tag && view().getInt(4) == checksum(this,8)

fun ByteArray.lookAt(base: Int, extra: Int = 0): List<Int> = List(56) {
    if (it < 16) this[base+it].toInt() else if (extra != 0) this[extra+it-16].toInt() else 0
}.also(::checkLook)

private fun Int.unpack(): Int {
    if (this == 0) return 0
    fun scale(c: Int, max: Int) = (c * 255f / max).roundToInt()
    return (255 shl 24) or (scale(this ushr 11,31) shl 16) or
        (scale(this ushr 5 and 63,63) shl 8) or scale(this and 31,31)
}

fun Int.rgb565(): Int = if (this == 0) 0 else
    ((this ushr 8 and 0xf800) or (this ushr 5 and 0x7e0) or (this ushr 3 and 31)).coerceAtLeast(1)

private val fallbackIcon = List(256) {
    val x = it % 16
    val y = it / 16
    when {
        x !in 2..13 || y !in 1..14 -> 0
        y == 1 || y == 14 || x == 2 || x == 13 -> 0xff191d1b.toInt()
        y in 6..10 -> 0xffef512c.toInt()
        x in 4..7 && y == 3 -> 0xfffff5dc.toInt()
        else -> 0xffffbf26.toInt()
    }
}

fun Simulation.iconForCard() = if (icon.all { it == 0 }) fallbackIcon else icon

data class CardFormat(
    val films: List<Simulation>, val settings: Preferences, val target: BuildFamily,
    val active: Int = 0, val generation: Int = 0,
    val fingerprint: Int? = null, val hasSavedState: Boolean = false
) {
    fun encode(): ByteArray {
        val list = films.filter { it.enabled }
        require(list.size <= 16) { "A camera can hold 16 film simulations. Disable one to make room." }
        require(list.all { it.cardId < 0 } && list.distinctBy { it.cardId }.size == list.size) {
            "Two film simulations share an identifier. Duplicate one to assign it a new identity."
        }
        val extended = list.any { sim -> sim.values.drop(16).any { it != 0 } }
        val a = ByteArray(if (extended) 9504 else 8864)
        val out = a.view()
        out.put((if (extended) "HMF2" else "HMF1").toByteArray())
        out.position(8)
        out.put(list.size.toByte())
        with(settings) {
            out.put(start.toByte()).put(flash.toByte()).put(if (remember) 1 else 0)
                .put(if (raw) 1 else 0).put(sounds.toByte()).putShort(filters.toShort())
            out.put(17, if (detail && target != BuildFamily.LATE) 1 else 0)
            out.put(19, target.number.toByte()).put(20, if (delayedStartup) 1 else 0)
            out.put(21, generation.toByte()).putInt(24, active)
            if(target==BuildFamily.EARLY) out.put(23,photoStamp.code.toByte())
            stamps?.let {
                out.put(22,1).put(28,it.photo.toByte()).put(29,if(it.video) 1 else 0).put(30,it.order.toByte())
            }
        }
        list.forEachIndexed { index, sim ->
            val start = 32 + index * 552
            out.position(start)
            val label = sim.cameraName
            require(label.isNotBlank()) { BLANK_CAMERA_LABEL }
            out.putInt(sim.cardId).put(label.toByteArray(Charsets.US_ASCII))
            sim.values.forEachIndexed { j, v ->
                if (j < 16) a[start+24+j] = v.toByte()
                else if (extended) a[8864+index*40+j-16] = v.toByte()
            }
            out.position(start+40)
            sim.iconForCard().forEach { out.putShort(it.rgb565().toShort()) }
        }
        out.putInt(4,checksum(a,8))
        return a
    }

    /** Selection may be a filter index or a 32-bit simulation ID. Never reuse an ID after removal. */
    fun revised(choices: List<Simulation>, prefs: Preferences): CardFormat {
        val keep = if (active < 0) choices.any { it.enabled && it.cardId == active }
            else active in 0..11 && prefs.filters and (1 shl active) != 0
        val safe = prefs.copy(
            detail = prefs.detail && target != BuildFamily.LATE, raw = prefs.raw && target != BuildFamily.LATE,
            delayedStartup = settings.delayedStartup,
            sounds = if (settings.delayedStartup) prefs.sounds else prefs.sounds or 1,
            stamps = settings.stamps?.let { prefs.stamps ?: it }
        )
        return CardFormat(choices,safe,target,if (keep) active else 0,(generation+1) and 255)
    }

    companion object {
        fun decode(bytes: ByteArray, states: List<ByteArray> = emptyList()): CardFormat = with(bytes) {
            val ext = valid("HMF2",9504)
            require((ext || valid("HMF1",8864)) && u(8) <= 16) { "Camera settings are incomplete or damaged." }
            val buf = view()
            val hash = buf.getInt(4)
            val defaults = Preferences(u(9),u(10),bool(11),bool(12),bool(17),u(13),
                buf.getShort(14).toInt() and 65535,bool(20),
                if (bool(22)) StampSettings(u(28),bool(29),u(30)) else null,
                photoStamp=if(u(19)==8) PhotoStamp.read(u(23)) else PhotoStamp.CAMERA)
            var chosen: ByteArray? = null
            var generation = 0
            var prefs = defaults
            for (s in states) {
                val modern = s.valid("HMS2",40)
                if ((!modern && !s.valid("HMS1",28)) || s.view().getInt(8)!=hash || s.u(25)>=3) continue
                val next=s.view().getInt(12)
                // Compare circular counters exactly as the camera does after wraparound.
                if (next==0 || (generation!=0 && next-generation<=0)) continue
                prefs = try {
                    defaults.copy(start=s.u(20),flash=s.u(21),remember=s.bool(22),raw=s.bool(23),
                        sounds=s.u(24),detail=s.bool(26),filters=if(modern) s.view().getShort(32).toInt() and 65535 else defaults.filters,
                        photoStamp=if(!modern && u(19)==8) PhotoStamp.read(s.u(27)) else defaults.photoStamp,
                        stamps=if(modern) StampSettings(s.u(28),s.bool(29),s.u(30)) else defaults.stamps)
                } catch (_: IllegalArgumentException) { continue }
                generation = next
                chosen = s
            }
            val list = List(u(8)) { i ->
                val j = 32 + 552*i
                val id = buf.getInt(j)
                require(id<0 && u(j+23)==0) { "Invalid film simulation on card." }
                val icon = List(256) { (buf.getShort(j+40+it*2).toInt() and 65535).unpack() }
                Simulation(String(this,j+4,19,Charsets.US_ASCII).substringBefore('\u0000').trim(),
                    "card_"+id.hex8(),true,icon,lookAt(j+24, if (ext) 8864+40*i else 0))
            }
            require(list.distinctBy { it.cardId }.size == list.size) { "Duplicate simulation on camera." }
            return CardFormat(list,prefs,BuildFamily.of(u(19)),chosen?.view()?.getInt(16) ?: buf.getInt(24),
                u(21),hash,chosen!=null)
        }
    }
}

data class Capture(
    val mode: Int, val width: Int, val name: String, val values: List<Int>? = null,
    val withRaw: Boolean = false, val flash: Int? = null, val battery: Int? = null,
    val target: BuildFamily? = null, val saveMs: Int? = null, val legacy: Boolean = false
) {
    companion object {
        fun fromRecord(a: ByteArray, jpegBytes: Long): Capture? = runCatching {
            require(a.valid("HMR1",100) && a.view().getInt(8).toLong() == jpegBytes)
            val mode = a.u(16)
            require(mode <= 27 && a.u(17) <= 2 && a.u(97) in setOf(8,12))
            val name = originals.getOrNull(mode) ?: String(a,20,19,Charsets.US_ASCII).substringBefore('\u0000').trim()
            require(name.isNotEmpty())
            Capture(mode, if(a.bool(19)) 960 else 800, name, if (mode>=12) a.lookAt(40,56) else null,
                a.bool(18),a.u(17),a.u(96).takeIf { it<=3 },BuildFamily.of(a.u(97)),
                ((a.view().getShort(98).toInt() and 65535)*10).takeIf { it>0 })
        }.getOrNull()
    }
}
