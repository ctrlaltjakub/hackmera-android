package computer.jakub.hackmera.film

import android.graphics.Bitmap
import computer.jakub.hackmera.camera.Capture
import computer.jakub.hackmera.media.Raw

/** One packed 1280 × 720, 10-bit Charmera sensor frame for preview and export. */
class Frame(
    val raw: ByteArray, val width: Int = 960,
    val name: String = "", val rotationKey: String = name, val capture: Capture? = null,
    val partnerRotationKey: String? = null
) {
    init {
        require(width == 960 || width == 800)
        require(raw.size == 1_152_000)
        if (capture != null) require(width == capture.width)
    }
}

/** Camera metadata takes precedence over the current Extra detail setting.
 * Older RAW formats and DNGs without metadata need the user's fallback. */
internal fun Raw.studioFrame(name:String,rotationKey:String,detail:Boolean,partnerRotationKey:String?=null)=Frame(
    raw=packed,width=capture?.width ?: if(detail) 960 else 800,
    name=name,rotationKey=rotationKey,capture=capture,partnerRotationKey=partnerRotationKey
)

/** Match the recorded settings without overwriting an edited local copy
 * that still shares a camera identifier. */
internal fun Capture.recordedSimulation(local:List<Simulation>, onCamera:List<Simulation>):Simulation? {
    val recorded=values ?: return null
    val label=cameraLabel(name).trim()
    fun List<Simulation>.match()=firstOrNull { it.values==recorded && it.name==name }
        ?: firstOrNull { label.isNotEmpty() && it.values==recorded && it.cameraName.trim()==label }
    local.match()?.let { return it }
    onCamera.match()?.let { match ->
        return if(local.none { it.cardId==match.cardId }) match
            else match.copy(id=java.util.UUID.randomUUID().toString())
    }
    local.firstOrNull { it.values==recorded }?.let { return it }
    return Simulation(name,values=recorded)
}

object Engine {
    init { System.loadLibrary("hackmera") }

    private external fun render(raw: ByteArray, output: Bitmap, w: Int, values: ByteArray, legacy: Boolean): Boolean

    fun develop(frame: Frame, settings: List<Int> = neutral, legacy: Boolean = false): Bitmap {
        checkLook(settings)
        val output = Bitmap.createBitmap(frame.width,frame.width*3/4,Bitmap.Config.ARGB_8888)
        check(render(frame.raw,output,frame.width,ByteArray(settings.size){ settings[it].toByte() },legacy)) {
            "The preview couldn't be developed. Your original is safe."
        }
        return output
    }
}
