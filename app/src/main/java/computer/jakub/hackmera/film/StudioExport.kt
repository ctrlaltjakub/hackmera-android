package computer.jakub.hackmera.film

import android.graphics.Bitmap
import android.graphics.Matrix
import computer.jakub.hackmera.camera.iconForCard
import computer.jakub.hackmera.camera.prefix
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal enum class StudioFormat(val mime:String,val extension:String) {
    PNG("image/png","png"), JSON("application/json","json"), JPEG("image/jpeg","jpg")
}

/** The document picker may outlive the displayed source or simulation.
 * Hold the reviewed frame in memory only, never in the saved activity state. */
internal class StudioExport(val format:StudioFormat,simulation:Simulation,
                            private val source:Frame?=null,private val turns:Int=0) {
    val item=simulation.copy(icon=simulation.icon.toList(),values=simulation.values.toList())

    init {
        require((source!=null)==(format==StudioFormat.JPEG))
        require(if(source==null) turns==0 else turns in 0..3)
    }

    private fun png():ByteArray {
        val icon=Bitmap.createBitmap(item.iconForCard().toIntArray(),16,16,Bitmap.Config.ARGB_8888)
        val cover=try { Bitmap.createScaledBitmap(icon,256,256,false) } finally { icon.recycle() }
        val bytes=ByteArrayOutputStream()
        try {
            check(cover.compress(Bitmap.CompressFormat.PNG,100,bytes)) { "PNG export failed." }
        } finally { cover.recycle() }
        return Recipe.embed(bytes.toByteArray(),item)
    }

    private fun jpeg():ByteArray {
        val image=Engine.develop(checkNotNull(source),item.values)
        val bytes=ByteArrayOutputStream()
        try {
            val rotated=if(turns==0) image else Bitmap.createBitmap(image,0,0,image.width,image.height,
                Matrix().apply { postRotate(90f*turns) },false)
            try {
                check(rotated.compress(Bitmap.CompressFormat.JPEG,97,bytes)) { "JPEG export failed." }
            } finally { if(rotated!==image) rotated.recycle() }
        } finally { image.recycle() }
        return bytes.toByteArray()
    }

    internal fun encode():ByteArray=when(format) {
        StudioFormat.PNG -> png()
        StudioFormat.JSON -> item.json().toString(2).toByteArray()
        StudioFormat.JPEG -> jpeg()
    }

    fun save(write:()->OutputStream?,read:()->InputStream?) {
        val data=encode()
        val failure="Couldn’t save and verify the export. Check the destination before trying again."
        try {
            checkNotNull(write()) { failure }.use { it.write(data) }
            val saved=checkNotNull(read()) { failure }.use { it.prefix(data.size+1) }
            check(data.contentEquals(saved)) { failure }
        } catch(e:IOException) {
            throw IllegalStateException(failure,e)
        }
    }
}
