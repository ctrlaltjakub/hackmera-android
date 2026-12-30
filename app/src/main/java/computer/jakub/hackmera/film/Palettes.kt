package computer.jakub.hackmera.film

import org.json.JSONArray
import org.json.JSONObject

data class Palette(val title: String, val colors: List<Int>, val author: String = "", val slug: String = "") {
    val builtin get() = slug.isNotBlank()
    init {
        require(title.isNotBlank() && title.length<=80)
        require(colors.size in 1..256 && colors.all { it ushr 24 == 255 }) { "Choose between 1 and 256 colours." }
    }
    fun json() = JSONObject().put("name",title).put("colors",JSONArray(colors.map { it.rgbHex().drop(1) }))
    companion object {
        fun readAll(text: String, builtins: Boolean = false): List<Palette> {
            val a=JSONArray(text)
            return List(a.length()) { read(a.getJSONObject(it),builtins) }
        }
        private fun read(j: JSONObject, trusted: Boolean): Palette {
            val c=j.getJSONArray("colors")
            require(c.length() in 1..256)
            return Palette(j.getString("name"),List(c.length()) { parseRgb("#"+c.getString(it).removePrefix("#")) },
                if (trusted) j.optString("author") else "",if (trusted) j.optString("slug") else "")
        }
        fun parse(text: String, name: String="Imported"): Palette {
            val body=text.trim().removePrefix("\ufeff")
            if(body.startsWith("{")) return read(JSONObject(body),false)
            val rows=body.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
            val values=if(body.startsWith("GIMP Palette") || body.startsWith("JASC-PAL")) {
                rows.drop(if(body.startsWith("GIMP"))1 else 3).mapNotNull { row ->
                    if(row.startsWith("#") || row.startsWith("Name:") || row.startsWith("Columns:")) null
                    else {
                        val rgb=row.split(Regex("\\s+")).take(3).map { it.toInt() }
                        require(rgb.size==3 && rgb.all { it in 0..255 }) { "Unexpected RGB value." }
                        -0x1000000 or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
                    }
                }
            } else body.split(Regex("[,;\\s]+")).filter(String::isNotEmpty).map { parseRgb("#"+it.removePrefix("#")) }
            return Palette(name,values.distinct())
        }
    }
}

/** Treat a typed name as a label. Keep one spelling for case and whitespace
 * comparisons even when the device locale changes. */
private fun key(name:String)=name.trim().lowercase()

private fun availableTitle(title:String, reserved:Set<String>, copy:Boolean=false):String {
    val root=title.trim()
    var i=1
    while(true) {
        val suffix=(if(copy) " copy" else "") + (if(i==1) "" else " $i")
        var prefix=root.take(80-suffix.length).trimEnd()
        if(prefix.lastOrNull()?.isHighSurrogate()==true) prefix=prefix.dropLast(1)
        val candidate=prefix+suffix
        if(key(candidate) !in reserved) return candidate
        i++
    }
}

fun paletteTitle(title:String,taken:List<Palette>,copy:Boolean=false)=
    availableTitle(title,taken.mapTo(mutableSetOf()) { key(it.title) },copy)

fun paletteInUse(name:String,taken:List<Palette>,excluding:Int = -1):Boolean =
    taken.indices.any { it!=excluding && key(taken[it].title)==key(name) }

/** Older versions allowed duplicate titles, including built-in names.
 * Keep every swatch and its position, reserving all existing labels before
 * assigning suffixes so that a later, explicitly named palette keeps its name. */
fun distinguishPalettes(saved:List<Palette>,builtins:List<Palette>):List<Palette> {
    val used=builtins.mapTo(mutableSetOf()) { key(it.title) }
    val reserved=saved.mapTo(used.toMutableSet()) { key(it.title) }
    return saved.map { p ->
        if(used.add(key(p.title))) p
        else {
            val name=availableTitle(p.title,reserved)
            reserved.add(key(name))
            p.copy(title=name)
        }
    }
}

enum class PixelTool(val label: String) { PEN("Pen"), ERASE("Erase"), FILL("Fill"), PICK("Pick colour"), PAN("Move") }

/** A whole drag is one undo operation. The path bridges dropped touch samples. */
fun paint(input: List<Int>, start: Int, end: Int, tool: PixelTool, color: Int): List<Int> {
    if(end !in 0..255 || start !in 0..255 || tool==PixelTool.PICK || tool==PixelTool.PAN) return input
    val result=input.toMutableList()
    if(tool==PixelTool.FILL) {
        val from=input[end]
        if(color==from) return input
        val todo=ArrayDeque<Int>()
        fun add(i: Int) {
            if(result[i]==from) { result[i]=color;todo.add(i) }
        }
        add(end)
        while(todo.isNotEmpty()) {
            val i=todo.removeFirst()
            if(i%16>0) add(i-1)
            if(i%16<15) add(i+1)
            if(i>=16) add(i-16)
            if(i<240) add(i+16)
        }
    } else {
        val x=start%16
        val y=start/16
        val dx=end%16-x
        val dy=end/16-y
        val n=maxOf(kotlin.math.abs(dx),kotlin.math.abs(dy),1)
        for(i in 0..n) {
            val column=Math.round(x+dx*i/n.toFloat())
            val row=Math.round(y+dy*i/n.toFloat())
            result[row*16+column]=if (tool==PixelTool.ERASE) 0 else color
        }
    }
    return result
}
