package computer.jakub.hackmera.film

/** New simulations get a 16 × 16 film cartridge. Save the actual pixels in the
 * existing recipe so the web editor and camera need no fonts or extra fields. */
internal object FilmIcon {
    // These are Simply 9 artwork colours. Changing the phone theme must never
    // recolour a recipe, even while the name dialog is open.
    private val ink=0xff432547.toInt()
    private val paper=0xfffff2c4.toInt()
    private val gold=0xfff7c233.toInt()
    private val orange=0xffe66d19.toInt()
    private val berry=0xffbd0463.toInt()
    private val plum=0xff691d8c.toInt()
    private val blue=0xff4c89ee.toInt()
    private val mint=0xff66ff9d.toInt()
    private val lilac=0xff908cc7.toInt()
    private data class Wrap(val label:Int, val stripe:Int, val letter:Int)
    private val wraps=listOf(
        Wrap(gold,berry,ink), Wrap(mint,blue,ink), Wrap(plum,mint,paper),
        Wrap(paper,orange,ink), Wrap(berry,gold,paper), Wrap(ink,blue,mint)
    )
    val count get()=wraps.size

    // Five pixels per row. Use the same accent folding as the camera label.
    private val glyphs=mapOf(
        'A' to listOf(14,17,17,31,17,17,17), 'B' to listOf(30,17,17,30,17,17,30),
        'C' to listOf(15,16,16,16,16,16,15), 'D' to listOf(30,17,17,17,17,17,30),
        'E' to listOf(31,16,16,30,16,16,31), 'F' to listOf(31,16,16,30,16,16,16),
        'G' to listOf(15,16,16,19,17,17,15), 'H' to listOf(17,17,17,31,17,17,17),
        'I' to listOf(14,4,4,4,4,4,14), 'J' to listOf(7,2,2,2,2,18,12),
        'K' to listOf(17,18,20,24,20,18,17), 'L' to listOf(16,16,16,16,16,16,31),
        'M' to listOf(17,27,21,21,17,17,17), 'N' to listOf(17,25,25,21,19,19,17),
        'O' to listOf(14,17,17,17,17,17,14), 'P' to listOf(30,17,17,30,16,16,16),
        'Q' to listOf(14,17,17,17,21,18,13), 'R' to listOf(30,17,17,30,20,18,17),
        'S' to listOf(15,16,16,14,1,1,30), 'T' to listOf(31,4,4,4,4,4,4),
        'U' to listOf(17,17,17,17,17,17,14), 'V' to listOf(17,17,17,17,17,10,4),
        'W' to listOf(17,17,17,21,21,21,10), 'X' to listOf(17,17,10,4,10,17,17),
        'Y' to listOf(17,17,10,4,4,4,4), 'Z' to listOf(31,1,2,4,8,16,31),
        '0' to listOf(14,17,19,21,25,17,14), '1' to listOf(4,12,4,4,4,4,14),
        '2' to listOf(14,17,1,2,4,8,31), '3' to listOf(30,1,1,14,1,1,30),
        '4' to listOf(2,6,10,18,31,2,2), '5' to listOf(31,16,16,30,1,1,30),
        '6' to listOf(14,16,16,30,17,17,14), '7' to listOf(31,1,2,4,8,8,8),
        '8' to listOf(14,17,17,14,17,17,14), '9' to listOf(14,17,17,15,1,1,14),
        '?' to listOf(14,17,1,2,4,0,4)
    )

    fun draw(name:String,style:Int):List<Int> {
        val wrap=wraps[style]
        val initial=cameraLabel(name.trim()).firstOrNull { it.isLetterOrDigit() } ?: '?'
        val letter=glyphs.getValue(initial)
        return List(256) { i ->
            val x=i%16
            val y=i/16
            when {
                y==0 && x in 4..9 -> ink
                y==1 && x in 4..9 -> if(x in 5..7) lilac else ink
                y==2 || y==14 -> if(x in 2..11) ink else 0
                y !in 3..13 -> 0
                x in 13..15 && y in 4..12 -> when {
                    x==14 && (y==5 || y==11) -> paper
                    x!=15 && y in 7..9 -> wrap.stripe
                    else -> ink
                }
                x !in 1..12 -> 0
                x==1 || x==12 -> ink
                x==2 && y in 4..10 -> paper
                x==11 -> if(y==3 || y==13) ink else plum
                y==3 || y==13 -> wrap.stripe
                x in 4..8 && y in 5..11 && letter[y-5] and (1 shl (8-x))!=0 -> wrap.letter
                else -> wrap.label
            }
        }
    }

    /** A single edited pixel, an intentionally blank icon and the original
     * Try-X artwork all stay untouched when the name changes. */
    fun styleOf(film:Simulation):Int? = wraps.indices.firstOrNull { draw(film.name,it)==film.icon }
}
