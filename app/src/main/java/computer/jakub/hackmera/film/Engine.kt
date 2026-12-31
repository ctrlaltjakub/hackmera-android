package computer.jakub.hackmera.film

import android.graphics.Bitmap
import computer.jakub.hackmera.camera.Capture
import computer.jakub.hackmera.media.Raw

/** One packed 1280 × 720, 10-bit Charmera sensor frame for preview and export. */
class Frame(
    val raw: ByteArray, val width: Int = 960,
    val name: String = "", val rotationKey: String = name, val capture: Capture? = null,
    val partnerRotationKey: String? = null, val capturedAt: Long? = null
) {
    init {
        require(width == 960 || width == 800)
        require(raw.size == 1_152_000)
        if (capture != null) require(width == capture.width)
    }
}

/** Camera metadata takes precedence over the current Extra detail setting.
 * Older RAW formats and DNGs without metadata need the user's fallback. */
internal fun Raw.studioFrame(name:String,rotationKey:String,detail:Boolean,partnerRotationKey:String?=null,
                             capturedAt:Long?=null)=Frame(
    raw=packed,width=capture?.width ?: if(detail) 960 else 800,
    name=name,rotationKey=rotationKey,capture=capture,partnerRotationKey=partnerRotationKey,capturedAt=capturedAt
)

/** Camera films are already imported into the phone library. Prefer the
 * recorded name, allowing for the camera's shortened label. After a rename,
 * only select a match if the recorded settings identify exactly one film.
 * Never overwrite a local edit or invent a new film while opening a RAW. */
internal fun Capture.matchingSimulation(local:List<Simulation>):Simulation? {
    val recorded=values ?: return null
    val matches=local.filter { it.values==recorded }
    val label=cameraLabel(name).trim()
    return matches.firstOrNull { it.name==name }
        ?: matches.singleOrNull { label.isNotEmpty() && it.cameraName.trim()==label }
        ?: matches.singleOrNull()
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
