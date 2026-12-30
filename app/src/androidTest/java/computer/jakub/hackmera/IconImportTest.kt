package computer.jakub.hackmera

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.film.Recipe
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.ui.cover
import computer.jakub.hackmera.ui.importIcon
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class) class IconImportTest {
    private fun png(w:Int,h:Int,pixel:(Int,Int)->Int):ByteArray {
        val source=Bitmap.createBitmap(IntArray(w*h) { pixel(it%w,it/w) },w,h,Bitmap.Config.ARGB_8888)
        return try {
            val encoded=ByteArrayOutputStream()
            assertTrue(source.compress(Bitmap.CompressFormat.PNG,100,encoded))
            encoded.toByteArray()
        } finally { source.recycle() }
    }

    private val pattern=List(256) { i ->
        if(i%5==0) 0 else Color.rgb(i%16*17,i/16*17,i)
    }

    private fun cropped(w:Int,h:Int) {
        val side=minOf(w,h)
        val data=png(w,h) { x,y ->
            val col=x-(w-side)/2
            val row=y-(h-side)/2
            if(col !in 0 until side || row !in 0 until side) Color.MAGENTA
            else pattern[row*16/side*16+col*16/side]
        }
        assertEquals(pattern,importIcon(data))
    }

    @Test fun widePhotosLoseEqualSideMarginsWithoutSqueezingTheCentre() {
        cropped(32,16)
        cropped(48,32)
    }

    @Test fun tallPhotosLoseEqualTopAndBottomMarginsWithoutSqueezingTheCentre() {
        cropped(16,32)
        cropped(32,48)
    }

    @Test fun opacityBelow120BecomesTransparentAndTheRestBecomesOpaque() {
        val levels=listOf(0,1,118,119,120,121,127,128,255)
        val image=png(16,16) { x,_ -> Color.argb(levels[x%levels.size],0,255,0) }
        val pixels=importIcon(image)
        assertEquals(256,pixels.size)
        pixels.forEachIndexed { i,p ->
            assertEquals(if(levels[i%16%levels.size]<120) 0 else Color.GREEN,p)
        }
    }

    @Test fun resamplingCombinesAlphaBeforeApplyingTheThreshold() {
        // Each two-by-two source block has either 25% or 50% coverage.
        val image=png(32,32) { x,y ->
            if(x%2==0 && (x>=16 || y%2==0)) Color.RED else Color.TRANSPARENT
        }
        assertEquals(List(256) { if(it%16<8) 0 else Color.RED },importIcon(image))
    }

    @Test fun simulationPngKeepsTheSameTransparentCellsInThePictureAndRecipe() {
        val simulation=Simulation("Corners",icon=pattern)
        val png=simulation.cover()
        assertEquals(pattern,importIcon(png))
        assertEquals(simulation,Recipe.read(png))
        assertEquals(pattern,importIcon(simulation.copy(icon=importIcon(png)).cover()))
    }
}
