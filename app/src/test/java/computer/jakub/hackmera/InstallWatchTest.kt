package computer.jakub.hackmera

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InstallWatchTest {
    private val usb=listOf("camera")
    private val drive=listOf("camera-drive")
    private val none=emptyList<String>()

    private fun detached()=InstallWatch().apply {
        assertFalse(observe(none,none))
        assertTrue(observe(usb,drive))
        assertFalse(observe(none,drive))
        assertTrue(waitingForRemoval)
    }

    @Test fun missingVolumeEventNeedsAnActualGapBeforeTheNextMount()=runBlocking {
        assertFalse(detached().observe(usb,drive))
        val watch=detached()
        var samples=0
        watch.awaitRemoval({}) {
            samples++
            VolumeRemoval.sample({true},{samples==3})
        }
        assertEquals(3,samples)
        assertFalse(watch.waitingForRemoval)
        assertFalse(watch.observe(usb,none))
        assertTrue(watch.observe(usb,drive))
        assertFalse(watch.observe(usb,drive+"other"))
        assertFalse(watch.observe(usb,drive))
    }

    @Test fun aLingeringDriveNeverBecomesAbsentByTimeout()=runBlocking {
        val watch=detached()
        var elapsed=0L
        var samples=0
        watch.awaitRemoval({ elapsed+=it }) { samples++; VolumeRemoval.LINGERING }
        assertTrue(elapsed in 1..60_000L)
        assertTrue(samples in 1..10)
        assertFalse(watch.waitingForRemoval)
        assertFalse(watch.observe(usb,drive))
    }

    @Test fun replugOrReadFailureDuringTheCheckEndsTheAttempt()=runBlocking {
        val interrupted=listOf<()->VolumeRemoval>(
            { VolumeRemoval.sample({false},{true}) },
            { VolumeRemoval.sample({error("USB unavailable")},{true}) },
            { VolumeRemoval.sample({true},{error("Volumes unavailable")}) },
            { var first=true; VolumeRemoval.sample({first.also { first=false }},{true}) },
            { var first=true; VolumeRemoval.sample({check(first);first=false;true},{true}) }
        )
        for(read in interrupted) {
            val watch=detached()
            var samples=0
            watch.awaitRemoval({}) { samples++; read() }
            assertEquals(1,samples)
            assertFalse(watch.observe(usb,drive))
        }
    }

    @Test fun aNewerCallbackOrLeavingTheAppInvalidatesThePendingRead()=runBlocking {
        val watch=detached()
        watch.awaitRemoval({}) {
            assertFalse(watch.observe(usb,none))
            VolumeRemoval.EMPTY
        }
        assertFalse(watch.observe(usb,drive))
        val later=detached()
        var samples=0
        later.awaitRemoval({}) {
            if(++samples==1) {
                assertFalse(later.observe(none,listOf(null)))
                VolumeRemoval.EMPTY
            } else VolumeRemoval.STOP
        }
        assertFalse(later.observe(usb,drive))
        val covered=detached()
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            covered.awaitRemoval({}) { awaitCancellation() }
        }
        job.cancelAndJoin()
        assertFalse(covered.observe(usb,drive))
    }
}
