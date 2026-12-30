package computer.jakub.hackmera

import computer.jakub.hackmera.ui.viewerSample
import org.junit.Assert.*
import org.junit.Test

class ViewerSampleTest {
    @Test fun cameraJpegsStaySharpAndOversizedFilesAreBoundedBeforeDecode() {
        assertEquals(1,viewerSample(1440,1080))
        assertEquals(1,viewerSample(960,720))
        for((w,h) in listOf(5000 to 5000,4200 to 3000,6000 to 4000,1024 to 8193,20000 to 1000)) {
            val n=viewerSample(w,h)
            assertEquals(0,n and (n-1))
            assertTrue(((w+n-1)/n)*((h+n-1)/n)<=2_100_000)
            assertTrue((maxOf(w,h)+n-1)/n<=2600)
        }
    }
}
