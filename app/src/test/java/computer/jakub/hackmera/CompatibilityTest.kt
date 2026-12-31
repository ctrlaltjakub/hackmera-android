package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class CompatibilityTest {
    private fun input(name: String) = javaClass.getResourceAsStream("/$name")!!.use { it.readBytes() }
    private val pref = Preferences(start=2,flash=1,raw=true,delayedStartup=true)
    private fun config(f: List<Simulation>) = CardFormat(f,pref,BuildFamily.EARLY,0x8910fa02.toInt(),254)
    @Test fun writerMatchesOriginalWebAppByteForByte() {
        val early = Recipe.read(input("v1.json"))
        val late = Recipe.read(input("web.png"))
        assertEquals(56,late.values.size)
        assertEquals("LODZ 1995",late.cameraName)
        assertEquals(Recipe.read(input("v2.json")),late)
        assertArrayEquals(input("v1.hmf"),config(listOf(early)).encode())
        val original = Recipe.read(input("try-x.json"))
        assertEquals(original.values,Simulation.legacyExample().values)
        assertNotEquals(original.icon,Simulation.legacyExample().icon)
        assertArrayEquals(input("v2.hmf"),config(listOf(late,original)).encode())
        for (name in listOf("v1.hmf","v2.hmf")) {
            val a = input(name)
            assertArrayEquals(a,CardFormat.decode(a).encode())
        }
    }

    @Test fun pngAndOldUnextendedJson() {
        val sim = Recipe.read(input("web.png"))
        val encoded = Recipe.embed(input("cover.png"), sim)
        assertEquals(sim,Recipe.read(encoded))
        File("build/compat").mkdirs()
        File("build/compat/android.png").writeBytes(encoded)
        assertThrows(IllegalArgumentException::class.java) { Recipe.embed(encoded,sim) }
        val old = Recipe.read(input("v1.json"))
        val json = old.json()
        dials.drop(16).forEach { json.getJSONObject("film").getJSONObject("look").remove(it.key) }
        assertEquals(old,Simulation.fromJson(json))
    }

    @Test fun refuseCorruptionAndAmbiguity() {
        for (name in listOf("web.png","v2.hmf")) {
            val a = input(name)
            for (p in listOf(0,8,11,100,a.size-1)) {
                val damaged = a.copyOf().apply { set(p,(this[p].toInt() xor 1).toByte()) }
                assertTrue(runCatching {
                    if (name.endsWith(".png")) Recipe.read(damaged) else CardFormat.decode(damaged)
                }.isFailure)
            }
        }
        val a = Simulation.example()
        assertThrows(IllegalArgumentException::class.java) { config(listOf(a,a)).encode() }
        assertThrows(IllegalArgumentException::class.java) { config(List(17){ Simulation("X") }).encode() }
        assertThrows(IllegalArgumentException::class.java) { Preferences(filters=4) }
        assertThrows(IllegalArgumentException::class.java) { a.copy(values=List(56){0}) }
    }

    @Test fun newestValidPreferencesWin() {
        val a = input("v2.hmf")
        val hash = checksum(a,8)
        fun state(seq: Int, match: Int = hash): ByteArray {
            val b = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            b.put("HMS1".toByteArray()).putInt(0).putInt(match).putInt(seq).putInt(1)
            b.put(byteArrayOf(1,(seq%3).toByte(),1,0,9,0,0,0))
            b.putInt(4,checksum(b.array(),8))
            return b.array()
        }
        val card = CardFormat.decode(a,listOf(state(2),state(4),state(5,0),state(6).apply { this[20]=0 }))
        assertTrue(card.hasSavedState)
        assertEquals(1,card.settings.flash)
        assertFalse(card.settings.raw)
        assertFalse(card.settings.detail)
        assertEquals(9,card.settings.sounds)
        assertEquals(0,card.revised(card.films,card.settings.copy(filters=1)).active)
        val edited = card.revised(card.films,card.settings)
        assertFalse(CardFormat.decode(edited.encode(),listOf(state(4))).hasSavedState)
    }

    @Test fun independentStampsAndNewestValidSlot() {
        val stamps=StampSettings(2,true,1)
        val a=config(listOf(Simulation.example())).copy(settings=pref.copy(stamps=stamps)).encode()
        assertEquals(stamps,CardFormat.decode(a).settings.stamps)
        fun slot(seq:Int,order:Int):ByteArray {
            val b=ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
            b.put("HMS2".toByteArray()).putInt(0).putInt(checksum(a,8)).putInt(seq).putInt(1)
            b.put(byteArrayOf(1,2,1,1,29,0,1,0,1,0,order.toByte(),0,3,0))
            b.putInt(4,checksum(b.array(),8))
            return b.array()
        }
        for(slots in listOf(listOf(slot(-1,0),slot(1,2)),listOf(slot(1,2),slot(-1,0)),
            listOf(slot(1,2),slot(3,3)),listOf(slot(1,2),slot(4,1).apply { this[10]=0 }))) {
            val parsed=CardFormat.decode(a,slots)
            assertEquals(StampSettings(1,false,2),parsed.settings.stamps)
            assertEquals(3,parsed.settings.filters)
            val revised=parsed.revised(parsed.films,parsed.settings.copy(stamps=stamps))
            assertEquals(stamps,CardFormat.decode(revised.encode(),slots).settings.stamps)
        }
        val old=config(emptyList())
        assertNull(old.revised(emptyList(),pref.copy(stamps=stamps)).settings.stamps)
    }

    @Test fun ownerCardReadOnlyCheckIfRequested() {
        val card = System.getenv("HACKMERA_TEST_CARD")?.let(::File) ?: return
        fun get(name: String) = File(card,name).takeIf { it.isFile && it.length() <= 9504L }?.readBytes()
        val cfg = CardFormat.decode(get("HACKMERA.DAT")!!, listOfNotNull(get("HMST0.DAT"),get("HMST1.DAT")))
        val log = get("HACKLOG.TXT")!!.decodeToString()
        assertTrue(log.contains("Applied config ${cfg.fingerprint!!.hex8()}."))
        assertTrue(log.contains("Ready. Films ${cfg.films.size}."))
        val roundtrip = CardFormat.decode(cfg.encode())
        assertEquals(cfg.settings,roundtrip.settings)
        assertEquals(cfg.films,roundtrip.films)
        println("Card read only. ${cfg.films.size} simulations. Saved preferences ${cfg.hasSavedState}.")
    }
}
