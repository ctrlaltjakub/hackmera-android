package computer.jakub.hackmera.film

import android.graphics.Bitmap
import android.graphics.Color

internal class PhotoSample(val colours:List<Int>,val brightness:IntArray)

/** Match the web editor's stride, brightness bins and preference for distinct
 * colours. A flat image should offer one swatch, even in the final pass. */
internal fun samplePhoto(bitmap:Bitmap):PhotoSample {
    val bins=IntArray(128)
    val groups=linkedMapOf<Int,IntArray>()
    val row=IntArray(bitmap.width)
    var x=0
    for(y in 0 until bitmap.height) {
        bitmap.getPixels(row,0,row.size,0,y,row.size,1)
        while(x<row.size) {
            val p=row[x]
            val r=Color.red(p)
            val g=Color.green(p)
            val b=Color.blue(p)
            bins[(r*77+g*150+b*29) ushr 9]++
            val group=groups.getOrPut(p and 0xe0e0e0) { IntArray(4) }
            group[0]++
            group[1]+=r
            group[2]+=g
            group[3]+=b
            x+=7
        }
        x-=row.size
    }
    val candidates=groups.values.sortedByDescending { it[0] }.map {
        fun average(i:Int)=(it[i]+it[0]/2)/it[0]
        Color.rgb(average(1),average(2),average(3))
    }
    fun distance(a:Int,b:Int):Int {
        val r=Color.red(a)-Color.red(b)
        val g=Color.green(a)-Color.green(b)
        val blue=Color.blue(a)-Color.blue(b)
        return r*r+g*g+blue*blue
    }
    val chosen=mutableListOf<Int>()
    for(gap in listOf(58,27,1)) for(c in candidates) {
        if(chosen.size==6) break
        if(chosen.none { distance(it,c)<gap*gap }) chosen.add(c)
    }
    return PhotoSample(chosen.sortedBy { Color.red(it)+2*Color.green(it)+Color.blue(it) },bins)
}
