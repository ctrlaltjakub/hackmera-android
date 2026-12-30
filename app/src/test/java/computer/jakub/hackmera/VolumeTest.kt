package computer.jakub.hackmera

import computer.jakub.hackmera.camera.FolderRequests
import computer.jakub.hackmera.camera.VolumeTracker
import computer.jakub.hackmera.camera.VolumeTracker.Access.*
import org.junit.Assert.*
import org.junit.Test

class VolumeTest {
    @Test fun writeGrantDoesNotOverrideMountState() {
        val tracker=VolumeTracker()
        val id="FEED-4321"
        fun mount(mode:VolumeTracker.Access)=tracker.update(id,listOf("feed-4321" to mode))
        assertTrue(mount(READ_WRITE).canWrite(true))
        val locked=mount(READ_ONLY)
        assertTrue(locked.available)
        assertTrue(locked.reopen)
        assertFalse(locked.canWrite(true))
        assertFalse(mount(READ_ONLY).reopen)
        assertFalse(tracker.update(id,emptyList()).canWrite(true))
        assertFalse(mount(UNAVAILABLE).canWrite(true))
        val writable=mount(READ_WRITE)
        assertTrue(writable.reopen)
        assertTrue(writable.canWrite(true))
        assertFalse(writable.canWrite(false))
        assertFalse(tracker.update(id,listOf(id to READ_WRITE,id to READ_ONLY)).canWrite(true))
    }

    @Test fun firstReadOnlyObservationReopensAnEarlierGrant() {
        val tracker=VolumeTracker()
        val id="CAFE-0011"
        assertTrue(tracker.update(null,emptyList()).canWrite(true))
        assertFalse(tracker.update(null,emptyList()).canWrite(false))
        assertTrue(tracker.update(id,emptyList()).canWrite(true))
        val locked=tracker.update(id,listOf(id to READ_ONLY))
        assertTrue(locked.reopen)
        assertFalse(locked.canWrite(true))
    }

    @Test fun folderChoiceHasPriorityOverSavedDriveDuringRestartAndMount() {
        val request=FolderRequests()
        val saved="previous"
        assertEquals(saved,request.automatic(saved,paused=false,remoteOnly=false))
        assertTrue(request.begin())
        assertFalse(request.begin())
        assertNull(request.automatic(saved,paused=false,remoteOnly=false))
        val restored=FolderRequests()
        if(request.pending) restored.begin()
        assertNull(restored.automatic(saved,paused=false,remoteOnly=false))
        restored.finish()
        assertEquals("selected",restored.automatic("selected",paused=false,remoteOnly=false))
        request.finish() // cancelled picker
        assertEquals(saved,request.automatic(saved,paused=false,remoteOnly=false))
        assertTrue(request.begin())
    }

    @Test fun remoteOnlyNeverOpensSavedStorage() {
        val request=FolderRequests()
        assertNull(request.automatic("saved",paused=false,remoteOnly=true))
        assertNull(request.automatic("saved",paused=true,remoteOnly=false))
        assertNull(request.automatic(null,paused=false,remoteOnly=false))
        assertEquals("saved",request.automatic("saved",paused=false,remoteOnly=false))
    }

    @Test fun ejectionCableStillAttached() {
        val t=VolumeTracker()
        val id="abcd-0111"
        val online="ABCD-0111" to READ_WRITE
        fun event(vararg disks:Pair<String,VolumeTracker.Access>)=t.update(id,disks.toList())
        assertTrue(event().available)
        assertTrue(event(online).available)
        assertFalse(event(online,"aa00-ab32" to UNAVAILABLE).reopen)
        assertFalse(event().available)
        assertFalse(event(id to UNAVAILABLE).available)
        assertTrue(event(online).reopen)
        assertFalse(event(online).reopen)
        assertTrue(event(id to READ_ONLY).reopen)
        assertFalse(event(online,online).available)
        assertTrue(t.update(null,emptyList()).available)
        assertTrue(t.update("eeee-1234",listOf(online)).available)
    }
}
