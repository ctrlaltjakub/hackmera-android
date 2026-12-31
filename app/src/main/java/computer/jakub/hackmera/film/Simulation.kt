package computer.jakub.hackmera.film

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32

fun checksum(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): Int {
    var hash = 0x811c9dc5.toInt()
    for (i in start until end) hash = (hash xor (bytes[i].toInt() and 255)) * 16777619
    return hash
}

fun Int.hex8() = toUInt().toString(16).padStart(8, '0')
fun Int.rgbHex() = "#"+hex8().takeLast(6)
fun parseRgb(value: String): Int {
    require(value.matches(Regex("#[0-9A-Fa-f]{6}"))) { "Use six hexadecimal digits for a colour." }
    return value.substring(1).toInt(16) or (255 shl 24)
}

internal const val BLANK_CAMERA_LABEL = "This name would be blank on the camera. Start it with a letter or number."
internal fun cameraLabel(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFKD)
    .replace(Regex("[\u0300-\u036f]"), "").replace('ł','L').replace('Ł','L')
    .uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9 .-]"), "?").take(19)

/** Keep a copy distinguishable even after the camera shortens a film name.
 * The suggested name is editable before saving. */
internal fun duplicateFilmName(name:String,library:List<Simulation>):String {
    val used=library.mapTo(hashSetOf()) { it.cameraName.trim() }
    var number=1
    while(true) {
        val suffix=if(number==1) " copy" else " copy $number"
        var prefix=name.take(19-suffix.length).trimEnd()
        // Some letters expand when the camera label is normalised.
        while(prefix.isNotEmpty() && (prefix.last().isHighSurrogate() || cameraLabel(prefix).length+suffix.length>19))
            prefix=prefix.dropLast(1).trimEnd()
        val candidate=(prefix+suffix).trim()
        if(cameraLabel(candidate) !in used) return candidate
        number++
    }
}

val neutral = dials.map { it.initial }
data class Simulation(
    val name: String,
    val id: String = UUID.randomUUID().toString(),
    val enabled: Boolean = true,
    // Transparent pixels are zero, all other pixels are opaque ARGB.
    val icon: List<Int> = List(256) { 0 },
    val values: List<Int> = neutral
) {
    init {
        require(name.isNotBlank() && name.codePointCount(0, name.length) <= 40 && name.none { it.code < 32 }) {
            "Give the simulation a name of 1–40 characters."
        }
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,48}")))
        require(icon.size == 256 && icon.all { it == 0 || it ushr 24 == 255 }) { "Expected a 16 × 16 icon." }
        checkLook(values)
    }
    val cardId: Int get() = if (id.matches(Regex("card_[89a-f][a-f0-9]{7}"))) id.takeLast(8).toUInt(16).toInt()
        else checksum(id.toByteArray()) or Int.MIN_VALUE
    val cameraName: String get() = cameraLabel(name)

    fun json(): JSONObject {
        val look = JSONObject()
        dials.forEachIndexed { i, dial -> look.put(dial.key, values[i]) }
        val pixels = JSONArray()
        icon.forEach { pixels.put(if (it == 0) JSONObject.NULL else it.rgbHex()) }
        return JSONObject().put("schema", 1).put("film", JSONObject()
            .put("id", id).put("name", name).put("enabled", enabled).put("icon", pixels).put("look", look))
    }

    companion object {
        fun fromJson(json: JSONObject): Simulation {
            require(json.opt("schema") == 1) { "Unsupported simulation format." }
            val film = json.getJSONObject("film")
            val look = film.getJSONObject("look")
            val pixels = film.getJSONArray("icon")
            require(pixels.length() == 256) { "This icon is incomplete." }
            val id = film.optString("id").takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,48}")) }
                ?: UUID.randomUUID().toString()
            return Simulation(
                (film.get("name") as String).trim(), id, film.opt("enabled") != false,
                List(256) { if (pixels.isNull(it)) 0 else parseRgb(pixels.getString(it)) },
                dials.mapIndexed { i, d ->
                    val n = if (i >= 16 && !look.has(d.key)) 0 else look.opt(d.key)
                    require(n is Number && n.toDouble() == n.toInt().toDouble()) { "Invalid ${d.label}." }
                    n.toInt()
                }
            )
        }

        // Use the exported recipe itself, so the app and first-install card
        // settings always start with exactly the same artwork and controls.
        private val bundled by lazy {
            val png=checkNotNull(Simulation::class.java.getResourceAsStream("/films/sweet-nostalgy.png"))
            png.use { Recipe.read(it.readBytes()) }
        }
        fun example(): Simulation = bundled

        // Required only to recognize incomplete settings files from older installs.
        internal fun legacyExample(): Simulation {
            val ink = 0xff432547.toInt()
            val gold = 0xfff7c233.toInt()
            val icon = List(256) {
                val x = it % 16
                val y = it / 16
                when {
                    x in 5..10 && y == 1 -> ink
                    x !in 2..13 || y !in 2..14 -> 0
                    x == 2 || x == 13 || y == 2 || y == 14 -> ink
                    x in 4..11 && (y == 4 || y == 12) -> ink
                    y in 6..10 && (x == y-1 || x == 15-y) -> ink
                    else -> gold
                }
            }
            val preset = mapOf("contrast" to 24, "shadows" to -6, "highlights" to -9, "saturation" to -100,
                "grain" to 22, "size" to 2, "vignette" to 9, "sharp" to -12, "denoise" to 21,
                "toe" to 14, "shoulder" to 22)
            return Simulation("Try-X 400", "tryx400", icon = icon, values = dials.map { preset[it.key] ?: it.initial })
        }
    }
}

fun checkLook(v: List<Int>) {
    require(v.size == dials.size)
    dials.forEachIndexed { i, d -> require(v[i] in d.min..d.max) { "Invalid ${d.label}." } }
}

/** Hackmera schema 1 uses a single uncompressed international text chunk before IEND. */
object Recipe {
    private val marker = ("Hackmera" + "\u0000".repeat(5)).toByteArray()
    private val signature = byteArrayOf(-119,80,78,71,13,10,26,10)

    fun read(input: ByteArray): Simulation {
        require(input.size in 1..2_000_000) { "Choose a simulation PNG or its JSON backup." }
        if (input.first() != signature.first()) return Simulation.fromJson(JSONObject(input.decodeToString(throwOnInvalidSequence = true)))
        val body = scan(input).second ?: error("No recipe found. Choose an original Hackmera simulation PNG.")
        return Simulation.fromJson(JSONObject(body.decodeToString(throwOnInvalidSequence = true)))
    }

    fun embed(png: ByteArray, simulation: Simulation): ByteArray {
        val (end, old) = scan(png)
        require(old == null) { "The cover already contains a simulation." }
        val body = marker + simulation.json().toString().toByteArray()
        require(body.size < 16_384 && png.size + body.size + 12 <= 2_000_000)
        val chunk = "iTXt".toByteArray() + body
        val crc = CRC32().apply { update(chunk) }.value.toInt()
        return ByteBuffer.allocate(png.size + body.size + 12).order(ByteOrder.BIG_ENDIAN)
            .put(png,0,end).putInt(body.size).put(chunk).putInt(crc).put(png,end,png.size-end).array()
    }

    private fun scan(png: ByteArray): Pair<Int, ByteArray?> {
        val message = "This PNG is damaged or incomplete."
        require(png.size in 20..2_000_000 && png.copyOfRange(0,8).contentEquals(signature)) { message }
        val b = ByteBuffer.wrap(png).order(ByteOrder.BIG_ENDIAN)
        var at = 8
        var result: ByteArray? = null
        repeat(1024) {
            require(at <= png.size - 12) { message }
            val n = b.getInt(at)
            require(n in 0..(png.size-at-12)) { message }
            val type = String(png,at+4,4,Charsets.US_ASCII)
            val actual = CRC32().apply { update(png,at+4,n+4) }.value.toInt()
            require(actual == b.getInt(at+8+n)) { message }
            if (at == 8) require(type == "IHDR" && n == 13) { message }
            if (type == "iTXt" && n >= marker.size && marker.indices.all { marker[it] == png[at+8+it] }) {
                require(result == null && n < 16_384) { "Ambiguous or oversized recipe." }
                result = png.copyOfRange(at+8+marker.size,at+8+n)
            }
            if (type == "IEND") {
                require(n == 0 && at+12 == png.size) { message }
                return at to result
            }
            at += n+12
        }
        error(message)
    }
}
