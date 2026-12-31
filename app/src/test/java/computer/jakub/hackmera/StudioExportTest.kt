package computer.jakub.hackmera

import computer.jakub.hackmera.camera.Capture
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.Raw
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class StudioExportTest {
    @Test fun recordedGeometryWinsAndOnlyUntaggedRawUsesExtraDetail() {
        val raw=Raw(ByteArray(1_152_000),null)
        for(detail in listOf(false,true)) {
            val fallback=raw.studioFrame("Photo","key",detail)
            assertEquals(if(detail) 960 else 800,fallback.width)
            assertSame(raw.packed,fallback.raw)
            assertNull(fallback.capture)
            assertNull(fallback.capturedAt)
            for(width in listOf(800,960)) {
                val shot=Capture(12,width,"MONO",Simulation.example().values)
                val frame=raw.copy(capture=shot).studioFrame("Photo","key",detail,capturedAt=1700000000000L)
                assertEquals(width,frame.width)
                assertSame(shot,frame.capture)
                assertEquals(1700000000000L,frame.capturedAt)
                assertEquals("key",frame.rotationKey)
            }
        }
    }

    @Test fun jsonBackupKeepsOneCompleteRecipeAsReviewed() {
        val icon=Simulation.example().icon.toMutableList()
        val values=dials.mapIndexed { i,d -> if(i%2==0) d.min else d.max }.toMutableList()
        val source=Simulation("Łódź 1995",enabled=false,icon=icon,values=values)
        val expected=source.copy(icon=icon.toList(),values=values.toList())
        val export=StudioExport(StudioFormat.JSON,source)
        icon.fill(0)
        values[0]=0
        var closed=false
        val out=object:ByteArrayOutputStream() {
            override fun close() { super.close();closed=true }
        }
        export.save({ out },{
            assertTrue(closed)
            out.toByteArray().inputStream()
        })
        assertEquals('{',out.toByteArray().first().toInt().toChar())
        assertEquals(expected,Recipe.read(out.toByteArray()))
    }

    @Test fun missingTruncatedCorruptedOrExtendedReadbackFails() {
        val export=StudioExport(StudioFormat.JSON,Simulation.example())
        val data=export.encode()
        for(copy in listOf(null,data.copyOf(data.size-1),data.clone().also { it[4]=0 },data+1.toByte())) {
            assertThrows(IllegalStateException::class.java) {
                export.save({ ByteArrayOutputStream() },{ copy?.inputStream() })
            }
        }
        assertThrows(IllegalStateException::class.java) {
            export.save({ ByteArrayOutputStream() },{ throw IOException("Disconnected") })
        }
        assertThrows(IllegalStateException::class.java) {
            export.save({ null },{ error("Should not reopen a failed write") })
        }
    }

    @Test fun jpegDocumentsCannotBecomeRawFramesEvenAtThePackedSensorSize() {
        val jpeg=byteArrayOf(-1,-40,-1,-32,0,16,74,70,73,70)
        for(size in listOf(jpeg.size,1_152_000,1_164_848,1_843_712)) {
            val error=assertThrows(IllegalArgumentException::class.java) {
                Raw.decode(jpeg.copyOf(size)).studioFrame("Renamed.dng","key",false)
            }
            assertTrue(error.message.orEmpty().contains("JPEG"))
        }
    }

    @Test fun onlyJpegExportTakesARawFrameAndRequiresOne() {
        val source=Frame(raw=ByteArray(1_152_000))
        val film=Simulation.example()
        assertThrows(IllegalArgumentException::class.java) { StudioExport(StudioFormat.JPEG,film) }
        assertThrows(IllegalArgumentException::class.java) { StudioExport(StudioFormat.JPEG,film,source,4) }
        assertThrows(IllegalArgumentException::class.java) { StudioExport(StudioFormat.PNG,film,source) }
        assertThrows(IllegalArgumentException::class.java) { StudioExport(StudioFormat.JSON,film,source) }
    }
}
