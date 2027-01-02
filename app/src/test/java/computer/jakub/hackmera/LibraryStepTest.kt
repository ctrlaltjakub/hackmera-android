package computer.jakub.hackmera

import org.junit.Assert.*
import org.junit.Test

class LibraryStepTest {
    @Test fun reinstallNeedsThePhoneFoldersEvenWhenTheCameraWasAllowed() {
        fun next(documents:Boolean=false,pictures:Boolean=false,movies:Boolean=false,completed:Boolean=false)=
            LibraryStep.next(documents,true,pictures,movies,completed)
        assertEquals(LibraryStep.DOCUMENTS,next())
        assertEquals(LibraryStep.PICTURES,next(documents=true))
        assertEquals(LibraryStep.MOVIES,next(documents=true,pictures=true))
        // Process death after Android granted the last picker but before
        // recovery finished must never start a fresh upload on reconnect.
        assertEquals(LibraryStep.CHECK,next(true,true,true))
        assertEquals(LibraryStep.READY,next(true,true,true,true))
    }

    @Test fun aPriorSetupCannotReplaceMissingReadWritePermissions() {
        val both=listOf(true,false)
        for(docs in both) for(photos in both) for(movies in both) for(completed in both) {
            val step=LibraryStep.next(docs,true,photos,movies,completed)
            assertEquals(docs && photos && movies && completed,step==LibraryStep.READY)
        }
        assertEquals(LibraryStep.PICTURES,LibraryStep.next(true,true,false,true,true))
        assertEquals(LibraryStep.MOVIES,LibraryStep.next(true,true,true,false,true))
        assertEquals(LibraryStep.DOCUMENTS,LibraryStep.next(false,true,true,true,true))
    }

    @Test fun onOlderAndroidOnlyThePortableLibraryIsRequired() {
        assertEquals(LibraryStep.DOCUMENTS,LibraryStep.next(false,false,false,false,true))
        assertEquals(LibraryStep.CHECK,LibraryStep.next(true,false,false,false,false))
        assertEquals(LibraryStep.READY,LibraryStep.next(true,false,false,false,true))
    }

    @Test fun aWaitingImportRunsOnceAfterSetupWithoutRepeatingTheClockSync() {
        val sync=ConnectionSync()
        sync.observe("usb",importNew=true,setClock=true,moveRaw=true)
        fun check(step:LibraryStep)=sync.next("usb",blocked=false,ready=true,
            hasMedia=step==LibraryStep.READY,canSetTime=true,canMove=step==LibraryStep.READY)
        assertEquals(ConnectionSync.Action.CLOCK,check(LibraryStep.DOCUMENTS))
        for(step in LibraryStep.entries.filter { it!=LibraryStep.READY }) assertNull(check(step))
        assertEquals(ConnectionSync.Action.IMPORT_AND_MOVE,check(LibraryStep.READY))
        assertNull(check(LibraryStep.READY))
    }
}
