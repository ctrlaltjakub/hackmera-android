package computer.jakub.hackmera

import computer.jakub.hackmera.camera.RemoteKey
import computer.jakub.hackmera.camera.RemoteScreen
import computer.jakub.hackmera.camera.RemoteVideo.*
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteVideoTest {
    private fun screen(mode:Int,result:Int=0,locked:Boolean=false)=
        RemoteScreen(7,1,1,mode,locked,if(result==0) 0 else 1,result,ByteArray(25600),0x82)

    @Test fun warnFromTheMomentAStartIsQueuedUntilVideoIsKnownIdle() {
        val video=NONE.observed(screen(4),false)
        assertEquals(IDLE,video)
        assertEquals(IDLE,video.queued(RemoteKey.BACK))
        val queued=video.queued(RemoteKey.SHUTTER)
        assertEquals(POSSIBLE,queued)
        assertEquals(POSSIBLE,queued.observed(screen(4),true))
        assertEquals(POSSIBLE,queued.observed(screen(4,result=1),false))
        assertEquals(POSSIBLE,queued.observed(screen(4,locked=true),false))
        assertEquals(IDLE,queued.observed(screen(4,result=3),false))
    }

    @Test fun anUnconfirmedStopStillNeedsTheWarning() {
        val recording=NONE.observed(screen(5,locked=true),false)
        assertEquals(POSSIBLE,recording)
        val stopping=recording.queued(RemoteKey.SHUTTER)
        assertEquals(POSSIBLE,stopping)
        assertEquals(POSSIBLE,stopping.observed(screen(5,result=2),false))
        assertEquals(IDLE,stopping.observed(screen(4,result=2),false))
    }

    @Test fun otherModesHaveNoVideoWarning() {
        for(mode in listOf(2,3,6)) {
            val state=POSSIBLE.observed(screen(mode),false)
            assertEquals(NONE,state)
            assertEquals(NONE,state.queued(RemoteKey.SHUTTER))
        }
    }
}
