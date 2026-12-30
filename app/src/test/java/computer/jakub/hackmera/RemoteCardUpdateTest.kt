package computer.jakub.hackmera

import computer.jakub.hackmera.camera.HybridUpdate.Phase
import computer.jakub.hackmera.camera.HybridKit
import computer.jakub.hackmera.ui.remoteGuideAvailable
import computer.jakub.hackmera.ui.CameraRoute
import computer.jakub.hackmera.ui.cameraRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteCardUpdateTest {
    private fun route(remotes:Int=1,storage:Boolean=false,required:Boolean=false,checking:Boolean=false,
                      pending:Boolean=true,phase:Phase=Phase.NONE,open:Boolean=true)=
        cameraRoute(softwareOpen=open,checking=checking,required=required,remotes=remotes,
            storage=storage,pending=pending,phase=phase)

    @Test fun remoteTemporarilyReplacesTheOpenUpdateSheet() {
        assertEquals(CameraRoute.SOFTWARE,route(storage=true,remotes=0,phase=Phase.RESTART))
        assertEquals(CameraRoute.SOFTWARE,route(remotes=0))
        assertEquals(CameraRoute.REMOTE_UPDATE,route())
        assertEquals(CameraRoute.SOFTWARE,route(remotes=0,storage=true))
        assertEquals(CameraRoute.SOFTWARE,route(remotes=0,storage=true,pending=false,phase=Phase.CONFIRMED))
    }

    @Test fun onlyASingleRemoteAndADisconnectedCardUpdateCanTakePriority() {
        assertEquals(CameraRoute.SOFTWARE,route(remotes=2))
        assertEquals(CameraRoute.SOFTWARE,route(storage=true))
        assertEquals(CameraRoute.SOFTWARE,route(pending=false))
        for(phase in Phase.entries.filter { it!=Phase.NONE })
            assertEquals(CameraRoute.SOFTWARE,route(phase=phase))
        assertEquals(CameraRoute.SOFTWARE,route(required=true))
        assertEquals(CameraRoute.CAMERA,route(checking=true))
    }

    @Test fun noRemoteStartupAdviceDuringUpdateOrRecovery() {
        for(phase in Phase.entries) {
            assertEquals(false,remoteGuideAvailable(phase,true,null))
            assertEquals(phase==Phase.NONE || phase==Phase.CONFIRMED,remoteGuideAvailable(phase,false,null))
        }
        assertEquals(false,HybridKit.remoteMenu(null))
        assertEquals(false,HybridKit.remoteMenu("0.3.3-dev"))
        assertEquals(true,HybridKit.remoteMenu("0.3.4-dev"))
        assertEquals(true,HybridKit.remoteMenu(HybridKit.VERSION))
    }

    @Test fun ordinaryCameraNavigationStillShowsTheReminderWithoutOpeningSoftware() {
        assertEquals(CameraRoute.REMOTE_UPDATE,route(open=false))
        assertEquals(CameraRoute.CAMERA,route(open=false,storage=true,remotes=0))
        assertEquals(CameraRoute.CAMERA,route(open=false,pending=false))
    }
}
