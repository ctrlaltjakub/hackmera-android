package computer.jakub.hackmera

import computer.jakub.hackmera.camera.RemoteKey
import computer.jakub.hackmera.camera.RemoteScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Same sequence over the JVM pipe and Android touch controls. The guest
 * checks the actual RAW setting and selected files on its synthetic card. */
internal fun hybridNavigation(press:(RemoteKey,Boolean)->RemoteScreen) {
    fun step(key:RemoteKey,mode:Int,held:Boolean=false,place:Int=0) {
        val screen=press(key,held)
        assertTrue(screen.navigation && screen.ready && screen.limited)
        assertEquals(2,screen.result)
        assertEquals(mode,screen.mode)
        assertEquals(place,screen.galleryPlace)
        assertTrue(!screen.supports(RemoteKey.POWER))
        if(mode==6) {
            assertTrue(screen.supports(RemoteKey.UP) && screen.supports(RemoteKey.DOWN))
            assertTrue(!screen.supports(RemoteKey.SHUTTER) && !screen.supports(RemoteKey.PLAY,true))
        }
    }
    step(RemoteKey.PLAY,3)
    step(RemoteKey.UP,11,held=true)
    step(RemoteKey.DOWN,11)
    repeat(2) { step(RemoteKey.PLAY,11) }
    step(RemoteKey.BACK,3)
    repeat(2) { step(RemoteKey.SHUTTER,3) }
    step(RemoteKey.PLAY,6,place=0x10001)
    step(RemoteKey.UP,6,place=0x10000)
    step(RemoteKey.DOWN,6,place=0x10001)
    step(RemoteKey.BACK,2)
}
